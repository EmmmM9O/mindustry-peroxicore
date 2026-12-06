package peroxicore.parsers

import org.antlr.v4.kotlinruntime.*

/**
 * Port of the `JavaScriptLexerBase` that ships with the grammar in `tmp/javascript`.
 *
 * The grammar embeds calls to this class because two things cannot be decided by a pure lexer:
 *
 * - a `/` starts a regular expression or is a division depending on the previous token
 *   ([IsRegexPossible], backed by [lastToken]);
 * - `}` closes a `${ ... }` interpolation or a plain block, which needs the brace depth at the
 *   time the template was opened ([IsInTemplateString] and the `Process*Brace` hooks).
 *
 * Strict mode is not tracked: the token types it switches (`StrictLet` / `NonStrictLet` and the
 * future reserved words) are all highlighted as keywords either way, so [IsStrictMode] stays
 * `false` and `ProcessStringLiteral` is a no-op.
 */
abstract class JavaScriptLexerBase(input: CharStream) : Lexer(input) {

  /** Last token kept for lookbehind; hidden tokens are skipped so `IsRegexPossible` sees code. */
  private var lastToken: Token? = null

  private var currentDepth = 0

  private val templateDepthStack = ArrayDeque<Int>()

  /** `true` before any token was produced, so a leading `#!` is a hashbang. */
  fun IsStartOfFile(): Boolean = lastToken == null

  /** Grammar-compatible name; strict mode is deliberately not modelled here. */
  fun IsStrictMode(): Boolean = false

  /** `true` when the lexer is at the brace depth where the innermost template opened. */
  fun IsInTemplateString(): Boolean =
    templateDepthStack.isNotEmpty() && templateDepthStack.last() == currentDepth

  override fun nextToken(): Token {
    val next = super.nextToken()
    if (!next.isHiddenForLookbehind()) lastToken = next
    return next
  }

  fun ProcessOpenBrace() {
    currentDepth++
  }

  fun ProcessCloseBrace() {
    currentDepth--
  }

  fun ProcessTemplateOpenBrace() {
    currentDepth++
    templateDepthStack.addLast(currentDepth)
  }

  fun ProcessTemplateCloseBrace() {
    if (templateDepthStack.isNotEmpty()) templateDepthStack.removeLast()
    currentDepth--
  }

  /** Strict-mode detection hook from the grammar; not needed for highlighting. */
  fun ProcessStringLiteral() {}

  /**
   * Whether a `/` at this point can start a regular expression.
   *
   * After a value (identifier, literal, closing bracket, `++`/`--`) a slash is division,
   * everywhere else a regex literal is possible.
   */
  fun IsRegexPossible(): Boolean =
    when (lastToken?.type) {
      null -> true
      JavaScriptLexer.Tokens.Identifier,
      JavaScriptLexer.Tokens.NullLiteral,
      JavaScriptLexer.Tokens.BooleanLiteral,
      JavaScriptLexer.Tokens.This,
      JavaScriptLexer.Tokens.CloseBracket,
      JavaScriptLexer.Tokens.CloseParen,
      JavaScriptLexer.Tokens.OctalIntegerLiteral,
      JavaScriptLexer.Tokens.DecimalLiteral,
      JavaScriptLexer.Tokens.HexIntegerLiteral,
      JavaScriptLexer.Tokens.StringLiteral,
      JavaScriptLexer.Tokens.PlusPlus,
      JavaScriptLexer.Tokens.MinusMinus -> false
      else -> true
    }

  /**
   * Tokens that must not become [lastToken]: whitespace, line terminators, comments and the
   * outdated markup comments. They all sit on the hidden channel in the Java implementation.
   */
  private fun Token.isHiddenForLookbehind(): Boolean =
    type == JavaScriptLexer.Tokens.WhiteSpaces ||
      type == JavaScriptLexer.Tokens.LineTerminator ||
      type == JavaScriptLexer.Tokens.MultiLineComment ||
      type == JavaScriptLexer.Tokens.SingleLineComment ||
      type == JavaScriptLexer.Tokens.HtmlComment ||
      type == JavaScriptLexer.Tokens.CDataComment
}
