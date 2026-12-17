package peroxicore.ui

/** Semantic category of a [CodeCompletion], used by editors to pick a badge and a color. */
enum class CodeCompletionKind(val badge: Char) {
  TEXT('T'),
  VARIABLE('V'),
  FIELD('F'),
  FUNCTION('M'),
  CLASS('C'),
  KEYWORD('K'),
  MODULE('P'),
  SNIPPET('S'),
}

/**
 * One problem reported by a [CodeDiagnostics] for the editor's error display.
 *
 * Positions are 0-based like the editor's own cursor/line indices, so the UI can mark [line]
 * directly.
 */
data class CodeDiagnostic(
  val line: Int,
  val column: Int,
  val message: String,
)

/**
 * Runs a lightweight static check over source text and returns the problems to display.
 *
 * Editors never execute the script, so this is a pure function over the buffer. Implementations
 * should be quick and tolerant of incomplete code: returning an empty list means "no known
 * problems", not "compiles".
 */
fun interface CodeDiagnostics {
  fun diagnose(code: String): List<CodeDiagnostic>
}

/**
 * Computes a breadcrumb of the code structure enclosing [line] (0-based).
 *
 * Each segment is a block or statement head, e.g. `frame`, `ifTrue`, `print`; editors draw them
 * joined with `>` in a bar above the code. Returning an empty list means no structure is known.
 */
fun interface CodeStructure {
  fun structureAt(code: String, line: Int): List<String>
}

/**
 * A single completion candidate.
 *
 * [text] is what gets inserted over `[replaceStart, replaceEnd)`. [label] is what the UI shows, so
 * a template can display `log` while inserting `console.log()`. [detail] is a short hint drawn on
 * the right of the row (a signature or the template's kind); [documentation] is free-form text for
 * a detail pane.
 *
 * @param caretOffset where the caret ends up, measured from the start of [text]. Templates use it
 *   to leave the caret inside `()` or a block instead of at the very end.
 * @param preselect set on the best candidate, so the list opens with it highlighted.
 * @param sortPriority breaks ties between equally matching candidates (higher comes first).
 */
data class CodeCompletion(
  val text: String,
  val replaceStart: Int,
  val replaceEnd: Int,
  val detail: String = "",
  val label: String = text,
  val kind: CodeCompletionKind = CodeCompletionKind.TEXT,
  val documentation: String = "",
  val preselect: Boolean = false,
  val sortPriority: Int = 0,
  val caretOffset: Int = text.length,
)

/** A named insertion template (snippet), used by [DocumentWordCompleter]. */
data class CodeTemplate(
  /** Text matched and displayed. */
  val label: String,
  /** Text actually inserted. */
  val insert: String,
  val detail: String = "snippet",
  val kind: CodeCompletionKind = CodeCompletionKind.SNIPPET,
  val documentation: String = "",
  /** Caret position after insertion, measured from the start of [insert]. */
  val caretOffset: Int = insert.length,
) {
  companion object {
    /**
     * Builds a template whose caret lands between [before] and [after].
     *
     * `CodeTemplate.at("fun", "fun (", ") { }")` inserts `fun () { }` and leaves the caret inside
     * the parentheses, which is what a snippet must do — plain [CodeTemplate] would put it after
     * the closing brace.
     */
    @JvmStatic
    @JvmOverloads
    fun at(
      label: String,
      before: String,
      after: String,
      detail: String = "snippet",
      kind: CodeCompletionKind = CodeCompletionKind.SNIPPET,
      documentation: String = "",
    ): CodeTemplate =
      CodeTemplate(label, before + after, detail, kind, documentation, caretOffset = before.length)
  }
}

/**
 * A snapshot of the editor handed to a [CodeCompleter].
 *
 * [wordStart] and [prefix] use the identifier rule `[A-Za-z0-9_$]`. A completer with its own word
 * rules (Ciallo's `@symbol.path`, for example) can ignore them and scan [text] itself.
 */
