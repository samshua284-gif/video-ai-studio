package com.hilalsameer.videoaistudio

import com.hilalsameer.videoaistudio.media.StorageStats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Host tests for the Settings storage arithmetic (0.14.1,
 * TD-041): sizes are measured, missing paths are zero, and
 * the clear-exports sweep frees exactly what it reports
 * while keeping the directory itself.
 */
class StorageStatsTest {

    private fun tempDir(): File = Files.createTempDirectory("vas-storage-test").toFile()

    private fun write(file: File, bytes: Int) {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(bytes))
    }

    @Test
    fun missingPathsMeasureZero() {
        assertEquals(0L, StorageStats.sizeBytes(null))
        assertEquals(0L, StorageStats.sizeBytes(File("/nonexistent/vas/path")))
        assertEquals(0L, StorageStats.totalBytes(emptyList()))
    }

    @Test
    fun sizesSumFilesAndTrees() {
        val root = tempDir()
        write(File(root, "a.bin"), 100)
        write(File(root, "sub/b.bin"), 250)
        write(File(root, "sub/deep/c.bin"), 50)
        assertEquals(100L, StorageStats.sizeBytes(File(root, "a.bin")))
        assertEquals(400L, StorageStats.sizeBytes(root))
        assertEquals(
            500L,
            StorageStats.totalBytes(listOf(File(root, "a.bin"), root))
        )
        root.deleteRecursively()
    }

    @Test
    fun clearFreesContentsAndKeepsTheDirectory() {
        val root = tempDir()
        write(File(root, "x.mp4"), 700)
        write(File(root, "sub/y.mp4"), 300)
        val freed = StorageStats.clearDirectoryContents(root)
        assertEquals(1000L, freed)
        assertTrue(root.isDirectory)
        assertEquals(0L, StorageStats.sizeBytes(root))
        assertFalse(File(root, "x.mp4").exists())
        root.deleteRecursively()
    }

    @Test
    fun clearOnMissingOrFileFreesNothing() {
        val root = tempDir()
        val f = File(root, "one.bin")
        write(f, 10)
        assertEquals(0L, StorageStats.clearDirectoryContents(f))
        assertTrue(f.exists())
        assertEquals(0L, StorageStats.clearDirectoryContents(File(root, "nope")))
        root.deleteRecursively()
    }
}
