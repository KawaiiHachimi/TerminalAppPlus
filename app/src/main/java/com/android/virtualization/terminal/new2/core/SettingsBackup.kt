/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal.new2.core

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import com.android.virtualization.terminal.AppStrings
import com.android.virtualization.terminal.FixedTerminalStyle
import com.android.virtualization.terminal.PortsStateManager
import com.android.virtualization.terminal.R
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Exports and restores app preferences (port forwarding policy, display/terminal/keep-awake
 * settings and the selected VM). VM disks and per-VM configs are handled by [VmBackup].
 */
object SettingsBackup {
    const val FORMAT = "terminal-plus-settings"
    const val VERSION = 1
    private const val MAX_BYTES = 512 * 1024
    private val TYPES = setOf("boolean", "int", "long", "float", "string", "string_set")

    internal fun prefNames(context: Context): List<String> = listOf(
        "terminal_settings",
        "terminal_appearance",
        "terminal_console_appearance",
        "vm-profiles",
        context.packageName + ".PORTS",
        context.packageName + ".GRAPHICS",
    )

    suspend fun export(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        val root = JsonObject()
        root.addProperty("format", FORMAT)
        root.addProperty("version", VERSION)
        val prefs = JsonObject()
        var valueCount = 0
        for (name in prefNames(context)) {
            val shared = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val values = JsonObject()
            for ((key, raw) in shared.all) {
                val encoded = encode(raw) ?: continue
                values.add(key, encoded)
                valueCount++
            }
            prefs.add(name, values)
        }
        root.add("prefs", prefs)
        val output = context.contentResolver.openOutputStream(uri, "wt") ?: error("Cannot open output")
        output.use { it.write(root.toString().toByteArray(Charsets.UTF_8)) }
        valueCount
    }

    private fun encode(value: Any?): JsonObject? {
        val obj = JsonObject()
        when (value) {
            is Boolean -> { obj.addProperty("type", "boolean"); obj.addProperty("value", value) }
            is Int -> { obj.addProperty("type", "int"); obj.addProperty("value", value) }
            is Long -> { obj.addProperty("type", "long"); obj.addProperty("value", value) }
            is Float -> { obj.addProperty("type", "float"); obj.addProperty("value", value) }
            is String -> { obj.addProperty("type", "string"); obj.addProperty("value", value) }
            is Set<*> -> {
                obj.addProperty("type", "string_set")
                val array = JsonArray()
                value.filterIsInstance<String>().forEach { array.add(it) }
                obj.add("value", array)
            }
            else -> return null
        }
        return obj
    }

    suspend fun import(context: Context, uri: Uri): Int = withContext(Dispatchers.IO) {
        val input = context.contentResolver.openInputStream(uri)
            ?: error(AppStrings.get(R.string.plus_settings_backup_invalid))
        val bytes = try {
            input.use { it.readNBytes(MAX_BYTES + 1) }
        } catch (e: IOException) {
            throw IllegalArgumentException(AppStrings.get(R.string.plus_settings_backup_invalid), e)
        }
        require(bytes.size <= MAX_BYTES && bytes.isNotEmpty()) { AppStrings.get(R.string.plus_settings_backup_invalid) }
        val root = try {
            JsonParser.parseString(String(bytes, Charsets.UTF_8)).asJsonObject
        } catch (e: Exception) {
            throw IllegalArgumentException(AppStrings.get(R.string.plus_settings_backup_invalid), e)
        }
        val format = runCatching { root.get("format")?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()
        require(format == FORMAT) {
            AppStrings.get(R.string.plus_settings_backup_invalid)
        }
        val version = runCatching { root.get("version")?.takeIf { it.isJsonPrimitive }?.asInt }.getOrNull()
        require(version == VERSION) {
            AppStrings.get(R.string.plus_settings_backup_invalid)
        }
        val prefs = root.get("prefs")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: error(AppStrings.get(R.string.plus_settings_backup_invalid))
        val allowed = prefNames(context).toSet()
        var valueCount = 0
        for ((name, valuesElement) in prefs.entrySet()) {
            if (name !in allowed) continue
            val values = valuesElement.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val shared = context.getSharedPreferences(name, Context.MODE_PRIVATE)
            val editor = shared.edit().clear()
            for ((key, element) in values.entrySet()) {
                val decoded = decode(key, element) ?: continue
                when (decoded) {
                    is Boolean -> editor.putBoolean(key, decoded)
                    is Int -> editor.putInt(key, decoded)
                    is Long -> editor.putLong(key, decoded)
                    is Float -> editor.putFloat(key, decoded)
                    is String -> editor.putString(key, decoded)
                    is Set<*> -> editor.putStringSet(key, decoded.filterIsInstance<String>().toSet())
                }
                valueCount++
            }
            editor.apply()
        }
        // Caches in singletons must observe the restored values immediately.
        PortsStateManager.getInstance(context).reload()
        VmProfiles.reloadSelected()
        FixedTerminalStyle.get(context).reloadFromPreferences()
        valueCount
    }

    private fun decode(key: String, element: JsonElement): Any? {
        if (!element.isJsonObject) return null
        val obj = element.asJsonObject
        val type = obj.get("type")?.takeIf { it.isJsonPrimitive }?.asString ?: return null
        if (type !in TYPES) return null
        val value = obj.get("value") ?: return null
        return runCatching {
            when (type) {
                "boolean" -> value.asBoolean
                "int" -> value.asInt
                "long" -> value.asLong
                "float" -> value.asFloat
                "string" -> value.asString
                "string_set" -> value.asJsonArray.mapNotNull { it.takeIf { item -> item.isJsonPrimitive }?.asString }.toSet()
                else -> null
            }
        }.getOrNull()
    }
}