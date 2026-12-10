package com.adshield.pro.dns

/** Minimal reflective runner: the standalone build has no JUnit jar. */
fun main() {
    val classNames = listOf(
        "com.adshield.pro.dns.DnsPacketWiringTest",
        "com.adshield.pro.dns.CnameChainExtractorTest",
        "com.adshield.pro.dns.Edns0Test",
        "com.adshield.pro.dns.CachedTtlAgeingTest",
        "com.adshield.pro.dns.DnssecObservationTest"
    )
    var passed = 0
    val failures = mutableListOf<String>()
    for (className in classNames) {
        val klass = Class.forName(className)
        for (m in klass.declaredMethods.filter { it.isAnnotationPresent(org.junit.Test::class.java) }.sortedBy { it.name }) {
            try {
                m.invoke(klass.getDeclaredConstructor().newInstance())
                passed++
                println("PASS ${m.name}")
            } catch (t: Throwable) {
                val cause = t.cause ?: t
                failures += "${m.name}: ${cause.message}"
                println("FAIL ${m.name}: ${cause.message}")
            }
        }
    }
    println("\nDNS WIRE SUITE: $passed passed, ${failures.size} failed")
    if (failures.isNotEmpty()) kotlin.system.exitProcess(1)
}
