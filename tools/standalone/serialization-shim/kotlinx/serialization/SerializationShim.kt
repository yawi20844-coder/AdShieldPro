// Stand-ins for the kotlinx.serialization annotations, compiled ONLY by the standalone harness so
// domain models that are @Serializable can be unit-tested without the serialization plugin.
// Never shipped: this directory is outside every Android source set.
package kotlinx.serialization

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.PROPERTY)
annotation class Serializable

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.PROPERTY)
annotation class SerialName(val value: String)
