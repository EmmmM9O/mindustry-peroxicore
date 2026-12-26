package peroxicore.ciallo

import org.antlr.v4.kotlinruntime.*
import peroxicore.parsers.*
import peroxicore.ui.*

/**
 * Breadcrumb-style structure for Ciallo source: the chain of enclosing blocks and the statement
 * head on the queried line, e.g. `frame > ifTrue > at`.
 *
 * Works on the token stream only, so it is cheap and still gives a reasonable answer for
 * incomplete or invalid code: unclosed blocks simply stay on the stack, stray closers are
 * ignored. Tokens are consumed straight from the lexer and scanning stops once the requested line
 * has been captured, so editing near the top of a long file does not lex the whole buffer.
 */
object CialloStructure : CodeStructure {
  override fun structureAt(code: String, line: Int): List<String> {
    if (code.isEmpty()) return emptyList()
    val target = line.coerceAtLeast(0)
    val stack = ArrayList<String>()
    var resultStack: List<String>? = null
    var resultHead: String? = null
    var statementHead: String? = null
    var atStatementStart = true
    var paren = 0
    var bracket = 0
    var lineIndex = 0
    var lineHead: String? = null

    fun capture() {
      if (lineIndex == target && resultStack == null) {
        resultStack = stack.toList()
        resultHead = lineHead
      }
    }

    /** Moves [lineIndex] up to [tokenLine], capturing the requested line on the way. */
    fun advanceTo(tokenLine: Int): Boolean {
      while (lineIndex < tokenLine) {
        capture()
        if (resultStack != null && lineIndex >= target) return false
        lineIndex++
        lineHead = null
        if (paren == 0 && bracket == 0) {
          statementHead = null
          atStatementStart = true
        }
      }
      return true
    }

    try {
      val lexer = CialloLexer(CharStreams.fromString(code, "<structure>"))
      lexer.removeErrorListeners()
      var token: Token = lexer.nextToken()
      while (token.type != Token.EOF) {
        val type = token.type
        val tokenLine = (token.line - 1).coerceAtLeast(0)
        if (tokenLine > lineIndex && !advanceTo(tokenLine)) break

        var advanced = false
        when (type) {
          CialloLexer.Tokens.LINE_COMMENT,
          CialloLexer.Tokens.BLOCK_COMMENT -> Unit
          CialloLexer.Tokens.NEWLINE -> {
            // The line boundary is handled when the next line's first token arrives.
          }
          CialloLexer.Tokens.IDENTIFIER -> {
            if (atStatementStart && paren == 0 && bracket == 0 && statementHead == null) {
              statementHead = token.text ?: ""
              lineHead = statementHead
            }
            atStatementStart = false
          }
          CialloLexer.Tokens.AT -> {
            if (atStatementStart && paren == 0 && bracket == 0 && statementHead == null) {
              // A name literal starts the statement: `@x local 1`. Consume the name token right
              // away so the loop does not classify it as a statement head of its own.
              token = lexer.nextToken()
              advanced = true
              val name = if (token.type == CialloLexer.Tokens.IDENTIFIER) token.text ?: "" else ""
              statementHead = "@" + name
              lineHead = statementHead
            }
            atStatementStart = false
          }
          CialloLexer.Tokens.LBRACE -> {
            stack += statementHead ?: "{"
            statementHead = null
            atStatementStart = true
            paren = 0
            bracket = 0
          }
          CialloLexer.Tokens.RBRACE -> {
            if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex)
            statementHead = null
            atStatementStart = true
            paren = 0
            bracket = 0
          }
          CialloLexer.Tokens.LPAREN -> {
            paren++
            atStatementStart = false
          }
          CialloLexer.Tokens.RPAREN -> {
            if (paren > 0) paren--
            atStatementStart = false
          }
          CialloLexer.Tokens.LBRACKET -> {
            bracket++
            atStatementStart = false
          }
          CialloLexer.Tokens.RBRACKET -> {
            if (bracket > 0) bracket--
            atStatementStart = false
          }
          else -> atStatementStart = false
        }
        if (!advanced) token = lexer.nextToken()
      }
    } catch (_: Throwable) {
      // Lexing errors on partial input simply end the scan with what was collected so far.
    }

    if (resultStack == null) capture()

    val result = ArrayList<String>()
    resultStack?.let { result += it }
    resultHead?.let { head ->
      if (result.lastOrNull() != head) result += head
    }
    return result
  }
}
