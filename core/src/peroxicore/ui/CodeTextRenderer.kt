package peroxicore.ui

import arc.graphics.*

/**
 * Metrics and drawing back end for [PCodeArea].
 *
 * The editor itself is font-agnostic: everything that depends on how glyphs are produced lives
 * behind this interface. Two implementations ship with the library:
 *
 * - [ArcCodeTextRenderer], using arc's bitmap [arc.graphics.g2d.Font] and [arc.graphics.g2d.FontCache]
 *   (available in `core`);
 * - `peroxicore.font.FreeTypeCodeTextRenderer` in the `lwjgl` font module, using
 *   `PFreeTypeFont` (FreeType rasterisation + HarfBuzz shaping).
 *
 * The editor calls [layout] whenever text or size changes, then [draw] every frame for the visible
 * window, and [caretX]/[columnAtX] for cursor placement and clicks. Implementations must be cheap
 * per frame: no shaping inside [draw] beyond what the cached [CodeLine]s hold.
 *
 * Coordinates are the editor's local space: [draw] receives the top-left corner of the text area
 * (already inside the background padding) and draws downward.
 */
interface CodeTextRenderer {

  /** Line height in the same units as [caretX]; the editor uses it for scrolling and guides. */
  val lineHeight: Float

  /**
   * Distance from the top of the capital letters to the baseline.
   *
   * [draw]/[drawText] place text with their `y`/`top` argument at this point, matching arc's
   * `Font.draw` convention, so the field can centre text vertically without guessing.
   */
  val capHeight: Float

  /** Advance of one space, used for indent guides. */
  val spaceWidth: Float

  /**
   * Lays out [text], split into logical lines by `'\n'`.
   *
   * Called on text change (and on language/scale change), not per frame. The result must stay
   * valid for [draw]/[caretX] until the next call.
   *
   * @param overrides optional packed color per character, taking precedence over [colors]; used
   *   for rainbow brackets and any other per-character recoloring. `null` entries fall through.
   */
  fun layout(
    text: String,
    colors: List<CodeToken>,
    palette: CodePalette,
    overrides: FloatArray? = null,
  ): CodeLayout

  /**
   * Draws [layout] starting at ([x], [y]), which is the top-left of the first line.
   *
   * @param firstLine index of the first visible logical line
   * @param lastLine one past the last visible logical line
   */
  fun draw(layout: CodeLayout, x: Float, y: Float, firstLine: Int, lastLine: Int)

  /** X offset of character boundary [column] within line [line], relative to the line start. */
  fun caretX(layout: CodeLayout, line: Int, column: Int): Float

  /** Character column closest to [x] (relative to the line start) within line [line]. */
  fun columnAtX(layout: CodeLayout, line: Int, x: Float): Int

  /** Width of [text] rendered on one line, in the same units as [caretX]. */
  fun measureText(text: String): Float

  /**
   * Draws [text] on a single line in one flat [color], with ([x], [top]) at the top-left of the
   * line box.
   *
   * Used for the line-number gutter and the status bar, so they use the same face as the code.
   */
  fun drawText(text: String, x: Float, top: Float, color: Color)
}

/**
 * Layout produced by a [CodeTextRenderer] for one revision of the text.
 *
 * Implementations own the contents; the editor only reads [lineCount] and hands the instance back
 * to the renderer that created it.
 */
interface CodeLayout {
  /** Number of logical lines; always at least 1. */
  val lineCount: Int

  /** Whether the layout's own text is still current; a stale layout must not be drawn. */
  val valid: Boolean
}

/**
 * Convenience base for renderers whose layout is just the source lines plus cached geometry.
 *
 * Subclasses fill [lineTexts] in [createLayout] and may keep any extra per-line data in
 * [extra].
 */
abstract class SimpleCodeLayout : CodeLayout {
  lateinit var lineTexts: List<String>
  override var valid: Boolean = true

  override val lineCount: Int
    get() = lineTexts.size

  companion object {
    /**
     * Splits [text] on `'\n'`, keeping empty and trailing lines.
     *
     * `'\r'` is dropped so Windows line endings do not leave an invisible character that would
     * shift caret columns by one.
     */
    fun splitLines(text: String): List<String> =
      text.split('\n').map { if (it.endsWith('\r')) it.dropLast(1) else it }
  }
}

/**
 * [CodeTextRenderer] backed by arc's bitmap fonts.
 *
 * Per-character highlight colors are applied with [arc.graphics.g2d.FontCache.setColors] on a
 * line-local layout, so the source text is never rewritten for markup.
 */
