/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.virtualization.terminal

import android.content.Context
import android.content.SharedPreferences
import com.android.internal.annotations.GuardedBy
import com.android.virtualization.terminal.proto.ActivePort
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.HashSet

/**
 * PortsStateManager is responsible for communicating with shared preferences and managing state of
 * ports.
 *
 * Two policies share the same active-port list reported by the guest:
 * - expose-all (default): every reported listening port and every manually saved port is
 *   forwarded, minus the ones the user excludes with the per-port switch.
 * - manual (AOSP behaviour): only ports enabled one by one are forwarded.
 *
 * Explicit host→guest port mappings (TCP or UDP) are stored alongside both policies.
 */
class PortsStateManager private constructor(private val sharedPref: SharedPreferences) {
    private val lock = Any()
    private val gson = Gson()

    @GuardedBy("lock") private val activePorts: MutableMap<Int, ActivePort> = hashMapOf()
    @GuardedBy("lock") private val enabledPorts: MutableSet<Int> = hashSetOf()
    @GuardedBy("lock") private val excludedPorts: MutableSet<Int> = hashSetOf()
    @GuardedBy("lock") private val mappings: MutableList<ForwardRules.Mapping> = mutableListOf()
    @GuardedBy("lock") private var exposeAll: Boolean = true
    @GuardedBy("lock") private var lanAccess: Boolean = true
    @GuardedBy("lock") private var lanWarningAcknowledged: Boolean = false
    @GuardedBy("lock") private val listeners: MutableSet<Listener> = hashSetOf()

    init {
        reload()
    }

