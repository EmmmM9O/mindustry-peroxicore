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

  /** Shaped geometry of one line's text, independent of its colors. */
  private class Shaped(
    val text: String,
    val glyphs: List<PFreeTypeFont.ShapedGlyph>,
    val charIndices: IntArray,
    val caret: FloatArray,
  )

  private val shapeCache = object : LinkedHashMap<String, Shaped>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Shaped>?): Boolean = size > 4096
  }

  private fun shaped(text: String): Shaped =
    shapeCache.getOrPut(text) {
      val glyphs = font.shape(text, ligatures)
      val charIndices = font.glyphCharIndices(text, glyphs)
      val caret =
        if (ligatures) font.caretPositions(text, font.shape(text, ligatures = false))
        else font.caretPositions(text, glyphs)
      Shaped(text, glyphs, charIndices, caret)
    }

  private class Line(
    val text: String,
    /** Packed color per character, from the token/override tables; handed to the glyph colors. */
    val colors: FloatArray,
  ) {
    /** Lazily resolved shaped geometry (cached by text in the renderer). */
    var shape: Shaped? = null

    /** Packed color per shaped glyph, derived when [shape] is resolved. */
    var glyphColors: FloatArray? = null
  }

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
        // Only color every character here — no HarfBuzz shaping. Shaping is by far the most
        // expensive part of a keystroke on a long buffer and is only needed for the handful of
        // visible lines (or the caret line) that request glyph geometry later.
        val lineColors = FloatArray(line.length) { default }
        for (i in line.indices) {
          val charIndex = globalAt + i
          val override = overrides?.getOrNull(charIndex)
          if (override != null && !override.isNaN()) {
            lineColors[i] = override
            continue
          }
          while (tokenIndex < colors.size && colors[tokenIndex].end <= charIndex) tokenIndex++
          val token = colors.getOrNull(tokenIndex)
          if (token != null && charIndex >= token.start && charIndex < token.end) {
            palette.colorOf(token.type)?.let { lineColors[i] = it.toFloatBits() }
          }
        }
        globalAt += line.length + 1 // skip the newline separator
        Line(line, lineColors)
      }
    return out
  }

  /** Resolves the shaped glyphs and their colors of [line] on first use. */
  private fun ensureGlyphs(line: Line) {
    if (line.shape != null) return
    val shape = shaped(line.text)
    line.shape = shape
    line.glyphColors =
      FloatArray(shape.glyphs.size) { g ->
        line.colors.getOrElse(shape.charIndices[g]) { Color.whiteFloatBits }
      }
  }

  /** Resolves the caret stops of [line] on first use. */
  private fun ensureCaret(line: Line) {
    if (line.shape == null) line.shape = shaped(line.text)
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
      ensureGlyphs(data)
      val glyphs = data.shape?.glyphs
      if (!glyphs.isNullOrEmpty()) {
        font.draw(
          glyphs,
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
    ensureCaret(data)
    val offsets = data.shape?.caret ?: return 0f
    return offsets[column.coerceIn(0, offsets.size - 1)] * scale
  }

  override fun columnAtX(layout: CodeLayout, line: Int, x: Float): Int {
    val data = (layout as Layout).lines.getOrNull(line) ?: return 0
    ensureCaret(data)
    val offsets = data.shape?.caret ?: return 0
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

  private val measureCache = object : LinkedHashMap<String, Float>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean = size > 4096
  }

  override fun measureText(text: String): Float {
    if (text.isEmpty()) return 0f
    measureCache[text]?.let { return it }
    val width = font.width(font.shape(text, ligatures = true)) * scale
    measureCache[text] = width
    return width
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
