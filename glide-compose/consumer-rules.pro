# Consumer ProGuard / R8 keep rules for :glide-compose (Kotlin Multiplatform Android target).
# Published automatically via AGP 9 android.optimization.consumerKeepRules (bundled as proguard.txt).
#
# R8 full-mode audit (:glide-compose, :glide-core, :glide-ktor, :glide-compose-resources):
# - Zero reflection, Class.forName, ServiceLoader, Parcelable, JNI, or @OnLifecycleEvent hooks.
# - Lifecycle observation uses androidx.lifecycle.LifecycleEventObserver SAM callbacks directly.
# - Compose layout sizing (SizeObservingModifierElement) inherits androidx.compose.ui's
#   ModifierNodeElement rule (-keep,allowobfuscation,allowshrinking).
# - RememberObserver painters (GlidePainter, CrossFadePainter, AnimatedImagePainter,
#   AnimatedFramesPainter, AndroidDrawablePainter) are dispatched via direct interface calls.
# - Intentionally defines zero broad -keep or -dontwarn directives so R8 full mode can shrink,
#   obfuscate, and tree-shake unused :glide-compose and :glide-core symbols cleanly.
