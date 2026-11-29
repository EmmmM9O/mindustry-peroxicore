package peroxicore.ui

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.input.*
import arc.scene.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.gen.*
import mindustry.ui.*
import peroxicore.*

/**
 * An editable code area built on arc's [TextArea], with pluggable highlighting, completion,
 * multi-line indentation and bracket auto-pairing.
 *
 * Everything language-specific lives in a [CodeLanguage], and everything font-specific behind a
 * [CodeTextRenderer], so this class knows neither Ciallo nor FreeType:
 *
 * - highlighting is [CodeLanguage.highlighter] + [CodeLanguage.palette]. Ranges are recomputed
 *   only when the text changes, never per frame, and never by rewriting the source;
 * - drawing is [renderer]: [ArcCodeTextRenderer] for arc bitmap fonts (core), or
 *   `peroxicore.font.FreeTypeCodeTextRenderer` for the LWJGL FreeType + HarfBuzz pipeline, which
 *   brings real shaping and ligatures;
 * - completion is [CodeLanguage.completer], triggered by `Ctrl+Space` (Tab inserts an indent level);
 * - indentation is [CodeLanguage.indentation], applied on Enter;
 * - [CodeLanguage.pairs] gives auto-closing and skip-over behaviour.
 *
 * With arc's renderer the selecting/clipping behaviour of [TextArea] is reused as-is; with a
 * shaping renderer the same fields (cursor, selection, scroll) drive a renderer-agnostic draw.
 *
 * @param text initial source
 * @param style text field style; its font is used only by [renderer] when that is arc-based
 * @param language behaviour pack, see [CodeLanguage.KOTLIN] / [CodeLanguage.CIALLO] / [CodeLanguage.PLAIN]
 * @param renderer metrics/drawing back end; defaults to one over `style.font`
 */