class CodeCompletionContext(val text: String, val cursor: Int) {
  /** 0-based caret line. */
  val line: Int

  /** Offset of the first character of the caret line. */
  val lineStart: Int

  /** Text between [lineStart] and [cursor]. */
  val linePrefix: String

  /** 0-based caret column. */
  val column: Int

  /** Start of the identifier run that ends at [cursor]. */
  val wordStart: Int

  /** Identifier text between [wordStart] and [cursor]. */
  val prefix: String

  /** Character directly before the caret, or `null` at the very start. */
  val charBefore: Char?

  /** Whether the caret directly follows a `.` (member completion). */
  val afterDot: Boolean

  /** Whether the caret directly follows an `@` (Ciallo symbol completion). */
  val afterAt: Boolean

  init {
    val caret = cursor.coerceIn(0, text.length)
    // `caret - 1` must not be clamped to 0 here: at caret 0 there is no preceding character, and
    // `lastIndexOf('\n', 0)` would find a leading newline and put lineStart *after* the caret.
    val newline = if (caret == 0) -1 else text.lastIndexOf('\n', caret - 1)
    lineStart = if (newline < 0) 0 else newline + 1
    linePrefix = text.substring(lineStart, caret)
    column = caret - lineStart

    var currentLine = 0
    for (i in 0 until caret) if (text[i] == '\n') currentLine++
    line = currentLine

    var start = caret
    while (start > 0 && isWordChar(text[start - 1])) start--
    wordStart = start
    prefix = text.substring(start, caret)

    charBefore = if (caret > 0) text[caret - 1] else null
    afterDot = charBefore == '.'
    afterAt = charBefore == '@'
  }

  companion object {
    @JvmStatic fun of(text: String, cursor: Int): CodeCompletionContext = CodeCompletionContext(text, cursor)

    /** Identifier character rule shared by the default completers: letters, digits, `_` and `$`. */
    @JvmStatic fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() || c == '_' || c == '$'
  }
}

/**
 * Produces completion candidates for a caret position.
 *
 * Implementations should be cheap: [PCodeArea] calls this on demand (while typing, Ctrl+Space), not
 * per frame. Return an empty list when there is nothing to offer.
 *
 * The [CodeCompletionContext] overload is the richer entry point; the default implementation
 * forwards to the plain one, so a lambda-style completer only has to implement one method.
 */
fun interface CodeCompleter {
  fun complete(text: String, cursor: Int): List<CodeCompletion>

  /** @return candidates for [context]; defaults to [complete] with its text and caret. */
  fun complete(context: CodeCompletionContext): List<CodeCompletion> =
    complete(context.text, context.cursor)
}

/**
 * Ranks candidates against a typed [prefix] the way an editor lists them.
 *
 * The scale is only comparable within one ranking: a whole-string prefix scores highest, then a
 * case-insensitive prefix, then a prefix at an inner camel-case/underscore segment (`Name` in
 * `getName`). [NO_MATCH] means the candidate should not be offered.
 *
 * There is deliberately no fuzzy/subsequence matching: a candidate must contain the prefix, which
 * keeps document-word completion predictable.
 */
object CodeCompletionMatcher {
  const val NO_MATCH: Int = Int.MIN_VALUE

  @JvmStatic
  @JvmOverloads
  fun score(candidate: String, prefix: String, caseSensitive: Boolean = true): Int {
    if (prefix.isEmpty()) return 0
    if (candidate.startsWith(prefix)) return PREFIX
    if (!caseSensitive && candidate.startsWith(prefix, ignoreCase = true)) return PREFIX_IGNORE_CASE

    var i = 1
    while (i < candidate.length) {
      val prev = candidate[i - 1]
      val ch = candidate[i]
      val boundary =
        prev == '_' || prev == '$' || prev == '.' ||
          (ch.isUpperCase() && !prev.isUpperCase() && prev.isLetter())
      if (boundary && candidate.startsWith(prefix, i, ignoreCase = !caseSensitive)) return SEGMENT
      i++
    }
    return NO_MATCH
  }

