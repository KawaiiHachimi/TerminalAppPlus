# 备份、还原与设置迁移

## 虚拟机备份（`.plusbackup.tar.gz`）

入口：虚拟机列表长按任意非内置、已安装的虚拟机 →「导出备份」；文件保存位置通过系统文件选择器（SAF）指定。还原入口：「导入自定义镜像 → 从备份还原」。

### 归档格式

gzip 压缩的 tar，条目固定为：

| 条目 | 内容 |
| --- | --- |
| `plus-backup.json` | 清单：`format=terminal-plus-backup`、`version=1`、原名称、`managedDebian`、`startupScreen` |
| `vm_config.json` | 归一化后的配置：`$PAYLOAD_DIR` 相对路径、`console_out=true`、`connect_console=false` |
| `payload/...` | 虚拟机负载目录下的全部真实文件（磁盘、内核、initrd、U-Boot、cidata.iso 或 cloud-init.iso/标记） |

- 导出前会先调用 `withStoppedProfile` 确保虚拟机已停止；虚拟机关闭中会先停止再导出。
- **内置官方 Debian 不支持导出**：它的磁盘逻辑大小按手机存储自动扩展（稀疏文件），体积过大且可重新下载，菜单项保持禁用，代码里也会拒绝。
- 自定义虚拟机导出时跳过 `profile.json`、`vm_config.json`、`vm_config.previous.json`、`vm_config.last-good.json` 这些元数据文件，还原时重新生成。

### 还原流程

1. 选择归档后在对话框中输入新虚拟机名称。
2. 必须第一个条目就是合法清单；只接受清单、`vm_config.json` 和 `payload/` 下的普通文件，拒绝绝对路径、`..` 路径逃逸、符号链接/硬链接、重复路径、超过 4096 个条目、超过大小的清单/配置。
3. 解压到 `.import-<uuid>` 暂存目录：受管 VM 的负载放到 `payload/`，自定义 VM 的负载直接放到根目录；磁盘用稀疏感知复制（`SparseFiles.copyStream`），保留空洞。
4. 校验配置引用的 kernel/initrd/bootloader/磁盘/分区路径都在 `$PAYLOAD_DIR` 内；受管 VM 缺少 `cidata.iso` 时自动补入 App 内置版本。
5. 重写 `name` 为新 ID、写入 `profile.json`、原子重命名为正式目录并刷新列表。原有虚拟机不受影响，还原结果是一台新的独立虚拟机。

## 设置导出 / 导入

入口：「设置 → 高级 → 备份与还原」。

- **导出**：通过 SAF 保存 `terminal-plus-settings.json`，内容为 `{format: "terminal-plus-settings", version: 1, prefs: {<prefs 名>: {<键>: {type, value}}}}`。
- **覆盖范围**（SharedPreferences）：`terminal_settings`、`terminal_appearance`、`terminal_console_appearance`、`vm-profiles`（当前选中的虚拟机 ID）、`<包名>.PORTS`（端口策略、排除列表、端口映射）、`<包名>.GRAPHICS`。
- **不包含**：虚拟机磁盘与每台 VM 的 `vm_config.json`（请使用虚拟机备份），也不包含 cloud-init ISO。
- **导入**：先弹确认对话框，只接受 `format`/`version` 匹配且大小不超过 512 KiB 的文件；只写入白名单中的 prefs 名；写入后立即调用 `PortsStateManager.reload()` 刷新端口策略，其余页面如仍显示旧值，重启应用即可。

## 代码位置

- `app/src/main/java/com/android/virtualization/terminal/new2/core/VmBackup.kt`：导入导出实现
- `app/src/main/java/com/android/virtualization/terminal/new2/core/SettingsBackup.kt`：设置 JSON 序列化与白名单恢复
- `app/src/main/java/com/android/virtualization/terminal/new2/ui/VmManagementPage.kt` / `VmManagementViewModel.kt`：导出菜单、还原对话框
- `app/src/main/java/com/android/virtualization/terminal/new2/ui/SettingsScreen.kt`（`AdvancedPage`）：设置导出/导入入口