    /** Re-reads every persisted value; used on first load and after importing settings. */
    fun reload() {
        synchronized(lock) {
            // activePorts is live guest state, not persisted: keep it across a preferences import.
            enabledPorts.clear()
            enabledPorts.addAll(
                sharedPref
                    .getAll()
                    .filter { (_, value) -> value is Int && (value as Int) and FLAG_ENABLED == FLAG_ENABLED }
                    .mapNotNull { (key, _) -> key.toIntOrNull() }
            )
            excludedPorts.clear()
            excludedPorts.addAll(
                (sharedPref.getStringSet(KEY_EXCLUDED_PORTS, emptySet()) ?: emptySet())
                    .mapNotNull { it.toIntOrNull() }
            )
            mappings.clear()
            mappings.addAll(readMappings())
            exposeAll = sharedPref.getBoolean(KEY_EXPOSE_ALL, true)
            lanAccess = sharedPref.getBoolean(KEY_LAN_ACCESS, true)
            lanWarningAcknowledged = sharedPref.getBoolean(KEY_LAN_WARNING_ACK, false)
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    private fun readMappings(): List<ForwardRules.Mapping> {
        val json = sharedPref.getString(KEY_PORT_MAPPINGS, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<ForwardRules.Mapping>>() {}.type
            gson.fromJson<List<ForwardRules.Mapping>>(json, type)
                .filter { ForwardRules.inRange(it.hostPort) && it.guestPort in ForwardRules.MIN_GUEST_PORT..ForwardRules.MAX_GUEST_PORT }
        }.getOrDefault(emptyList())
    }

    fun getActivePorts(): Set<Int> {
        synchronized(lock) {
            return HashSet<Int>(activePorts.keys)
        }
    }

    fun getActivePortInfo(port: Int): ActivePort? {
        synchronized(lock) {
            return activePorts[port]
        }
    }

    fun getEnabledPorts(): Set<Int> {
        synchronized(lock) {
            return HashSet<Int>(enabledPorts)
        }
    }

    fun getExcludedPorts(): Set<Int> {
        synchronized(lock) {
            return HashSet<Int>(excludedPorts)
        }
    }

    fun getPortMappings(): List<ForwardRules.Mapping> {
        synchronized(lock) {
            return mappings.toList()
        }
    }

    fun isExposeAllEnabled(): Boolean {
        synchronized(lock) {
            return exposeAll
        }
    }

    fun isLanAccessEnabled(): Boolean {
        synchronized(lock) {
            return lanAccess
        }
    }

    /** Whether [port] should be listening on the host right now. */
    fun isPortForwarded(port: Int): Boolean {
        synchronized(lock) {
            return ForwardRules.isPortForwarded(port, exposeAll, activePorts.keys, enabledPorts, excludedPorts)
        }
    }

    /** Ports that should be forwarded right now (same-number TCP ports). */
    fun resolvePorts(): Set<Int> {
        synchronized(lock) {
            return ForwardRules.resolvePorts(exposeAll, activePorts.keys, enabledPorts, excludedPorts)
        }
    }

    /** Full listener plan including explicit port mappings. */
    fun forwardTargets(): List<ForwardRules.Target> {
        synchronized(lock) {
            return ForwardRules.forwardTargets(exposeAll, activePorts.keys, enabledPorts, excludedPorts, mappings)
        }
    }

    fun updateActivePorts(ports: List<ActivePort>) {
        val oldPorts = getActivePorts()
        synchronized(lock) {
            activePorts.clear()
            activePorts.putAll(ports.associateBy { it.port })
        }
        notifyPortsStateUpdated(oldPorts, getActivePorts())
    }

    fun updateEnabledPort(port: Int, enabled: Boolean) {
        synchronized(lock) {
            val editor = sharedPref.edit()
            editor.putInt(port.toString(), if (enabled) FLAG_ENABLED else 0)
            editor.apply()
            if (enabled) {
                enabledPorts.add(port)
            } else {
                enabledPorts.remove(port)
            }
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    /** Routes a per-port switch to whichever policy is active. */
    fun setPortForwarding(port: Int, enabled: Boolean) {
        synchronized(lock) {
            ForwardRules.setPortForwarding(port, enabled, exposeAll, activePorts.keys, enabledPorts, excludedPorts)
            persistEnabledAndExcluded()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    /** Adds a manually saved port, clearing any cached exclusion so it shows as forwarded. */
    fun addManualPort(port: Int) {
        synchronized(lock) {
            ForwardRules.addManualPort(port, exposeAll, activePorts.keys, enabledPorts, excludedPorts)
            persistEnabledAndExcluded()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    /** Deletes a manually saved port entirely instead of excluding it. */
    fun removeSavedPort(port: Int) {
        synchronized(lock) {
            ForwardRules.removeSavedPort(port, exposeAll, activePorts.keys, enabledPorts, excludedPorts)
            persistEnabledAndExcluded()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    private fun persistEnabledAndExcluded() {
        val editor = sharedPref.edit()
        // Numeric keys are the per-port flags (1 = manually enabled). Drop stale ones.
        val stored = sharedPref.all.keys.mapNotNull { it.toIntOrNull() }
        for (port in stored) {
            if (port !in enabledPorts) editor.remove(port.toString())
        }
        for (port in enabledPorts) editor.putInt(port.toString(), FLAG_ENABLED)
        editor.putStringSet(KEY_EXCLUDED_PORTS, excludedPorts.map { it.toString() }.toSet())
        editor.apply()
    }

    fun setExposeAll(enabled: Boolean) {
        synchronized(lock) {
            if (exposeAll == enabled) return
            exposeAll = enabled
            sharedPref.edit().putBoolean(KEY_EXPOSE_ALL, enabled).apply()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    fun setLanAccess(enabled: Boolean) {
        synchronized(lock) {
            if (lanAccess == enabled) return
            lanAccess = enabled
            sharedPref.edit().putBoolean(KEY_LAN_ACCESS, enabled).apply()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    fun setPortExcluded(port: Int, excluded: Boolean) {
        synchronized(lock) {
            if (excluded) excludedPorts.add(port) else excludedPorts.remove(port)
            persistEnabledAndExcluded()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    /** Adds a host→guest mapping. Returns null on success, or the validation error. */
    fun addPortMapping(hostPort: Int, guestPort: Int, udp: Boolean): ForwardRules.MappingError? {
        synchronized(lock) {
            val error = ForwardRules.validateMapping(mappings, hostPort, guestPort, udp)
            if (error != null) return error
            mappings.add(ForwardRules.Mapping(hostPort, guestPort, udp))
            sharedPref.edit().putString(KEY_PORT_MAPPINGS, gson.toJson(mappings)).apply()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
        return null
    }

    fun removePortMapping(hostPort: Int, guestPort: Int, udp: Boolean) {
        synchronized(lock) {
            if (!mappings.remove(ForwardRules.Mapping(hostPort, guestPort, udp))) return
            sharedPref.edit().putString(KEY_PORT_MAPPINGS, gson.toJson(mappings)).apply()
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    fun isLanWarningAcknowledged(): Boolean {
        synchronized(lock) {
            return lanWarningAcknowledged
        }
    }

    fun acknowledgeLanWarning() {
        synchronized(lock) {
            if (lanWarningAcknowledged) return
            lanWarningAcknowledged = true
            sharedPref.edit().putBoolean(KEY_LAN_WARNING_ACK, true).apply()
        }
    }

    fun clearEnabledPorts() {
        synchronized(lock) {
            val editor = sharedPref.edit()
            editor.clear()
            editor.apply()
            enabledPorts.clear()
            excludedPorts.clear()
            mappings.clear()
            // Removing the keys restores the shipped defaults.
            exposeAll = true
            lanAccess = true
            lanWarningAcknowledged = false
        }
        notifyPortsStateUpdated(getActivePorts(), getActivePorts())
    }

    fun registerListener(listener: Listener) {
        synchronized(lock) { listeners.add(listener) }
    }

    fun unregisterListener(listener: Listener) {
        synchronized(lock) { listeners.remove(listener) }
    }

    // TODO: it notifies when both enabledPort and activePort are changed, but doesn't provide
    // enabledPort's value change. Make this callback provide that information as well.
    private fun notifyPortsStateUpdated(oldActivePorts: Set<Int>, newActivePorts: Set<Int>) {
        synchronized(lock) { HashSet<Listener>(this@PortsStateManager.listeners) }
            .forEach {
                it.onPortsStateUpdated(HashSet<Int>(oldActivePorts), HashSet<Int>(newActivePorts))
            }
    }

    interface Listener {
        fun onPortsStateUpdated(oldActivePorts: Set<Int>, newActivePorts: Set<Int>) {}
    }

    companion object {
        private const val PREFS_NAME = ".PORTS"
        private const val FLAG_ENABLED = 1
        private const val KEY_EXPOSE_ALL = "expose_all"
        private const val KEY_LAN_ACCESS = "lan_access"
        private const val KEY_EXCLUDED_PORTS = "excluded_ports"
        private const val KEY_PORT_MAPPINGS = "port_mappings"
        private const val KEY_LAN_WARNING_ACK = "lan_warning_ack"

        private var instance: PortsStateManager? = null

        @Synchronized
        fun getInstance(context: Context): PortsStateManager {
            if (instance == null) {
                val sharedPref =
                    context.getSharedPreferences(
                        context.packageName + PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                instance = PortsStateManager(sharedPref)
            }
            return instance!!
        }
    }
}