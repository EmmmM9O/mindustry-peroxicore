package peroxicore.annotations

/**
 * Structured documentation for an [ApiTemplate] function.
 *
 * KSP turns these fields into the KDoc of generated Kotlin action overloads, the `doc` text of the
 * generated Ciallo binding and the Markdown reference of a template configured with [TemplateDoc].
 * Every field is optional: empty fields fall back to the function's KDoc or the legacy `doc`
 * argument of [ActionEnd] / [ToAction].
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class ApiDoc(
  /** Short description of what the function does. */
  val summary: String = "",
  /** Parameter documentation; each entry is formatted as `"name: description"`. */
  val params: Array<String> = [],
  /** Description of the returned value. */
  val returns: String = "",
  /** Kotlin usage example, rendered as a `kotlin` code block. */
  val exampleKt: String = "",
  /** Ciallo usage example, rendered in Ciallo documentation and the Ciallo completion tip. */
  val exampleCiallo: String = "",
)

/**
 * Enables Markdown reference generation for an [ApiTemplate].
 *
 * When present, KSP writes `<GeneratedApiName>.kt.md` and `<GeneratedApiName>.ciallo.md` into
 * [dir] under the KSP generated resources root (`build/generated/ksp/<sourceSet>/resources`), so
 * they are packaged with the module's resources. Only functions declared directly by the template
 * are documented.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class TemplateDoc(
  /** Output directory for the generated Markdown files, relative to the generated resources root. */
  val dir: String,
  /** Document title; defaults to the generated API name. */
  val title: String = "",
)
