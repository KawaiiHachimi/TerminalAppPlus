/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Pure port-forwarding policy shared by [PortsStateManager] and [ForwarderHost].
 *
 * Kept free of Android APIs so the decisions can be unit-tested on the JVM.
 */
object ForwardRules {
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535
    const val MIN_GUEST_PORT = 1
    const val MAX_GUEST_PORT = 65535

    /** A host listener and the guest port it should reach. */
    data class Target(val hostPort: Int, val guestPort: Int, val udp: Boolean = false)

    /** A user-defined port mapping; [hostPort] is the Android side, [guestPort] the guest side. */
    data class Mapping(val hostPort: Int, val guestPort: Int, val udp: Boolean = false)

    enum class MappingError { INVALID_HOST, INVALID_GUEST, DUPLICATE }

    fun inRange(port: Int): Boolean = port in MIN_PORT..MAX_PORT

    /**
     * Ports that should be forwarded right now.
     *
     * Expose-all forwards every reported listening port plus manually added (saved) ports, minus
     * the ones the user excluded. Manual mode forwards only the manually enabled ports.
     */
    fun resolvePorts(
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: Set<Int>,
        excludedPorts: Set<Int>,
    ): Set<Int> {
        val ports =
            if (exposeAll) (activePorts + enabledPorts) - excludedPorts
            else enabledPorts
        return ports.filter(::inRange).toSet()
    }

    /** Whether the per-port switch should show as enabled for [port]. */
    fun isPortForwarded(
        port: Int,
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: Set<Int>,
        excludedPorts: Set<Int>,
    ): Boolean {
        if (!inRange(port)) return false
        return if (exposeAll) {
            (port in activePorts || port in enabledPorts) && port !in excludedPorts
        } else {
            port in enabledPorts
        }
    }

    /** Manual add: the port is always a forwarded port and must not stay excluded. */
    fun addManualPort(
        port: Int,
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: MutableSet<Int>,
        excludedPorts: MutableSet<Int>,
    ) {
        require(inRange(port)) { "Port out of range: $port" }
        enabledPorts.add(port)
        // A cached exclusion from expose-all must not keep a freshly added port switched off.
        excludedPorts.remove(port)
    }

    /** Remove a saved port: drops it from the manual list and any stale exclusion. */
    fun removeSavedPort(
        port: Int,
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: MutableSet<Int>,
        excludedPorts: MutableSet<Int>,
    ) {
        enabledPorts.remove(port)
        excludedPorts.remove(port)
    }

    /** Routes the per-port switch. Expose-all turns it into an exclusion list. */
    fun setPortForwarding(
        port: Int,
        enabled: Boolean,
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: MutableSet<Int>,
        excludedPorts: MutableSet<Int>,
    ) {
        require(inRange(port)) { "Port out of range: $port" }
        if (exposeAll) {
            if (enabled) excludedPorts.remove(port) else excludedPorts.add(port)
        } else {
            if (enabled) enabledPorts.add(port) else enabledPorts.remove(port)
        }
    }

    /**
     * Full listener plan: auto/exposed ports with the same guest port, plus explicit mappings.
     * A TCP mapping takes precedence over an auto-forwarded port with the same host port.
     */
    fun forwardTargets(
        exposeAll: Boolean,
        activePorts: Set<Int>,
        enabledPorts: Set<Int>,
        excludedPorts: Set<Int>,
        mappings: List<Mapping>,
    ): List<Target> {
        val validMappings = mappings.filter { inRange(it.hostPort) && it.guestPort in MIN_GUEST_PORT..MAX_GUEST_PORT }
        val tcpMapped = validMappings.filter { !it.udp }.map { it.hostPort }.toSet()
        val base =
            resolvePorts(exposeAll, activePorts, enabledPorts, excludedPorts)
                .filterNot { it in tcpMapped }
                .map { Target(it, it, false) }
        val mapped = validMappings.map { Target(it.hostPort, it.guestPort, it.udp) }
        return (base + mapped)
            .distinctBy { it.udp to it.hostPort }
            .sortedWith(compareBy<Target> { it.hostPort }.thenBy { it.udp })
    }

    fun validateMapping(
        existing: List<Mapping>,
        hostPort: Int,
        guestPort: Int,
        udp: Boolean,
    ): MappingError? = when {
        !inRange(hostPort) -> MappingError.INVALID_HOST
        guestPort !in MIN_GUEST_PORT..MAX_GUEST_PORT -> MappingError.INVALID_GUEST
        existing.any { it.hostPort == hostPort && it.udp == udp } -> MappingError.DUPLICATE
        else -> null
    }

    /**
     * LAN exposure has no authentication, so only loopback, link-local and private sources are
     * accepted. Public addresses are rejected even if they reach a wildcard listener.
     */
    fun isAllowedAddress(address: InetAddress?, lan: Boolean): Boolean {
        if (!lan) return true
        if (address == null) return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
        if (address is Inet4Address) return isPrivateV4(address.address, 0)
        if (address is Inet6Address) {
            val bytes = address.address
            val mapped =
                bytes.size == 16 &&
                    (0 until 10).all { bytes[it].toInt() == 0 } &&
                    (bytes[10].toInt() and 0xFF) == 0xFF &&
                    (bytes[11].toInt() and 0xFF) == 0xFF
            if (mapped) return isPrivateV4(bytes, 12)
            // fc00::/7 unique local addresses (isSiteLocalAddress covers deprecated fec0::/10).
            return address.isSiteLocalAddress || (bytes[0].toInt() and 0xFE) == 0xFC
        }
        return false
    }

    fun isPrivateV4(bytes: ByteArray, offset: Int): Boolean {
        if (bytes.size < offset + 2) return false
        val a = bytes[offset].toInt() and 0xFF
        val b = bytes[offset + 1].toInt() and 0xFF
        return when (a) {
            10 -> true
            100 -> b in 64..127 // 100.64.0.0/10 carrier-grade NAT
            172 -> b in 16..31
            192 -> b == 168
            169 -> b == 254
            else -> false
        }
    }
}