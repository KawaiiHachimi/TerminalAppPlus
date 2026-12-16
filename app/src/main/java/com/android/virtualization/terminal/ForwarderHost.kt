/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal

import android.os.ParcelFileDescriptor
import android.system.virtualmachine.VirtualMachine
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Live connection counters and the most recent remote sources seen on one host port. */
data class PortActivity(
    val active: Int = 0,
    val total: Long = 0,
    val recentSources: List<String> = emptyList(),
) {
    companion object {
        val EMPTY = PortActivity()
    }
}

/**
 * Local TCP/UDP listeners -> AVF-owned vsock -> small guest localhost proxy (bundled in cidata).
 *
 * Listeners are loopback-only by default (AOSP behaviour). When LAN access is enabled they bind
 * every interface and only accept connections from private or loopback sources.
 *
 * TCP uses guest vsock 7682 (raw stream after a 2-byte guest port header). UDP uses vsock 7685
 * with the same 2-byte guest port header followed by length-prefixed datagrams.
 */
object ForwarderHost {
    interface ForwardingCallback {
        fun onForwardingRequestReceived(guestTcpPort: Int, vsockPort: Int)
    }

    private const val TAG = "ForwarderHost"
    private const val GUEST_PROXY_VSOCK_PORT = 7682L
    private const val GUEST_UDP_PROXY_VSOCK_PORT = 7685L
    private const val UDP_IDLE_TIMEOUT_MS = 60_000L
    private const val UDP_REAP_INTERVAL_MS = 15_000
    private const val MAX_RECENT_SOURCES = 5

    /**
     * Host ports/protocols that could not be bound, keyed by [failureKey] ("t:2222" / "u:5353").
     * Shown in the port settings screen.
     */
    private val _bindFailures = MutableStateFlow<Map<String, String>>(emptyMap())
    val bindFailures: StateFlow<Map<String, String>> = _bindFailures.asStateFlow()

    fun failureKey(udp: Boolean, port: Int): String = (if (udp) "u:" else "t:") + port

    /** Per host-port connection visibility (active count, total, recent sources). */
    private val _portActivity = MutableStateFlow<Map<Int, PortActivity>>(emptyMap())
    val portActivity: StateFlow<Map<Int, PortActivity>> = _portActivity.asStateFlow()

    private val lock = Any()
    private var requested = emptyList<ForwardRules.Target>()
    private var running: Session? = null
    private var vm: VirtualMachine? = null

    @Volatile private var lanAccess = false

    fun attach(vm: VirtualMachine) = synchronized(lock) { this.vm = vm }

    /** Custom guests provide the vsock proxy without an AOSP Guest Agent. */
    fun startCustom(machine: VirtualMachine, targets: List<ForwardRules.Target>, lan: Boolean) = synchronized(lock) {
        check(vm === machine) { "Stale forwarding request" }
        lanAccess = lan
        requested = sanitize(targets)
        running?.stop()
        running = Session(machine).also { update(it) }
    }

    fun updateCustom(machine: VirtualMachine, targets: List<ForwardRules.Target>, lan: Boolean) = synchronized(lock) {
        if (running?.vm !== machine) return@synchronized
        lanAccess = lan
        requested = sanitize(targets)
        running?.let { update(it) }
    }

    private fun sanitize(targets: List<ForwardRules.Target>): List<ForwardRules.Target> =
        targets.filter {
            ForwardRules.inRange(it.hostPort) && it.guestPort in ForwardRules.MIN_GUEST_PORT..ForwardRules.MAX_GUEST_PORT
        }

    private class TcpListener(val socket: ServerSocket, val hostPort: Int, val guestPort: Int)
    private class UdpListener(val socket: DatagramSocket, val hostPort: Int, val guestPort: Int)

