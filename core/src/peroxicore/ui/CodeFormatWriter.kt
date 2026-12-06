package peroxicore.ui

/**
 * Line/indent accumulator shared by [CodeFormatter] implementations.
 *
 * It never inspects the tokens: callers decide when to write a token ([write]), when to force a
 * line break ([newline]) and when to change the indent level. [finish] normalizes leading and
 * trailing whitespace and applies [FormatterConfig.trailingNewline].
 */
internal class CodeFormatWriter(
  private val config: FormatterConfig,
) {
  private val builder = StringBuilder()
  private var indent = 0
  private var atLineStart = true
  private var trailingNewlines = 0

  /** Whether the next [write] will start a line (used to suppress leading spaces). */
  val isAtLineStart: Boolean
    get() = atLineStart

  /** Largest run of blank lines this writer may emit. */
  val maxBlankLines: Int
    get() = config.maxBlankLines

  private val newline: String
    get() = config.newline

  fun indentMore() {
    indent++
  }

  fun indentLess() {
    if (indent > 0) indent--
  }

  /**
   * Ensures [count] line breaks are pending; never shrinks what is already there, so repeated
   * calls are idempotent.
   */
  fun newline(count: Int = 1) {
    val target = count.coerceAtLeast(1)
    while (trailingNewlines < target) {
      builder.append(newline)
      trailingNewlines++
    }
    atLineStart = true
  }

  fun write(text: String, spaceBefore: Boolean = false) {
    if (text.isEmpty()) return

    if (atLineStart) {
      repeat(indent) { builder.append(config.indentUnit) }
      atLineStart = false
      trailingNewlines = 0
    } else if (spaceBefore) {
      builder.append(' ')
    }

    builder.append(text)
    updateLineState()
  }

  /**
   * Writes a multi-line block comment, de-indenting continuation lines by their common indent so
   * the comment keeps its own internal alignment.
   */
  fun writeBlockComment(text: String) {
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    val minIndent =
      lines.drop(1)
        .filter { it.isNotBlank() }
        .map { line -> line.takeWhile { it == ' ' || it == '\t' }.length }
        .minOrNull() ?: 0

    for ((lineIndex, line) in lines.withIndex()) {
      val content =
        if (lineIndex == 0) line.trimEnd()
        else line.drop(minIndent).trimEnd()

      if (content.isNotEmpty()) {
        write(content)
      } else {
        newline()
      }

      if (lineIndex != lines.lastIndex) {
        newline()
      }
    }
  }

  /**
   * Appends [text] verbatim, normalizing embedded line breaks to [FormatterConfig.newline].
   *
   * Used for tokens whose inner layout must not be touched (template literals), so no spacing
   * rules are applied.
   */
  fun writeRaw(text: String, spaceBefore: Boolean = false) {
    if (text.isEmpty()) return
    if (atLineStart) {
      repeat(indent) { builder.append(config.indentUnit) }
      atLineStart = false
    } else if (spaceBefore) {
      builder.append(' ')
    }
    builder.append(text.replace("\r\n", "\n").replace('\r', '\n').replace("\n", newline))
    updateLineState()
  }

  /** Pops one trailing space, if any; used before a closing delimiter. Returns whether it did. */
  fun trimTrailingSpace(): Boolean {
    if (builder.isEmpty() || builder.last() != ' ') return false
    builder.deleteCharAt(builder.length - 1)
    return true
  }

  /** Counts trailing occurrences of the configured newline in the builder tail. */
  private fun updateLineState() {
    var end = builder.length
    var count = 0
    while (end >= newline.length && builder.regionMatches(end - newline.length, newline, 0, newline.length)) {
      end -= newline.length
      count++
    }
    trailingNewlines = count
    atLineStart = count > 0
  }

  fun finish(): String {
    val body = builder.toString().trimEnd().trimStart('\n').trimStart('\r')
    if (body.isEmpty()) return ""
    return if (config.trailingNewline) body + newline else body
  }
}
