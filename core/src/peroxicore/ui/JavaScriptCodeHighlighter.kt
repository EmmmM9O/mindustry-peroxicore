package peroxicore.ui

import org.antlr.v4.kotlinruntime.*
import peroxicore.parsers.*

/**
 * [CodeHighlighter] for JavaScript source, driven by the generated [JavaScriptLexer].
 *
 * Only the lexer is used, so incomplete snippets still highlight; unknown characters keep the
 * default foreground color. Classification heuristics on top of plain token types:
 *
 * - an identifier after `function` is [CodeTokenType.FUNCTION];
 * - an identifier called like a function (`foo(`, `foo {`) is [CodeTokenType.FUNCTION];
 * - a member (`a.b`) or object-literal key (`{ key: ... }`) is [CodeTokenType.SYMBOL];
 * - an identifier after `class` / `extends` / `new` or with an uppercase initial (constructor
 *   reference) is [CodeTokenType.SYMBOL].
 *
 * Template literals: the `` ` `` delimiters and the text between `${ ... }` are
 * [CodeTokenType.STRING], while the interpolation content is lexed normally, so the expression
 * inside is highlighted as code.
 *
 * Color choice is left to the caller through [CodePalette]; this object only emits [CodeToken]s.
 */
object JavaScriptCodeHighlighter : CodeHighlighter {

  /** One token with whitespace-trimmed bounds. */
  private class LexToken(
    val type: Int,
    val start: Int,
    val end: Int,
    /** Whether this token participates in classification (i.e. is not whitespace/comment). */
    val significant: Boolean,
    /** First visible character, used to spot type-like (uppercase) identifiers. */
    val firstChar: Char,
  )

  override fun highlight(code: String): List<CodeToken> {
    if (code.isEmpty()) return emptyList()
    return try {
      val tokens = lex(code)
      val previous = previousSignificant(tokens)
      val next = nextSignificant(tokens)

      val out = ArrayList<CodeToken>(tokens.size)
      for (i in tokens.indices) {
        val token = tokens[i]
        if (token.type in ignoredTokens) continue

        val prevType = previous[i].takeIf { it >= 0 }?.let { tokens[it].type }
        val nextType = next[i].takeIf { it >= 0 }?.let { tokens[it].type }
        val type = classify(token, prevType, nextType)
        if (type != null) out.add(CodeToken(token.start, token.end, type))
      }
      out
    } catch (_: Exception) {
      emptyList()
    }
  }

  // -----------------------------------------------------------------------------------
  // Lexing
  // -----------------------------------------------------------------------------------

  private fun lex(code: String): List<LexToken> {
    val lexer = JavaScriptLexer(CharStreams.fromString(code, "<highlight>"))
    lexer.removeErrorListeners()
    // Token ranges come from the lexer's own indices, so recovery is harmless here.
    lexer.addErrorListener(SilentErrorListener)

    val tokens = ArrayList<LexToken>()
    var token = lexer.nextToken()
    while (token.type != Token.EOF) {
      val stop = (token.stopIndex + 1).coerceAtMost(code.length)
      var start = token.startIndex.coerceAtLeast(0)
      var end = stop

      // Template lexing can emit tokens that start or end on a blade; trim to visible chars.
      while (end > start && code[end - 1].isBlankChar()) end--
      while (start < end && code[start].isBlankChar()) start++

      if (end > start) {
        tokens.add(
          LexToken(
            type = token.type,
            start = start,
            end = end,
            significant = token.type !in ignoredTokens,
            firstChar = code[start],
          )
        )
      }
      token = lexer.nextToken()
    }
    return tokens
  }

  /** Maps each index to the previous significant token index, or -1. */
  private fun previousSignificant(tokens: List<LexToken>): IntArray {
    val out = IntArray(tokens.size) { -1 }
    var last = -1
    for (i in tokens.indices) {
      out[i] = last
      if (tokens[i].significant) last = i
    }
    return out
  }

  /** Maps each index to the next significant token index, or -1. */
  private fun nextSignificant(tokens: List<LexToken>): IntArray {
    val out = IntArray(tokens.size) { -1 }
    var last = -1
    for (i in tokens.indices.reversed()) {
      out[i] = last
      if (tokens[i].significant) last = i
    }
    return out
  }

  // -----------------------------------------------------------------------------------
  // Classification
  // -----------------------------------------------------------------------------------

  private fun classify(token: LexToken, prevType: Int?, nextType: Int?): CodeTokenType? =
    when (token.type) {
      in commentTokens -> CodeTokenType.COMMENT
      in stringTokens -> CodeTokenType.STRING
      in numberTokens -> CodeTokenType.NUMBER
      in keywordTokens -> CodeTokenType.KEYWORD
      in operatorTokens -> CodeTokenType.OPERATOR
      JavaScriptLexer.Tokens.Identifier -> classifyIdentifier(token, prevType, nextType)
      else -> null
    }