open class ArcCodeTextRenderer(
  var font: arc.graphics.g2d.Font,
  var highlightBaseColor: Color = Color.white,
) : CodeTextRenderer {

  override val lineHeight: Float
    get() = font.lineHeight

  // arc's Font.draw takes the cap top as `y` and adds `data.ascent` internally, so the visible
  // cap height is what separates the two.
  override val capHeight: Float
    get() = font.data.capHeight

  override val spaceWidth: Float
    get() = font.data.getGlyph(' ')?.xadvance?.toFloat() ?: font.spaceXadvance

  private val lineLayout = arc.graphics.g2d.GlyphLayout()
  private var cache: arc.graphics.g2d.FontCache? = null
  private val scratchColor = Color()

  private class Line(
    val text: String,
    val positions: FloatArray,
    val colors: FloatArray,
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

    val default = palette.foreground ?: highlightBaseColor
    var tokenIndex = 0
    var globalAt = 0

    out.lines =
      plain.map { line ->
        val positions = FloatArray(line.length + 1)
        val lineColors = FloatArray(line.length) { default.toFloatBits() }

        var pen = 0f
        for (i in line.indices) {
          positions[i] = pen
          val ch = line[i]

          // Advance the token cursor to the token covering this character, if any.
          while (tokenIndex < colors.size && colors[tokenIndex].end <= globalAt) tokenIndex++
          val token = colors.getOrNull(tokenIndex)
          if (token != null && globalAt >= token.start && globalAt < token.end) {
            palette.colorOf(token.type)?.let { lineColors[i] = it.toFloatBits() }
          }
          // Per-character overrides (rainbow brackets) win over the token color.
          overrides?.getOrNull(globalAt)?.let { lineColors[i] = it }

          pen += font.data.getGlyph(ch)?.xadvance?.toFloat() ?: font.spaceXadvance
          globalAt++
        }
        positions[line.length] = pen
        Line(line, positions, lineColors)
      }
    return out
  }

  override fun draw(layout: CodeLayout, x: Float, y: Float, firstLine: Int, lastLine: Int) {
    val l = layout as Layout
    var offsetY = 0f

    if (l.lines.none { line -> line.colors.any { it != line.colors.firstOrNull() } }) {
      // Uniform colors: arc's plain draw is the cheapest path.
      for (line in firstLine until lastLine.coerceAtMost(l.lines.size)) {
        val text = l.lines[line].text
        if (text.isNotEmpty()) font.setColor(scratchColor.set(highlightBaseColor))
        if (text.isNotEmpty()) font.draw(text, x, y + offsetY)
        offsetY -= lineHeight
      }
      return
    }

    val c = cache ?: arc.graphics.g2d.FontCache(font).also { cache = it }
    val had = font.data.markupEnabled
    font.data.markupEnabled = false
    try {
      for (line in firstLine until lastLine.coerceAtMost(l.lines.size)) {
        val data = l.lines[line]
        if (data.text.isNotEmpty()) {
          lineLayout.setText(font, data.text)
          c.setText(lineLayout, x, y + offsetY)
          var at = 0
          while (at < data.colors.size) {
            val packed = data.colors[at]
            var runEnd = at + 1
            while (runEnd < data.colors.size && data.colors[runEnd] == packed) runEnd++
            c.setColors(packed, at, runEnd)
            at = runEnd
          }
          c.draw()
          c.clear()
        }
        offsetY -= lineHeight
      }
    } finally {
      font.data.markupEnabled = had
    }
  }

  override fun caretX(layout: CodeLayout, line: Int, column: Int): Float {
    val l = layout as Layout
    val data = l.lines.getOrNull(line) ?: return 0f
    return data.positions[column.coerceIn(0, data.positions.size - 1)]
  }

  override fun columnAtX(layout: CodeLayout, line: Int, x: Float): Int {
    val l = layout as Layout
    val data = l.lines.getOrNull(line) ?: return 0
    val positions = data.positions
    var best = 0
    var bestDistance = Float.MAX_VALUE
    for (i in positions.indices) {
      val d = kotlin.math.abs(positions[i] - x)
      if (d < bestDistance) {
        bestDistance = d
        best = i
      }
    }
    return best
  }

  /** Guides need the indent of a rendered line. */
  fun lineText(layout: CodeLayout, line: Int): String =
    (layout as Layout).lines.getOrNull(line)?.text ?: ""

  override fun measureText(text: String): Float {
    var pen = 0f
    for (ch in text) pen += font.data.getGlyph(ch)?.xadvance?.toFloat() ?: font.spaceXadvance
    return pen
  }

  override fun drawText(text: String, x: Float, top: Float, color: Color) {
    if (text.isEmpty()) return
    val had = font.data.markupEnabled
    font.data.markupEnabled = false
    font.setColor(color)
    try {
      // arc's Font.draw already treats `y` as the top of the text (it adds `data.ascent` itself),
      // so `top` can be passed through unchanged. Subtracting capHeight here shifted everything up.
      font.draw(text, x, top)
    } finally {
      font.data.markupEnabled = had
      font.setColor(Color.white)
    }
  }
}
