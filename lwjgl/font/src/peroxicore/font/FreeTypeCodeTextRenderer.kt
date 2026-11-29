package peroxicore.font

import arc.graphics.*
import arc.graphics.g2d.*
import peroxicore.ui.*

/**
 * A [CodeTextRenderer] backed by [PFreeTypeFont], i.e. LWJGL FreeType rasterisation plus HarfBuzz
 * shaping, so a [peroxicore.ui.PCodeArea] gets real kerning, ligatures and complex-script support
 * instead of arc's per-character bitmap font.
 *
 * The renderer works in *character columns*: every line is shaped with ligatures disabled (see
 * [PFreeTypeFont.shape]'s `ligatures` flag) so that caret positions can be computed by counting
 * characters. Set [ligatures] to true only for display-only views — with ligatures on, `"->"` is a
 * single glyph and caret math would drift.
 *
 * Layout is per-line and cached: [layout] shapes each line once, [draw] only uploads vertices.
 */
open class FreeTypeCodeTextRenderer @JvmOverloads constructor(
  var font: PFreeTypeFont,
  var scale: Float = 1f,
  /**
   * Shape with ligatures when drawing.
   *
   * Defaults to true: an editor should show `->` / `!=` / `ffi` the way the font intends. Caret
   * stops are always taken from a ligature-free shape, so enabling this does not break cursor
   * positioning — only the exact x of a stop inside a ligature may differ by a pixel or two.
   */
  var ligatures: Boolean = true,
) : CodeTextRenderer {

  override val lineHeight: Float
    get() = font.lineHeight * scale

  override val capHeight: Float
    get() = font.capHeight * scale

  override val spaceWidth: Float by lazy { advanceOf(' ') * scale }

  private class Line(
    val text: String,
    /** Glyphs actually drawn (ligatures on or off per [ligatures]). */
    val glyphs: List<PFreeTypeFont.ShapedGlyph>,
    /**
     * Character boundary x offsets; `size == text.length + 1`.
     *
     * Always computed from a *separate* ligature-free shape, so `"->"` still yields two caret
     * stops even when it is drawn as one ligature glyph.
     */
    val caretOffsets: FloatArray,
    /** Packed color per shaped glyph, so a line draws in one batch. */
    val glyphColors: FloatArray,
  )

  private class Layout : SimpleCodeLayout() {
    var lines: List<Line> = emptyList()
  }

  override fun layout(
    text: String,
    colors: List<CodeToken>,
    palette: CodePalette,
    overrides: FloatArray?,
  ): CodeLayout {
    val plain = SimpleCodeLayout.splitLines(text)
    val out = Layout().apply { lineTexts = plain }

    val default = palette.foreground?.toFloatBits() ?: Color.whiteFloatBits
    var tokenIndex = 0
    var globalAt = 0

    out.lines =
      plain.map { line ->
        val glyphs = font.shape(line, ligatures)
        // Caret stops always come from a ligature-free shape: with ligatures on, one glyph covers
        // several characters and a character-indexed table would collapse those stops.
        val caret =
          if (ligatures) font.caretPositions(line, font.shape(line, ligatures = false))
          else font.caretPositions(line, glyphs)
        val charIndices = font.glyphCharIndices(line, glyphs)

        // Color each shaped glyph from the token covering its first source character; explicit
        // per-character overrides (rainbow brackets) win over the token color.
        val glyphColors = FloatArray(glyphs.size) { default }
        for (g in glyphs.indices) {
          val charIndex = globalAt + charIndices[g]
          val override = overrides?.getOrNull(charIndex)
          if (override != null && !override.isNaN()) {
            glyphColors[g] = override
            continue
          }
          while (tokenIndex < colors.size && colors[tokenIndex].end <= charIndex) tokenIndex++
          val token = colors.getOrNull(tokenIndex)
          if (token != null && charIndex >= token.start && charIndex < token.end) {
            palette.colorOf(token.type)?.let { glyphColors[g] = it.toFloatBits() }
          }
        }

        globalAt += line.length + 1 // skip the newline separator
        Line(line, glyphs, caret, glyphColors)
      }
    return out
  }

  override fun draw(layout: CodeLayout, x: Float, y: Float, firstLine: Int, lastLine: Int) {
    val l = layout as Layout
    // `y` follows arc's convention: the top of the capital letters (cap top), not the em box top.
    // PFreeTypeFont draws from a baseline, so drop by capHeight — using `ascent` here shifted the
    // text below the intended line because FreeType's ascender is taller than the cap height.
    val baseline = y - font.capHeight * scale

    var offsetY = 0f
    for (line in firstLine until lastLine.coerceAtMost(l.lines.size)) {
      val data = l.lines[line]
      if (data.glyphs.isNotEmpty()) {
        font.draw(
          data.glyphs,
          x,
          baseline - offsetY,
          Color.whiteFloatBits,
          0,
          scale,
          scale,
          data.glyphColors,
        )
      }
      offsetY += lineHeight
    }
  }

  override fun caretX(layout: CodeLayout, line: Int, column: Int): Float {
    val data = (layout as Layout).lines.getOrNull(line) ?: return 0f
    return data.caretOffsets[column.coerceIn(0, data.caretOffsets.size - 1)] * scale
  }

  override fun columnAtX(layout: CodeLayout, line: Int, x: Float): Int {
    val data = (layout as Layout).lines.getOrNull(line) ?: return 0
    val offsets = data.caretOffsets
    val target = x / scale
    var best = 0
    var bestDistance = Float.MAX_VALUE
    for (i in offsets.indices) {
      val d = kotlin.math.abs(offsets[i] - target)
      if (d < bestDistance) {
        bestDistance = d
        best = i
      }
    }
    return best
  }

  override fun measureText(text: String): Float {
    if (text.isEmpty()) return 0f
    return font.width(font.shape(text, ligatures = true)) * scale
  }

  override fun drawText(text: String, x: Float, top: Float, color: Color) {
    if (text.isEmpty()) return
    val glyphs = font.shape(text, ligatures = true)
    if (glyphs.isEmpty()) return
    // Same convention as `draw`: `top` is the cap top, so the baseline is capHeight below it.
    font.draw(glyphs, x, top - font.capHeight * scale, color.toFloatBits(), 0, scale, scale)
  }

  /** Advance of one character, used for indent guides. */
  private fun advanceOf(ch: Char): Float {
    val glyphs = font.shape(ch.toString(), ligatures = true)
    return if (glyphs.isEmpty()) 0f else glyphs.first().advanceX
  }
}