  private fun classifyIdentifier(
    token: LexToken,
    prevType: Int?,
    nextType: Int?,
  ): CodeTokenType? {
    // `function foo(...)` and `function* foo(...)`.
    if (prevType == JavaScriptLexer.Tokens.Function_) return CodeTokenType.FUNCTION

    // Constructor/class references: `class Foo`, `extends Foo`, `new Foo(...)`.
    if (prevType in typeIntroducers) return CodeTokenType.SYMBOL

    // Called like a function: `foo(...)` or `foo { ... }`.
    if (nextType == JavaScriptLexer.Tokens.OpenParen || nextType == JavaScriptLexer.Tokens.OpenBrace) {
      return CodeTokenType.FUNCTION
    }

    // Member access / optional call: `a.b`, `a?.b`.
    if (prevType == JavaScriptLexer.Tokens.Dot || prevType == JavaScriptLexer.Tokens.QuestionMarkDot) {
      return CodeTokenType.SYMBOL
    }

    // Object-literal key: `{ key: value }` or `{ a, key: value }`.
    if (
      nextType == JavaScriptLexer.Tokens.Colon &&
        (prevType == JavaScriptLexer.Tokens.OpenBrace || prevType == JavaScriptLexer.Tokens.Comma)
    ) {
      return CodeTokenType.SYMBOL
    }

    // Private class member: `#field`.
    if (prevType == JavaScriptLexer.Tokens.Hashtag) return CodeTokenType.SYMBOL

    // Constructor references by naming convention (`Array`, `Promise`).
    if (token.firstChar.isUpperCase()) return CodeTokenType.SYMBOL

    return null
  }

  private fun Char.isBlankChar(): Boolean =
    this == ' ' || this == '\t' || this == '\r' || this == '\n' || this == '\u000C' ||
      this == '\u000B' || this == '\u00A0' || this == '\u2028' || this == '\u2029'

  private object SilentErrorListener : BaseErrorListener()

  // -----------------------------------------------------------------------------------
  // Token sets
  // -----------------------------------------------------------------------------------

  /** Tokens kept out of highlighting: whitespace, line terminators and the error channel. */
  private val ignoredTokens =
    setOf(
      JavaScriptLexer.Tokens.WhiteSpaces,
      JavaScriptLexer.Tokens.LineTerminator,
      JavaScriptLexer.Tokens.UnexpectedCharacter,
    )

  private val commentTokens =
    setOf(
      JavaScriptLexer.Tokens.HashBangLine,
      JavaScriptLexer.Tokens.MultiLineComment,
      JavaScriptLexer.Tokens.SingleLineComment,
      JavaScriptLexer.Tokens.HtmlComment,
      JavaScriptLexer.Tokens.CDataComment,
    )

  /**
   * String tokens, including regular-expression literals and everything that belongs to a
   * template literal on the outer level (`${` and its closing brace included).
   */
  private val stringTokens =
    setOf(
      JavaScriptLexer.Tokens.StringLiteral,
      JavaScriptLexer.Tokens.RegularExpressionLiteral,
      JavaScriptLexer.Tokens.BackTick,
      JavaScriptLexer.Tokens.TemplateStringAtom,
      JavaScriptLexer.Tokens.TemplateStringStartExpression,
      JavaScriptLexer.Tokens.TemplateCloseBrace,
    )

  private val numberTokens =
    setOf(
      JavaScriptLexer.Tokens.DecimalLiteral,
      JavaScriptLexer.Tokens.HexIntegerLiteral,
      JavaScriptLexer.Tokens.OctalIntegerLiteral,
      JavaScriptLexer.Tokens.OctalIntegerLiteral2,
      JavaScriptLexer.Tokens.BinaryIntegerLiteral,
      JavaScriptLexer.Tokens.BigHexIntegerLiteral,
      JavaScriptLexer.Tokens.BigOctalIntegerLiteral,
      JavaScriptLexer.Tokens.BigBinaryIntegerLiteral,
      JavaScriptLexer.Tokens.BigDecimalIntegerLiteral,
    )

