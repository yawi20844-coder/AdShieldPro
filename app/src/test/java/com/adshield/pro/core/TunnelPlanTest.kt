package com.adshield.pro.core

import com.adshield.pro.core.service.TunnelPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for R02-F48: tunnel configuration used to be built inline in the VPN service, so
 * a bad IPv6 literal or an accidental default route could only be detected on a device. These tests
 * pin the DNS-only invariant and the literal validation that used to be invisible.
 */
class TunnelPlanTest {

    private fun request(
        ipv4Client: String = "10.215.173.1",
        ipv4Dns: String = "10.215.173.2",
        clientPrefix: Int = 30,
        routePrefix: Int = 32,
        ipv6: Boolean = false,
        ipv6Client: String? = "fd00:ad51::1",
        ipv6Dns: String? = "fd00:ad51::2",
        mtu: Int = 1500,
        ownPackage: String = "com.adshield.pro",
        excluded: List<String> = emptyList()
    ) = TunnelPlan.Request(
        ipv4ClientAddress = ipv4Client,
        ipv4DnsServer = ipv4Dns,
        ipv4ClientPrefix = clientPrefix,
        ipv4RoutePrefix = routePrefix,
        enableIpv6 = ipv6,
        ipv6ClientAddress = ipv6Client,
        ipv6DnsServer = ipv6Dns,
        mtu = mtu,
        ownPackage = ownPackage,
        userExcludedPackages = excluded
    )

    private fun planOf(result: TunnelPlan.Result): TunnelPlan.Plan {
        assertTrue("expected a valid plan, got ${(result as? TunnelPlan.Result.Invalid)?.reasons}", result is TunnelPlan.Result.Valid)
        return (result as TunnelPlan.Result.Valid).plan
    }

    private fun reasonsOf(result: TunnelPlan.Result): List<String> {
        assertTrue("expected an invalid plan, got $result", result is TunnelPlan.Result.Invalid)
        return (result as TunnelPlan.Result.Invalid).reasons
    }

    @Test
    fun ipv4OnlyPlanRoutesOnlyTheDnsServer() {
        val plan = planOf(TunnelPlan.build(request()))
        assertEquals(listOf("10.215.173.1/30"), plan.addresses)
        assertEquals(listOf("10.215.173.2/32"), plan.routes)
        assertEquals(listOf("10.215.173.2"), plan.dnsServers)
        assertFalse(plan.usesIpv6)
        assertTrue("the tunnel must never capture more than DNS", plan.isDnsOnly)
    }

    @Test
    fun dualStackPlanAddsTheIpv6DnsHostRoute() {
        val plan = planOf(TunnelPlan.build(request(ipv6 = true)))
        assertEquals(2, plan.addresses.size)
        assertEquals(listOf("10.215.173.2/32", "fd00:ad51::2/128"), plan.routes)
        assertEquals(2, plan.dnsServers.size)
        assertTrue(plan.usesIpv6)
        assertTrue(plan.isDnsOnly)
    }

    @Test
    fun aWiderRouteIsRejectedBecauseItWouldNoLongerBeDnsOnly() {
        val reasons = reasonsOf(TunnelPlan.build(request(routePrefix = 24)))
        assertTrue(
            "the reason must explain the DNS-only invariant: $reasons",
            reasons.any { it.contains("/32") && it.contains("non-DNS") }
        )
    }

    @Test
    fun aWiderIpv6RouteIsRejectedToo() {
        val req = TunnelPlan.Request(
            ipv4ClientAddress = "10.215.173.1",
            ipv4DnsServer = "10.215.173.2",
            enableIpv6 = true,
            ipv6ClientAddress = "fd00::1",
            ipv6DnsServer = "fd00::2",
            ipv6RoutePrefix = 64,
            ownPackage = "com.adshield.pro"
        )
        val reasons = reasonsOf(TunnelPlan.build(req))
        assertTrue(reasons.any { it.contains("/128") })
    }

    @Test
    fun anInvalidIpv6LiteralIsReportedInsteadOfCrashingSetup() {
        // This is the historical defect: "fd00:ad5h::1" contains 'h', which is not hex.
        val reasons = reasonsOf(TunnelPlan.build(request(ipv6 = true, ipv6Client = "fd00:ad5h::1")))
        assertTrue("the bad literal must be named: $reasons", reasons.any {
            it.contains("fd00:ad5h::1") && it.contains("not a valid literal")
        })
    }

