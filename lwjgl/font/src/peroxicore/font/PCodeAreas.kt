package peroxicore.font

import arc.graphics.*
import peroxicore.ui.*

/**
 * Entry points for driving a [PCodeArea] with the LWJGL FreeType + HarfBuzz pipeline instead of
 * arc's bitmap fonts.
 *
 * A code area always keeps arc's [arc.scene.ui.TextField.TextFieldStyle] for layout (background,
 * padding, cursor and selection drawables); this helper only swaps the glyph back end through
 * [PCodeArea.renderer], so input, scrolling, selection and the style keep working unchanged.
 *
 * ```kotlin
 * val font = PFreeTypeFont.load("fonts/JetBrainsMono.ttf", Scl.scl(16f).toInt())
 * val area = PCodeArea.ligature(text = sample, font = font, language = CodeLanguage.KOTLIN)
 * ```
 */
object PCodeAreas {

  /**
   * Builds a [PCodeArea] that draws with [font].
   *
   * @param ligatures shape with ligatures; keep false for editable areas, where the caret is
   *   positioned by counting characters
   */
  @JvmStatic
  @JvmOverloads
  fun of(
    text: String = "",
    font: PFreeTypeFont,
    language: CodeLanguage = CodeLanguage.PLAIN,
    scale: Float = 1f,
    ligatures: Boolean = false,
  ): PCodeArea =
    PCodeArea(text, PCodeArea.defaultStyle(), language).apply {
      renderer = FreeTypeCodeTextRenderer(font, scale, ligatures)
    }
}
