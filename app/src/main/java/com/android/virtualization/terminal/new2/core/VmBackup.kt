/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal.new2.core

import android.content.Context
import android.net.Uri
import com.android.virtualization.terminal.AppStrings
import com.android.virtualization.terminal.GuestKernelCompat
import com.android.virtualization.terminal.InstalledImage
import com.android.virtualization.terminal.R
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream

/**
 * Portable VM backup: a gzip-compressed tar containing a small manifest, the normalized
 * vm_config.json and every payload file (disks, kernel, bootloader, cidata or cloud-init seed).
 * Restoring always creates a new independent VM; existing VMs are never modified.
 */
internal object VmBackup {
    const val MANIFEST_NAME = "plus-backup.json"
    const val CONFIG_NAME = "vm_config.json"
    const val PAYLOAD_PREFIX = "payload/"
    const val FORMAT = "terminal-plus-backup"
    const val VERSION = 1
    private const val MAX_ENTRIES = 4096
    private const val MAX_MANIFEST_BYTES = 64 * 1024
    private const val MAX_CONFIG_BYTES = 256 * 1024
    private val metadataFiles = setOf("profile.json", "vm_config.json", "vm_config.previous.json", "vm_config.last-good.json")

    data class Manifest(
        val format: String = FORMAT,
        val version: Int = VERSION,
        val name: String = "",
        val managedDebian: Boolean = false,
        val startupScreen: String? = null,
    )

    private fun normalizedConfig(profile: VmProfile): String {
        val text = VmProfiles.readConfig(profile)
        val payloadPath = VmProfiles.payloadDirectory(profile).canonicalPath
        val directoryPath = VmProfiles.directory(profile).canonicalPath
        val rewritten =
            text.replace(payloadPath, "\$PAYLOAD_DIR")
                .replace(directoryPath, "\$PAYLOAD_DIR")
        val json = JsonParser.parseString(rewritten).asJsonObject
        json.remove("platform_version")
        json.addProperty("console_out", true)
        json.addProperty("connect_console", false)
        return VmConfigDocument.format(json)
    }

    private fun exportFiles(profile: VmProfile): List<Pair<String, File>> {
        val base = VmProfiles.payloadDirectory(profile)
        val files = mutableListOf<Pair<String, File>>()
        base.walkTopDown().forEach { file ->
            if (!file.isFile) return@forEach
            if (Files.isSymbolicLink(file.toPath())) return@forEach
            val relative = file.relativeTo(base).path.replace(File.separatorChar, '/')
            if (!profile.isManaged && relative in metadataFiles) return@forEach
            require(relative.isNotEmpty() && !relative.startsWith("/") && !relative.contains("..")) {
                AppStrings.get(R.string.plus_archive_path_escape)
            }
            files.add(relative to file)
        }
        return files.sortedBy { it.first }
    }

    suspend fun export(context: Context, profile: VmProfile, uri: Uri, progress: (Long) -> Unit) =
        withContext(Dispatchers.IO) {
            VmController.withStoppedProfile(profile) {
                require(VmProfiles.isInstalled(profile)) { AppStrings.get(R.string.plus_system_not_installed) }
                require(!profile.isDefault) { AppStrings.get(R.string.plus_backup_default_unsupported) }
                val config = normalizedConfig(profile)
                val files = exportFiles(profile)
                val manifest = Manifest(
                    name = profile.name,
                    managedDebian = profile.isManaged,
                    startupScreen = profile.startupScreen,
                )
                val manifestBytes = VmProfiles.gson.toJson(manifest).toByteArray(Charsets.UTF_8)
                val configBytes = config.toByteArray(Charsets.UTF_8)
                val output = context.contentResolver.openOutputStream(uri, "wt")
                    ?: error(AppStrings.get(R.string.plus_backup_export_failed))
                output.use { raw ->
                    GZIPOutputStream(BufferedOutputStream(raw, 256 * 1024), 64 * 1024).use { gzip ->
                        TarArchiveOutputStream(gzip).use { tar ->
                            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                            writeBytes(tar, MANIFEST_NAME, manifestBytes)
                            writeBytes(tar, CONFIG_NAME, configBytes)
                            var copied = 0L
                            progress(0)
                            val buffer = ByteArray(1024 * 1024)
                            for ((relative, file) in files) {
                                currentCoroutineContext().ensureActive()
                                val entry = TarArchiveEntry(PAYLOAD_PREFIX + relative)
                                entry.size = file.length()
                                entry.mode = 0b110100100 // 0644
                                tar.putArchiveEntry(entry)
                                file.inputStream().use { input ->
                                    while (true) {
                                        currentCoroutineContext().ensureActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        tar.write(buffer, 0, count)
                                        copied += count
                                        progress(copied)
                                    }
                                }
                                tar.closeArchiveEntry()
                            }
                            tar.finish()
                        }
                    }
                }
            }
        }

