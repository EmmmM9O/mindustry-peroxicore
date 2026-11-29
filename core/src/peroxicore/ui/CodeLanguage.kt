package peroxicore.ui

/**
 * A single completion candidate.
 *
 * @param text the text to insert
 * @param replaceStart first character to replace (inclusive, absolute offset)
 * @param replaceEnd last character to replace (exclusive, absolute offset)
 * @param detail optional one-line hint shown next to the candidate
 */
data class CodeCompletion(
  val text: String,
  val replaceStart: Int,
  val replaceEnd: Int,
  val detail: String = "",
)

/**
 * Produces completion candidates for a caret position.
 *
 * Implementations should be cheap: [PCodeArea] calls this on demand (Tab / Ctrl+Space), not per
 * frame. Return an empty list when there is nothing to offer.
 */
fun interface CodeCompleter {
  fun complete(text: String, cursor: Int): List<CodeCompletion>
}

/**
 * A [CodeCompleter] over a fixed vocabulary, replacing the identifier-like prefix at the caret.
 *
 * The prefix is the run of `[A-Za-z0-9_]`, optionally prefixed by `@` or `.` so that Ciallo-style
 * symbols (`@Blocks.duo`) complete as a whole.
 */
open class WordListCompleter(
  words: Collection<String>,
  private val caseSensitive: Boolean = true,
) : CodeCompleter {
  private val sorted = words.distinct().sorted()

  override fun complete(text: String, cursor: Int): List<CodeCompletion> {
    val caret = cursor.coerceIn(0, text.length)
    val start = prefixStart(text, caret)
    val prefix = text.substring(start, caret)
    if (prefix.isEmpty()) return emptyList()
    val needle = if (caseSensitive) prefix else prefix.lowercase()

    return sorted.asSequence()
      .filter { word ->
        val candidate = if (caseSensitive) word else word.lowercase()
        candidate.startsWith(needle) && word.length > prefix.length
      }
      .map { CodeCompletion(it, start, caret) }
      .toList()
  }

  /** Start of the identifier prefix immediately before [caret], including a leading `@`. */
  open fun prefixStart(text: String, caret: Int): Int {
    var i = caret
    while (i > 0 && (text[i - 1].isLetterOrDigit() || text[i - 1] == '_' || text[i - 1] == '.')) i--
    // A leading '@' belongs to the prefix so `@Blocks` completes as one word.
    if (i > 0 && text[i - 1] == '@') i--
    return i
  }
}

/**
 * Computes the text to insert when Enter is pressed.
 *
 * [PCodeArea] inserts the line break first and then calls this with the caret right after it, so
 * [text] always has `'\n'` at `cursor - 1`. The returned string is inserted at [cursor]; it may
 * itself contain a newline (brace auto-indent does), in which case the caret ends up after the
 * first line of the insertion.
 */
