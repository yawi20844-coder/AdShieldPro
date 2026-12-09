// Source-compatible stand-ins for the two DI annotations, compiled ONLY by the standalone harness
// so Android-free classes that happen to be @Inject-able can be unit-tested without Hilt on the
// classpath. Never shipped: this directory is outside every Android source set.
package javax.inject

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CONSTRUCTOR, AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class Inject

@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class Singleton
