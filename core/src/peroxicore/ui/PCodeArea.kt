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
import java.util.concurrent.*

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
 * - completion is [CodeLanguage.completer], offered automatically while typing (see
 *   [autoComplete]) and on `Ctrl+Space`; `Up`/`Down`/`PageUp`/`PageDown` browse, `Enter`/`Tab`
 *   accept, `Escape` dismisses (Tab otherwise inserts an indent level);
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

  /** Whether [CodeLanguage.diagnostics] runs over the current text. */
  var checkDiagnostics: Boolean = true
    set(value) {
      field = value
      diagnosticsDirty = true
    }

  /** Draws a breadcrumb bar on top of the code showing the enclosing structure. */
  var structureBar: Boolean = true
    set(value) {
      field = value
      invalidateHierarchy()
      sizeChanged()
    }

  /** Whether the structure breadcrumb (when [structureBar] is on) is computed. */
  var checkStructure: Boolean = true
    set(value) {
      field = value
      structureDirty = true
    }

  /**
   * Problems the language's [CodeLanguage.diagnostics] reported for the current text.
   *
   * Lines with a problem are tinted red and their line number turns red; the first problem (or
   * the one on the caret line) is also shown in the status bar.
   */
  var diagnostics: List<CodeDiagnostic> = emptyList()
    private set

  private var diagnosticsDirty = true
  private var lastDiagnosedText: String? = null

  /**
   * How long the text must stay unchanged before [CodeLanguage.diagnostics] runs, in milliseconds.
   *
   * Diagnostics run the language parser over the whole buffer, which is expensive for a long
   * script (hundreds of lines take hundreds of milliseconds). Running that on every keystroke
   * froze typing; the pass is debounced and executed on a background thread instead (see
   * [scheduleDiagnostics]). Set to `0` to diagnose synchronously on the next draw.
   */
  var diagnosticsDebounceMs: Long = 300L

  /** Bumped on every schedule/cancel so a stale background result is discarded. */
  private var diagnosticsGeneration = 0L
  private var diagnosticsFuture: ScheduledFuture<*>? = null
  private var diagnosticsPendingText: String? = null

  /** Breadcrumb segments for the caret line, e.g. `frame`, `ifTrue`, `print`. */
  var structurePath: List<String> = emptyList()
    private set

  /**
   * 0-based line the running script is currently at, drawn as a translucent band with its line
   * number tinted. `null` hides the marker.
   */
  var executionLine: Int? = null
    set(value) {
      if (field == value) return
      field = value
      if (value != null) revealExecutionLine(value)
    }

  /**
   * Fractional first visible line used for smooth scrolling.
   *
   * [firstLineShowing] is an Int that arc's TextArea expects; animating the line jump directly on
   * that field would make the scroll snap. The drawn window uses [scrollFirstLine] instead, and
   * `act()` settles it to the target line; when no animation is running it equals
   * [firstLineShowing] so all hand-written geometry stays consistent.
   */
  private var scrollFirstLine: Float = 0f
  private var scrollTargetLine: Int = 0
  private var scrollAnimating: Boolean = false
  /** Value written to [firstLineShowing] by the last animation step or scroll command. */
  private var lastShownFirstLine: Int = 0
  private var scrollAnimFrom: Float = 0f
  private var scrollAnimTo: Float = 0f
  private var scrollAnimElapsed: Float = 0f
  private var scrollAnimDuration: Float = 0.3f

  /** Whether the visible window should currently animate towards [scrollTargetLine]. */
  private fun scrollTo(line: Int) {
    val visible = linesShowing
    if (visible <= 0) {
      scrollFirstLine = line.toFloat()
      scrollTargetLine = line
      scrollAnimating = false
      firstLineShowing = line
      return
    }
    val maxFirst = (visibleLineCount - visible).coerceAtLeast(0)
    val target = line.coerceIn(0, maxFirst)
    scrollTargetLine = target
    val distance = kotlin.math.abs(scrollFirstLine - target)
    if (distance <= 0.01f) {
      scrollFirstLine = target.toFloat()
      scrollAnimating = false
      firstLineShowing = target
      lastShownFirstLine = target
      return
    }
    scrollAnimFrom = scrollFirstLine
    scrollAnimTo = target.toFloat()
    scrollAnimElapsed = 0f
    // Longer jumps take slightly longer, but always feel like a short eased animation.
    scrollAnimDuration = (0.2f + 0.012f * distance).coerceIn(0.22f, 0.55f)
    scrollAnimating = true
  }

  /** Extra vertical pixel offset produced by the fractional part of [scrollFirstLine]. */
  private val scrollOffset: Float
    get() = (scrollFirstLine - firstLineShowing) * renderer.lineHeight

  /** Floating tip shown while hovering an error line. */
  private var diagnosticTip: Table? = null
  private var diagnosticTipLine: Int = -1

  private var structureDirty = true
  private var lastStructuredText: String? = null
  private var lastStructureLine: Int = -1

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

  /** Offers candidates while typing, in addition to `Ctrl+Space`. */
  var autoComplete: Boolean = true

  /** Minimum typed prefix before [autoComplete] opens the popup; member completion after `.` ignores it. */
  var autoCompleteMinPrefix: Int = 1

  private var completionPopup: CompletionPopup? = null

  /**
   * Set when the user dismissed the popup with Escape, so the next keystrokes of the same word do
   * not reopen it. Cleared by a non-identifier character (the word ended) or by `Ctrl+Space`.
   */
  private var completionDismissed = false

  /** Number of candidates currently listed, or 0 when the popup is closed. */
  val completionCount: Int get() = completionPopup?.items?.size ?: 0

  /** Index of the highlighted candidate, or -1 when the popup is closed. */
  val completionSelectedIndex: Int get() = completionPopup?.selected ?: -1

  /** Maximum undo/redo history length. */
  var maxUndoSteps: Int = 200

  private data class EditSnapshot(val text: String, val cursor: Int)

  private val undoStack = ArrayDeque<EditSnapshot>()
  private val redoStack = ArrayDeque<EditSnapshot>()
  private var latestSnapshot: EditSnapshot? = null
  private var restoringEdit = false
  private var lastEditTime = 0L

  val canUndo: Boolean get() = undoStack.isNotEmpty()
  val canRedo: Boolean get() = redoStack.isNotEmpty()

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
        if (Core.input.ctrl() && keycode == KeyCode.space) {
          // An explicit request always re-enables the popup.
          completionDismissed = false
          return consume(event, showCompletion())
        }
        if (Core.input.ctrl() && keycode == KeyCode.z) {
          if (Core.input.shift()) redo() else undo()
          consume(event)
          return true
        }
        if (Core.input.ctrl() && keycode == KeyCode.y) {
          redo()
          consume(event)
          return true
        }

        if (completionPopup != null) {
          if (handleCompletionNavigation(keycode)) {
            // `stop`, not just a `true` return: otherwise TextField/TextArea still move the caret.
            consume(event)
            return true
          }
          // Any other movement invalidates the anchor, so the list would lie.
          if (keycode in completionCancelKeys) hideCompletion()
        }
        return false
      }

      override fun keyTyped(event: InputEvent, character: Char): Boolean {
        if (!hasKeyboardFocus()) return false
        // Accept before the branch below, so Enter/Tab never reach the text while the list is up.
        if (character == '\b' || character == '\u007f') hideCompletion()
        else if (completionPopup != null && acceptCompletionCharacter(character)) {
          consume(event)
          return true
        }

        return when {
          character == TAB -> {
            insertIndent()
            consume(event)
            true
          }
          character == '\n' || character == '\r' -> {
            // Let TextArea insert the line break first, then indent the fresh line.
            Core.app.post { indentNewLine() }
            false
          }
          else -> {
            // Any character that cannot continue an identifier ends the completion word, so the
            // list is closed now — before pairing or the text insertion shifts the caret.
            if (!CodeCompletionContext.isWordChar(character)) {
              hideCompletion()
              completionDismissed = false
            }
            // A closer typed on an indented blank line drops one level first; the character itself
            // is then inserted normally (returning false lets TextArea do it).
            dedentForCloser(character)
            if (handlePairing(character)) {
              consume(event)
              return true
            }
            // Refresh against the text that includes the character just typed; the edit itself
            // already closed the list, so this runs after the insertion lands.
            if (shouldAutoComplete(character)) Core.app.post { afterCharacterTyped(character) }
            false
          }
        }
      }

      /** Marks the event consumed so TextArea's own listener does not also act on it. */
      private fun consume(event: InputEvent, consumed: Boolean = true): Boolean {
        if (consumed) event.stop()
        return consumed
      }

      // Capture phase again: the scrollbar sits over the text, so it must win before TextArea
      // turns the touch into a caret move.
      override fun touchDown(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode): Boolean {
        // Clicking anywhere in the editor means "I am done with the list": accepting a row is the
        // popup's own click handler, which never reaches this listener.
        if (completionPopup != null) hideCompletion()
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
      recordEdit()
      // The tip is anchored to a line of the old text; drop it so a stale message never lingers.
      hideDiagnosticTip()
    }

    // Hovering an error line shows the full diagnostic in a floating tip after the line.
    addListener(
      object : InputListener() {
        override fun mouseMoved(event: InputEvent, x: Float, y: Float): Boolean {
          val line = lineAtLocalY(y)
          val diagnostic = diagnostics.firstOrNull { it.line == line }
          if (diagnostic == null) {
            hideDiagnosticTip()
          } else {
            showDiagnosticTip(diagnostic, line)
          }
          return false
        }

        override fun exit(event: InputEvent, x: Float, y: Float, pointer: Int, toActor: Element) {
          hideDiagnosticTip()
        }
      }
    )

    latestSnapshot = EditSnapshot(text, getCursorPosition())

    // A popup anchored to the caret is meaningless once the editor loses focus or leaves the
    // scene (its dialog closed, a tab switched, …).
    addListener(
      object : FocusListener() {
        override fun keyboardFocusChanged(event: FocusEvent, element: Element, focused: Boolean) {
          if (!focused) hideCompletion()
        }
      }
    )
  }

  override fun setScene(stage: Scene?) {
    super.setScene(stage)
    if (stage == null) {
      hideCompletion()
      hideDiagnosticTip()
    }
  }

  /** Overrides the public cursor setter to keep the undo snapshot's caret in step. */
  override fun setCursorPosition(cursorPosition: Int) {
    super.setCursorPosition(cursorPosition)
    latestSnapshot?.let { latestSnapshot = it.copy(cursor = cursor) }
    hideDiagnosticTip()
  }

  /**
   * Overrides the touch-to-caret mapping so the touched line is measured with [renderer]'s
   * [CodeTextRenderer.lineHeight] instead of the style font's line height.
   *
   * The shaping back end can use a different line height than the arc bitmap font kept in
   * `style.font`; using the latter left the caret above the finger, worst on scaled mobile
   * screens where every line's offset accumulates.
   */
  override fun createInputListener(): InputListener =
    object : TextAreaListener() {
      override fun setCursorPosition(x: Float, y: Float) {
        this@PCodeArea.moveOffset = -1f

        val background = this@PCodeArea.currentBackground()
        val localX = (x - (background?.leftWidth ?: 0f)).coerceAtLeast(0f)

        // Same top as TextArea.drawText: line 0's cap top, inside the background's top padding.
        val textTop = this@PCodeArea.getTextY(this@PCodeArea.style.font, background)
        var line =
          this@PCodeArea.firstLineShowing +
            kotlin.math.floor((textTop - y) / this@PCodeArea.renderer.lineHeight).toInt()
        line = line.coerceIn(0, (this@PCodeArea.visibleLineCount - 1).coerceAtLeast(0))
        val showing = this@PCodeArea.linesShowing
        if (showing > 0) {
          line = line.coerceIn(this@PCodeArea.firstLineShowing, this@PCodeArea.firstLineShowing + showing - 1)
        }
        this@PCodeArea.cursorLine = line

        this@PCodeArea.lastBlink = 0
        this@PCodeArea.cursorOn = false
        this@PCodeArea.cursor = this@PCodeArea.letterUnderCursor(localX)
        this@PCodeArea.syncCursorLineFromCursor()
      }
    }

  /**
   * Mirrors `TextArea.updateCurrentLine` (package-private there): keeps [cursorLine] in step with
   * the character index picked from the touch x, except for the boundary cases where the touched
   * line must stay authoritative.
   */
  private fun syncCursorLineFromCursor() {
    var index = 0
    while (index < linesBreak.size && cursor > linesBreak[index]) index++
    val line = index / 2
    if (index % 2 == 0 || index + 1 >= linesBreak.size || cursor != linesBreak[index] ||
      linesBreak[index + 1] != linesBreak[index]
    ) {
      if (line < linesBreak.size / 2 || text.isEmpty() || text.endsWith('\n') || text.endsWith('\r')) {
        cursorLine = line
      }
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
    // Fast path for the unwrapped editor. `TextArea.calculateOffsets` re-measures the growing prefix
    // of every line with `GlyphLayout` to find wrap points — O(n²) shaping per keystroke and the
    // main source of typing lag on long buffers. Without wrapping we only need the line boundaries
    // (a single newline scan); pre-filling them and `lastText` makes TextArea's own pass a no-op.
    val rebuilt = text != lastText
    if (rebuilt) {
      lastText = text
      rebuildLineBreaks()
    }
    measuringUnwrapped = true
    try {
      super.calculateOffsets()
    } finally {
      measuringUnwrapped = false
    }
    if (rebuilt) {
      // TextArea calls its package-private `showCursor()` inside the skipped block; replicate the
      // parts we need so the caret line stays in sync with the freshly built `linesBreak`.
      syncCursorLineFromCursor()
      val visible = linesShowing
      if (visible > 0) {
        val step = if (cursorLine >= firstLineShowing) 1 else -1
        while (firstLineShowing > cursorLine || firstLineShowing + visible - 1 < cursorLine) {
          firstLineShowing += step
        }
      } else {
        firstLineShowing = cursorLine
      }
    }
  }

  /** Rebuilds [linesBreak] (one start/end pair per logical line) without measuring any glyph. */
  private fun rebuildLineBreaks() {
    linesBreak.clear()
    var lineStart = 0
    for (index in text.indices) {
      val ch = text[index]
      if (ch == '\n' || ch == '\r') {
        linesBreak.add(lineStart)
        linesBreak.add(index)
        lineStart = index + 1
      }
    }
    if (lineStart < text.length) {
      linesBreak.add(lineStart)
      linesBreak.add(text.length)
    }
  }

  /** Allow visual wrapping of long lines. Off by default; see [calculateOffsets]. */
  var wrapLines: Boolean = false
    set(value) {
      field = value
      // The line-break cache now depends on the wrap mode: force TextArea to rebuild it.
      lastText = null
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
   * Rewrites the buffer through [CodeLanguage.formatter], keeping the caret near its old offset.
   *
   * Returns `false` when the language has no formatter or it refuses the source (a syntax error
   * for languages that validate first); the buffer is left untouched in both cases.
   */
  fun format(config: FormatterConfig = FormatterConfig(indentUnit = language.indentUnit)): Boolean {
    val formatter = language.formatter ?: return false
    val source = text
    val formatted =
      try {
        formatter.format(source, config)
      } catch (_: Exception) {
        return false
      }
    if (formatted == source) return true

    replaceText(formatted, cursor.coerceIn(0, formatted.length))
    return true
  }

  /**
   * Records the current text/caret as an undo step, unless the change happened while restoring
   * an earlier step.
   *
   * Typing within [UNDO_COALESCE_MS] of the previous edit replaces the top step, so a burst of
   * characters undoes as one edit rather than one character at a time.
   */
  private fun recordEdit() {
    if (restoringEdit) return
    val snapshot = EditSnapshot(text, getCursorPosition())
    if (snapshot.text == latestSnapshot?.text) {
      // Only the caret moved; keep the undo step's caret current for the next restore.
      latestSnapshot = snapshot
      return
    }
    val now = System.currentTimeMillis()
    if (latestSnapshot != null && now - lastEditTime > UNDO_COALESCE_MS) {
      // A fresh edit burst: the state before it becomes the undo target.
      undoStack.addLast(latestSnapshot!!)
      if (undoStack.size > maxUndoSteps) undoStack.removeFirst()
      redoStack.clear()
    } else if (undoStack.isNotEmpty()) {
      // Continuing the same burst: no extra step, but new typing invalidates redo.
      redoStack.clear()
    }
    latestSnapshot = snapshot
    lastEditTime = now
  }

  /** Restores the previous edit step and pushes the current state onto the redo stack. */
  fun undo(): Boolean {
    val target = undoStack.removeLastOrNull() ?: return false
    redoStack.addLast(EditSnapshot(text, getCursorPosition()))
    applySnapshot(target)
    lastEditTime = 0L
    return true
  }

  /** Re-applies the most recently undone edit. */
  fun redo(): Boolean {
    val target = redoStack.removeLastOrNull() ?: return false
    undoStack.addLast(EditSnapshot(text, getCursorPosition()))
    applySnapshot(target)
    lastEditTime = 0L
    return true
  }

  private fun applySnapshot(snapshot: EditSnapshot) {
    restoringEdit = true
    try {
      if (text != snapshot.text) setText(snapshot.text)
      setCursorPosition(snapshot.cursor.coerceIn(0, text.length))
      firstLineShowing = firstLineShowing.coerceIn(0, (visibleLineCount - linesShowing).coerceAtLeast(0))
      latestSnapshot = snapshot
    } finally {
      restoringEdit = false
    }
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

    // On-screen keyboards reach neither the capture listener nor `Ctrl+Space`, so the same
    // post-character policy is applied here.
    afterCharacterTyped(character)
  }

  /**
   * Moves the caret or edits by a [KeyCode], mirroring the hardware keyboard bindings.
   *
   * Only the keys an on-screen keyboard offers are handled; anything else is ignored, so callers
   * can map a button grid straight onto this.
   */
  fun pressKey(keycode: KeyCode) {
    // While the popup is open, the same keys navigate it instead of the caret.
    if (completionPopup != null && handleCompletionNavigation(keycode)) return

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
  /** Scrolls [line] into the visible window without moving the caret. */
  fun revealExecutionLine(line: Int) {
    val target = line.coerceIn(0, (visibleLineCount - 1).coerceAtLeast(0))
    val visible = linesShowing
    if (visible <= 0) return
    val current = if (scrollAnimating) scrollTargetLine else firstLineShowing
    val desired =
      when {
        target < current -> target
        target >= current + visible -> target - visible + 1
        else -> current
      }
    val maxFirst = (visibleLineCount - visible).coerceAtLeast(0)
    scrollTo(desired.coerceIn(0, maxFirst))
  }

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
    scrollFirstLine = firstLineShowing.toFloat()
    scrollTargetLine = firstLineShowing
    scrollAnimating = false
    lastShownFirstLine = firstLineShowing
  }

  // -----------------------------------------------------------------------------------
  // Highlight / layout caches
  // -----------------------------------------------------------------------------------

  /** Marks the highlight cache stale; recomputed on the next draw. */
  open fun invalidateHighlight() {
    highlightDirty = true
    diagnosticsDirty = true
    structureDirty = true
    cancelPendingDiagnostics()
    hideDiagnosticTip()
    hideCompletion()
  }

  /** Drops any in-flight diagnostics pass; its result will be ignored when it arrives. */
  private fun cancelPendingDiagnostics() {
    diagnosticsGeneration++
    diagnosticsFuture?.cancel(false)
    diagnosticsFuture = null
    diagnosticsPendingText = null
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

  /**
   * Re-runs the language's diagnostics when the text or language changed.
   *
   * The parse is debounced ([diagnosticsDebounceMs]) and run off the UI thread, so typing never
   * waits on the language parser; the previous result stays visible until the fresh one arrives.
   */
  protected fun refreshDiagnostics() {
    if (!diagnosticsDirty && lastDiagnosedText == text) return
    val reporter = language.diagnostics
    if (!checkDiagnostics || reporter == null) {
      cancelPendingDiagnostics()
      diagnostics = emptyList()
      lastDiagnosedText = text
      diagnosticsDirty = false
      if (diagnosticTip != null) hideDiagnosticTip()
      return
    }
    if (diagnosticsPendingText == text) return
    scheduleDiagnostics(text, reporter)
  }

  private fun scheduleDiagnostics(snapshot: String, reporter: CodeDiagnostics) {
    cancelPendingDiagnostics()
    val generation = ++diagnosticsGeneration
    diagnosticsPendingText = snapshot
    val app = Core.app
    val debounce = diagnosticsDebounceMs
    if (debounce <= 0L) {
      applyDiagnostics(generation, snapshot, runDiagnostics(reporter, snapshot))
      return
    }
    diagnosticsFuture =
      diagnosticsExecutor.schedule(
        {
          val result = runDiagnostics(reporter, snapshot)
          val apply = { applyDiagnostics(generation, snapshot, result) }
          if (app != null) app.post(apply) else apply()
        },
        debounce,
        TimeUnit.MILLISECONDS,
      )
  }

  private fun runDiagnostics(reporter: CodeDiagnostics, snapshot: String): List<CodeDiagnostic> =
    try {
      reporter.diagnose(snapshot)
    } catch (_: Throwable) {
      emptyList()
    }

  private fun applyDiagnostics(
    generation: Long,
    snapshot: String,
    result: List<CodeDiagnostic>,
  ) {
    if (generation != diagnosticsGeneration) return
    diagnostics = result
    lastDiagnosedText = snapshot
    diagnosticsPendingText = null
    diagnosticsDirty = false
    if (diagnosticTip != null && diagnostics.none { it.line == diagnosticTipLine }) {
      hideDiagnosticTip()
    }
    try {
      Core.graphics?.requestRendering()
    } catch (_: Throwable) {
    }
  }

  /** Row index under a local y, in the same space as [letterUnderCursor]. */
  private fun lineAtLocalY(y: Float): Int {
    val top = getTextY(style.font, currentBackground())
    val line = firstLineShowing + kotlin.math.floor((top - y + scrollOffset) / renderer.lineHeight).toInt()
    return line.coerceIn(0, (visibleLineCount - 1).coerceAtLeast(0))
  }

  /**
   * Shows the full diagnostic of [line] in a floating tip just after the line.
   *
   * Built as its own scene actor (like the completion popup) so it is never clipped by the editor
   * and does not disturb keyboard focus. The tip is positioned at the end of the line's text, on
   * the same row.
   */
  private fun showDiagnosticTip(diagnostic: CodeDiagnostic, line: Int) {
    val stage = scene ?: return
    if (diagnosticTip != null && diagnosticTipLine == line) return
    hideDiagnosticTip()
    val tip =
      Table(Styles.black8).apply {
        touchable = Touchable.disabled
        margin(4f)
        left()
        add("第 ${line + 1} 行").color(ERROR).left().row()
        add(diagnostic.message).color(Color.white).left().wrap().width(DIAGNOSTIC_TIP_WIDTH_DP).row()
      }
    tip.pack()
    stage.add(tip)
    (stage as? peroxicore.scene.POCScene)?.addKeepOnTop(tip)
    diagnosticTip = tip
    diagnosticTipLine = line

    val background = currentBackground()
    val bgLeft = background?.leftWidth ?: 0f
    val bgTop = background?.topHeight ?: 0f
    val lineWidth = renderer.measureText(text.substring(lineStart(line), lineEnd(line)))
    // Local x of the line end in the same space TextArea draws at (x + bgLeft + textOffset +
    // gutter + glyphs), then converted to stage coordinates so the tip is a scene sibling.
    val localX = bgLeft + textOffset + gutterWidth + lineWidth + Scl.scl(8f)
    val localY = height - bgTop - (if (structureBar) structureBarHeight else 0f) - (line - firstLineShowing) * renderer.lineHeight + scrollOffset - renderer.lineHeight / 2f
    val stagePoint = localToStageCoordinates(Tmp.v1.set(localX, localY))
    val tipX = stagePoint.x.coerceIn(Scl.scl(4f), (stage.width - tip.width - Scl.scl(4f)).coerceAtLeast(Scl.scl(4f)))
    val tipY = (stagePoint.y - tip.height / 2f).coerceIn(Scl.scl(4f), (stage.height - tip.height - Scl.scl(4f)).coerceAtLeast(Scl.scl(4f)))
    tip.setPosition(tipX, tipY)
  }

  private fun hideDiagnosticTip() {
    diagnosticTip?.let { tip ->
      (scene as? peroxicore.scene.POCScene)?.removeKeepOnTop(tip)
      tip.remove()
    }
    diagnosticTip = null
    diagnosticTipLine = -1
  }

  /** Recomputes the breadcrumb for the caret line when the text or caret line changed. */
  protected fun refreshStructure() {
    if (!structureDirty && lastStructuredText == text && lastStructureLine == cursorLine) return
    structureDirty = false
    lastStructuredText = text
    lastStructureLine = cursorLine
    val provider = language.structure
    structurePath =
      if (checkStructure && provider != null) {
        try {
          provider.structureAt(text, cursorLine)
        } catch (_: Throwable) {
          emptyList()
        }
      } else {
        emptyList()
      }
  }

  /** Whether [line] has at least one diagnostic, for the gutter/row tint. */
  protected fun hasDiagnostic(line: Int): Boolean = diagnostics.any { it.line == line }

  /** The first diagnostic on [line], or the first overall, for the status bar message. */
  protected fun diagnosticFor(line: Int): CodeDiagnostic? =
    diagnostics.firstOrNull { it.line == line } ?: diagnostics.firstOrNull()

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

  /**
   * Opens the completion popup for the caret, e.g. for `Ctrl+Space` or an on-screen button.
   *
   * @return true when candidates were offered; false when the language has no completer or
   *   nothing matched.
   */
  fun showCompletion(): Boolean {
    val completer = language.completer ?: return false
    val context = CodeCompletionContext.of(text, getCursorPosition())
    val candidates = completer.complete(context)
    if (candidates.isEmpty()) return false

    hideCompletion()
    val popup = CompletionPopup(this, candidates) { applyCompletion(it) }
    if (!popup.show()) return false
    completionPopup = popup
    return true
  }

  /** Re-runs completion after an edit, keeping the popup open only while it still has candidates. */
  private fun refreshCompletion() {
    if (completionDismissed) return
    if (language.completer == null || scene == null) return
    showCompletion()
  }

  private fun hideCompletion() {
    completionPopup?.hide()
    completionPopup = null
  }

  /** Dismisses the popup and suppresses automatic reopening until the current word ends. */
  private fun dismissCompletion() {
    hideCompletion()
    completionDismissed = true
  }

  /**
   * Whether the character just typed should (re)open the popup.
   *
   * `.`/`@` always refresh, because they start a member/symbol name; otherwise the identifier run
   * at the caret must reach [autoCompleteMinPrefix]. Whitespace and punctuation close the list.
   *
   * @param inserted true when the character has already landed in [text] (the on-screen-keyboard
   *   path); the hardware path asks before insertion, so it counts the character itself.
   */
  private fun shouldAutoComplete(character: Char, inserted: Boolean = false): Boolean {
    if (!autoComplete) return false
    if (character.isWhitespace()) return false
    if (character == '.' || character == '@') return true
    if (!CodeCompletionContext.isWordChar(character)) return false
    val typed = CodeCompletionContext.of(text, getCursorPosition()).prefix.length + if (inserted) 0 else 1
    return typed >= autoCompleteMinPrefix
  }

  /**
   * Applies the post-character completion policy shared by the hardware and on-screen paths.
   *
   * Called *after* the character was inserted: a word character refreshes the list, anything else
   * closes it and re-arms auto-open (Escape's suppression only lasts for the current word).
   */
  private fun afterCharacterTyped(character: Char) {
    if (shouldAutoComplete(character, inserted = true)) {
      refreshCompletion()
    } else if (character.isWhitespace() || !CodeCompletionContext.isWordChar(character)) {
      hideCompletion()
      completionDismissed = false
    }
  }

  /** @return true when [character] accepted a candidate and must not reach the text field. */
  private fun acceptCompletionCharacter(character: Char): Boolean {
    if (character != '\n' && character != '\r' && character != TAB) return false
    return acceptSelectedCompletion()
  }

  /** @return true when [keycode] was consumed by the open popup. */
  private fun handleCompletionNavigation(keycode: KeyCode): Boolean {
    val popup = completionPopup ?: return false
    return when (keycode) {
      KeyCode.escape -> {
        dismissCompletion()
        true
      }
      KeyCode.up -> {
        popup.move(-1)
        true
      }
      KeyCode.down -> {
        popup.move(1)
        true
      }
      KeyCode.pageUp -> {
        popup.move(-COMPLETION_PAGE)
        true
      }
      KeyCode.pageDown -> {
        popup.move(COMPLETION_PAGE)
        true
      }
      else -> false
    }
  }

  /** Accepts the highlighted candidate (or the first one); @return false when none was listed. */
  private fun acceptSelectedCompletion(): Boolean {
    val popup = completionPopup ?: return false
    val picked = popup.selectedItem() ?: return false
    applyCompletion(picked)
    return true
  }

  private fun applyCompletion(completion: CodeCompletion) {
    hideCompletion()
    val start = completion.replaceStart.coerceIn(0, text.length)
    val end = completion.replaceEnd.coerceIn(start, text.length)
    val newText = text.substring(0, start) + completion.text + text.substring(end)
    setText(newText)
    setCursorPosition((start + completion.caretOffset).coerceIn(start, start + completion.text.length))
    revealCaret()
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
    val bars = (if (statusBar) statusBarHeight else 0f) + (if (structureBar) structureBarHeight else 0f)
    return if (bg == null) padded + lineHeight + bars else padded + bg.topHeight + bg.bottomHeight + bars
  }

  /**
   * Shifts the text block down by the structure bar so line 0 starts below it.
   *
   * The bottom status bar is handled inside the drawn bounds instead; the top bar needs this shift
   * because text is laid out from the top edge.
   */
  override fun getTextY(font: Font, background: Drawable?): Float =
    super.getTextY(font, background) - (if (structureBar) structureBarHeight else 0f)

  override fun getPrefWidth(): Float {
    // Follow the widest line, so long code is wide instead of wrapping.
    val bg = style.background
    val pad = (bg?.leftWidth ?: 0f) + (bg?.rightWidth ?: 0f)
    return (widestLineWidth() + gutterWidth + pad).coerceAtLeast(120f)
  }

  /**
   * No minimum size: a cell that grows the editor must be free to shrink it when its dialog is
   * resized, instead of forcing the dialog wider than the screen. Drawing and scrolling already
   * clamp to the actual bounds, so a tiny editor is safe.
   */
  override fun getMinWidth(): Float = 0f

  override fun getMinHeight(): Float = 0f

  /**
   * Visible line count, reduced by the status bar.
   *
   * [TextArea.sizeChanged] computes `linesShowing` from the full height; recomputing here keeps
   * scrolling and the caret-into-view logic from counting the strip. The text block still starts
   * at the top (see [getTextY]), so only the *bottom* of the usable area shrinks.
   */
  override fun sizeChanged() {
    super.sizeChanged()
    val background = style.background
    val chrome =
      (if (statusBar) statusBarHeight else 0f) + (if (structureBar) structureBarHeight else 0f)
    if (chrome <= 0f) return
    val available = height - chrome - (background?.bottomHeight ?: 0f) - (background?.topHeight ?: 0f)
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

  /** Height of the top structure breadcrumb strip. */
  protected val structureBarHeight: Float
    get() = (renderer.lineHeight + Scl.scl(8f)).coerceAtLeast(Scl.scl(20f))

  /**
   * Draws the code area.
   *
   * `super.draw()` paints the background and then the text, so the gutter and status bar are
   * painted after it: they occupy regions the text does not, so drawing them later keeps them
   * above the background instead of being covered by it. Indent guides are drawn from
   * [drawText] instead, which is the only hook that runs after the background and before the text.
   */
  /** Advances the smooth scroll animation; called by the scene's act pass. */
  override fun act(delta: Float) {
    super.act(delta)
    // TextArea's own caret-following (typing, arrow keys) writes firstLineShowing directly; adopt
    // that jump and stop any running animation instead of fighting it.
    if (scrollAnimating && firstLineShowing != lastShownFirstLine) {
      scrollAnimating = false
      scrollFirstLine = firstLineShowing.toFloat()
      scrollTargetLine = firstLineShowing
      lastShownFirstLine = firstLineShowing
    }
    if (!scrollAnimating) {
      // Keep the fractional position glued to the target when anything clamps firstLineShowing.
      if (kotlin.math.abs(scrollFirstLine - firstLineShowing) > 0.01f) {
        scrollFirstLine = firstLineShowing.toFloat()
      }
      scrollTargetLine = firstLineShowing
      return
    }
    scrollAnimElapsed += delta
    val t = (scrollAnimElapsed / scrollAnimDuration).coerceIn(0f, 1f)
    val eased = arc.math.Interp.smoother.apply(t)
    scrollFirstLine = scrollAnimFrom + (scrollAnimTo - scrollAnimFrom) * eased
    if (t >= 1f) {
      scrollFirstLine = scrollAnimTo
      firstLineShowing = scrollAnimTo.toInt().coerceAtLeast(0)
      scrollAnimating = false
    } else {
      // Draw from the line at or above the viewport top (floor) and slide the whole block by the
      // fractional part; `draw()` clips to the editor bounds so the partially visible line never
      // bleeds over the toolbar or status strip.
      firstLineShowing = kotlin.math.floor(scrollFirstLine).toInt().coerceAtLeast(0)
    }
    lastShownFirstLine = firstLineShowing
  }

  override fun draw() {
    if (!scrollAnimating && kotlin.math.abs(scrollFirstLine - firstLineShowing) > 0.01f) {
      scrollFirstLine = firstLineShowing.toFloat()
      scrollTargetLine = firstLineShowing
      lastShownFirstLine = firstLineShowing
    }
    refreshHighlight()
    refreshDiagnostics()
    refreshStructure()
    refreshLayout()
    // A fractional scroll leaves the top line partially above the editor; clip to our bounds so it
    // is cut at the top edge instead of painting over the toolbar above.
    val clipped = scrollOffset > 0.01f && clipBegin(x, y, width, height)
    try {
      super.draw()
      drawLineNumbers()
      drawStatusBar()
      drawStructureBar()
      drawScrollBar()
    } finally {
      if (clipped) clipEnd()
    }
  }

  // -----------------------------------------------------------------------------------
  // Scrollbar
  // -----------------------------------------------------------------------------------

  /** Vertical extent of the scrollbar track: the code area, excluding the status strip. */
  private fun scrollTrackBottom(): Float =
    y + (currentBackground()?.bottomHeight ?: 0f) + (if (statusBar) statusBarHeight else 0f)

  private fun scrollTrackHeight(): Float =
    (height - scrollTrackBottom() + y - (currentBackground()?.topHeight ?: 0f) -
        (if (structureBar) structureBarHeight else 0f))
      .coerceAtLeast(0f)

  /**
   * Draws the scrollbar and its knob.
   *
   * The editor scrolls by whole lines ([firstLineShowing]), so the knob position maps that offset
   * onto the track. Note the y axis grows upward while scrolling grows downward, so both the knob
   * position and the drag mapping are inverted: line 0 sits at the *top* of the track.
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
    // fraction 0 == top of the document, drawn at the top of the track.
    val fraction = (scrollFirstLine / maxScroll).coerceIn(0f, 1f)
    val knobY = trackBottom + (trackHeight - knobHeight) * (1f - fraction)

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

  /** Maps a touch y (local coordinates) onto the first visible line, top = line 0. */
  private fun scrollToTouchY(touchY: Float) {
    val trackBottom = scrollTrackBottom() - y
    val trackHeight = scrollTrackHeight()
    if (trackHeight <= 0f) return
    // Local y grows upward; flip so 0 is the top.
    val fromTop = 1f - ((touchY - trackBottom) / trackHeight).coerceIn(0f, 1f)
    val visible = linesShowing
    val maxFirst = (visibleLineCount - visible).coerceAtLeast(0)
    firstLineShowing = (fromTop * maxFirst).toInt().coerceIn(0, maxFirst)
    scrollFirstLine = firstLineShowing.toFloat()
    scrollTargetLine = firstLineShowing
    scrollAnimating = false
  }

  /**
   * Tints every line carrying a diagnostic with a translucent red band.
   *
   * Drawn from [drawText] (after the field background, before the glyphs) so the text stays
   * readable on top of the tint. The band spans the full editor width, not just the text, so a
   * short error line is still obvious in the gutter.
   */
  protected fun drawDiagnosticLines(y: Float) {
    if (!checkDiagnostics || diagnostics.isEmpty()) return
    val lineHeight = renderer.lineHeight
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)
    var drawn = false
    for (line in first until last) {
      if (!hasDiagnostic(line)) continue
      val top = y - (line - first) * lineHeight + scrollOffset
      Draw.color(ERROR_LINE)
      Draw.alpha(Draw.getColor().a * parentAlpha)
      Fill.rect(this.x + width / 2f, top - lineHeight / 2f, width, lineHeight)
      drawn = true
    }
    if (drawn) Draw.color()
  }

  /** Tints the line the running script is executing, behind the glyphs. */
  protected fun drawExecutionLine(y: Float) {
    val line = executionLine ?: return
    val first = firstLineShowing
    val visible = linesShowing
    if (line < first || line >= first + visible) return
    val lineHeight = renderer.lineHeight
    val top = y - (line - first) * lineHeight + scrollOffset
    Draw.color(EXEC_LINE)
    Draw.alpha(Draw.getColor().a * parentAlpha)
    Fill.rect(this.x + width / 2f, top - lineHeight / 2f, width, lineHeight)
    Draw.color()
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
        val gy = top - (line - first) * lineHeight + scrollOffset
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
      val color =
        when {
          hasDiagnostic(line) -> ERROR
          line == executionLine -> EXEC
          line == cursorLine -> active
          else -> normal
        }
      renderer.drawText(label, right - width, top - (line - first) * lineHeight + scrollOffset, color)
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
   * Top strip showing the enclosing code structure as a breadcrumb (`frame > ifTrue > at`).
   *
   * Drawn after `super.draw()` because the text area shifted down by [getTextY] leaves this strip
   * empty; the bar paints its own backdrop and hairline like the status bar.
   */
  protected fun drawStructureBar() {
    if (!structureBar) return

    val background = currentBackground()
    val bgLeft = background?.leftWidth ?: 0f
    val bgRight = background?.rightWidth ?: 0f
    val bgTop = background?.topHeight ?: 0f
    val barHeight = structureBarHeight
    val barLeft = x + bgLeft
    val barWidth = (width - bgLeft - bgRight).coerceAtLeast(0f)
    val barTop = y + height - bgTop
    val barBottom = barTop - barHeight

    Draw.color(language.palette.background ?: Color.black)
    Draw.alpha(Draw.getColor().a * 0.7f * parentAlpha)
    Fill.rect(barLeft + barWidth / 2f, barBottom + barHeight / 2f, barWidth, barHeight)

    Draw.color(language.palette.comment ?: Color.gray)
    Draw.alpha(Draw.getColor().a * 0.25f * parentAlpha)
    Lines.stroke(Scl.scl(1f))
    Lines.line(barLeft, barBottom, barLeft + barWidth, barBottom)

    if (structurePath.isEmpty()) {
      Draw.color()
      return
    }
    val text = structurePath.joinToString(" > ")
    val color = language.palette.comment ?: Color.lightGray
    val capHeight = renderer.capHeight
    val textTop = barBottom + (barHeight + capHeight) / 2f
    val usable = barWidth - GUTTER_PADDING * 2f
    val fitted =
      if (renderer.measureText(text) <= usable) text
      else fitStatusText(text, usable)
    renderer.drawText(fitted, barLeft + GUTTER_PADDING, textTop, color)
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
    val execLine = executionLine
    val info =
      buildString {
        append("Ln ").append(row).append(", Col ").append(column)
        append("   ").append(languageTag)
        append("   ").append(text.length).append(" chars")
        if (execLine != null) append("   运行 Ln ").append(execLine + 1)
      }

    // Vertically centre the glyphs in the strip: cap tops sit half the leftover space down.
    val capHeight = renderer.capHeight
    val textTop = barBottom + (barHeight + capHeight) / 2f
    renderer.drawText(info, barLeft + GUTTER_PADDING, textTop, color)

    // Error count sits on the right edge, with the active line's message just left of it.
    val countText = if (diagnostics.isEmpty()) "0 errors" else "${diagnostics.size} errors"
    val countWidth = renderer.measureText(countText)
    val right = barLeft + barWidth - GUTTER_PADDING
    val countLeft = right - countWidth
    renderer.drawText(countText, countLeft, textTop, if (diagnostics.isEmpty()) color else ERROR)

    // The active line's diagnostic wins; otherwise show the first problem in the buffer.
    diagnosticFor(cursorLine)?.let { diagnostic ->
      val message = "! " + diagnostic.message
      val infoWidth = renderer.measureText(info)
      val available = countLeft - Scl.scl(10f) - (barLeft + GUTTER_PADDING + infoWidth) - Scl.scl(8f)
      if (available > Scl.scl(20f)) {
        val fitted = fitStatusText(message, available)
        val messageWidth = renderer.measureText(fitted)
        renderer.drawText(fitted, countLeft - Scl.scl(10f) - messageWidth, textTop, ERROR)
      }
    }
    Draw.color()
  }

  /** 1-based line and column of the caret, for the status bar. */
  protected fun cursorRowColumn(): Pair<Int, Int> {
    val row = cursorLine + 1
    val column = (cursor - lineStart(cursorLine)).coerceAtLeast(0) + 1
    return row to column
  }

  /** Trims [text] with a trailing ellipsis so it fits within [maxWidth] in the status bar. */
  private fun fitStatusText(text: String, maxWidth: Float): String {
    if (renderer.measureText(text) <= maxWidth) return text
    var end = text.length
    while (end > 1 && renderer.measureText(text.substring(0, end) + "…") > maxWidth) end--
    return text.substring(0, end).trimEnd() + "…"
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
    // Runs after the background and before the glyphs, the only correct slots for the tint and guides.
    drawDiagnosticLines(y)
    drawExecutionLine(y)
    drawIndentGuides()

    val shifted = x + gutterWidth
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      drawWithArcFont(font, shifted, y)
      drawDiagnosticInline(shifted, y)
      return
    }
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)
    r.draw(layout, shifted, y + scrollOffset, first, last)
    drawDiagnosticInline(shifted, y)
  }

  /**
   * Draws a short diagnostic message inline at the end of each visible error line.
   *
   * The full message is available in the hover tip; this only marks the line with a compact,
   * truncated hint so the error is visible without moving the pointer. [x] is the text origin
   * (already past the gutter), [y] the cap top of the first visible line.
   */
  protected fun drawDiagnosticInline(x: Float, y: Float) {
    if (!checkDiagnostics || diagnostics.isEmpty()) return
    val lineHeight = renderer.lineHeight
    val first = firstLineShowing
    val last = (first + linesShowing).coerceAtMost(visibleLineCount)
    val rightLimit = this.x + width - GUTTER_PADDING
    for (line in first until last) {
      val diagnostic = diagnostics.firstOrNull { it.line == line } ?: continue
      val lineWidth = renderer.measureText(text.substring(lineStart(line), lineEnd(line)))
      val startX = x + lineWidth + Scl.scl(14f)
      val available = rightLimit - startX
      if (available <= Scl.scl(16f)) continue
      val label = "! " + diagnostic.message
      val fitted = fitStatusText(label, available)
      val top = y - (line - first) * lineHeight + scrollOffset
      renderer.drawText(fitted, startX, top, ERROR)
    }
    Draw.color()
  }

  /** arc bitmap-font path, with per-character highlight colors from the token list. */
  private fun drawWithArcFont(font: Font, x: Float, y: Float) {
    val had = font.data.markupEnabled
    font.data.markupEnabled = false
    try {
      val colors = tokens
      if (colors.isEmpty()) {
        var offsetY = scrollOffset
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
      var offsetY = scrollOffset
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
   *
   * `TextAreaListener.setCursorPosition` already subtracted the background's left padding before
   * calling this, so only the gutter is removed here — subtracting `leftWidth` again shifted every
   * click right by one padding width.
   */
  override fun letterUnderCursor(x: Float): Int {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) return super.letterUnderCursor(x - gutterWidth)

    val localX = x - gutterWidth
    val column = r.columnAtX(layout, cursorLine, localX)
    return (lineStart(cursorLine) + column).coerceIn(0, text.length)
  }

  override fun drawCursor(cursorPatch: Drawable, font: Font, x: Float, y: Float) {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      super.drawCursor(cursorPatch, font, x + gutterWidth, y + scrollOffset)
      return
    }

    val column = (cursor - lineStart(cursorLine)).coerceAtLeast(0)
    val caretX = r.caretX(layout, cursorLine, column)
    cursorPatch.draw(
      x + gutterWidth + caretX,
      y - font.descent / 2f - (cursorLine - firstLineShowing + 1) * r.lineHeight + scrollOffset,
      cursorPatch.minWidth,
      r.lineHeight,
    )
  }

  override fun drawSelection(selection: Drawable, font: Font, x: Float, y: Float) {
    val r = renderer
    val layout = codeLayout
    if (r is ArcCodeTextRenderer || layout == null) {
      super.drawSelection(selection, font, x + gutterWidth, y + scrollOffset)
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
        y - r.lineHeight - font.descent - (line - first) * r.lineHeight + scrollOffset,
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

  /**
   * Overlay list of completion candidates, shaped like an editor's autocomplete popup.
   *
   * Rows show a coloured kind badge, the label and a dim detail column; the highlighted row has a
   * full-width background. The widget is a [ScrollPane] around a [Table], anchored above or below
   * the caret depending on the space left in the scene, and never wider than the scene.
   *
   * It is a separate actor in the scene rather than a child of the editor, so it is not clipped by
   * the editor's scroll region and can hang over its edge. The editor keeps keyboard focus the
   * whole time: navigation and acceptance are handled in [PCodeArea]'s capture listener, so the
   * popup itself is only a view.
   */
  private class CompletionPopup(
    private val owner: PCodeArea,
    val items: List<CodeCompletion>,
    private val onPick: (CodeCompletion) -> Unit,
  ) {
    /** Index into [items] of the highlighted candidate. */
    var selected: Int = items.indexOfFirst { it.preselect }.let { if (it < 0) 0 else it }
      private set

    private var root: Table? = null
    private var detail: Table? = null
    private val rowTables = ArrayList<Table>(items.size)
    private var rows: Table? = null
    private var pane: ScrollPane? = null
    private var stage: Scene? = null

    fun show(): Boolean {
      val scene = owner.scene ?: return false
      stage = scene

      val list = Table()
      rows = list
      for (index in items.indices) rowTables += addRow(list, index, items[index])

      val scroll =
        ScrollPane(list, Styles.noBarPane).apply {
          setScrollingDisabled(true, false)
          setFadeScrollBars(false)
          setOverscroll(false, false)
          setClip(true)
        }
      pane = scroll

      val popup =
        Table(Styles.black8).apply {
          // `enabled`, not `childrenOnly`: a click on the popup's padding must not fall through
          // to the editor behind it and move the caret.
          touchable = Touchable.enabled
          // Table.margin and Cell.height already apply the scale factor.
          margin(3f)
          // A fixed row-area height makes the pane scroll once more than MAX_ROWS are offered.
          add(scroll).growX().height(visibleRows() * ROW_HEIGHT_DP)
        }
      root = popup

      popup.pack()
      scene.add(popup)
      // The popup and its detail tip are siblings of the editor's floating dialog, which calls
      // `toFront()` every frame; pin them on top so the dialog cannot cover them. The tip is
      // registered after the popup so, when they overlap, the tip stays above the list.
      (scene as? peroxicore.scene.POCScene)?.addKeepOnTop(popup)
      val tip = buildDetail()
      detail = tip
      if (tip != null) {
        scene.add(tip)
        (scene as? peroxicore.scene.POCScene)?.addKeepOnTop(tip)
      }
      position()
      applySelectionBackground()
      scrollToSelected()
      refreshDetail()
      return true
    }

    /** Moves the highlight by [delta] rows (wrapping) and keeps it visible. */
    fun move(delta: Int) {
      if (items.isEmpty()) return
      select(Math.floorMod(selected + delta, items.size))
      scrollToSelected()
    }

    /** Highlights [index] and updates the detail tip. */
    private fun select(index: Int) {
      if (index !in items.indices || index == selected) return
      rowTables.getOrNull(selected)?.background(null)
      selected = index
      applySelectionBackground()
      refreshDetail()
    }

    /** The highlighted candidate, or `null` when the popup holds nothing. */
    fun selectedItem(): CodeCompletion? = items.getOrNull(selected)

    fun hide() {
      // The editor keeps keyboard focus; the popup is only a sibling in the scene.
      val keepScene = stage as? peroxicore.scene.POCScene
      val popup = root
      val tip = detail
      if (popup != null) {
        keepScene?.removeKeepOnTop(popup)
        popup.remove()
      }
      if (tip != null) {
        keepScene?.removeKeepOnTop(tip)
        tip.remove()
      }
      root = null
      detail = null
      rows = null
      pane = null
      stage = null
      rowTables.clear()
    }

    private fun addRow(list: Table, index: Int, item: CodeCompletion): Table {
      val row =
        Table().apply {
          touchable = Touchable.enabled
          // Clicking a row accepts it without moving keyboard focus off the editor.
          clicked { onPick(item) }
          // Hovering a row makes it the current candidate, so the floating detail follows the
          // mouse as well as the keyboard.
          hovered { select(index) }
        }

      row.add(item.kind.badge.toString()).color(kindColor(item.kind)).padLeft(7f).padRight(7f)
      row.add(item.label).left().growX().padRight(14f)
      if (item.detail.isNotEmpty()) {
        row.add(item.detail).color(Color.lightGray).right().padRight(7f)
      }

      list.add(row).growX().height(ROW_HEIGHT_DP).row()
      return row
    }

    /** Builds the floating detail tip; null when no candidate carries extra information. */
    private fun buildDetail(): Table? {
      if (items.none { it.hasDetail }) return null
      return Table(Styles.black8).apply {
        touchable = Touchable.disabled
        margin(4f)
        left()
        visible = false
      }
    }

    private val CodeCompletion.hasDetail: Boolean
      get() = detail.isNotEmpty() || documentation.isNotEmpty() || text != label

    /** Fills the detail tip for the highlighted candidate and shows/hides it accordingly. */
    private fun refreshDetail() {
      val tip = detail ?: return
      val item = selectedItem()
      tip.clearChildren()
      if (item == null || !item.hasDetail) {
        tip.visible = false
        return
      }
      tip.add(item.label).color(kindColor(item.kind)).left().row()
      if (item.detail.isNotEmpty()) {
        tip.add(item.detail).color(Color.lightGray).left().wrap().width(TOOLTIP_WIDTH_DP).row()
      }
      if (item.documentation.isNotEmpty()) {
        tip.add(item.documentation).color(Color.white).left().wrap().width(TOOLTIP_WIDTH_DP).row()
      }
      if (item.text != item.label) {
        tip.add(item.text).color(Color.lightGray).left().wrap().width(TOOLTIP_WIDTH_DP).row()
      }
      tip.visible = true
      tip.pack()
      positionDetail()
    }

    /** Paints the highlighted row only, leaving the others transparent. */
    private fun applySelectionBackground() {
      rowTables.getOrNull(selected)?.background(Styles.flatDown)
    }

    private fun visibleRows(): Int = items.size.coerceAtMost(MAX_ROWS)

    private fun scrollToSelected() {
      val scroll = pane ?: return
      val list = rows ?: return
      // Lay the pane (and therefore the list) out first, so the list has a real height.
      scroll.validate()
      list.validate()
      // Widget-local y grows upward from the list's bottom, so the selected row's box starts at
      // `(count - 1 - selected) * ROW_HEIGHT`. Non-centred scrolling only moves when the row is
      // actually out of view, which keeps the list steady while browsing.
      val bottom = (items.size - 1 - selected) * ROW_HEIGHT
      scroll.scrollTo(0f, bottom, 1f, ROW_HEIGHT, false, false)
    }

    /** Anchors the popup under the caret, flipping above it when there is no room below. */
    private fun position() {
      val popup = root ?: return
      val scene = stage ?: return
      val caret = owner.localToStageCoordinates(Tmp.v1.set(owner.cursorX, owner.height - owner.cursorY))
      val maxWidth = (scene.width - Scl.scl(8f)).coerceAtLeast(Scl.scl(120f))
      val width = popup.width.coerceAtLeast(Scl.scl(160f)).coerceAtMost(maxWidth)
      if (popup.width != width) {
        popup.setWidth(width)
        popup.validate()
      }

      val x = caret.x.coerceIn(Scl.scl(4f), (scene.width - width - Scl.scl(4f)).coerceAtLeast(Scl.scl(4f)))
      val below = caret.y - popup.height
      val y = if (below >= 0f) below else caret.y + owner.renderer.lineHeight
      popup.setPosition(x, y)
    }

    /**
     * Places the detail tip beside the list: to its right if that fits, otherwise to its left,
     * and clamped inside the scene vertically.
     */
    private fun positionDetail() {
      val tip = detail ?: return
      val popup = root ?: return
      val scene = stage ?: return
      if (!tip.visible) return
      val gap = Scl.scl(4f)
      val right = popup.x + popup.width + gap
      val x =
        if (right + tip.width <= scene.width - gap) right
        else (popup.x - gap - tip.width).coerceAtLeast(gap)
      val y = popup.y.coerceIn(gap, (scene.height - tip.height - gap).coerceAtLeast(gap))
      tip.setPosition(x, y)
    }

    private fun kindColor(kind: CodeCompletionKind): Color =
      when (kind) {
        CodeCompletionKind.FUNCTION -> Color.valueOf("7aa2f7ff")
        CodeCompletionKind.VARIABLE -> Color.valueOf("a9b1d6ff")
        CodeCompletionKind.FIELD -> Color.valueOf("7dcfffff")
        CodeCompletionKind.CLASS -> Color.valueOf("ff9e64ff")
        CodeCompletionKind.KEYWORD -> Color.valueOf("bb9af7ff")
        CodeCompletionKind.MODULE -> Color.valueOf("9ece6aff")
        CodeCompletionKind.SNIPPET -> Color.valueOf("ffd37fff")
        CodeCompletionKind.TEXT -> Color.white
      }

    private companion object {
      /** Rows drawn at most before the list scrolls. */
      const val MAX_ROWS = 10

      /** Height of one row in unscaled units; `Cell.height` applies the scale factor. */
      const val ROW_HEIGHT_DP = 24f

      /** Height of one row in screen units, for scroll math. */
      val ROW_HEIGHT: Float = Scl.scl(ROW_HEIGHT_DP)

      /** Width of the hover tip's wrapped text; [Cell.wrap] uses it as the label's line width. */
      const val TOOLTIP_WIDTH_DP = 280f
    }
  }

  companion object {
    /** Single daemon worker for debounced [CodeLanguage.diagnostics] passes. */
    private val diagnosticsExecutor: ScheduledExecutorService =
      Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "peroxicore-diagnostics").apply { isDaemon = true }
      }

    /** Horizontal padding inside the line-number gutter, and between gutter and code. */
    private const val GUTTER_PADDING = 8f

    /** Opaque red used for error line numbers and status-bar messages. */
    private val ERROR: Color = Color.valueOf("ff5555ff")

    /** Translucent red band painted behind a line with a diagnostic. */
    private val ERROR_LINE: Color = Color.valueOf("ff555538")

    /** Opaque accent used for the line number of the statement currently executing. */
    private val EXEC: Color = Color.valueOf("7aa2f7ff")

    /** Translucent accent band painted behind the statement currently executing. */
    private val EXEC_LINE: Color = Color.valueOf("7aa2f738")

    /** Wrap width of the hover diagnostic tip, in unscaled units. */
    private const val DIAGNOSTIC_TIP_WIDTH_DP = 260f

    /** Edits closer together than this are merged into one undo step. */
    private const val UNDO_COALESCE_MS = 750L

    /**
     * Keys that move the caret, so an open completion list no longer matches the text at the
     * caret and has to be dismissed. `Up`/`Down`/`PageUp`/`PageDown` are absent: they navigate
     * the list instead (see [handleCompletionNavigation]).
     */
    private val completionCancelKeys: Set<KeyCode> =
      setOf(KeyCode.left, KeyCode.right, KeyCode.home, KeyCode.end)

    /** Rows moved by `PageUp`/`PageDown` while the completion popup is open. */
    private const val COMPLETION_PAGE = 6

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
      if (text.isEmpty()) return out
      val closers = pairs.values.toSet()
      var depth = 0
      // Tokens are sorted and non-overlapping, so advance one cursor instead of rescanning the
      // list per character (the old linear scan per character was O(text * tokens)).
      var tokenIndex = 0
      val tokenCount = tokens.size
      for (i in text.indices) {
        while (tokenIndex < tokenCount && tokens[tokenIndex].end <= i) tokenIndex++
        if (tokenIndex < tokenCount) {
          val token = tokens[tokenIndex]
          if (token.start <= i && i < token.end &&
            (token.type == CodeTokenType.STRING || token.type == CodeTokenType.COMMENT)
          ) {
            continue
          }
        }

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