fun interface CodeIndentation {
  /**
   * @param text whole source, with the just-inserted newline at `cursor - 1`
   * @param cursor caret position, right after that newline
   * @param indentUnit one indent level as literal text
   * @param pairs bracket pairs of the language, opener to closer
   */
  fun indentFor(text: String, cursor: Int, indentUnit: String, pairs: Map<Char, Char>): String

  companion object {
    /** No automatic indentation. */
    val NONE: CodeIndentation = CodeIndentation { _, _, _, _ -> "" }

    /**
     * Brace indentation, following the usual editor behaviour:
     *
     * - copy the previous line's leading whitespace;
     * - after a line ending in an opener, add one level;
     * - if the new line would start with the matching closer of that opener, add a level and then
     *   push the closer onto its own line (`{` + Enter becomes `{`, an indented blank line, `}`);
     * - if the new line would start with any closer, remove one level.
     */
    val BRACES: CodeIndentation = CodeIndentation { text, cursor, indentUnit, pairs ->
      // Only asymmetric pairs indent. `"`/`'`/`` ` `` are their own closer, and auto-pairing leaves
      // the caret *between* them, so treating them as brackets would indent inside a plain string:
      // `print ""` + Enter must stay at column 0.
      val indentPairs = pairs.filter { (open, close) -> open != close }

      // Line the caret sits on; only its leading whitespace matters, so bail out when the caret is
      // in the middle of actual content (re-indenting mid-line would be destructive).
      val lineStart = text.lastIndexOf('\n', (cursor - 1).coerceAtLeast(0)).let {
        if (it < 0) 0 else it + 1
      }
      val beforeCaret = text.substring(lineStart, cursor.coerceIn(lineStart, text.length))
      if (beforeCaret.any { it != ' ' && it != '\t' }) return@CodeIndentation ""

      val previous = if (lineStart <= 1) "" else {
        val newline = lineStart - 1
        val start = text.lastIndexOf('\n', newline - 1).let { if (it < 0) 0 else it + 1 }
        text.substring(start, newline)
      }
      val base = previous.takeWhile { it == ' ' || it == '\t' }
      val lastChar = previous.trimEnd().lastOrNull()
      val expectedCloser = lastChar?.let { indentPairs[it] }
      val nextChar = nextNonSpace(text, cursor)

      when {
        // Opener above, caret on a brand-new empty line, closer right after it: keep the closer on
        // its own line with an indented blank line in between. Gated on an empty line so that a
        // caret already sitting inside existing indentation takes the dedent branch instead.
        expectedCloser != null && nextChar == expectedCloser && beforeCaret.isEmpty() ->
          base + indentUnit + "\n" + base

        nextChar != null && nextChar in indentPairs.values -> dedent(base, indentUnit)
        expectedCloser != null -> base + indentUnit
        else -> base
      }
    }

    /** First non-space character on the current line, or `null` at end of line/end of text. */
    private fun nextNonSpace(text: String, cursor: Int): Char? {
      var i = cursor
      while (i < text.length) {
        val c = text[i]
        if (c == '\n') return null
        if (c != ' ' && c != '\t') return c
        i++
      }
      return null
    }

    /** Removes one indent level, falling back to [base] when it does not end with one. */
    private fun dedent(base: String, indentUnit: String): String =
      if (base.endsWith(indentUnit)) base.dropLast(indentUnit.length) else base
  }
}

/**
 * Everything [PCodeArea] needs to know about a language: colors, highlighting, completion and
 * indentation. Instances are cheap value holders, so a language can be swapped at runtime.
 *
 * All three behaviours are optional: leave [highlighter] / [completer] `null` for plain text, or
 * pass [CodeIndentation.NONE] to disable auto-indent.
 */
open class CodeLanguage @JvmOverloads constructor(
  /** Display name, also used as the code block's language tag. */
  val name: String,
  val palette: CodePalette = CodePalette(),
  val highlighter: CodeHighlighter? = null,
  val completer: CodeCompleter? = null,
  val indentation: CodeIndentation = CodeIndentation.BRACES,
  /** Bracket pairs auto-closed by [PCodeArea]; openers on the left. */
  val pairs: Map<Char, Char> = DEFAULT_PAIRS,
  /** One indent level as literal text (spaces, normally). */
  val indentUnit: String = "  ",
) {
  override fun toString(): String = "CodeLanguage($name)"

  /** Copy with a different [palette]; every other behaviour is shared. */
  fun withPalette(value: CodePalette): CodeLanguage =
    CodeLanguage(
      name = name,
      palette = value,
      highlighter = highlighter,
      completer = completer,
      indentation = indentation,
      pairs = pairs,
      indentUnit = indentUnit,
    )

  companion object {
    val DEFAULT_PAIRS: Map<Char, Char> =
      mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'', '`' to '`')

    /** Kotlin: keywords/types via [KotlinCodeHighlighter], brace indentation. */
    @JvmField
    val KOTLIN: CodeLanguage = CodeLanguage(
      name = "kotlin",
      highlighter = KotlinCodeHighlighter,
    )

    /**
     * Ciallo: highlighting via `CialloCodeHighlighter`.
     *
     * Completion needs an interpreter/environment, so build it in `peroxicore.ciallo` with
     * `CialloCodeLanguage.of(environment, scope)`; this plain instance has no completer.
     */
    @JvmField
    val CIALLO: CodeLanguage = CodeLanguage(
      name = "ciallo",
      highlighter = peroxicore.ciallo.CialloCodeHighlighter,
    )

    /** Plain text: no highlighting, no completion, no auto-indent. */
    @JvmField
    val PLAIN: CodeLanguage = CodeLanguage(
      name = "",
      highlighter = null,
      completer = null,
      indentation = CodeIndentation.NONE,
      pairs = emptyMap(),
    )
  }
}
