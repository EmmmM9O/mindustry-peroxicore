package peroxicore.ciallo

import peroxicore.ui.*

/**
 * A [CodeLanguage] for Ciallo, wired to a live [CialloEnvironment].
 *
 * Highlighting is [CialloCodeHighlighter]; completion is [CialloEditorCompleter], which offers the
 * names the interpreter will resolve (natives, free functions, mounted globals, `@symbols` and
 * members) plus whatever the host advertises through
 * [CialloEnvironment.hostSurface] / [CialloEnvironment.completionWords]. Completion is opt-in
 * because it needs a scope.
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
    return CodeLanguage(
      name = "ciallo",
      highlighter = CialloCodeHighlighter,
      completer = CialloEditorCompleter(environment, scope),
      indentation = CodeIndentation.BRACES,
      formatter = CialloFormatter,
      diagnostics = CialloDiagnostics,
      structure = CialloStructure,
    )
  }

  /**
   * Completion only, for a language whose highlighter/formatter the caller already picked.
   *
   * `CodeLanguage.CIALLO.withCompleter(CialloCodeLanguage.completer(environment))` keeps the plain
   * preset in sync with any future highlighting change while still completing against a live
   * environment.
   */
  fun completer(
    environment: CialloEnvironment,
    scope: CialloScope = environment.globalScope,
  ): CodeCompleter = CialloEditorCompleter(environment, scope)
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
