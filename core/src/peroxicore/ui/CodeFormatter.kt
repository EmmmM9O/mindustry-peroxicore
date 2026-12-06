package peroxicore.ui

/** Where a block's opening brace goes relative to the statement that owns it. */
enum class BraceStyle {
  /** `if (x) {` — the brace stays on the statement's line. */
  SAME_LINE,

  /** `if (x)` then `{` on the next line. */
  NEXT_LINE,
}

/**
 * Layout options shared by every [CodeFormatter].
 *
 * Instances are immutable: pass a copy (or build a new one) when a different layout is wanted,
 * so one config can be reused by several editors/languages.
 */
data class FormatterConfig @JvmOverloads constructor(
  /** One indent level as literal text (spaces, normally). */
  val indentUnit: String = "  ",
  /** Line separator written by the formatter. */
  val newline: String = "\n",
  /** Maximum number of consecutive blank lines kept between statements. */
  val maxBlankLines: Int = 1,
  /** Brace placement for blocks (objects/arrays are always laid out by their own rules). */
  val braceStyle: BraceStyle = BraceStyle.SAME_LINE,
  /** Whether the formatted output ends with a [newline]. */
  val trailingNewline: Boolean = true,
) {
  init {
    require(indentUnit.isNotEmpty()) { "indentUnit must not be empty" }
    require(newline.isNotEmpty()) { "newline must not be empty" }
    require(maxBlankLines >= 0) { "maxBlankLines must not be negative" }
  }

  companion object {
    /** Default layout: two spaces, `\n`, at most one blank line, K&R braces, trailing newline. */
    @JvmField
    val DEFAULT: FormatterConfig = FormatterConfig()
  }
}

/**
 * Rewrites source code into a canonical layout.
 *
 * Implementations work on the language's token stream only, so formatting never changes
 * semantics: only whitespace is rewritten, comments are preserved and no token is added, removed
 * or reordered. Whether syntactically invalid source is rejected or formatted as far as it parses
 * is up to the implementation; editors catch the failure and leave the buffer untouched.
 */
interface CodeFormatter {
  fun format(code: String, config: FormatterConfig): String
}

/** Formats [code] with [FormatterConfig.DEFAULT]. */
fun CodeFormatter.format(code: String): String = format(code, FormatterConfig.DEFAULT)
