package com.adshield.pro.core

import com.adshield.pro.core.dns.CacheKeyComposition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** R4-02a - two different guarantees must never share a cache entry. */
class CacheKeyCompositionTest {

    private val identity = CacheKeyComposition.resolverIdentity(
        protocol = "DOH",
        preset = "CLOUDFLARE",
        dohUrl = "https://cloudflare-dns.com/dns-query",
        dotHost = "one.one.one.one",
        primaryIpv4 = "1.1.1.1",
        secondaryIpv4 = "1.0.0.1",
    )

    @Test
    fun sameInputsGiveTheSameKey() {
        val a = CacheKeyComposition.answerKey(identity, "ads.example.com|1|1", true, true)
        val b = CacheKeyComposition.answerKey(identity, "ads.example.com|1|1", true, true)
        assertEquals(a, b)
    }

    @Test
    fun validationStateIsPartOfTheKey() {
        val validated = CacheKeyComposition.answerKey(identity, "q", true, true)
        val unvalidated = CacheKeyComposition.answerKey(identity, "q", false, true)
        assertNotEquals(validated, unvalidated)
    }

    @Test
    fun ednsStateIsPartOfTheKey() {
        assertNotEquals(
            CacheKeyComposition.answerKey(identity, "q", true, true),
            CacheKeyComposition.answerKey(identity, "q", true, false),
        )
    }

    @Test
    fun resolverChangeInvalidatesTheKey() {
        val other = CacheKeyComposition.resolverIdentity(
            protocol = "DOT",
            preset = "CLOUDFLARE",
            dohUrl = "https://cloudflare-dns.com/dns-query",
            dotHost = "one.one.one.one",
            primaryIpv4 = "1.1.1.1",
            secondaryIpv4 = "1.0.0.1",
        )
        assertNotEquals(
            CacheKeyComposition.answerKey(identity, "q", true, true),
            CacheKeyComposition.answerKey(other, "q", true, true),
        )
    }

    @Test
    fun separatorInjectionCannotCollide() {
        val a = CacheKeyComposition.answerKey("a|b", "c", true, true)
        val b = CacheKeyComposition.answerKey("a", "b|c", true, true)
        assertNotEquals(a, b)
    }
}
