package kotlinx.serialization

/**
 * Standalone compile-only marker. The Android build uses the real kotlinx.serialization
 * annotation and compiler plugin; pure-JVM protocol tests never invoke a generated serializer.
 */
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY)
annotation class Serializable
