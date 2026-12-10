package com.adshield.pro.data.repository

/**
 * Catalog of filter-list assets shipped inside the APK.
 *
 * Keeping the allowed asset names here prevents an `asset://` database value from being
 * treated as an arbitrary path when bundled sources are loaded.
 */
object BundledFilterCatalog {
    const val CORE_SOURCE_ID = "bundled_adshield_core"
    const val CORE_ASSET_NAME = "default_blocklist.txt"

    /**
     * First-launch display counts for the bundled lists. Must match the number of
     * valid rules the filter parser extracts from each asset; the engine's rebuild
     * also re-persists the true parsed count on every launch, so a mismatch is
     * corrected automatically rather than shown as live data.
     */
    const val CORE_RULE_COUNT = 248

    const val AI_REELS_SOURCE_ID = "ai_reels_short_drama_ads"
    const val AI_REELS_ASSET_NAME = "ai_reels_ads.txt"
    const val AI_REELS_RULE_COUNT = 94

    const val SOCIAL_VIDEO_SOURCE_ID = "social_video_ads"
    const val SOCIAL_VIDEO_ASSET_NAME = "social_video_ads.txt"
    const val SOCIAL_VIDEO_RULE_COUNT = 48

    const val PLAYBACK_GUARD_SOURCE_ID = "video_playback_guard"
    const val PLAYBACK_GUARD_ASSET_NAME = "video_playback_guard.txt"
    const val PLAYBACK_GUARD_RULE_COUNT = 32

    private val allowedAssetNames = setOf(
        CORE_ASSET_NAME,
        AI_REELS_ASSET_NAME,
        SOCIAL_VIDEO_ASSET_NAME,
        PLAYBACK_GUARD_ASSET_NAME
    )

    fun assetNameForUrl(url: String): String? {
        if (!url.startsWith("asset://", ignoreCase = true)) return null
        val assetName = url.substring("asset://".length)
        return assetName.takeIf { it in allowedAssetNames }
    }
}
