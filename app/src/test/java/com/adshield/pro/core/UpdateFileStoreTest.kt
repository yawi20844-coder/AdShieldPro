package com.adshield.pro.core

import com.adshield.pro.update.UpdateFileStore
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateFileStoreTest {
    @Test
    fun concurrentDownloadsUseDistinctStagingFiles() {
        val dir = Files.createTempDirectory("adshield-update-test").toFile()
        try {
            val first = UpdateFileStore.createStagingFile(dir, 30200)
            val second = UpdateFileStore.createStagingFile(dir, 30200)
            assertTrue(first != second)
            assertTrue(first.isFile)
            assertTrue(second.isFile)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun publicationReplacesTheDestinationWithTheVerifiedFile() {
        val dir = Files.createTempDirectory("adshield-update-test").toFile()
        try {
            val staging = UpdateFileStore.createStagingFile(dir, 30200)
            val destination = dir.resolve("app.apk").apply { writeText("old") }
            staging.writeText("verified-new")
            UpdateFileStore.publishAtomically(staging, destination)
            assertEquals("verified-new", destination.readText())
            assertFalse(staging.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