    @Test
    fun ipv6FieldsAreRequiredWhenIpv6IsEnabled() {
        val reasons = reasonsOf(TunnelPlan.build(request(ipv6 = true, ipv6Client = null, ipv6Dns = null)))
        assertTrue(reasons.any { it.contains("IPv6 client address is required") })
        assertTrue(reasons.any { it.contains("IPv6 DNS server is required") })
    }

    @Test
    fun ipv6FieldsAreIgnoredWhenIpv6IsDisabled() {
        val plan = planOf(
            TunnelPlan.build(request(ipv6 = false, ipv6Client = "not-an-address", ipv6Dns = null))
        )
        assertFalse(plan.usesIpv6)
        assertEquals(listOf("10.215.173.2/32"), plan.routes)
    }

    @Test
    fun theOwnPackageIsAlwaysExcluded() {
        val plan = planOf(TunnelPlan.build(request(excluded = listOf("com.example.browser"))))
        assertTrue(
            "the app must never route its own upstream sockets into its own tunnel",
            plan.excludedPackages.contains("com.adshield.pro")
        )
        assertEquals(listOf("com.adshield.pro", "com.example.browser"), plan.excludedPackages)
    }

    @Test
    fun exclusionsAreDeduplicatedAndFilesOrderIsStable() {
        val plan = planOf(
            TunnelPlan.build(
                request(excluded = listOf("com.a", "com.a", " com.b ", "com.adshield.pro"))
            )
        )
        assertEquals(listOf("com.adshield.pro", "com.a", "com.b"), plan.excludedPackages)
    }

    @Test
    fun anInvalidPackageNameIsRejectedRatherThanPassedToThePlatform() {
        val reasons = reasonsOf(TunnelPlan.build(request(excluded = listOf("not a package!"))))
        assertTrue(reasons.any { it.contains("not a valid package name") })
    }

    @Test
    fun aBlankOwnPackageIsRejected() {
        val reasons = reasonsOf(TunnelPlan.build(request(ownPackage = "  ")))
        assertTrue(reasons.any { it.contains("own package name is blank") })
    }

    @Test
    fun malformedIpv4AndOutOfRangePrefixesAreReported() {
        val reasons = reasonsOf(
            TunnelPlan.build(request(ipv4Client = "10.215.173.300", ipv4Dns = "10.215.173", clientPrefix = 33))
        )
        assertTrue(reasons.any { it.contains("10.215.173.300") })
        assertTrue(reasons.any { it.contains("10.215.173") })
        assertTrue(reasons.any { it.contains("outside 0..32") })
    }

    @Test
    fun leadingZeroOctetsAreRejectedBecauseTheyAreOctalOnSomePlatforms() {
        val reasons = reasonsOf(TunnelPlan.build(request(ipv4Client = "10.215.173.010")))
        assertTrue(reasons.any { it.contains("10.215.173.010") })
    }

    @Test
    fun theDnsServerMustLiveInsideTheClientSubnet() {
        val reasons = reasonsOf(TunnelPlan.build(request(ipv4Dns = "10.215.174.2")))
        assertTrue("a DNS server outside the tunnel subnet is unreachable", reasons.any {
            it.contains("outside the client subnet")
        })
    }

    @Test
    fun clientAndDnsServerMustDiffer() {
        val reasons = reasonsOf(TunnelPlan.build(request(ipv4Client = "10.215.173.2", ipv4Dns = "10.215.173.2")))
        assertTrue(reasons.any { it.contains("must differ") })
    }

    @Test
    fun mtuIsBoundedToWhatIpv6CanCarry() {
        assertTrue(reasonsOf(TunnelPlan.build(request(mtu = 1200))).any { it.contains("outside") })
        assertTrue(reasonsOf(TunnelPlan.build(request(mtu = 20_000))).any { it.contains("outside") })
        assertEquals(1280, planOf(TunnelPlan.build(request(mtu = 1280))).mtu)
    }

    @Test
    fun everyProblemIsReportedInOnePassRatherThanOneAtATime() {
        val reasons = reasonsOf(
            TunnelPlan.build(
                request(
                    ipv4Client = "bad",
                    routePrefix = 16,
                    mtu = 1,
                    ownPackage = "",
                    excluded = listOf("bad name")
                )
            )
        )
        assertTrue("expected several reasons, got $reasons", reasons.size >= 4)
    }

    @Test
    fun aValidPlanIsValueEqualForIdenticalInput() {
        val first = planOf(TunnelPlan.build(request(excluded = listOf("com.b", "com.a"))))
        val second = planOf(TunnelPlan.build(request(excluded = listOf("com.b", "com.a"))))
        assertEquals(first, second)
    }
}
