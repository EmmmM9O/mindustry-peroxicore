package peroxicore.ciallo

import org.antlr.v4.kotlinruntime.*
import peroxicore.parsers.*
import peroxicore.ui.*

/**
 * Basic syntax diagnostics for Ciallo, for the code editor's error display.
 *
 * Runs the lexer and parser only (never the interpreter), collecting the first syntax problem
 * each rule reports instead of throwing. This catches malformed tokens, unmatched brackets and
 * incomplete expressions — structural problems a script fails to parse with — while avoiding
 * runtime checks such as undefined variables or duplicate `mount`s, which depend on execution.
 *
 * Parsing stops after the first few errors so a wildly broken buffer stays cheap and does not
 * flood the gutter with cascading follow-up errors.
 */
object CialloDiagnostics : CodeDiagnostics {
  override fun diagnose(code: String): List<CodeDiagnostic> {
    if (code.isBlank()) return emptyList()

    val problems = ArrayList<CodeDiagnostic>()
    val collector = object : BaseErrorListener() {
      override fun syntaxError(
        recognizer: Recognizer<*, *>,
        offendingSymbol: Any?,
        line: Int,
        charPositionInLine: Int,
        msg: String,
        e: RecognitionException?,
      ) {
        if (problems.size >= MAX_PROBLEMS) return
        val diagnostic = CodeDiagnostic((line - 1).coerceAtLeast(0), charPositionInLine.coerceAtLeast(0), msg)
        if (problems.none { it.line == diagnostic.line && it.column == diagnostic.column }) {
          problems += diagnostic
        }
      }
    }

    try {
      val lexer = CialloLexer(CharStreams.fromString(code, "<diagnostics>"))
      lexer.removeErrorListeners()
      lexer.addErrorListener(collector)

      val parser = CialloParser(CommonTokenStream(lexer))
      parser.removeErrorListeners()
      parser.addErrorListener(collector)
      // The default error strategy already recovers to report more than one problem; catch
      // anything unexpected so a malformed buffer never breaks drawing.
      parser.program()
    } catch (_: Throwable) {
      // Even a failed parse has already reported what it could; the list is the useful output.
    }

    return problems.sortedWith(compareBy({ it.line }, { it.column }))
  }

  /** At most this many diagnostics per check; enough to point at the broken area without noise. */
  private const val MAX_PROBLEMS = 20
}
