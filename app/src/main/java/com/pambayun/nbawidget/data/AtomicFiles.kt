package com.pambayun.nbawidget.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe text writes: unique temp file + fsync + replace.
 * Readers never observe a truncated destination, even if rename-over-existing
 * is required on Android filesystems.
 */
internal object AtomicFiles {

    fun writeText(target: File, content: String): Boolean {
        val parent = target.parentFile ?: return false
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${target.name}.${System.nanoTime()}.tmp")
        return try {
            FileOutputStream(tmp).use { out ->
                out.write(content.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            try {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            true
        } catch (_: Exception) {
            runCatching { tmp.delete() }
            false
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    fun readText(target: File): String? {
        if (!target.exists() || target.length() == 0L) return null
        return runCatching { target.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }
}
