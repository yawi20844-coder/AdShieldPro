@file:Suppress("unused")

package org.junit

/**
 * Source-compatible, minimal stand-in for the parts of JUnit 4 used by the core suite.
 * Compiled ONLY by tools/build-standalone.sh so the verification suite can run with just a
 * JDK + Kotlin compiler (no Gradle, no Maven, no network). Never shipped in the app: it is
 * outside every Android source set, and the Gradle build uses the real JUnit artifacts.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class Test

object Assert {

    @JvmStatic
    fun assertTrue(condition: Boolean) = assertTrue(null, condition)

    @JvmStatic
    fun assertTrue(message: String?, condition: Boolean) {
        if (!condition) throw AssertionError(message ?: "expected true")
    }

    @JvmStatic
    fun assertFalse(condition: Boolean) = assertFalse(null, condition)

    @JvmStatic
    fun assertFalse(message: String?, condition: Boolean) {
        if (condition) throw AssertionError(message ?: "expected false")
    }

    @JvmStatic
    fun assertNotEquals(message: String?, unexpected: Any?, actual: Any?) {
        if (unexpected == actual) {
            throw AssertionError((message?.let { "$it: " } ?: "") + "expected not equal to <$unexpected>")
        }
    }

    @JvmStatic
    fun assertNotEquals(unexpected: Any?, actual: Any?) = assertNotEquals(null, unexpected, actual)

    @JvmStatic
    fun assertNull(value: Any?) = assertNull(null, value)

    @JvmStatic
    fun assertNull(message: String?, value: Any?) {
        if (value != null) throw AssertionError((message?.let { "$it: " } ?: "") + "expected null but was $value")
    }

    @JvmStatic
    fun assertNotNull(value: Any?) = assertNotNull(null, value)

    @JvmStatic
    fun assertNotNull(message: String?, value: Any?) {
        if (value == null) throw AssertionError(message ?: "expected non-null")
    }

    @JvmStatic
    fun assertEquals(expected: Any?, actual: Any?) = assertEquals(null, expected, actual)

    @JvmStatic
    fun assertEquals(message: String?, expected: Any?, actual: Any?) {
        if (expected != actual) {
            throw AssertionError((message?.let { "$it: " } ?: "") + "expected <$expected> but was <$actual>")
        }
    }

    @JvmStatic
    fun assertEquals(expected: Long, actual: Long) = assertEquals(null, expected, actual)

    @JvmStatic
    fun assertEquals(message: String?, expected: Long, actual: Long) {
        if (expected != actual) {
            throw AssertionError((message?.let { "$it: " } ?: "") + "expected <$expected> but was <$actual>")
        }
    }

    @JvmStatic
    fun assertEquals(expected: Float, actual: Float, delta: Float) =
        assertEquals(null, expected.toDouble(), actual.toDouble(), delta.toDouble())

    @JvmStatic
    fun assertEquals(message: String?, expected: Float, actual: Float, delta: Float) =
        assertEquals(message, expected.toDouble(), actual.toDouble(), delta.toDouble())

    @JvmStatic
    fun assertEquals(expected: Double, actual: Double, delta: Double) = assertEquals(null, expected, actual, delta)

    @JvmStatic
    fun assertEquals(message: String?, expected: Double, actual: Double, delta: Double) {
        if (expected != actual && kotlin.math.abs(expected - actual) > delta) {
            throw AssertionError((message?.let { "$it: " } ?: "") + "expected <$expected> but was <$actual> (delta $delta)")
        }
    }

    @JvmStatic
    fun assertArrayEquals(expected: ByteArray?, actual: ByteArray?) =
        assertArrayEquals(null, expected, actual)

    fun assertArrayEquals(message: String?, expected: ByteArray?, actual: ByteArray?) {
        if (expected == null && actual == null) return
        if (expected == null || actual == null) {
            fail((message ?: "") + ": one array was null (expected ${expected?.size}, actual ${actual?.size})")
        }
        if (!expected!!.contentEquals(actual!!)) {
            val common = minOf(expected.size, actual.size)
            var first = -1
            for (i in 0 until common) if (expected[i] != actual[i]) { first = i; break }
            if (first < 0) first = common
            fail(
                (message ?: "") + ": arrays differ at index $first " +
                    "(expected ${expected.size} bytes, actual ${actual.size} bytes)"
            )
        }
    }

    fun fail(message: String) {
        throw AssertionError(message)
    }
}
