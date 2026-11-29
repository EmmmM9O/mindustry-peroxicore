package peroxicore.ciallo

import peroxicore.ui.*

/**
 * A [CodeLanguage] for Ciallo, wired to a live [CialloEnvironment].
 *
 * Highlighting is [CialloCodeHighlighter]; completion reuses the console's [CialloCompleter], so
 * the editor offers exactly the names the interpreter will resolve (natives, free functions,
 * mounted globals, `@symbols` and members). Completion is opt-in because it needs a scope.
 */
object CialloCodeLanguage {

  /**
   * @param environment the environment whose symbols/natives should complete
   * @param scope the scope whose locals should complete (usually the engine's global scope)
   */
  fun of(
    environment: CialloEnvironment,
    scope: CialloScope = environment.globalScope,
  ): CodeLanguage {
    val completer = CialloCompleter(environment, scope)
    return CodeLanguage(
      name = "ciallo",
      highlighter = CialloCodeHighlighter,
      completer = CodeCompleter { text, cursor ->
        val start = CialloCompletionPrefix.start(text, cursor)
        val prefix = text.substring(start, cursor)
        if (prefix.isEmpty()) return@CodeCompleter emptyList()
        completer.candidatesFor(prefix).map { CodeCompletion(it, start, cursor) }
      },
      indentation = CodeIndentation.BRACES,
    )
  }
}

/**
 * Prefix detection shared by the Ciallo completer adapter.
 *
 * Ciallo names may be `@symbol.path` or `member.path`, so `.` and a leading `@` are part of the
 * prefix rather than boundaries.
 */
internal object CialloCompletionPrefix {
  fun start(text: String, caret: Int): Int {
    var i = caret.coerceIn(0, text.length)
    while (i > 0) {
      val c = text[i - 1]
      if (c.isLetterOrDigit() || c == '_' || c == '.') i-- else break
    }
    if (i > 0 && text[i - 1] == '@') i--
    return i
  }
}
