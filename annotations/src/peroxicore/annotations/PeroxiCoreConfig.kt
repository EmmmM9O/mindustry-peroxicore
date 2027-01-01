package peroxicore.annotations

@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class PeroxiCoreConfig(
  val packageName: String = "peroxicore.gen",
  val config: RemoteConfig = RemoteConfig(),
)

@Target(AnnotationTarget.ANNOTATION_CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class RemoteConfig(
  val callName: String = "PCall",
  val packetName: String = "{}CallPacket",
)

/**
 * Enables the generated `Tex` class (like `mindustry.gen.Tex`, without styles).
 *
 * Put this annotation on the same class as [PeroxiCoreConfig]; the Tex class is generated only
 * when this annotation is present.
 *
 * @property className name of the generated class
 * @property packageName package of the generated class; empty means [PeroxiCoreConfig.packageName]
 * @property dir sprite directory, relative to the module root unless absolute
 * @property prefix atlas region name prefix; `{}` is replaced with the module's `@ModConfig` name,
 *   empty means no prefix
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class TexConfig(
  val className: String = "Tex",
  val packageName: String = "",
  val dir: String = "assets/sprites/ui",
  val prefix: String = "{}-",
)
