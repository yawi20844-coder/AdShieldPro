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

class AiReelsFilterProfileTest {

    private fun readAiReelsAsset(): String {
        val candidates = listOf(
            File("src/main/assets/${BundledFilterCatalog.AI_REELS_ASSET_NAME}"),
            File("app/src/main/assets/${BundledFilterCatalog.AI_REELS_ASSET_NAME}")
        )
        val asset = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate ${BundledFilterCatalog.AI_REELS_ASSET_NAME} from ${File("").absolutePath}")
        return asset.readText(Charsets.UTF_8)
    }

    @Test
    fun bundledCatalogAcceptsOnlyKnownAssetNames() {
        assertEquals(
            BundledFilterCatalog.AI_REELS_ASSET_NAME,
            BundledFilterCatalog.assetNameForUrl("asset://${BundledFilterCatalog.AI_REELS_ASSET_NAME}")
        )
        assertEquals(
            BundledFilterCatalog.CORE_ASSET_NAME,
            BundledFilterCatalog.assetNameForUrl("asset://${BundledFilterCatalog.CORE_ASSET_NAME}")
        )
        assertNull(BundledFilterCatalog.assetNameForUrl("asset://../private.txt"))
        assertNull(BundledFilterCatalog.assetNameForUrl("https://example.com/filter.txt"))
    }

    @Test
    fun aiReelsProfileBlocksThirdPartyAdsButAllowsContentAndAuthDomains() {
        val engine = FilterRuleEngine()
        val parsed = engine.parseFilterListContent(
            content = readAiReelsAsset(),
            defaultCategory = RuleCategory.ADS,
            sourceName = "AI Reels Test Profile"
        ).getOrThrow()

        assertEquals(
            "Bundled rule count must match the catalog metadata",
            BundledFilterCatalog.AI_REELS_RULE_COUNT,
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

        val adDomains = listOf(
            "googleads.g.doubleclick.net",
            "rt.applovin.com",
            "unityads.unity3d.com",
            "ads.api.vungle.com",
            "init.supersonicads.com",
            "live.chartboost.com",
            "ads.pangle.com",
            "ads.tiktok.com",
            "an.facebook.com",
            "ads.mopub.com"
        )
        adDomains.forEach { domain ->
            assertTrue("Expected advertising domain to be blocked: $domain", engine.evaluate(domain).isBlocked)
        }

        val contentAndAuthDomains = listOf(
            "video.example.com",
            "api.example.com",
            "cdn.example.com",
            "login.example.com",
            "graph.facebook.com",
            "api.tiktok.com",
            "googlevideo.com",
            "ytimg.com",
            "fbcdn.net",
            "cdninstagram.com",
            "tiktokcdn.com",
            "akamaized.net",
            "cloudfront.net",
            "fastly.net"
        )
        contentAndAuthDomains.forEach { domain ->
            assertFalse("Content/auth domain must remain allowed: $domain", engine.evaluate(domain).isBlocked)
        }
    }

    @Test
    fun aiReelsProfileDoesNotBlockBroadPlatformOrCdnRoots() {
        val normalizedRules = readAiReelsAsset()
            .lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("||") && it.endsWith("^") }
            .map { it.removePrefix("||").removeSuffix("^") }
            .toList()

        val broadRoots = listOf(
            "google.com",
            "facebook.com",
            "youtube.com",
            "googlevideo.com",
            "ytimg.com",
            "fbcdn.net",
            "cdninstagram.com",
            "tiktok.com",
            "tiktokcdn.com",
            "byteoversea.com",
            "snssdk.com",
            "akamaized.net",
            "cloudfront.net",
            "fastly.net"
        )
        broadRoots.forEach { domain ->
            assertFalse("Profile must not block broad root domain: $domain", domain in normalizedRules)
        }
    }
}
