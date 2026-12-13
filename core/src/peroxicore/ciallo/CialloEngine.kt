package peroxicore.ciallo

import org.antlr.v4.kotlinruntime.*
import peroxicore.ciallo.value.*
import peroxicore.parsers.*
import java.io.*

internal object CialloErrorListener : BaseErrorListener() {
  override fun syntaxError(
    recognizer: Recognizer<*, *>,
    offendingSymbol: Any?,
    line: Int,
    charPositionInLine: Int,
    msg: String,
    e: RecognitionException?,
  ) {
    throw CialloSyntaxException(msg, line, charPositionInLine, e)
  }
}

/**
 * Convenience entry point around the generated parser and the interpreter.
 *
 * Globals belong to [CialloEnvironment], so engines created with the same
 * environment share mounted variables; create a new environment for an isolated
 * global scope and sandbox.
 */
class CialloEngine(
  val environment: CialloEnvironment = CialloEnvironment(),
) {
  val globalScope: CialloScope get() = environment.globalScope

  /** Parses [source] without running it. Throws [CialloSyntaxException] on a grammar error. */
  fun parse(source: String, sourceName: String = "<ciallo>"): CialloParser.ProgramContext {
    val lexer = CialloLexer(CharStreams.fromString(source, sourceName))
    lexer.removeErrorListeners()
    lexer.addErrorListener(CialloErrorListener)

    val parser = CialloParser(CommonTokenStream(lexer))
    parser.removeErrorListeners()
    parser.addErrorListener(CialloErrorListener)
    return parser.program()
  }

  fun execute(source: String, sourceName: String = "<ciallo>"): CialloValue =
    CialloInterpreter(environment, globalScope).execute(parse(source, sourceName))

  /**
   * Runs an already-parsed [program] in [scope] instead of the global scope.
   *
   * Hosts that execute a script against a block-scoped surface (Ponder scenes define their
   * timeline functions in a [peroxicore.ciallo.host.CialloNatives] backing) parse once and run
   * here; blocks the program creates keep [scope] as their closure, so they can be replayed later.
   *
   * @param globalScope the scope `mount` writes into and lookups fall back to. Defaults to the
   *   environment's global scope; pass [CialloScope.isolated] to keep one round's mounts private.
   */
  fun executeInScope(
    program: CialloParser.ProgramContext,
    scope: CialloScope,
    globalScope: CialloScope = this.globalScope,
  ): CialloValue = CialloInterpreter(environment, globalScope).executeInScope(program, scope)

  fun executeFile(file: File): CialloValue = execute(file.readText(), file.name)
}
