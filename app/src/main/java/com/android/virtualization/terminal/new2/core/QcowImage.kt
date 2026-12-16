/* Copyright 2026 Terminal Plus contributors. SPDX-License-Identifier: Apache-2.0 */
package com.android.virtualization.terminal.new2.core

import com.android.virtualization.terminal.AppStrings
import com.android.virtualization.terminal.R
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import org.tukaani.xz.XZInputStream

internal object QcowImage {
    private const val MAGIC_BUFFER = 8

    /** Transparently opens gzip, XZ and single-entry ZIP streams; plain images pass through. */
    fun decoded(input: InputStream): InputStream {
        val source = input.buffered(64 * 1024)
        source.mark(MAGIC_BUFFER)
        val magic = ByteArray(MAGIC_BUFFER)
        var read = 0
        while (read < MAGIC_BUFFER) {
            val n = source.read(magic, read, MAGIC_BUFFER - read)
            if (n < 0) break
            read += n
        }
        source.reset()
        fun starts(vararg values: Int) = read >= values.size && values.indices.all { (magic[it].toInt() and 0xFF) == values[it] }
        return when {
            starts(0x1f, 0x8b) -> GZIPInputStream(source)
            starts(0xfd, 0x37, 0x7a, 0x58, 0x5a, 0x00) -> XZInputStream(source)
            starts(0x50, 0x4b, 0x03, 0x04) -> firstZipEntry(source)
            else -> source
        }
    }

    private fun firstZipEntry(source: InputStream): InputStream {
        val zip = ZipInputStream(source)
        val entry = try {
            generateSequence { zip.nextEntry }.firstOrNull { !it.isDirectory }
        } catch (e: ZipException) {
            throw IllegalArgumentException(AppStrings.get(R.string.plus_zip_encrypted), e)
        }
        requireNotNull(entry) { AppStrings.get(R.string.plus_zip_empty) }
        return zip
    }

    fun isQcow(header: ByteArray): Boolean = header.size >= 4 &&
        header[0] == 0x51.toByte() && header[1] == 0x46.toByte() && header[2] == 0x49.toByte() && header[3] == 0xfb.toByte()

    fun validate(header: ByteArray): Long {
        require(isQcow(header) && header.size >= 72) { AppStrings.get(R.string.plus_qcow_header_incomplete) }
        val data = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        val version = data.getInt(4)
        require(version == 2 || version == 3) { AppStrings.get(R.string.plus_qcow_version_unsupported) }
        require(data.getLong(8) == 0L && data.getInt(16) == 0) { AppStrings.get(R.string.plus_qcow_backing_file) }
        require(data.getInt(32) == 0) { AppStrings.get(R.string.plus_qcow_encrypted) }
        if (version == 3) {
            require(header.size >= 104) { AppStrings.get(R.string.plus_qcow_v3_header_incomplete) }
            val features = data.getLong(72)
            require(features and 4L == 0L) { AppStrings.get(R.string.plus_qcow_external_data) }
            require(features and 2L == 0L) { AppStrings.get(R.string.plus_qcow_corrupt) }
            require(features and 25L.inv() == 0L) { AppStrings.get(R.string.plus_qcow_features) }
        }
        val size = data.getLong(24)
        require(size >= 1024 * 1024 && size % 512 == 0L) { AppStrings.get(R.string.plus_qcow_invalid_size) }
        return size
    }
}