    private class UdpRelay(val address: InetSocketAddress, val guest: ParcelFileDescriptor, val owner: Any, val hostPort: Int) {
        val writer = ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(guest.fileDescriptor))
        val writeLock = Any()
        private val activityReleased = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var closed = false
        @Volatile var lastActive = System.currentTimeMillis()
        fun claimActivityRelease(): Boolean = activityReleased.compareAndSet(false, true)
        fun close() {
            if (closed) return
            closed = true
            runCatching { writer.close() }
            runCatching { guest.close() }
        }
    }

    private class Session(val vm: VirtualMachine) {
        val done = CountDownLatch(1)
        val tcpListeners = mutableMapOf<String, TcpListener>()
        val udpListeners = mutableMapOf<String, UdpListener>()
        val udpRelays = ConcurrentHashMap<String, UdpRelay>()
        val sockets = ConcurrentHashMap.newKeySet<Socket>()
        val descriptors = ConcurrentHashMap.newKeySet<ParcelFileDescriptor>()
        val failures = ConcurrentHashMap<String, String>()
        val activityLock = Any()
        val activity = mutableMapOf<Int, PortActivity>()

        @Volatile var stopped = false
        @Volatile var lanAccess = false

        fun stop() {
            stopped = true
            tcpListeners.values.forEach { runCatching { it.socket.close() } }
            tcpListeners.clear()
            udpListeners.values.forEach { runCatching { it.socket.close() } }
            udpListeners.clear()
            udpRelays.values.forEach { it.close() }
            udpRelays.clear()
            sockets.forEach { runCatching { it.close() } }
            sockets.clear()
            descriptors.forEach { runCatching { it.close() } }
            descriptors.clear()
            failures.clear()
            synchronized(activityLock) { activity.clear() }
            done.countDown()
        }
    }

    @JvmStatic
    fun run(cid: Int, callback: ForwardingCallback?) {
        val session =
            synchronized(lock) {
                val machine = checkNotNull(vm) { "No VM attached" }
                check(machine.cid == cid) { "Stale forwarding request" }
                Session(machine).also {
                    running?.stop()
                    running = it
                    update(it)
                }
            }
        try {
            session.done.await()
        } finally {
            synchronized(lock) {
                session.stop()
                if (running === session) running = null
                publishFailures(null)
                publishActivity(null)
            }
        }
    }

    @JvmStatic
    fun shutdown() =
        synchronized(lock) {
            running?.stop()
            running = null
            publishFailures(null)
            publishActivity(null)
        }

    @JvmStatic
    fun updateListeningPorts(targets: List<ForwardRules.Target>, lan: Boolean) =
        synchronized(lock) {
            lanAccess = lan
            requested = sanitize(targets)
            running?.let { update(it) }
        }

    private fun update(session: Session) {
        if (session.stopped) return
        session.lanAccess = lanAccess
        val hosts = if (session.lanAccess) listOf("0.0.0.0", "::") else listOf("127.0.0.1", "::1")
        val tcpTargets = requested.filter { !it.udp }
        val udpTargets = requested.filter { it.udp }

        val desiredTcp = tcpTargets.flatMap { target -> hosts.map { key("t", it, target.hostPort) } }.toSet()
        val desiredUdp = udpTargets.flatMap { target -> hosts.map { key("u", it, target.hostPort) } }.toSet()
        (session.tcpListeners.keys - desiredTcp).forEach { session.tcpListeners.remove(it)?.let { l -> runCatching { l.socket.close() } } }
        (session.udpListeners.keys - desiredUdp).forEach { session.udpListeners.remove(it)?.let { l -> runCatching { l.socket.close() } } }
        if (desiredUdp.isEmpty()) {
            // No UDP listener left anywhere; drop any relays that were still alive.
            val relays = session.udpRelays.values.toList()
            session.udpRelays.clear()
            relays.forEach { relay ->
                relay.close()
                session.descriptors.remove(relay.guest)
                if (relay.claimActivityRelease()) connectionClosed(session, relay.hostPort)
            }
        }

        for (target in tcpTargets) updateTcpTarget(session, target, hosts)
        for (target in udpTargets) updateUdpTarget(session, target, hosts)

        session.failures.keys.retainAll(requested.map { failureKey(it.udp, it.hostPort) }.toSet())
        publishFailures(session)
    }

    private fun updateTcpTarget(session: Session, target: ForwardRules.Target, hosts: List<String>) {
        var bound = false
        var failure: String? = null
        hosts.forEachIndexed { index, host ->
            val key = key("t", host, target.hostPort)
            val existing = session.tcpListeners[key]
            if (existing != null && existing.guestPort == target.guestPort) {
                bound = true
                return@forEachIndexed
            }
            if (existing != null) {
                session.tcpListeners.remove(key)
                runCatching { existing.socket.close() }
            }
            try {
                val listener = ServerSocket()
                listener.reuseAddress = true
                listener.bind(InetSocketAddress(InetAddress.getByName(host), target.hostPort), 50)
                session.tcpListeners[key] = TcpListener(listener, target.hostPort, target.guestPort)
                startAcceptor(session, listener, target.hostPort, target.guestPort)
                bound = true
            } catch (e: Exception) {
                // The IPv6 wildcard normally fails once IPv4 already covers the same port.
                if (index == 0) {
                    failure = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "Cannot bind $key", e)
                } else {
                    Log.d(TAG, "Cannot bind $key", e)
                }
            }
        }
        val failKey = failureKey(false, target.hostPort)
        if (bound) {
            session.failures.remove(failKey)
        } else {
            session.failures[failKey] = failure ?: "bind failed"
        }
    }

    private fun updateUdpTarget(session: Session, target: ForwardRules.Target, hosts: List<String>) {
        var bound = false
        var failure: String? = null
        hosts.forEachIndexed { index, host ->
            val key = key("u", host, target.hostPort)
            val existing = session.udpListeners[key]
            if (existing != null && existing.guestPort == target.guestPort) {
                bound = true
                return@forEachIndexed
            }
            if (existing != null) {
                session.udpListeners.remove(key)
                runCatching { existing.socket.close() }
            }
            try {
                val socket = DatagramSocket(null)
                socket.reuseAddress = true
                socket.broadcast = false
                socket.soTimeout = UDP_REAP_INTERVAL_MS
                socket.bind(InetSocketAddress(InetAddress.getByName(host), target.hostPort))
                session.udpListeners[key] = UdpListener(socket, target.hostPort, target.guestPort)
                startUdpReceiver(session, socket, target.hostPort, target.guestPort)
                bound = true
            } catch (e: Exception) {
                if (index == 0) {
                    failure = e.message ?: e.javaClass.simpleName
                    Log.w(TAG, "Cannot bind UDP $key", e)
                } else {
                    Log.d(TAG, "Cannot bind UDP $key", e)
                }
            }
        }
        val failKey = failureKey(true, target.hostPort)
        if (bound) {
            session.failures.remove(failKey)
        } else {
            session.failures[failKey] = failure ?: "bind failed"
        }
    }

    private fun publishFailures(session: Session?) {
        _bindFailures.value = if (session == null) emptyMap() else HashMap(session.failures)
    }

    private fun publishActivity(session: Session?) {
        _portActivity.value =
            if (session == null) emptyMap()
            else synchronized(session.activityLock) { HashMap(session.activity) }
    }

    private fun connectionOpened(session: Session, hostPort: Int, source: String?) {
        synchronized(session.activityLock) {
            val current = session.activity[hostPort] ?: PortActivity.EMPTY
            val recent = (listOfNotNull(source) + current.recentSources).distinct().take(MAX_RECENT_SOURCES)
            session.activity[hostPort] = current.copy(active = current.active + 1, total = current.total + 1, recentSources = recent)
            _portActivity.value = HashMap(session.activity)
        }
    }

    private fun connectionClosed(session: Session, hostPort: Int) {
        synchronized(session.activityLock) {
            val current = session.activity[hostPort] ?: return
            session.activity[hostPort] = current.copy(active = (current.active - 1).coerceAtLeast(0))
            _portActivity.value = HashMap(session.activity)
        }
    }

    private fun key(proto: String, host: String, port: Int): String =
        if (host.contains(':')) "$proto:[$host]:$port" else "$proto:$host:$port"

    private fun startAcceptor(session: Session, listener: ServerSocket, hostPort: Int, guestPort: Int) {
        thread(name = "PlusForward-$hostPort", isDaemon = true) {
            while (!session.stopped && !listener.isClosed) {
                try {
                    val client = listener.accept()
                    if (!ForwardRules.isAllowedAddress(client.inetAddress, session.lanAccess)) {
                        Log.i(TAG, "Rejected non-local connection on port $hostPort from ${client.inetAddress?.hostAddress}")
                        runCatching { client.close() }
                        continue
                    }
                    session.sockets.add(client)
                    connectionOpened(session, hostPort, client.inetAddress?.hostAddress)
                    thread(name = "PlusForwardSession", isDaemon = true) {
                        try {
                            forward(session, client, hostPort, guestPort)
                        } finally {
                            connectionClosed(session, hostPort)
                        }
                    }
                } catch (e: Exception) {
                    if (!listener.isClosed) Log.w(TAG, "Accept failed", e)
                    break
                }
            }
        }
    }

    private fun forward(session: Session, client: Socket, hostPort: Int, guestPort: Int) {
        var guest: ParcelFileDescriptor? = null
        var writeFd: ParcelFileDescriptor? = null
        try {
            if (session.stopped) return
            guest = session.vm.connectVsock(GUEST_PROXY_VSOCK_PORT)
            session.descriptors.add(guest)
            writeFd = ParcelFileDescriptor.dup(guest.fileDescriptor)
            session.descriptors.add(writeFd)
            if (session.stopped) return
            val input = ParcelFileDescriptor.AutoCloseInputStream(guest)
            val output = ParcelFileDescriptor.AutoCloseOutputStream(writeFd)
            output.write(byteArrayOf((guestPort ushr 8).toByte(), guestPort.toByte()))
            output.flush()
            val upload =
                thread(name = "PlusForwardUpload", isDaemon = true) {
                    try {
                        client.getInputStream().copyTo(output)
                    } catch (_: Exception) {
                    } finally {
                        runCatching {
                            android.system.Os.shutdown(
                                writeFd.fileDescriptor,
                                android.system.OsConstants.SHUT_WR,
                            )
                        }
                    }
                }
            try {
                input.copyTo(client.getOutputStream())
            } finally {
                runCatching { input.close() }
                runCatching { client.close() }
            }
            upload.join()
        } catch (e: Exception) {
            if (!session.stopped) Log.w(TAG, "Forwarding port $hostPort -> $guestPort failed", e)
        } finally {
            runCatching { client.close() }
            session.sockets.remove(client)
            guest?.let {
                runCatching { it.close() }
                session.descriptors.remove(it)
            }
            writeFd?.let {
                runCatching { it.close() }
                session.descriptors.remove(it)
            }
        }
    }

    // ---- UDP relay -------------------------------------------------------

    private fun startUdpReceiver(session: Session, socket: DatagramSocket, hostPort: Int, guestPort: Int) {
        thread(name = "PlusForwardUdp-$hostPort", isDaemon = true) {
            val buffer = ByteArray(65535)
            while (!session.stopped && !socket.isClosed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    val source = packet.socketAddress as? InetSocketAddress ?: continue
                    if (!ForwardRules.isAllowedAddress(source.address, session.lanAccess)) {
                        Log.i(TAG, "Rejected non-local UDP datagram on port $hostPort from ${source.address?.hostAddress}")
                        continue
                    }
                    val data = packet.data.copyOfRange(packet.offset, packet.offset + packet.length)
                    relayUdpDatagram(session, socket, hostPort, guestPort, source, data)
                } catch (_: SocketTimeoutException) {
                    reapIdleUdpRelays(session, hostPort)
                } catch (e: Exception) {
                    if (!socket.isClosed && !session.stopped) Log.w(TAG, "UDP receive failed on $hostPort", e)
                    break
                }
            }
            // Only this listener's relays; a replacement listener may already own its own.
            closeUdpRelaysFor(session, hostPort, socket)
        }
    }

    private fun relayUdpDatagram(
        session: Session,
        owner: DatagramSocket,
        hostPort: Int,
        guestPort: Int,
        source: InetSocketAddress,
        data: ByteArray,
    ) {
        val mapKey = "$hostPort#$guestPort#${source.address?.hostAddress}:${source.port}"
        var relay = session.udpRelays[mapKey]
        if (relay == null || relay.closed) {
            val fd = try {
                session.vm.connectVsock(GUEST_UDP_PROXY_VSOCK_PORT)
            } catch (e: Exception) {
                if (!session.stopped) Log.w(TAG, "UDP relay connect failed for $hostPort", e)
                return
            }
            session.descriptors.add(fd)
            val header = byteArrayOf((guestPort ushr 8).toByte(), guestPort.toByte())
            val created = try {
                UdpRelay(source, fd, owner, hostPort).also { relay ->
                    synchronized(relay.writeLock) { relay.writer.write(header) }
                }
            } catch (e: Exception) {
                runCatching { fd.close() }
                session.descriptors.remove(fd)
                return
            }
            val previous = session.udpRelays.put(mapKey, created)
            if (previous != null) {
                previous.close()
                session.descriptors.remove(previous.guest)
                if (previous.claimActivityRelease()) connectionClosed(session, hostPort)
            }
            relay = created
            connectionOpened(session, hostPort, source.address?.hostAddress)
            startUdpRelayReader(session, created, hostPort, mapKey)
        }
        val active = relay ?: return
        active.lastActive = System.currentTimeMillis()
        if (data.size > 65535) return
        try {
            synchronized(active.writeLock) {
                if (active.closed) return
                active.writer.write(byteArrayOf((data.size ushr 8).toByte(), data.size.toByte()))
                active.writer.write(data)
            }
        } catch (e: Exception) {
            if (!session.stopped) Log.w(TAG, "UDP relay write failed on $hostPort", e)
            closeUdpRelay(session, mapKey, active, hostPort)
        }
    }

    private fun startUdpRelayReader(session: Session, relay: UdpRelay, hostPort: Int, mapKey: String) {
        thread(name = "PlusForwardUdpRelay", isDaemon = true) {
            val input = ParcelFileDescriptor.AutoCloseInputStream(relay.guest)
            val out = DatagramSocket()
            try {
                while (!session.stopped && !relay.closed) {
                    val length = readUdpFrameLength(input) ?: break
                    val payload = ByteArray(length)
                    var read = 0
                    while (read < length) {
                        val n = input.read(payload, read, length - read)
                        if (n < 0) return@thread
                        read += n
                    }
                    relay.lastActive = System.currentTimeMillis()
                    out.send(DatagramPacket(payload, length, relay.address))
                }
            } catch (_: Exception) {
            } finally {
                runCatching { out.close() }
                runCatching { input.close() }
                closeUdpRelay(session, mapKey, relay, hostPort)
            }
        }
    }

    private fun readUdpFrameLength(input: java.io.InputStream): Int? {
        val hi = input.read()
        if (hi < 0) return null
        val lo = input.read()
        if (lo < 0) return null
        return (hi shl 8) or lo
    }

    private fun closeUdpRelay(session: Session, mapKey: String, relay: UdpRelay, hostPort: Int) {
        relay.close()
        session.descriptors.remove(relay.guest)
        session.udpRelays.remove(mapKey, relay)
        if (relay.claimActivityRelease()) connectionClosed(session, hostPort)
    }

    private fun closeUdpRelaysFor(session: Session, hostPort: Int, owner: DatagramSocket) {
        val entries = session.udpRelays.entries.filter { it.key.startsWith("$hostPort#") && it.value.owner === owner }
        for ((key, relay) in entries) {
            closeUdpRelay(session, key, relay, hostPort)
        }
    }

    private fun reapIdleUdpRelays(session: Session, hostPort: Int) {
        val now = System.currentTimeMillis()
        for ((key, relay) in session.udpRelays.entries.toList()) {
            if (key.startsWith("$hostPort#") && now - relay.lastActive > UDP_IDLE_TIMEOUT_MS) {
                closeUdpRelay(session, key, relay, hostPort)
            }
        }
    }
}