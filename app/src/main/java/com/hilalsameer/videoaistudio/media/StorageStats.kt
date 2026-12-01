package com.hilalsameer.videoaistudio.media

import java.io.File

/**
 * Pure storage arithmetic for the Settings screen (0.14.1,
 * TD-041): recursive sizes and the clear-exports sweep.
 * java.io only, no Android dependencies, so the whole file
 * is host-testable exactly as it ships. The screen decides
 * WHICH directories these functions measure (exports,
 * on-disk models, work drafts — the real stores the app
 * owns); this file only measures and clears honestly: a
 * missing path measures zero, and the sweep reports the
 * bytes it actually freed.
 */
object StorageStats {

    /** Size of one file, or of a directory's whole tree. */
    fun sizeBytes(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        var total = 0L
        file.listFiles()?.forEach { total += sizeBytes(it) }
        return total
    }

    /** Sum of [sizeBytes] over a list of files/directories. */
    fun totalBytes(files: List<File>): Long = files.sumOf { sizeBytes(it) }

    /**
     * Deletes every entry inside [dir], keeping [dir]
     * itself (the exports directory must survive its own
     * clearing — the services write into it by path).
     * Returns the bytes actually freed.
     */
    fun clearDirectoryContents(dir: File): Long {
        if (!dir.isDirectory) return 0L
        val before = sizeBytes(dir)
        dir.listFiles()?.forEach { it.deleteRecursively() }
        return (before - sizeBytes(dir)).coerceAtLeast(0L)
    }
}
