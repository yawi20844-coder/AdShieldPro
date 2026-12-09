package com.adshield.pro.core

import com.adshield.pro.core.audit.CodeAuditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the forward-compatibility audit rule (CA-8).
 *
 * Defect pinned: `core/dns/QueryDispatcher.release` was declared as
 * `fun release(key: String, token: Long?) = synchronized(this) { ... return ... }`.
 * Kotlin forbids `return` inside an expression-bodied function without an explicit return type.
 * The project's pinned compiler (Kotlin 2.0.21 / K2) accepted it; a newer Kotlin 2.5 frontend
 * rejects it with:
 *
 *   error: returns are prohibited in functions with expression body and without explicit
 *          return type. Use block body '{...}' or add an explicit return type.
 *
 * That is a latent build break: the tree compiles today and stops compiling after an unrelated
 * toolchain upgrade. The source was rewritten as a block body (behaviour identical), and CA-8 now
 * fails the suite if the shape returns.
 */
class CodeAuditorForwardCompatTest {

    @Test
    fun theDefectiveShapeIsDetected() {
        val source = """
            class Dispatcher {
                fun release(key: String, token: Long?) = synchronized(this) {
                    val current = entries[key] ?: return
                    if (token == null) return
                    entries.remove(key)
                }
            }
        """.trimIndent()
        val offenders = CodeAuditor.expressionBodyWithReturn(source)
        assertEquals("one offending declaration expected, got $offenders", 1, offenders.size)
        assertTrue("evidence must name the line", offenders.single().contains("line 2"))
    }

    @Test
    fun aCorrectBlockBodyIsNotFlagged() {
        val source = """
            class Dispatcher {
                fun release(key: String, token: Long?) {
                    synchronized(this) {
                        val current = entries[key] ?: return
                        if (token == null) return
                        entries.remove(key)
                    }
                }
                fun clear() = synchronized(this) {
                    entries.clear()
                }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), CodeAuditor.expressionBodyWithReturn(source))
    }

    @Test
    fun labelledReturnsAndReturnLikeIdentifiersAreNotFlagged() {
        // `return@withLock` is a labelled return and is legal inside an expression body;
        // `returnValue` is an identifier, not a keyword.
        val source = """
            object Config {
                fun load(mutex: Any) = run {
                    val value = listOf(1).firstOrNull() ?: return@run null
                    val returnValue = value
                    returnValue
                }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), CodeAuditor.expressionBodyWithReturn(source))
    }

    @Test
    fun commentsCannotHideOrFabricateAnOffender() {
        val prose = """
            // fun legacy() = sync { return 1 }   <-- mention in a comment only
            /* fun old() = sync { return 2 } */
            fun fine() = sync { 3 }
        """.trimIndent()
        assertEquals(emptyList<String>(), CodeAuditor.expressionBodyWithReturn(prose))
    }

    @Test
    fun theRepositoryCoreIsFreeOfTheDefect() {
        val repo = java.io.File(".").absoluteFile
        if (!java.io.File(repo, "app/src/main/java/com/adshield/pro/core").isDirectory) return
        val report = CodeAuditor.audit(repo)
        val ca8 = report.rules.first { it.id == "CA-8" }
        assertEquals("CA-8 must be evaluated, not skipped", CodeAuditor.Verdict.PASS, ca8.verdict)
    }
}
