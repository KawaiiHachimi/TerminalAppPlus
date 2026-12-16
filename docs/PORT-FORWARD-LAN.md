# 端口转发到局域网

面向"把 Guest 里跑的服务直接给同一局域网的电脑/手机用"，以及把 Guest 的特权端口映射到手机高位端口。

## 行为

端口链路没有变，只换了监听地址和启用策略：

```text
局域网设备 → 手机 0.0.0.0:port
  → ForwarderHost 监听（原为 127.0.0.1）
  → vsock 7682(TCP) / 7685(UDP) → Guest terminal-plus-proxy.py
  → Guest 127.0.0.1:port
```

「设置 → 端口」页面顶部有两个开关，都默认开启：

| 开关 | 作用 |
| --- | --- |
| 自动转发全部监听端口 | 不再逐个勾选。Guest 上报的所有监听端口**加上手动添加的保存端口**都转发，单个端口开关变成"排除" |
| 允许局域网访问 | 监听 `0.0.0.0` 和 `::`。关闭后只监听回环，与 AOSP 原行为一致 |

首次进入页面且局域网访问开启时弹一次确认提示，确认后不再弹出（`lan_warning_ack`）。`ACCESS_LOCAL_NETWORK` 未授权时页面会显示红色提示。

端口列表里的开关语义随策略切换：自动转发开启时关掉某个端口＝排除该端口，不会从列表中删除；自动转发关闭时关掉＝取消勾选，端口回到"已保存端口"。

### 已保存端口

- 手动添加的端口同时进入"已保存端口"和启用集合；自动转发开启时它们也会被转发，除非被单独排除。
- 已保存端口行的右侧是删除按钮（×）：调用 `removeSavedPort()`，会把它从保存列表和排除集合里一起移除，而不是只加入排除列表。
- 已保存端口同样会显示绑定失败原因和连接统计。

### 端口映射（手机端口 → Guest 端口）

「端口映射」区可以添加 `hostPort → guestPort` 的显式映射，协议可选 TCP 或 UDP：

- 解决 Guest 22/53 等 **< 1024 端口无法在手机侧监听**的问题：例如手机 `2222 → Guest 22 (TCP)`。
- 手机侧端口与其他应用冲突时可以换一个手机端口。
- TCP 映射的 hostPort 若同时是自动转发端口，映射优先（不再按同号转发）。
- UDP 映射走 Guest 代理的 vsock 7685 中继：每个"来源地址:端口"对应一条 vsock 连接，帧格式为 2 字节大端长度 + 数据报，双向一致。UDP 中继 60 秒无流量自动回收。
- Guest 的端口自动上报只覆盖 TCP，UDP 服务需要通过映射显式添加。

### 连接可见性

每个端口行在有流量后显示 `活跃 N · 累计 M · 最近：来源地址`（`ForwarderHost.portActivity`，保留最近 5 个来源）。

### 二维码分享

端口行右侧的分享按钮会弹出局域网访问信息：列出手机当前的私网 IPv4 地址，并为第一个地址生成二维码（TCP 为 `http://IP:端口/`，UDP 显示 `udp://IP:端口`），可一键复制。该功能只负责生成二维码，不发起任何网络请求。

## 限制

这些是当前架构的硬限制，不是配置问题：

- **手机侧端口必须 ≥ 1024**。沙箱应用不能监听特权端口；列表里低于 1024 的 Guest 端口会显示"无法转发"并禁用开关，请改用「端口映射」。
- **UDP 只支持显式映射**（见上）。
- **并发上限默认 128**（Guest 代理 `PLUS_PROXY_MAX_CONNECTIONS`，UDP 默认 64，可用 `PLUS_PROXY_UDP_MAX_CONNECTIONS` 调整），超出直接关闭连接。空闲连接默认 120 秒超时回收（`PLUS_PROXY_IDLE_TIMEOUT`），避免慢客户端长期占满槽位。
- **只能转发 Guest 上报的端口**。上报来自 cidata 里的 Rust agent，只读 `/proc/net/tcp`，因此 IPv4-only，且是周期轮询——新起的服务要等下一轮才出现。自定义镜像若没有该 agent，则回退为"只转发手动添加的端口"。
- **Guest 服务必须能从 `127.0.0.1` 连到**。只绑定在 Guest eth0 地址上的服务反而不通。
- **没有认证**。局域网内任何人可直连，Guest 里的服务自身需要密码/密钥保护。

## 安全边界

- 源地址过滤：仅接受回环、链路本地和私网来源（`10/8`、`172.16/12`、`192.168/16`、`169.254/16`、`100.64/10`、`fc00::/7`、IPv4-mapped 形式）。来自公网地址的连接在 accept 后立即关闭；UDP 同样过滤。
- 绑定失败（被系统或其他应用占用）不会崩溃，会在对应端口行显示"端口已被占用"。
- Android 17 起接收局域网 TCP 入站连接需要 `ACCESS_LOCAL_NETWORK`（NEARBY_DEVICES 权限组）。清单已声明，`BaseActivity` 在 `android.permission.flags.Flags.accessLocalNetworkPermissionEnabled()` 为 true 时申请；该 flag 为 false 时不会申请，局域网会连不通。
- 隐私：连接统计只记录对端 IP 与数量，保存在内存中，停止转发即清空。

## 默认值改回

两个默认值在 `PortsStateManager.kt` 的 `getBoolean(KEY_EXPOSE_ALL, true)` / `getBoolean(KEY_LAN_ACCESS, true)`，改成 `false` 即为默认关闭。已安装的设备以已存的 SharedPreferences 为准，改默认值不影响现有数据。

## 排查

```sh
# 宿主侧监听是否在通配地址上
adb shell 'toybox netstat -ltn | grep :18080'

# 绑定失败与非本机来源被拒
adb logcat -d | grep ForwarderHost

# 从同一局域网的电脑（Guest 里 18080 已监听、应用内该端口未被排除）
curl -v http://<手机局域网IP>:18080/
```

服务端返回内容即链路正常。若电脑连接被拒绝，先确认手机与电脑在同一网段、`ACCESS_LOCAL_NETWORK` 已授予。

## 代码位置

- `app/src/main/java/com/android/virtualization/terminal/ForwarderHost.kt`：TCP/UDP 监听、源地址过滤、绑定失败上报、连接统计、vsock 中转
- `app/src/main/java/com/android/virtualization/terminal/ForwardRules.kt`：无 Android 依赖的转发策略（端口集合、排除、映射、私网地址过滤），配套 `ForwardRulesTest`
- `app/src/main/java/com/android/virtualization/terminal/PortsStateManager.kt`：`expose_all` / `lan_access` / `excluded_ports` / `port_mappings` 持久化与 `forwardTargets()`、`reload()`
- `app/src/main/java/com/android/virtualization/terminal/new2/ui/SettingsScreen.kt`：`PortControlPage` / `PortExposureSection` / `AddPortMappingDialog` / `SharePortDialog`
- `guest/root_files/usr/local/bin/terminal-plus-proxy.py`：Guest 侧 TCP/UDP 代理，并发、空闲超时与端口下限在这里（测试：`tests/test_guest_proxy.py`）