  private val keywordTokens =
    setOf(
      JavaScriptLexer.Tokens.NullLiteral,
      JavaScriptLexer.Tokens.BooleanLiteral,
      JavaScriptLexer.Tokens.Break,
      JavaScriptLexer.Tokens.Do,
      JavaScriptLexer.Tokens.Instanceof,
      JavaScriptLexer.Tokens.Typeof,
      JavaScriptLexer.Tokens.Case,
      JavaScriptLexer.Tokens.Else,
      JavaScriptLexer.Tokens.New,
      JavaScriptLexer.Tokens.Var,
      JavaScriptLexer.Tokens.Catch,
      JavaScriptLexer.Tokens.Finally,
      JavaScriptLexer.Tokens.Return,
      JavaScriptLexer.Tokens.Void,
      JavaScriptLexer.Tokens.Continue,
      JavaScriptLexer.Tokens.For,
      JavaScriptLexer.Tokens.Switch,
      JavaScriptLexer.Tokens.While,
      JavaScriptLexer.Tokens.Debugger,
      JavaScriptLexer.Tokens.Function_,
      JavaScriptLexer.Tokens.This,
      JavaScriptLexer.Tokens.With,
      JavaScriptLexer.Tokens.Default,
      JavaScriptLexer.Tokens.If,
      JavaScriptLexer.Tokens.Throw,
      JavaScriptLexer.Tokens.Delete,
      JavaScriptLexer.Tokens.In,
      JavaScriptLexer.Tokens.Try,
      JavaScriptLexer.Tokens.As,
      JavaScriptLexer.Tokens.From,
      JavaScriptLexer.Tokens.Of,
      JavaScriptLexer.Tokens.Yield,
      JavaScriptLexer.Tokens.YieldStar,
      JavaScriptLexer.Tokens.Class,
      JavaScriptLexer.Tokens.Enum,
      JavaScriptLexer.Tokens.Extends,
      JavaScriptLexer.Tokens.Super,
      JavaScriptLexer.Tokens.Const,
      JavaScriptLexer.Tokens.Export,
      JavaScriptLexer.Tokens.Import,
      JavaScriptLexer.Tokens.Async,
      JavaScriptLexer.Tokens.Await,
      JavaScriptLexer.Tokens.Implements,
      JavaScriptLexer.Tokens.StrictLet,
      JavaScriptLexer.Tokens.NonStrictLet,
      JavaScriptLexer.Tokens.Private,
      JavaScriptLexer.Tokens.Public,
      JavaScriptLexer.Tokens.Interface,
      JavaScriptLexer.Tokens.Package,
      JavaScriptLexer.Tokens.Protected,
      JavaScriptLexer.Tokens.Static,
    )

  private val operatorTokens =
    setOf(
      JavaScriptLexer.Tokens.OpenBracket,
      JavaScriptLexer.Tokens.CloseBracket,
      JavaScriptLexer.Tokens.OpenParen,
      JavaScriptLexer.Tokens.CloseParen,
      JavaScriptLexer.Tokens.OpenBrace,
      JavaScriptLexer.Tokens.CloseBrace,
      JavaScriptLexer.Tokens.SemiColon,
      JavaScriptLexer.Tokens.Comma,
      JavaScriptLexer.Tokens.Assign,
      JavaScriptLexer.Tokens.QuestionMark,
      JavaScriptLexer.Tokens.QuestionMarkDot,
      JavaScriptLexer.Tokens.Colon,
      JavaScriptLexer.Tokens.Ellipsis,
      JavaScriptLexer.Tokens.Dot,
      JavaScriptLexer.Tokens.PlusPlus,
      JavaScriptLexer.Tokens.MinusMinus,
      JavaScriptLexer.Tokens.Plus,
      JavaScriptLexer.Tokens.Minus,
      JavaScriptLexer.Tokens.BitNot,
      JavaScriptLexer.Tokens.Not,
      JavaScriptLexer.Tokens.Multiply,
      JavaScriptLexer.Tokens.Divide,
      JavaScriptLexer.Tokens.Modulus,
      JavaScriptLexer.Tokens.Power,
      JavaScriptLexer.Tokens.NullCoalesce,
      JavaScriptLexer.Tokens.Hashtag,
      JavaScriptLexer.Tokens.RightShiftArithmetic,
      JavaScriptLexer.Tokens.LeftShiftArithmetic,
      JavaScriptLexer.Tokens.RightShiftLogical,
      JavaScriptLexer.Tokens.LessThan,
      JavaScriptLexer.Tokens.MoreThan,
      JavaScriptLexer.Tokens.LessThanEquals,
      JavaScriptLexer.Tokens.GreaterThanEquals,
      JavaScriptLexer.Tokens.Equals_,
      JavaScriptLexer.Tokens.NotEquals,
      JavaScriptLexer.Tokens.IdentityEquals,
      JavaScriptLexer.Tokens.IdentityNotEquals,
      JavaScriptLexer.Tokens.BitAnd,
      JavaScriptLexer.Tokens.BitXOr,
      JavaScriptLexer.Tokens.BitOr,
      JavaScriptLexer.Tokens.And,
      JavaScriptLexer.Tokens.Or,
      JavaScriptLexer.Tokens.MultiplyAssign,
      JavaScriptLexer.Tokens.DivideAssign,
      JavaScriptLexer.Tokens.ModulusAssign,
      JavaScriptLexer.Tokens.PlusAssign,
      JavaScriptLexer.Tokens.MinusAssign,
      JavaScriptLexer.Tokens.LeftShiftArithmeticAssign,
      JavaScriptLexer.Tokens.RightShiftArithmeticAssign,
      JavaScriptLexer.Tokens.RightShiftLogicalAssign,
      JavaScriptLexer.Tokens.BitAndAssign,
      JavaScriptLexer.Tokens.BitXorAssign,
      JavaScriptLexer.Tokens.BitOrAssign,
      JavaScriptLexer.Tokens.PowerAssign,
      JavaScriptLexer.Tokens.NullishCoalescingAssign,
      JavaScriptLexer.Tokens.ARROW,
    )

  /** Tokens that introduce a type/constructor name after them. */
  private val typeIntroducers =
    setOf(
      JavaScriptLexer.Tokens.Class,
      JavaScriptLexer.Tokens.Extends,
      JavaScriptLexer.Tokens.New,
    )
}