open class PCodeArea @JvmOverloads constructor(
  text: String = "",
  style: TextField.TextFieldStyle = defaultStyle(),
  language: CodeLanguage = CodeLanguage.PLAIN,
  textRenderer: CodeTextRenderer? = null,
) : TextArea(text, style) {

  // -----------------------------------------------------------------------------------
  // Configuration
  // -----------------------------------------------------------------------------------

  /** Swaps the language pack and re-highlights from scratch. */
  var language: CodeLanguage = language
    set(value) {
      field = value
      invalidateHighlight()
      invalidateHierarchy()
    }

  /**
   * Metrics and drawing back end. Swapping it re-lays-out the text, so an editor can switch
   * between arc fonts and the LWJGL shaping pipeline at runtime.
   *
   * The backing field may be null while `TextArea`'s constructor runs: `TextField` calls
   * `getPrefWidth()` at the end of its own constructor, which happens before this class's
   * properties are initialised. The getter therefore creates the default renderer on demand
   * instead of relying on a non-null field.
   */
  private var rendererImpl: CodeTextRenderer? = textRenderer

  var renderer: CodeTextRenderer
    get() = rendererImpl ?: defaultRenderer().also { rendererImpl = it }
    set(value) {
      rendererImpl = value
      invalidateMetrics()
      invalidateLayout()
      invalidateHierarchy()
    }

  /**
   * Renderer used when none was supplied.
   *
   * [peroxicore.PConfig] wins: the `:lwjgl:font` module installs a FreeType/HarfBuzz factory there,
   * so editors get shaped text without this class knowing about LWJGL. Falls back to arc's bitmap
   * font, which is what core can build on its own.
   */
  private fun defaultRenderer(): CodeTextRenderer =
    PConfig.ui.codeTextRenderer.get()?.invoke(style) ?: ArcCodeTextRenderer(style.font)

  /** Re-highlights on text change when true. */
  var highlight: Boolean = true

  /** Draws a faint vertical guide per indent level. */
  var indentGuides: Boolean = true

  /** Draws line numbers in a gutter to the left of the text. */
  var lineNumbers: Boolean = true
    set(value) {
      field = value
      invalidateMetrics()
      invalidateHierarchy()
    }

  /** Colors nesting levels of `()[]{}` cyclically so matching pairs share a color. */
  var rainbowBrackets: Boolean = true
    set(value) {
      field = value
      invalidateLayout()
    }

  /** Draws a one-line status bar under the text (position, language). */
  var statusBar: Boolean = true
    set(value) {
      field = value
      invalidateHierarchy()
      sizeChanged()
    }

  /** Draws a draggable vertical scrollbar on the right edge (needed on touch screens). */
  var scrollBar: Boolean = true

  /** Width of the scrollbar track, in screen units. */
  var scrollBarWidth: Float = Scl.scl(10f)

  /** Automatically inserts the matching closer when an opener is typed, and skips over closers. */
  var autoPair: Boolean = true

  /** Automatically removes one indent level when a closer is typed on an otherwise blank line. */
  var autoDedent: Boolean = true

  /** Automatically re-indents the new line on Enter ([CodeLanguage.indentation]). */
  var autoIndent: Boolean = true

  /** Colors used by [rainbowBrackets], cycled per nesting depth. */
  var rainbowColors: Array<Color> =
    arrayOf(
      Color.valueOf("ffd37fff"), // yellow
      Color.valueOf("af9fffff"), // indigo
      Color.valueOf("7af8caff"), // teal
      Color.valueOf("ff966cff"), // orange
      Color.valueOf("fc8ac9ff"), // pink
      Color.valueOf("7cafffff"), // blue
    )

  /** Base text color used by the arc renderer's plain path. */
  var baseColor: Color get() = language.palette.foreground ?: Color.white
    set(value) {
      language = language.withPalette(language.palette.copy(foreground = value))
      invalidateHighlight()
    }

  // -----------------------------------------------------------------------------------
  // State
  // -----------------------------------------------------------------------------------

  /** Highlight ranges for the current text. */
  protected var tokens: List<CodeToken> = emptyList()

  private var highlightDirty = true
  private var lastHighlightedText: String? = null

  /** Renderer layout for [lastLaidOutText]; `null` until the first draw. */
  protected var codeLayout: CodeLayout? = null
  private var layoutDirty = true
  private var lastLaidOutText: String? = null

  private var completionPopup: CompletionPopup? = null

  init {
    // On Android arc's TextField opens a small "text input" popup (its `addInputDialog`) instead of
    // letting you edit in place. A code editor needs the full-area behaviour — caret, selection and
    // scrolling right where the text is — so that popup is removed; the on-screen keyboard is still
    // shown, driven by `TextAreaListener`'s focus handling.
    removeInputDialog()

    // Capture phase: Tab / Enter / bracket pairing must be handled before TextArea inserts text.
    addCaptureListener(object : InputListener() {
      override fun keyDown(event: InputEvent, keycode: KeyCode): Boolean {
        if (!hasKeyboardFocus()) return false
        if (Core.input.ctrl() && keycode == KeyCode.space) return showCompletion()
        if (keycode == KeyCode.escape && completionPopup != null) {
          hideCompletion()
          return true
        }
        return false
      }

      override fun keyTyped(event: InputEvent, character: Char): Boolean {
        if (!hasKeyboardFocus()) return false
        if (character == '\b' || character == '\u007f') hideCompletion()

        return when {
          character == TAB -> {
            insertIndent()
            true
          }
          character == '\n' || character == '\r' -> {
            // Let TextArea insert the line break first, then indent the fresh line.
            Core.app.post { indentNewLine() }
            false
          }
          else -> {
            // A closer typed on an indented blank line drops one level first; the character itself
            // is then inserted normally (returning false lets TextArea do it).
            dedentForCloser(character)
            handlePairing(character)
          }
        }
      }

      // Capture phase again: the scrollbar sits over the text, so it must win before TextArea
      // turns the touch into a caret move.
      override fun touchDown(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode): Boolean {
        if (pointer != 0 || button != KeyCode.mouseLeft) return false
        return scrollBarTouchDown(x, y)
      }

      override fun touchDragged(event: InputEvent, x: Float, y: Float, pointer: Int) {
        if (!scrollBarDragging) return
        scrollToTouchY(y)
        event.stop()
      }

      override fun touchUp(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode) {
        scrollBarDragging = false
      }
    })

    setProgrammaticChangeEvents(true)
    changed {
      invalidateHighlight()
      invalidateLayout()
    }
  }

  /**
   * While `true`, [getWidth] reports an unbounded width, so [TextArea.calculateOffsets] never
   * wraps a long line.
   *
   * A code editor must keep one entry in `linesBreak` per logical line: the renderers, the gutter
   * and the caret math all assume that 1:1 mapping. Toggled only around the offsets pass, so
   * drawing and hit testing still see the real width.
   */
  private var measuringUnwrapped = false

  override fun getWidth(): Float =
    if (measuringUnwrapped) Float.MAX_VALUE else super.getWidth()

  override fun calculateOffsets() {
    if (wrapLines) {
      super.calculateOffsets()
      return
    }
    measuringUnwrapped = true
    try {
      super.calculateOffsets()
    } finally {
      measuringUnwrapped = false
    }
  }

  /** Allow visual wrapping of long lines. Off by default; see [calculateOffsets]. */
  var wrapLines: Boolean = false
    set(value) {
      field = value
      invalidateHierarchy()
      invalidateMetrics()
      invalidateLayout()
    }

  // -----------------------------------------------------------------------------------
  // Measured metrics (cached)
  // -----------------------------------------------------------------------------------

  /** Cached widest-line width; recomputed only when the text or renderer changes. */
  private var widestLine = -1f
  private var widestLineText: String? = null

  /** Cached gutter width; depends on the line count and the renderer. */
  private var gutterWidthCache = -1f
  private var gutterWidthLines = -1

  /** Marks the cached measurements stale; called on text/renderer/language change. */
  protected fun invalidateMetrics() {
    widestLine = -1f
    widestLineText = null
    gutterWidthCache = -1f
    gutterWidthLines = -1
  }

  private fun widestLineWidth(): Float {
    if (widestLineText === text && widestLine >= 0f) return widestLine
    widestLine =
      text.split('\n').maxOfOrNull { line ->
        // Leading tabs are places the renderer treats as one column; measure them as spaces so a
        // line made of tabs does not report a zero width.
        renderer.measureText(line)
      } ?: 0f
    widestLineText = text
    return widestLine
  }

  // -----------------------------------------------------------------------------------
  // Public editing API
  // -----------------------------------------------------------------------------------

  /** Inserts [value] at the caret, replacing any selection. */
  fun insertAtCursor(value: CharSequence) {
    // Capture the selection before clearing it — `hasSelection` is false afterwards.
    val hadSelection = hasSelection
    val start = if (hadSelection) minOf(cursor, selectionStart) else cursor
    val end = if (hadSelection) maxOf(cursor, selectionStart) else cursor
    if (hadSelection) clearSelection()

    val newText = text.substring(0, start) + value + text.substring(end)
    val newCursor = start + value.length
    setText(newText)
    setCursorPosition(newCursor)
  }

  /** Inserts one indent level ([CodeLanguage.indentUnit]) at the caret. */
  fun insertIndent() = insertAtCursor(language.indentUnit)

  /**
   * Replaces the whole document, e.g. after an import or a format pass.
   *
   * [setText] already resets the caret; this also drops the highlight/layout caches eagerly so a
   * redraw right after the call sees the new text, and clamps the scroll position.
   */
  fun replaceText(value: String, caret: Int = 0) {
    setText(value)
    setCursorPosition(caret.coerceIn(0, text.length))
    invalidateHighlight()
    invalidateLayout()
    firstLineShowing = firstLineShowing.coerceIn(0, (visibleLineCount - linesShowing).coerceAtLeast(0))
  }

  /**
   * Feeds one printable [character] through the same path as a physical key press.
   *
   * Used by on-screen keyboards (mobile users have no hardware keys for brackets or Tab), so the
   * auto-pair / auto-dedent / indent handling applies exactly as if it had been typed.
   */
  fun typeCharacter(character: Char) {
    when (character) {
      '\t' -> insertIndent()
      '\n', '\r' -> {
        insertAtCursor("\n")
        indentNewLine()
      }
      else -> {
        dedentForCloser(character)
        if (!handlePairing(character)) insertAtCursor(character.toString())
      }
    }
    revealCaret()
  }

  /**
   * Moves the caret or edits by a [KeyCode], mirroring the hardware keyboard bindings.
   *
   * Only the keys an on-screen keyboard offers are handled; anything else is ignored, so callers
   * can map a button grid straight onto this.
   */
  fun pressKey(keycode: KeyCode) {
    when (keycode) {
      KeyCode.left -> moveCursorHorizontal(false)
      KeyCode.right -> moveCursorHorizontal(true)
      KeyCode.up -> moveCursorLine(cursorLine - 1)
      KeyCode.down -> moveCursorLine(cursorLine + 1)
      KeyCode.home -> setCursorPosition(lineStart(cursorLine))
      KeyCode.end -> setCursorPosition(lineEnd(cursorLine))
      KeyCode.backspace -> deleteBackward()
      KeyCode.forwardDel -> deleteForward()
      else -> return
    }
    revealCaret()
  }

  private fun moveCursorHorizontal(forward: Boolean) {
    clearSelection()
    setCursorPosition((cursor + if (forward) 1 else -1).coerceIn(0, text.length))
  }

  private fun deleteBackward() {
    val cursor = getCursorPosition()
    if (hasSelection) {
      deleteSelection()
      return
    }
    if (cursor == 0) return
    setText(text.substring(0, cursor - 1) + text.substring(cursor))
    setCursorPosition(cursor - 1)
  }

  private fun deleteForward() {
    val cursor = getCursorPosition()
    if (hasSelection) {
      deleteSelection()
      return
    }
    if (cursor >= text.length) return
    setText(text.substring(0, cursor) + text.substring(cursor + 1))
    setCursorPosition(cursor)
  }

  private fun deleteSelection() {
    val start = minOf(cursor, selectionStart)
    val end = maxOf(cursor, selectionStart)
    clearSelection()
    setText(text.substring(0, start) + text.substring(end))
    setCursorPosition(start)
  }

  /**
   * Scrolls so the caret line stays visible.
   *
   * `TextArea.showCursor` does this, but it is package-private, so an on-screen keyboard driving
   * the editor has to do it here.
   */
  private fun revealCaret() {
    val visible = linesShowing
    if (visible <= 0) return
    if (cursorLine < firstLineShowing) {
      firstLineShowing = cursorLine
    } else if (cursorLine >= firstLineShowing + visible) {
      firstLineShowing = cursorLine - visible + 1
    }
    val maxFirst = (visibleLineCount - visible).coerceAtLeast(0)
    firstLineShowing = firstLineShowing.coerceIn(0, maxFirst)
  }

  // -----------------------------------------------------------------------------------
  // Highlight / layout caches
  // -----------------------------------------------------------------------------------

  /** Marks the highlight cache stale; recomputed on the next draw. */
  open fun invalidateHighlight() {
    highlightDirty = true
    hideCompletion()
  }

  /** Marks the renderer layout stale; recomputed on the next draw. */
  open fun invalidateLayout() {
    invalidateMetrics()
    layoutDirty = true
  }

  protected fun refreshHighlight() {
    if (!highlightDirty && lastHighlightedText == text) return
    highlightDirty = false
    lastHighlightedText = text
    tokens = if (highlight) language.highlighter?.highlight(text) ?: emptyList() else emptyList()
    invalidateLayout()
  }

  protected fun refreshLayout() {
    if (!layoutDirty && lastLaidOutText == text) return
    layoutDirty = false
    lastLaidOutText = text
    codeLayout = renderer.layout(text, tokens, language.palette, rainbowOverrides())
  }

  // -----------------------------------------------------------------------------------
  // Rainbow brackets
  // -----------------------------------------------------------------------------------

  /**
   * Packed per-character colors for bracket characters, or `null` when rainbow brackets are off.
   *
   * Brackets inside strings and comments are skipped: in Ciallo a literal `"{"` is text, and
   * counting it would both mis-color it and corrupt the depth of every bracket after it. The token
   * list from the highlighter is what tells the two apart.
   */
  protected fun rainbowOverrides(): FloatArray? {
    if (!rainbowBrackets) return null
    return rainbowOverridesOf(text, language.pairs, rainbowColors, tokens)
  }

  // -----------------------------------------------------------------------------------
  // Indentation / pairing
  // -----------------------------------------------------------------------------------

  /** Applies [CodeLanguage.indentation] to the line the caret just moved onto. */
  protected fun indentNewLine() {
    if (!autoIndent) return
    val cursor = getCursorPosition()
    val insert = language.indentation.indentFor(text, cursor, language.indentUnit, language.pairs)
    if (insert.isEmpty()) return

    setText(text.substring(0, cursor) + insert + text.substring(cursor))
    val firstLineEnd = insert.indexOf('\n').let { if (it < 0) insert.length else it }
    setCursorPosition(cursor + firstLineEnd)
  }

  /** @return true when the key was consumed. */
  protected fun handlePairing(character: Char): Boolean {
    val pairs = language.pairs
    if (pairs.isEmpty()) return false

    val closer = pairs[character]
    if (closer != null) {
      if (!autoPair) return false
      // Do not auto-close while typing inside a word or identifier.
      val before = text.getOrNull(getCursorPosition() - 1)
      if (before != null && (before.isLetterOrDigit() || before == '_')) return false
      insertAtCursor("$character$closer")
      setCursorPosition(getCursorPosition() - 1)
      return true
    }

    // Typing a closer that is already present merely steps over it.
    val cursor = getCursorPosition()
    if (autoPair && cursor < text.length && text[cursor] == character && pairs.containsValue(character)) {
      setCursorPosition(cursor + 1)
      return true
    }
    return false
  }

  /**
   * Re-indents the current line when a closing bracket is typed at its start.
   *
   * `if (x) {` + Enter leaves an indented empty line; typing `}` there should drop one level so
   * the closer lines up with its opener, without the user deleting spaces by hand.
   *
   * @return true when the line was dedented (the caller inserted nothing extra)
   */
  protected fun dedentForCloser(character: Char): Boolean {
    if (!autoDedent) return false
    // Symmetric quotes are not real brackets for indentation, so typing them never dedents.
    val closers = language.pairs.filter { (open, close) -> open != close }.values
    if (character !in closers) return false

    val cursor = getCursorPosition()
    val start = lineStart(cursorLine)
    // Only whitespace between the line start and the caret, otherwise the closer is mid-line.
    for (i in start until cursor) {
      if (text[i] != ' ' && text[i] != '\t') return false
    }

    val unit = language.indentUnit
    if (unit.isEmpty()) return false
    val leading = cursor - start
    if (leading < unit.length) return false
    // The spaces immediately before the caret must be one full indent level.
    for (i in cursor - unit.length until cursor) {
      if (text[i] != ' ' && text[i] != '\t') return false
    }

    val newText = text.substring(0, cursor - unit.length) + text.substring(cursor)
    setText(newText)
    setCursorPosition(cursor - unit.length)
    return true
  }

  // -----------------------------------------------------------------------------------
  // Completion
  // -----------------------------------------------------------------------------------

  private fun showCompletion(): Boolean {
    val completer = language.completer ?: return false
    val candidates = completer.complete(text, getCursorPosition())
    if (candidates.isEmpty()) return false

    hideCompletion()
    completionPopup = CompletionPopup(candidates) { applyCompletion(it) }.also { it.show(this) }
    return true
  }

  private fun hideCompletion() {
    completionPopup?.hide()
    completionPopup = null
  }

  private fun applyCompletion(completion: CodeCompletion) {
    hideCompletion()
    val start = completion.replaceStart.coerceIn(0, text.length)
    val end = completion.replaceEnd.coerceIn(start, text.length)
    val newText = text.substring(0, start) + completion.text + text.substring(end)
    setText(newText)
    setCursorPosition(start + completion.text.length)
  }

  // -----------------------------------------------------------------------------------
  // Layout
  // -----------------------------------------------------------------------------------

  /** Width reserved on the left for line numbers, or 0 when [lineNumbers] is off. */
  protected val gutterWidth: Float
    get() {
      if (!lineNumbers) return 0f
      val lines = visibleLineCount
      if (lines == gutterWidthLines && gutterWidthCache >= 0f) return gutterWidthCache
      // Reserve room for the widest number plus padding on both sides.
      val digits = lines.toString().length
      gutterWidthCache = renderer.measureText("0".repeat(digits)) + GUTTER_PADDING * 2
      gutterWidthLines = lines
      return gutterWidthCache
    }

  /** Left edge of the text area (inside background padding and the gutter). */
  protected val textLeft: Float
    get() = x + (currentBackground()?.leftWidth ?: 0f) + gutterWidth

  override fun getPrefHeight(): Float {
    val lineHeight = renderer.lineHeight
    val padded = visibleLineCount * lineHeight
    val bg = style.background
    val bars = if (statusBar) statusBarHeight else 0f
    return if (bg == null) padded + lineHeight + bars else padded + bg.topHeight + bg.bottomHeight + bars
  }

  override fun getPrefWidth(): Float {
    // Follow the widest line, so long code is wide instead of wrapping.
    val bg = style.background
    val pad = (bg?.leftWidth ?: 0f) + (bg?.rightWidth ?: 0f)
    return (widestLineWidth() + gutterWidth + pad).coerceAtLeast(120f)
  }

  /**
   * Visible line count, reduced by the status bar.
   *
   * [TextArea.sizeChanged] computes `linesShowing` from the full height; recomputing here keeps
   * scrolling and the caret-into-view logic from counting the strip. The text block still starts
   * at the top (see [getTextY]), so only the *bottom* of the usable area shrinks.
   */
  override fun sizeChanged() {
    super.sizeChanged()
    if (!statusBar) return
    val background = style.background
    val available =
      height - statusBarHeight -
        (background?.bottomHeight ?: 0f) - (background?.topHeight ?: 0f)
    linesShowing = (available / renderer.lineHeight).toInt().coerceAtLeast(0)
  }

  private fun hasKeyboardFocus(): Boolean = scene?.keyboardFocus === this

  private fun currentBackground(): Drawable? =
    when {
      disabled && style.disabledBackground != null -> style.disabledBackground
      hasKeyboardFocus() && style.focusedBackground != null -> style.focusedBackground
      else -> style.background
    }

  // -----------------------------------------------------------------------------------
  // Drawing
  // -----------------------------------------------------------------------------------

  /**
   * Height of the status strip: one line of the renderer's font plus a little padding, so the
   * text always fits no matter which font backend is in use.
   */
  protected val statusBarHeight: Float
    get() = (renderer.lineHeight + Scl.scl(8f)).coerceAtLeast(Scl.scl(20f))

  /**
   * Draws the code area.
   *
   * `super.draw()` paints the background and then the text, so the gutter and status bar are
   * painted after it: they occupy regions the text does not, so drawing them later keeps them
   * above the background instead of being covered by it. Indent guides are drawn from
   * [drawText] instead, which is the only hook that runs after the background and before the text.
   */
  override fun draw() {
    refreshHighlight()
    refreshLayout()
    super.draw()
    drawLineNumbers()
    drawStatusBar()
    drawScrollBar()
  }

  // -----------------------------------------------------------------------------------
  // Scrollbar
  // -----------------------------------------------------------------------------------

  /** Vertical extent of the scrollbar track: the code area, excluding the status strip. */
  private fun scrollTrackBottom(): Float =
    y + (currentBackground()?.bottomHeight ?: 0f) + (if (statusBar) statusBarHeight else 0f)

  private fun scrollTrackHeight(): Float =
    (height - scrollTrackBottom() + y - (currentBackground()?.topHeight ?: 0f)).coerceAtLeast(0f)

  /**
   * Draws the scrollbar and its knob.
   *
   * The editor scrolls by whole lines ([firstLineShowing]), so the knob position maps that offset
   * onto the track. Dragging is handled in [handleScrollBarDrag], which the input listener calls
   * from `touchDragged`.
   */
  protected fun drawScrollBar() {
    if (!scrollBar) return
    val total = visibleLineCount
    val visible = linesShowing
    if (total <= visible || visible <= 0) return

    val trackBottom = scrollTrackBottom()
    val trackHeight = scrollTrackHeight()
    if (trackHeight <= 0f) return

    val trackLeft = x + width - (currentBackground()?.rightWidth ?: 0f) - scrollBarWidth
    val knobHeight = (trackHeight * visible / total).coerceAtLeast(Scl.scl(24f))
    val maxScroll = (total - visible).coerceAtLeast(1)
    val knobY = trackBottom + (trackHeight - knobHeight) * (firstLineShowing.toFloat() / maxScroll)

    Draw.color(language.palette.comment ?: Color.gray)
    Draw.alpha(Draw.getColor().a * 0.15f * parentAlpha)
    Fill.rect(trackLeft + scrollBarWidth / 2f, trackBottom + trackHeight / 2f, scrollBarWidth, trackHeight)

    Draw.alpha((if (scrollBarDragging) 0.85f else 0.5f) * parentAlpha)
    Fill.rect(trackLeft + scrollBarWidth / 2f, knobY + knobHeight / 2f, scrollBarWidth - Scl.scl(2f), knobHeight)
    Draw.color()
  }

  private var scrollBarDragging = false

  /** @return true when the touch hit the scrollbar and should be consumed. */
  private fun scrollBarTouchDown(touchX: Float, touchY: Float): Boolean {
    if (!scrollBar) return false
    val total = visibleLineCount
    if (total <= linesShowing) return false

    val trackLeft = width - (currentBackground()?.rightWidth ?: 0f) - scrollBarWidth
    if (touchX < trackLeft) return false

    scrollBarDragging = true
    scrollToTouchY(touchY)
    return true
  }

  /** Maps a touch y (local coordinates) onto the first visible line. */
  private fun scrollToTouchY(touchY: Float) {
    val trackBottom = scrollTrackBottom() - y
    val trackHeight = scrollTrackHeight()
    if (trackHeight <= 0f) return
    val ratio = ((touchY - trackBottom) / trackHeight).coerceIn(0f, 1f)
    val visible = linesShowing
    val maxFirst = (visibleLineCount - visible).coerceAtLeast(0)
    firstLineShowing = (ratio * maxFirst).toInt().coerceIn(0, maxFirst)
  }

  /** One faint vertical guide per indent level, for visible lines only. */
  protected fun drawIndentGuides() {
    if (!indentGuides) return
    val unit = language.indentUnit.length
    if (unit <= 0) return

    val background = currentBackground()
    val left = textLeft + textOffset
    val top = y + getTextY(style.font, background)
    val lineHeight = renderer.lineHeight
    val spaceWidth = renderer.spaceWidth
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)

    Draw.color(language.palette.comment ?: Color.gray)
    Draw.alpha(Draw.getColor().a * 0.35f * parentAlpha)
    Lines.stroke(Scl.scl(1f))

    for (line in first until last) {
      val start = lineStart(line)
      val end = lineEnd(line)
      var spaces = 0
      while (start + spaces < end && text[start + spaces] == ' ') spaces++

      var level = 1
      while (level * unit <= spaces) {
        val gx = left + level * unit * spaceWidth
        val gy = top - (line - first) * lineHeight
        Lines.line(gx, gy, gx, gy - lineHeight)
        level++
      }
    }
    Draw.color()
  }

  /**
   * Right-aligned line numbers in the gutter, plus a faint divider between gutter and code.
   *
   * Only visible lines are drawn, and only the number itself is measured, so cost is independent
   * of document size.
   */
  protected fun drawLineNumbers() {
    if (!lineNumbers) return
    val background = currentBackground()
    val bgLeft = background?.leftWidth ?: 0f
    val top = y + getTextY(style.font, background)
    val lineHeight = renderer.lineHeight
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)

    // The current line's number is brighter, like most editors.
    val normal = language.palette.comment ?: Color.gray
    val active = language.palette.foreground ?: Color.lightGray
    val right = x + bgLeft + gutterWidth - GUTTER_PADDING

    for (line in first until last) {
      val label = (line + 1).toString()
      val width = renderer.measureText(label)
      val color = if (line == cursorLine) active else normal
      renderer.drawText(label, right - width, top - (line - first) * lineHeight, color)
    }

    // Divider between gutter and code.
    Draw.color(normal)
    Draw.alpha(Draw.getColor().a * 0.25f * parentAlpha)
    Lines.stroke(Scl.scl(1f))
    val dividerX = x + bgLeft + gutterWidth - GUTTER_PADDING / 2f
    Lines.line(dividerX, y + (background?.bottomHeight ?: 0f), dividerX, y + height - (background?.topHeight ?: 0f))
    Draw.color()
  }

  /**
   * One-line strip along the bottom edge of the widget showing `line:column`, language and
   * character count.
   *
   * It is drawn *inside* the field's bounds (bottom margin included), not below them, so it can
   * never fall outside the clip rectangle. The text block above it is shortened by [sizeChanged]
   * so no line is covered.
   */
  protected fun drawStatusBar() {
    if (!statusBar) return

    val background = currentBackground()
    val bgLeft = background?.leftWidth ?: 0f
    val bgRight = background?.rightWidth ?: 0f
    val barHeight = statusBarHeight

    // Sit right above the background's bottom padding, inside the widget.
    val barBottom = y + (background?.bottomHeight ?: 0f)
    val barLeft = x + bgLeft
    val barWidth = (width - bgLeft - bgRight).coerceAtLeast(0f)

    // Backdrop so the strip reads as a separate zone. `Fill.rect` anchors at the *centre*
    // (Draw.rect subtracts half the size), so the centre of the strip must be passed.
    Draw.color(language.palette.background ?: Color.black)
    Draw.alpha(Draw.getColor().a * 0.7f * parentAlpha)
    Fill.rect(barLeft + barWidth / 2f, barBottom + barHeight / 2f, barWidth, barHeight)

    // Hairline above it.
    Draw.color(language.palette.comment ?: Color.gray)
    Draw.alpha(Draw.getColor().a * 0.25f * parentAlpha)
    Lines.stroke(Scl.scl(1f))
    Lines.line(barLeft, barBottom + barHeight, barLeft + barWidth, barBottom + barHeight)

    val color = language.palette.comment ?: Color.lightGray
    val (row, column) = cursorRowColumn()
    val languageTag = language.name.ifEmpty { "text" }
    val info =
      buildString {
        append("Ln ").append(row).append(", Col ").append(column)
        append("   ").append(languageTag)
        append("   ").append(text.length).append(" chars")
      }

    // Vertically centre the glyphs in the strip: cap tops sit half the leftover space down.
    val capHeight = renderer.capHeight
    val textTop = barBottom + (barHeight + capHeight) / 2f
    renderer.drawText(info, barLeft + GUTTER_PADDING, textTop, color)
    Draw.color()
  }

  /** 1-based line and column of the caret, for the status bar. */
  protected fun cursorRowColumn(): Pair<Int, Int> {
    val row = cursorLine + 1
    val column = (cursor - lineStart(cursorLine)).coerceAtLeast(0) + 1
    return row to column
  }

  /**
   * Number of logical lines to render and scroll over, always at least 1.
   *
   * [TextArea.getLines] returns 0 for empty text, which would leave the gutter (and the caret's
   * line) with nothing to draw — an empty editor still shows line 1.
   */
  protected val visibleLineCount: Int
    get() = getLines().coerceAtLeast(1)

  private fun lineStart(line: Int): Int {
    val index = line * 2
    return if (index < linesBreak.size) linesBreak[index].coerceIn(0, text.length) else text.length
  }

  private fun lineEnd(line: Int): Int {
    val index = line * 2 + 1
    return if (index < linesBreak.size) linesBreak[index].coerceIn(0, text.length) else text.length
  }

  /**
   * Draws visible lines through [renderer] when it is not the arc one, and through arc's own
   * `FontCache` path otherwise.
   *
   * The arc path has to stay here rather than in [ArcCodeTextRenderer.draw] because [TextArea]
   * calls this hook with its own `x`/`y` (already including background padding and the first
   * visible line) and expects [displayText] to be used, so that IME/on-screen-keyboard input
   * keeps working.
   */
  override fun drawText(font: Font, x: Float, y: Float) {
    // Runs after the background and before the glyphs, the only correct slot for the guides.
    drawIndentGuides()

    val shifted = x + gutterWidth
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      drawWithArcFont(font, shifted, y)
      return
    }
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)
    r.draw(layout, shifted, y, first, last)
  }

  /** arc bitmap-font path, with per-character highlight colors from the token list. */
  private fun drawWithArcFont(font: Font, x: Float, y: Float) {
    val had = font.data.markupEnabled
    font.data.markupEnabled = false
    try {
      val colors = tokens
      if (colors.isEmpty()) {
        var offsetY = 0f
        var line = firstLineShowing
        val lastLine = (firstLineShowing + linesShowing).coerceAtMost(visibleLineCount)
        while (line < lastLine) {
          val start = lineStart(line)
          val end = lineEnd(line)
          if (end > start) font.draw(displayText, x, y + offsetY, start, end, 0f, Align.left, false)
          offsetY -= font.lineHeight
          line++
        }
        return
      }

      val layout = tokenColorLayout(colors)
      val cache = arcLineCache ?: FontCache(font).also { arcLineCache = it }
      var offsetY = 0f
      var line = firstLineShowing
      val lastLine = (firstLineShowing + linesShowing).coerceAtMost(visibleLineCount)
      val lineLayout = arcLineLayout
      while (line < lastLine) {
        val start = lineStart(line)
        val end = lineEnd(line)
        if (end > start) {
          lineLayout.setText(font, displayText, start, end, Color.white, 0f, Align.left, false, null)
          cache.setText(lineLayout, x, y + offsetY)
          var at = start
          while (at < end) {
            val packed = layout.colorAt(at)
            var runEnd = at + 1
            while (runEnd < end && layout.colorAt(runEnd) == packed) runEnd++
            if (packed != 0f) cache.setColors(packed, at - start, runEnd - start)
            at = runEnd
          }
          cache.draw()
          cache.clear()
        }
        offsetY -= font.lineHeight
        line++
      }
    } finally {
      font.data.markupEnabled = had
    }
  }

  private var arcLineCache: FontCache? = null
  private val arcLineLayout = GlyphLayout()

  // -----------------------------------------------------------------------------------
  // Caret / selection geometry
  // -----------------------------------------------------------------------------------

  /**
   * Character index closest to [x] on [cursorLine].
   *
   * The arc renderer keeps using `TextArea`'s glyph-position table; a shaping renderer answers
   * from its own layout, which is the only correct source once ligatures change glyph counts.
   */
  override fun letterUnderCursor(x: Float): Int {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) return super.letterUnderCursor(x - gutterWidth)

    val localX = x - (currentBackground()?.leftWidth ?: 0f) - gutterWidth
    val column = r.columnAtX(layout, cursorLine, localX)
    return (lineStart(cursorLine) + column).coerceIn(0, text.length)
  }

  override fun drawCursor(cursorPatch: Drawable, font: Font, x: Float, y: Float) {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      super.drawCursor(cursorPatch, font, x + gutterWidth, y)
      return
    }

    val column = (cursor - lineStart(cursorLine)).coerceAtLeast(0)
    val caretX = r.caretX(layout, cursorLine, column)
    cursorPatch.draw(
      x + gutterWidth + caretX,
      y - font.descent / 2f - (cursorLine - firstLineShowing + 1) * r.lineHeight,
      cursorPatch.minWidth,
      r.lineHeight,
    )
  }

  override fun drawSelection(selection: Drawable, font: Font, x: Float, y: Float) {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      super.drawSelection(selection, font, x + gutterWidth, y)
      return
    }

    val minIndex = minOf(cursor, selectionStart)
    val maxIndex = maxOf(cursor, selectionStart)
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)

    for (line in first until last) {
      val start = lineStart(line)
      val end = lineEnd(line)
      // Skip lines entirely outside the selection.
      if (maxIndex < start || minIndex > end) continue

      val from = (minIndex.coerceAtLeast(start) - start).coerceAtMost(end - start)
      val to = (maxIndex.coerceAtMost(end) - start).coerceIn(from, end - start)
      val fromX = r.caretX(layout, line, from)
      val toX = r.caretX(layout, line, to)
      selection.draw(
        x + gutterWidth + fromX,
        y - r.lineHeight - font.descent - (line - first) * r.lineHeight,
        toX - fromX,
        r.lineHeight,
      )
    }
  }

  /** Caret x inside the field, used to anchor the completion popup. */
  override fun getCursorX(): Float {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) return super.getCursorX() + gutterWidth

    val column = (cursor - lineStart(cursorLine)).coerceAtLeast(0)
    return (currentBackground()?.leftWidth ?: 0f) + gutterWidth + r.caretX(layout, cursorLine, column)
  }

  /** Distance from the field's bottom to the caret line, mirroring [TextArea.getCursorY]. */
  override fun getCursorY(): Float {
    val r = renderer
    if (r is ArcCodeTextRenderer) return super.getCursorY()
    return style.font.descent / 2f + (cursorLine - firstLineShowing + 1) * r.lineHeight
  }

  /** Per-character packed colors for the arc path. */
  private fun tokenColorLayout(colors: List<CodeToken>): ColorLayout {
    val cached = arcColors
    if (cached != null && cached.text === lastHighlightedText) return cached
    return ColorLayout(text, colors, language.palette, rainbowOverrides()).also { arcColors = it }
  }

  private var arcColors: ColorLayout? = null

  private class ColorLayout(
    val text: String?,
    colors: List<CodeToken>,
    palette: CodePalette,
    overrides: FloatArray?,
  ) {
    private val packed = FloatArray(text?.length ?: 0) {
      (palette.foreground ?: Color.white).toFloatBits()
    }

    init {
      val length = text?.length ?: 0
      for (token in colors) {
        val color = palette.colorOf(token.type)?.toFloatBits() ?: continue
        for (i in token.start.coerceAtLeast(0) until token.end.coerceAtMost(length)) packed[i] = color
      }
      // Rainbow brackets (and anything else in the override table) win over the token colors.
      overrides?.let { table ->
        for (i in 0 until minOf(table.size, length)) {
          if (!table[i].isNaN()) packed[i] = table[i]
        }
      }
    }

    fun colorAt(index: Int): Float = if (index in packed.indices) packed[index] else 0f
  }

  // -----------------------------------------------------------------------------------
  // Defaults
  // -----------------------------------------------------------------------------------

  /** Overlay list of completion candidates: click to accept, Escape to dismiss. */
  private class CompletionPopup(
    private val candidates: List<CodeCompletion>,
    private val onPick: (CodeCompletion) -> Unit,
  ) {
    private var table: Table? = null
    private var keyListener: InputListener? = null

    fun show(area: PCodeArea) {
      val stage = area.scene ?: return

      val list = Table(Styles.black6).apply {
        margin(4f)
        candidates.take(MAX_VISIBLE).forEach { candidate ->
          val label = if (candidate.detail.isEmpty()) candidate.text else "${candidate.text}  ${candidate.detail}"
          button(label, Styles.cleart) { onPick(candidate) }
            .left()
            .growX()
            .height(Scl.scl(30f))
          row()
        }
      }

      val caret = area.localToStageCoordinates(Tmp.v1.set(area.cursorX, area.height - area.cursorY))
      list.pack()
      list.setPosition(caret.x, caret.y - list.height)

      keyListener = object : InputListener() {
        override fun keyDown(event: InputEvent, keycode: KeyCode): Boolean =
          when (keycode) {
            KeyCode.escape -> {
              hide()
              true
            }
            KeyCode.down, KeyCode.up -> true
            else -> false
          }
      }
      area.addCaptureListener(keyListener)
      stage.add(list)
      table = list
    }

    fun hide() {
      table?.remove()
      table = null
    }

    private companion object {
      const val MAX_VISIBLE = 8
    }
  }

  companion object {
    /** Horizontal padding inside the line-number gutter, and between gutter and code. */
    private const val GUTTER_PADDING = 8f

    /**
     * Per-character packed bracket colors, or `null` when [colors] is empty.
     *
     * Nesting depth is tracked with a counter: an opener gets the color of the depth it
     * introduces, a closer the color of the opener it matches, so a pair always shares one color.
     * Non-brackets, unmatched closers, and — when [tokens] is given — anything inside a string or
     * comment stay `NaN`, meaning "no override".
     *
     * @param pairs opener → closer
     * @param tokens highlight ranges used to skip strings/comments; may be empty
     */
    @JvmStatic
    @JvmOverloads
    fun rainbowOverridesOf(
      text: String,
      pairs: Map<Char, Char>,
      colors: Array<Color>,
      tokens: List<CodeToken> = emptyList(),
    ): FloatArray? {
      if (colors.isEmpty()) return null
      val out = FloatArray(text.length) { Float.NaN }
      val closers = pairs.values.toSet()
      var depth = 0

      for (i in text.indices) {
        if (isStringOrComment(tokens, i)) continue

        val ch = text[i]
        when {
          ch in pairs -> {
            out[i] = colors[depth % colors.size].toFloatBits()
            depth++
          }
          ch in closers -> {
            // Only color a closer when it actually matches; otherwise keep the token color.
            if (depth > 0) {
              depth--
              out[i] = colors[depth % colors.size].toFloatBits()
            }
          }
          else -> Unit
        }
      }
      return out
    }

    /** Whether [index] falls inside a string or comment token. */
    private fun isStringOrComment(tokens: List<CodeToken>, index: Int): Boolean {
      if (tokens.isEmpty()) return false
      // Tokens are ordered and non-overlapping, so a linear scan with early exit is fine here; this
      // runs once per text change, not per frame.
      for (token in tokens) {
        if (token.start > index) return false
        if (index < token.end) {
          return token.type == CodeTokenType.STRING || token.type == CodeTokenType.COMMENT
        }
      }
      return false
    }

    /** A dark mono style matching [PCodeBlock]'s default palette. */
    @JvmStatic
    fun defaultStyle(): TextField.TextFieldStyle =
      TextField.TextFieldStyle(Styles.defaultField).apply {
        font = Fonts.monospace
        fontColor = Color.white
        background = (Tex.whiteui as TextureRegionDrawable).tint(Color.valueOf("1a1b26cc"))
        cursor = Tex.cursor
        selection = Tex.selection
      }
  }
}
