package com.adshield.pro.dns

/** Minimal reflective runner: the standalone build has no JUnit jar. */
fun main() {
    val klass = Class.forName("com.adshield.pro.dns.DnsPacketWiringTest")
    var passed = 0
    val failures = mutableListOf<String>()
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
    println("\nDNS WIRE SUITE: $passed passed, ${failures.size} failed")
    if (failures.isNotEmpty()) kotlin.system.exitProcess(1)
}
