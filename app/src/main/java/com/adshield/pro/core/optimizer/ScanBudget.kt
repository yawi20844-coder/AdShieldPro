package com.adshield.pro.core.optimizer

/**
 * Bounds how much of the filesystem one scan will walk (R7-09, Round 7).
 *
 * Deep scan walks Downloads and external directories. On a device with a large music library that
 * walk can take minutes and hold the scan in memory long after the user stopped waiting. This caps
 * the work and reports that it stopped early, instead of stalling silently.
 */
class ScanBudget(
    private val maxFiles: Int = MAX_FILES,
    private val maxDirectories: Int = MAX_DIRECTORIES,
) {

    var filesVisited: Int = 0
        private set
    var directoriesVisited: Int = 0
        private set

    val exhausted: Boolean
        get() = filesVisited >= maxFiles || directoriesVisited >= maxDirectories

    /** @return true when this file may still be examined */
    fun visitFile(): Boolean {
        if (exhausted) return false
        filesVisited++
        return true
    }

    fun visitDirectory(): Boolean {
        if (exhausted) return false
        directoriesVisited++
        return true
    }

    fun summary(): String = if (exhausted) {
        "Scan stopped after $filesVisited files and $directoriesVisited folders to keep it quick; run Deep Scan again to continue from the top."
    } else {
        "Scanned $filesVisited files."
    }

    companion object {
        const val MAX_FILES = 20_000
        const val MAX_DIRECTORIES = 4_000
    }
}
