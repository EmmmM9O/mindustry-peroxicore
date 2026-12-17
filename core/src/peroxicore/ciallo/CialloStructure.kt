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
 * ignored.
 */
object CialloStructure : CodeStructure {
  override fun structureAt(code: String, line: Int): List<String> {
    if (code.isEmpty()) return emptyList()
    val tokens = lex(code)
    val maxLine = code.count { it == '\n' }
    val stack = ArrayList<String>()
    val snapshots = ArrayList<List<String>>()
    val heads = HashMap<Int, String>()
    var statementHead: String? = null
    var atStatementStart = true
    var paren = 0
    var bracket = 0
    var lineIndex = 0
    var lineHead: String? = null

    fun flushUntil(targetLine: Int) {
      while (lineIndex < targetLine) {
        snapshots += stack.toList()
        if (lineHead != null) heads[lineIndex] = lineHead!!
        lineIndex++
        lineHead = null
        if (paren == 0 && bracket == 0) {
          statementHead = null
          atStatementStart = true
        }
      }
    }

    for (i in tokens.indices) {
      val token = tokens[i]
      val tokenLine = (tokenLine(token) - 1).coerceAtLeast(0)
      if (tokenLine > lineIndex) flushUntil(tokenLine)

      when (token.type) {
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
            // A name literal starts the statement: `@x local 1`.
            val next = tokens.getOrNull(i + 1)
            val name = if (next != null && next.type == CialloLexer.Tokens.IDENTIFIER) next.text ?: "" else ""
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
    }

    while (lineIndex <= maxLine) {
      snapshots += stack.toList()
      if (lineHead != null) heads[lineIndex] = lineHead!!
      lineIndex++
      lineHead = null
    }

    val target = line.coerceIn(0, snapshots.lastIndex.coerceAtLeast(0))
    val result = ArrayList<String>()
    snapshots.getOrNull(target)?.let { result += it }
    heads[target]?.let { head ->
      if (result.lastOrNull() != head) result += head
    }
    return result
  }

  private fun tokenLine(token: Token): Int = token.line

  /** Token stream without comments; keeps identifiers and punctuation needed for nesting. */
  private fun lex(code: String): List<Token> {
    return try {
      val lexer = CialloLexer(CharStreams.fromString(code, "<structure>"))
      lexer.removeErrorListeners()
      val out = ArrayList<Token>()
      var token = lexer.nextToken()
      while (token.type != Token.EOF) {
        if (token.type != CialloLexer.Tokens.LINE_COMMENT && token.type != CialloLexer.Tokens.BLOCK_COMMENT) {
          out += token
        }
        token = lexer.nextToken()
      }
      out
    } catch (_: Throwable) {
      emptyList()
    }
  }
}
