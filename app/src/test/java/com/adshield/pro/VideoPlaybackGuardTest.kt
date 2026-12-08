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

class VideoPlaybackGuardTest {

    private fun readPlaybackGuardAsset(): String {
        val candidates = listOf(
            File("src/main/assets/${BundledFilterCatalog.PLAYBACK_GUARD_ASSET_NAME}"),
            File("app/src/main/assets/${BundledFilterCatalog.PLAYBACK_GUARD_ASSET_NAME}")
        )
        val asset = candidates.firstOrNull { it.isFile }
            ?: error("Unable to locate ${BundledFilterCatalog.PLAYBACK_GUARD_ASSET_NAME} from ${File("").absolutePath}")
        return asset.readText(Charsets.UTF_8)
    }

    @Test
    fun bundledCatalogAcceptsPlaybackGuardAssetOnlyByExactName() {
        assertEquals(
            BundledFilterCatalog.PLAYBACK_GUARD_ASSET_NAME,
            BundledFilterCatalog.assetNameForUrl("asset://${BundledFilterCatalog.PLAYBACK_GUARD_ASSET_NAME}")
        )
        assertNull(BundledFilterCatalog.assetNameForUrl("asset://../video_playback_guard.txt"))
        assertNull(BundledFilterCatalog.assetNameForUrl("asset://video_playback_guard.txt.bak"))
    }

    @Test
    fun playbackGuardContainsOnlySafetyAllowRules() {
        val parsed = FilterRuleEngine().parseFilterListContent(
            content = readPlaybackGuardAsset(),
            defaultCategory = RuleCategory.SAFETY,
            sourceName = "Playback Guard Test"
        ).getOrThrow()

        assertEquals(
            "Bundled rule count must match the catalog metadata",
            BundledFilterCatalog.PLAYBACK_GUARD_RULE_COUNT,
            parsed.totalValidRules
        )
        assertTrue("Playback guard must not contain block rules", parsed.subdomainRules.isEmpty())
        assertTrue("Playback guard must not contain exact block rules", parsed.exactRules.isEmpty())
        assertTrue("Playback guard must not contain wildcards", parsed.wildcardRules.isEmpty())
        assertEquals(BundledFilterCatalog.PLAYBACK_GUARD_RULE_COUNT, parsed.allowSubdomains.size)
    }

    @Test
    fun playbackGuardOverridesBroadListBlocksButKeepsAdDomainsBlocked() {
        val engine = FilterRuleEngine()
        val blockBatch = engine.parseFilterListContent(
            content = """
                ||youtube.com^
                ||facebook.com^
                ||tiktok.com^
                ||googlevideo.com^
                ||fbcdn.net^
                ||tiktokcdn.com^
                ||doubleclick.net^
            """.trimIndent(),
            defaultCategory = RuleCategory.ADS,
            sourceName = "Overbroad Test List"
        ).getOrThrow()
        val guardBatch = engine.parseFilterListContent(
            content = readPlaybackGuardAsset(),
            defaultCategory = RuleCategory.SAFETY,
            sourceName = "Playback Guard Test"
        ).getOrThrow()

        engine.updateFilterListRules(
            subdomainRules = blockBatch.subdomainRules + guardBatch.subdomainRules,
            exactRules = blockBatch.exactRules + guardBatch.exactRules,
            wildcardRules = blockBatch.wildcardRules + guardBatch.wildcardRules,
            allowSubdomains = guardBatch.allowSubdomains
        )
        engine.updateProtectionMode(ProtectionMode.STANDARD)

        val protectedDomains = listOf(
            "www.youtube.com",
            "graph.facebook.com",
            "api.tiktok.com",
            "googlevideo.com",
            "fbcdn.net",
            "tiktokcdn.com"
        )
        protectedDomains.forEach { domain ->
            assertFalse("Playback guard should allow content domain: $domain", engine.evaluate(domain).isBlocked)
        }

        val adDomains = listOf(
            "ads.youtube.com",
            "an.facebook.com",
            "ads.tiktok.com",
            "doubleclick.net"
        )
        adDomains.forEach { domain ->
            assertTrue("Playback guard must not allow ad domain: $domain", engine.evaluate(domain).isBlocked)
        }
    }

    @Test
    fun userCustomBlockStillOverridesPlaybackGuard() {
        val engine = FilterRuleEngine()
        val guardBatch = engine.parseFilterListContent(
            content = readPlaybackGuardAsset(),
            defaultCategory = RuleCategory.SAFETY,
            sourceName = "Playback Guard Test"
        ).getOrThrow()
        engine.updateFilterListRules(
            subdomainRules = emptyMap(),
            exactRules = emptyMap(),
            wildcardRules = emptyList(),
            allowSubdomains = guardBatch.allowSubdomains
        )
        engine.updateCustomRules(
            listOf(engine.validateAndParseRuleInput("||googlevideo.com^").getOrThrow())
        )

        assertTrue("Explicit user block must remain higher priority", engine.evaluate("googlevideo.com").isBlocked)
    }

    @Test
    fun playbackGuardDoesNotAllowBroadAdHostingRoots() {
        val allowedRoots = readPlaybackGuardAsset()
            .lineSequence()
            .map { it.trim() }
            .filter { it.startsWith("@@||") && it.endsWith("^") }
            .map { it.removePrefix("@@||").removeSuffix("^") }
            .toList()

        val forbiddenBroadRoots = listOf(
            "youtube.com",
            "facebook.com",
            "instagram.com",
            "tiktok.com",
            "doubleclick.net",
            "googlesyndication.com"
        )
        forbiddenBroadRoots.forEach { domain ->
            assertFalse("Playback guard must not allow broad root: $domain", domain in allowedRoots)
        }
    }
}
