package com.adshield.pro.update

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Staging/publication rules for verified APK updates, independent of Android/network APIs. */
object UpdateFileStore {
    fun createStagingFile(updatesDir: File, releaseCode: Int): File {
        require(releaseCode > 0) { "Release code must be positive" }
        if (!updatesDir.isDirectory && !updatesDir.mkdirs()) throw IOException("Could not create update directory")
        // A unique file belongs to exactly one downloader. A shared version.apk.part let two
        // requests truncate/delete each other's bytes and could expose a partial APK to install.
        return File.createTempFile("adshield-$releaseCode-", ".apk.part", updatesDir)
    }

    /** Publishes only a fully verified staging file; readers see either the old or new complete APK. */
    fun publishAtomically(staging: File, destination: File) {
        try {
            Files.move(staging.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            // A non-atomic replace can expose a truncated install artifact. Fail closed instead.
            throw IOException("Atomic update publication is not supported on this storage")
        }
    }
}