    private fun writeBytes(tar: TarArchiveOutputStream, name: String, bytes: ByteArray) {
        val entry = TarArchiveEntry(name)
        entry.size = bytes.size.toLong()
        entry.mode = 0b110100100
        tar.putArchiveEntry(entry)
        tar.write(bytes)
        tar.closeArchiveEntry()
    }

    suspend fun import(context: Context, uri: Uri, name: String, progress: (Long) -> Unit): VmProfile =
        withContext(Dispatchers.IO) {
            require(name.trim().isNotEmpty()) { AppStrings.get(R.string.plus_vm_name_required) }
            val profile = VmProfile(UUID.randomUUID().toString(), name.trim().take(80))
            val staging = File(VmProfiles.root, ".import-${profile.id}")
            check(staging.mkdir()) { AppStrings.get(R.string.plus_import_directory_failed) }
            try {
                val base = staging.canonicalFile
                var manifest: Manifest? = null
                val seen = mutableSetOf<String>()
                var entries = 0
                var total = 0L
                val input = context.contentResolver.openInputStream(uri)
                    ?: error(AppStrings.get(R.string.plus_backup_invalid))
                try {
                    input.use { raw ->
                        TarArchiveInputStream(GZIPInputStream(BufferedInputStream(raw, 256 * 1024))).use { tar ->
                            while (true) {
                                currentCoroutineContext().ensureActive()
                                val entry = (tar.nextEntry ?: break) as TarArchiveEntry
                                require(++entries <= MAX_ENTRIES) { AppStrings.get(R.string.plus_archive_too_many_files) }
                                val entryName = entry.name
                                require(!entryName.startsWith('/') && entryName.isNotEmpty()) { AppStrings.get(R.string.plus_archive_path_escape) }
                                require(entry.isDirectory || (entry.isFile && !entry.isSymbolicLink && !entry.isLink)) { AppStrings.get(R.string.plus_archive_special_files) }
                                if (entry.isDirectory) continue
                                require(tar.canReadEntryData(entry)) { AppStrings.get(R.string.plus_archive_entry_unreadable, entryName) }
                                when {
                                    entryName == MANIFEST_NAME -> {
                                        require(manifest == null && entry.size in 0..MAX_MANIFEST_BYTES) { AppStrings.get(R.string.plus_backup_invalid) }
                                        val bytes = tar.readNBytes(entry.size.toInt())
                                        require(bytes.size == entry.size.toInt()) { AppStrings.get(R.string.plus_backup_invalid) }
                                        val parsed = runCatching {
                                            VmProfiles.gson.fromJson(String(bytes, Charsets.UTF_8), Manifest::class.java)
                                        }.getOrNull()
                                        require(parsed != null && parsed.format == FORMAT) { AppStrings.get(R.string.plus_backup_invalid) }
                                        require(parsed.version == VERSION) { AppStrings.get(R.string.plus_backup_unsupported_version) }
                                        manifest = parsed
                                    }
                                    else -> {
                                        val current = manifest ?: error(AppStrings.get(R.string.plus_backup_invalid))
                                        val isConfig = entryName == CONFIG_NAME
                                        val isPayload = entryName.startsWith(PAYLOAD_PREFIX) && entryName.length > PAYLOAD_PREFIX.length
                                        require(isConfig || isPayload) { AppStrings.get(R.string.plus_backup_invalid) }
                                        val target =
                                            if (isConfig) File(base, CONFIG_NAME).canonicalFile
                                            else File(base, entryName.removePrefix(PAYLOAD_PREFIX)).canonicalFile
                                        require(target.path.startsWith(base.path + File.separator)) { AppStrings.get(R.string.plus_archive_path_escape) }
                                        // Decide the payload layout once the manifest is known.
                                        val destination =
                                            if (isConfig) target
                                            else if (current.managedDebian) File(File(base, "payload"), target.relativeTo(base).path).canonicalFile
                                            else target
                                        require(destination.path.startsWith(base.path + File.separator)) { AppStrings.get(R.string.plus_archive_path_escape) }
                                        require(seen.add(destination.path)) { AppStrings.get(R.string.plus_archive_duplicate_path) }
                                        if (isConfig) require(entry.size <= MAX_CONFIG_BYTES) { AppStrings.get(R.string.plus_config_too_large) }
                                        destination.parentFile!!.mkdirs()
                                        SparseFiles.copyStream(tar, destination) { progress(total + it) }
                                        total += destination.length()
                                    }
                                }
                            }
                        }
                    }
                } catch (e: IOException) {
                    throw IllegalArgumentException(AppStrings.get(R.string.plus_backup_invalid), e)
                }
                // Reject header-less streams such as an empty gzip file.
                require(manifest != null) { AppStrings.get(R.string.plus_backup_invalid) }
                val restoredManifest = manifest!!
                val configFile = File(staging, CONFIG_NAME)
                val payloadDirectory = if (restoredManifest.managedDebian) File(staging, "payload") else staging
                require(configFile.isFile && payloadDirectory.isDirectory) { AppStrings.get(R.string.plus_backup_invalid) }
                if (restoredManifest.managedDebian) {
                    if (!File(payloadDirectory, "cidata.iso").exists()) {
                        for (asset in listOf("cidata.iso", InstalledImage.CIDATA_BUILD_ID_FILENAME)) {
                            context.assets.open(asset).use { source ->
                                File(payloadDirectory, asset).outputStream().use { source.copyTo(it) }
                            }
                        }
                    }
                    File(payloadDirectory, InstalledImage.MARKER_FILENAME).writeText("")
                }
                val json = JsonParser.parseString(configFile.readText()).asJsonObject
                json.remove("platform_version")
                json.addProperty("name", "plus-${profile.id}")
                json.addProperty("console_out", true)
                json.addProperty("connect_console", false)
                // Keep managed restores bootable on hosts whose kernel requires the hvc0 console.
                if (restoredManifest.managedDebian && GuestKernelCompat.required) {
                    json.addProperty("console_input_device", "hvc0")
                }
                val parsed = VmConfigDocument.parse(VmConfigDocument.format(json))
                fun checkPath(value: String) {
                    require(value.startsWith("\$PAYLOAD_DIR/")) { AppStrings.get(R.string.plus_archive_payload_path, value) }
                    val target = File(value.replace("\$PAYLOAD_DIR", payloadDirectory.canonicalPath)).canonicalFile
                    require(target.path.startsWith(payloadDirectory.canonicalPath + File.separator)) { AppStrings.get(R.string.plus_archive_config_path_escape) }
                }
                listOf("kernel", "initrd", "bootloader").forEach { key ->
                    parsed.get(key)?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }?.let(::checkPath)
                }
                parsed.getAsJsonArray("disks")?.forEach { item ->
                    val disk = item.asJsonObject
                    disk.get("image")?.takeUnless { it.isJsonNull }?.let { checkPath(it.asString) }
                    disk.getAsJsonArray("partitions")?.forEach { checkPath(it.asJsonObject.get("path").asString) }
                }
                VmConfigDocument.validateFiles(parsed, payloadDirectory)
                val restoredProfile = profile.copy(
                    name = name.trim().take(80),
                    managedDebian = restoredManifest.managedDebian,
                    startupScreen = restoredManifest.startupScreen,
                )
                VmProfiles.atomicWrite(configFile, VmConfigDocument.format(parsed))
                VmProfiles.atomicWrite(File(staging, "profile.json"), VmProfiles.gson.toJson(restoredProfile))
                currentCoroutineContext().ensureActive()
                check(staging.renameTo(VmProfiles.directory(restoredProfile))) { AppStrings.get(R.string.plus_image_import_failed) }
                VmProfiles.refresh()
                restoredProfile
            } finally {
                staging.deleteRecursively()
            }
        }
}