  private const val PREFIX = 1000
  private const val PREFIX_IGNORE_CASE = 900
  private const val SEGMENT = 700
}

/**
 * A [CodeCompleter] over a fixed vocabulary, replacing the identifier-like prefix at the caret.
 *
 * The prefix is the run of `[A-Za-z0-9_]`, optionally prefixed by `@` or `.` so that Ciallo-style
 * symbols (`@Blocks.duo`) complete as a whole. Candidates are ordered by
 * [CodeCompletionMatcher] and the best one is marked [CodeCompletion.preselect].
 */
open class WordListCompleter(
  words: Collection<String>,
  private val caseSensitive: Boolean = true,
  private val kind: CodeCompletionKind = CodeCompletionKind.TEXT,
) : CodeCompleter {
  private val sorted = words.distinct().sorted()

  override fun complete(text: String, cursor: Int): List<CodeCompletion> {
    val caret = cursor.coerceIn(0, text.length)
    val start = prefixStart(text, caret)
    val prefix = text.substring(start, caret)
    if (prefix.isEmpty()) return emptyList()

    val ranked =
      sorted
        .asSequence()
        .filter { it.length > prefix.length }
        .map { it to CodeCompletionMatcher.score(it, prefix, caseSensitive) }
        .filter { it.second != CodeCompletionMatcher.NO_MATCH }
        .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
        .toList()

    return ranked.mapIndexed { index, entry ->
      CodeCompletion(entry.first, start, caret, kind = kind, preselect = index == 0)
    }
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
 * An IDE-style "words already in the document" completer, plus optional [templates].
 *
 * Every identifier present in the document becomes a candidate when it matches the prefix at the
 * caret; duplicates collapse and the word currently being typed is never offered to itself.
 * [templates] are offered even though they never appear in the source, carrying their own insert
 * text and [CodeTemplate.caretOffset] (so `function` can expand to `function () {\n  \n}` with the
 * caret inside the parentheses). The best match is marked [CodeCompletion.preselect] and the list
 * is ordered by [CodeCompletionMatcher].
 *
 * The prefix is only the identifier run at the caret, so completion keeps working after `.` or
 * `@`: typing `obj.na` replaces just `na` and lists document words. [keywords] (optional) are
 * offered as [CodeCompletionKind.KEYWORD] regardless of whether they occur in the document.
 */
open class DocumentWordCompleter @JvmOverloads constructor(
  private val templates: List<CodeTemplate> = emptyList(),
  private val keywords: Collection<String> = emptyList(),
  private val caseSensitive: Boolean = true,
  /** Maximum number of candidates returned for one request. */
  private val limit: Int = 50,
) : CodeCompleter {

  override fun complete(text: String, cursor: Int): List<CodeCompletion> =
    complete(CodeCompletionContext.of(text, cursor))

  override fun complete(context: CodeCompletionContext): List<CodeCompletion> {
    val caret = context.cursor.coerceIn(0, context.text.length)
    val start = context.wordStart
    val prefix = context.prefix

    // Blank prefix: templates are the only useful list. After `.`/`@` all document words are
    // members the user may want, so fall through and match them with an empty prefix.
    if (prefix.isEmpty() && !context.afterDot && !context.afterAt) {
      return rank(templates.map { it.toCompletion(start, caret) }, "")
    }

    val candidates = LinkedHashMap<String, CodeCompletion>()
    for (template in templates) {
      if (!matches(template.label, prefix)) continue
      candidates.putIfAbsent(template.label, template.toCompletion(start, caret))
    }
    for (keyword in keywords) {
      if (!matches(keyword, prefix)) continue
      candidates.putIfAbsent(
        keyword,
        CodeCompletion(keyword, start, caret, label = keyword, kind = CodeCompletionKind.KEYWORD),
      )
    }
    for (word in documentWords(context.text, caret)) {
      if (word == prefix || !matches(word, prefix)) continue
      candidates.putIfAbsent(
        word,
        CodeCompletion(word, start, caret, label = word, kind = CodeCompletionKind.VARIABLE),
      )
    }
    return rank(candidates.values.toList(), prefix)
  }

  private fun matches(candidate: String, prefix: String): Boolean =
    CodeCompletionMatcher.score(candidate, prefix, caseSensitive) != CodeCompletionMatcher.NO_MATCH

  private fun rank(items: List<CodeCompletion>, prefix: String): List<CodeCompletion> {
    val ranked =
      items
        .map { it to CodeCompletionMatcher.score(it.label, prefix, caseSensitive) }
        .filter { it.second != CodeCompletionMatcher.NO_MATCH }
        .sortedWith(
          compareByDescending<Pair<CodeCompletion, Int>> { it.second }
            .thenByDescending { it.first.sortPriority }
            .thenBy { it.first.label }
        )
        .take(limit)
        .toList()

    return ranked.mapIndexed { index, entry ->
      if (index == 0) entry.first.copy(preselect = true) else entry.first
    }
  }

  /** Identifier runs in [text], skipping the one under the caret; insertion order, deduplicated. */
  private fun documentWords(text: String, caret: Int): Collection<String> {
    val words = LinkedHashSet<String>()
    var i = 0
    while (i < text.length) {
      if (!isWordStart(text[i])) {
        i++
        continue
      }
      val start = i
      i++
      while (i < text.length && CodeCompletionContext.isWordChar(text[i])) i++
      // `caret in start..i`: the caret is inside or at the end of this token, i.e. it is the word
      // being typed right now and must not complete to itself.
      if (caret in start..i) continue
      words += text.substring(start, i)
    }
    return words
  }

  private fun isWordStart(c: Char): Boolean = c.isLetter() || c == '_' || c == '$'

  private fun CodeTemplate.toCompletion(start: Int, replaceEnd: Int): CodeCompletion =
    CodeCompletion(
      text = insert,
      replaceStart = start,
      replaceEnd = replaceEnd,
      detail = detail,
      label = label,
      kind = kind,
      documentation = documentation,
      caretOffset = caretOffset.coerceIn(0, insert.length),
    )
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
  /** Canonical-source rewriter for this language, or `null` when the editor cannot format it. */
  val formatter: CodeFormatter? = null,
  /** Static problems reporter for the editor, or `null` for languages without one. */
  val diagnostics: CodeDiagnostics? = null,
  /** Breadcrumb provider for the editor's structure bar, or `null` for languages without one. */
  val structure: CodeStructure? = null,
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
      formatter = formatter,
      diagnostics = diagnostics,
      structure = structure,
    )

  /** Copy with a different [completer]; every other behaviour is shared. */
  fun withCompleter(value: CodeCompleter?): CodeLanguage =
    CodeLanguage(
      name = name,
      palette = palette,
      highlighter = highlighter,
      completer = value,
      indentation = indentation,
      pairs = pairs,
      indentUnit = indentUnit,
      formatter = formatter,
      diagnostics = diagnostics,
      structure = structure,
    )

  /** Copy with a different [diagnostics] reporter; every other behaviour is shared. */
  fun withDiagnostics(value: CodeDiagnostics?): CodeLanguage =
    CodeLanguage(
      name = name,
      palette = palette,
      highlighter = highlighter,
      completer = completer,
      indentation = indentation,
      pairs = pairs,
      indentUnit = indentUnit,
      formatter = formatter,
      diagnostics = value,
      structure = structure,
    )

  /** Copy with a different [structure] provider; every other behaviour is shared. */
  fun withStructure(value: CodeStructure?): CodeLanguage =
    CodeLanguage(
      name = name,
      palette = palette,
      highlighter = highlighter,
      completer = completer,
      indentation = indentation,
      pairs = pairs,
      indentUnit = indentUnit,
      formatter = formatter,
      diagnostics = diagnostics,
      structure = value,
    )

  companion object {
    val DEFAULT_PAIRS: Map<Char, Char> =
      mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"', '\'' to '\'', '`' to '`')

    /** Kotlin keywords, offered by the default Kotlin completer. */
    val KOTLIN_KEYWORDS: Set<String> =
      setOf(
        "package",
        "import",
        "class",
        "interface",
        "fun",
        "object",
        "val",
        "var",
        "typealias",
        "constructor",
        "by",
        "companion",
        "init",
        "this",
        "super",
        "where",
        "if",
        "else",
        "when",
        "try",
        "catch",
        "finally",
        "for",
        "do",
        "while",
        "throw",
        "return",
        "continue",
        "break",
        "as",
        "is",
        "in",
        "out",
        "public",
        "private",
        "protected",
        "internal",
        "enum",
        "sealed",
        "annotation",
        "data",
        "inner",
        "operator",
        "inline",
        "infix",
        "external",
        "suspend",
        "override",
        "abstract",
        "final",
        "open",
        "const",
        "lateinit",
        "vararg",
      )

    /** JavaScript keywords, offered by the default JavaScript completer. */
    val JAVASCRIPT_KEYWORDS: Set<String> =
      setOf(
        "break",
        "case",
        "catch",
        "class",
        "const",
        "continue",
        "debugger",
        "default",
        "delete",
        "do",
        "else",
        "export",
        "extends",
        "finally",
        "for",
        "function",
        "if",
        "import",
        "in",
        "instanceof",
        "let",
        "new",
        "return",
        "super",
        "switch",
        "this",
        "throw",
        "try",
        "typeof",
        "var",
        "void",
        "while",
        "with",
        "yield",
        "async",
        "await",
        "static",
        "get",
        "set",
      )

    /** Kotlin snippets. */
    val KOTLIN_TEMPLATES: List<CodeTemplate> =
      listOf(
        CodeTemplate.at("fun", "fun (", ") {\n  \n}", "function"),
        CodeTemplate.at("class", "class  {", "\n  \n}", "class"),
        CodeTemplate.at("if", "if (", ") {\n  \n}", "if block"),
        CodeTemplate.at("for", "for (", ") {\n  \n}", "for loop"),
        CodeTemplate.at("when", "when (", ") {\n  \n}", "when block"),
      )

    /** JavaScript snippets. */
    val JAVASCRIPT_TEMPLATES: List<CodeTemplate> =
      listOf(
        CodeTemplate.at("function", "function (", ") {\n  \n}", "function"),
        CodeTemplate.at("arrow", "(", ") => {\n  \n}", "arrow function"),
        CodeTemplate.at("if", "if (", ") {\n  \n}", "if block"),
        CodeTemplate.at("for", "for (", ") {\n  \n}", "for loop"),
        CodeTemplate.at("log", "console.log(", ")", "console.log"),
        CodeTemplate.at("try", "try {", "\n  \n} catch (e) {\n  \n}", "try/catch"),
      )

    /** Kotlin: keywords/types via [KotlinCodeHighlighter], brace indentation, document words. */
    @JvmField
    val KOTLIN: CodeLanguage = CodeLanguage(
      name = "kotlin",
      highlighter = KotlinCodeHighlighter,
      completer = DocumentWordCompleter(KOTLIN_TEMPLATES, KOTLIN_KEYWORDS),
    )

    /** JavaScript: keywords/functions via [JavaScriptCodeHighlighter], brace indentation. */
    @JvmField
    val JAVASCRIPT: CodeLanguage = CodeLanguage(
      name = "javascript",
      highlighter = JavaScriptCodeHighlighter,
      completer = DocumentWordCompleter(JAVASCRIPT_TEMPLATES, JAVASCRIPT_KEYWORDS),
      formatter = JavaScriptFormatter,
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
      formatter = peroxicore.ciallo.CialloFormatter,
      diagnostics = peroxicore.ciallo.CialloDiagnostics,
      structure = peroxicore.ciallo.CialloStructure,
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
