package com.adshield.pro

import com.adshield.pro.data.repository.BundledFilterCatalog
import com.adshield.pro.domain.model.ProtectionMode
import com.adshield.pro.domain.model.RuleCategory
import com.adshield.pro.engine.filter.FilterRuleEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SocialVideoFilterProfileTest {

    private fun readSocialVideoAsset(): String {
        val candidates = listOf(
            File("src/main/assets/${BundledFilterCatalog.SOCIAL_VIDEO_ASSET_NAME}"),
            File("app/src/main/assets/${BundledFilterCatalog.SOCIAL_VIDEO_ASSET_NAME}")
        )
        val asset = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate ${BundledFilterCatalog.SOCIAL_VIDEO_ASSET_NAME} from ${File("").absolutePath}")
        return asset.readText(Charsets.UTF_8)
    }

    @Test
    fun bundledCatalogAcceptsSocialVideoAssetOnlyByExactName() {
        assertEquals(
            BundledFilterCatalog.SOCIAL_VIDEO_ASSET_NAME,
            BundledFilterCatalog.assetNameForUrl("asset://${BundledFilterCatalog.SOCIAL_VIDEO_ASSET_NAME}")
        )
        assertNull(BundledFilterCatalog.assetNameForUrl("asset://../social_video_ads.txt"))
        assertNull(BundledFilterCatalog.assetNameForUrl("asset://social_video_ads.txt.bak"))
    }

    @Test
    fun socialVideoProfileBlocksDedicatedAdsAndTrackersButAllowsPlaybackDomains() {
        val engine = FilterRuleEngine()
        val parsed = engine.parseFilterListContent(
            content = readSocialVideoAsset(),
            defaultCategory = RuleCategory.ADS,
            sourceName = "Social Video Test Profile"
        ).getOrThrow()

        assertEquals(
            "Bundled rule count must match the catalog metadata",
            BundledFilterCatalog.SOCIAL_VIDEO_RULE_COUNT,
            parsed.totalValidRules
        )
        assertTrue("DNS profile must not contain broad wildcard rules", parsed.wildcardRules.isEmpty())
        assertTrue("Profile must not introduce global safety allowlist side effects", parsed.allowSubdomains.isEmpty())

        engine.updateFilterListRules(
            subdomainRules = parsed.subdomainRules,
            exactRules = parsed.exactRules,
            wildcardRules = parsed.wildcardRules,
            allowSubdomains = parsed.allowSubdomains
        )
        engine.updateProtectionMode(ProtectionMode.STANDARD)

        val adAndTrackerDomains = listOf(
            "doubleclick.net",
            "googleads.g.doubleclick.net",
            "pagead2.googlesyndication.com",
            "ads.youtube.com",
            "an.facebook.com",
            "pixel.facebook.com",
            "ads.tiktok.com",
            "ads-api.tiktok.com",
            "ads.pangle.com",
            "google-analytics.com",
            "analytics.facebook.com",
            "analytics.tiktok.com"
        )
        adAndTrackerDomains.forEach { domain ->
            assertTrue("Expected dedicated ad/tracker domain to be blocked: $domain", engine.evaluate(domain).isBlocked)
        }

        val playbackAndAuthDomains = listOf(
            "youtube.com",
            "www.youtube.com",
            "m.youtube.com",
            "youtu.be",
            "youtubei.googleapis.com",
            "youtube.googleapis.com",
            "googlevideo.com",
            "ytimg.com",
            "ggpht.com",
            "gvt1.com",
            "facebook.com",
            "graph.facebook.com",
            "api.facebook.com",
            "connect.facebook.net",
            "fbcdn.net",
            "scontent.xx.fbcdn.net",
            "video.xx.fbcdn.net",
            "instagram.com",
            "cdninstagram.com",
            "tiktok.com",
            "api.tiktok.com",
            "tiktokcdn.com",
            "tiktokcdn-us.com",
            "byteoversea.com",
            "snssdk.com",
            "ibytedtos.com",
            "pstatp.com",
            "musical.ly"
        )
        playbackAndAuthDomains.forEach { domain ->
            assertFalse("Playback/auth domain must remain allowed: $domain", engine.evaluate(domain).isBlocked)
        }
    }

    @Test
    fun socialVideoProfileDoesNotBlockPrimaryPlatformOrCdnRoots() {
        val normalizedRules = readSocialVideoAsset()
            .lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("||") && it.endsWith("^") }
            .map { it.removePrefix("||").removeSuffix("^") }
            .toList()

        val protectedRoots = listOf(
            "youtube.com",
            "youtu.be",
            "youtube.googleapis.com",
            "googlevideo.com",
            "ytimg.com",
            "ggpht.com",
            "gvt1.com",
            "facebook.com",
            "fbcdn.net",
            "instagram.com",
            "cdninstagram.com",
            "tiktok.com",
            "tiktokcdn.com",
            "tiktokcdn-us.com",
            "byteoversea.com",
            "snssdk.com",
            "ibytedtos.com",
            "pstatp.com",
            "musical.ly"
        )
        protectedRoots.forEach { domain ->
            assertFalse("Profile must not block primary platform/CDN root: $domain", domain in normalizedRules)
        }
    }
}
