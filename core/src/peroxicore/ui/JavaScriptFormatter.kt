package peroxicore.ui

import org.antlr.v4.kotlinruntime.*
import peroxicore.parsers.*

/**
 * [CodeFormatter] for JavaScript, driven by the generated [JavaScriptLexer].
 *
 * Only whitespace is rewritten; every token is emitted in order, so the result always means the
 * same thing. Layout rules:
 *
 * - a statement ends at `;` and gets its own line (inside `(...)` a `;` stays inline);
 * - block braces (`{` after `)`, `else`, `=>`, `class X`, …) get one line per statement and one
 *   indent level, following [FormatterConfig.braceStyle];
 * - object literals and everything inside `(...)` / `[...]` stay inline;
 * - commas and binary operators get one space, `.` / `?.` none, calls stay glued to `(`;
 * - string/template/regex literals are written raw, so template text is never reflowed;
 * - comments are preserved, and multi-line block comments keep their internal alignment.
 *
 * Incomplete source formats as far as it lexes, matching [JavaScriptCodeHighlighter]'s tolerance.
 */
object JavaScriptFormatter : CodeFormatter {

  override fun format(code: String, config: FormatterConfig): String {
    if (code.isBlank()) return ""
    val tokens = lex(code)
    val writer = CodeFormatWriter(config)

    /** One entry per open `{`: `true` for a block, `false` for an object literal. */
    val braces = ArrayDeque<Boolean>()
    var parenDepth = 0
    var previous: Token? = null
    var pendingNewlines = 0
    var lineAfterBlock = false

    /** Line breaks from the source only count at statement level, never inside `(...)`. */
    fun flushPending(nextType: Int) {
      if (pendingNewlines > 0 && parenDepth == 0 && braces.lastOrNull() != false &&
        nextType !in continuationKeywords
      ) {
        writer.newline(minOf(pendingNewlines, config.maxBlankLines + 1))
      }
      pendingNewlines = 0
    }

    for ((index, token) in tokens.withIndex()) {
      val type = token.type
      val text = token.text ?: ""

      when (type) {
        JavaScriptLexer.Tokens.WhiteSpaces -> continue

        JavaScriptLexer.Tokens.LineTerminator -> {
          val count = text.count { it == '\n' || it == '\r' }.coerceAtLeast(1)
          pendingNewlines = maxOf(pendingNewlines, minOf(count, config.maxBlankLines + 1))
          continue
        }

        JavaScriptLexer.Tokens.SingleLineComment,
        JavaScriptLexer.Tokens.HashBangLine -> {
          flushPending(type)
          if (lineAfterBlock) {
            writer.newline()
            lineAfterBlock = false
          }
          writer.write(text.trimEnd(), spaceBefore = previous != null && !writer.isAtLineStart)
          writer.newline()
          previous = token
          continue
        }

        JavaScriptLexer.Tokens.MultiLineComment -> {
          flushPending(type)
          if (lineAfterBlock) {
            writer.newline()
            lineAfterBlock = false
          }
          if (text.contains('\n') || text.contains('\r')) {
            writer.newline()
            writer.writeBlockComment(text)
            writer.newline()
          } else {
            writer.write(text, spaceBefore = previous != null && !writer.isAtLineStart)
          }
          previous = token
          continue
        }

        JavaScriptLexer.Tokens.HtmlComment,
        JavaScriptLexer.Tokens.CDataComment -> {
          flushPending(type)
          writer.write(text, spaceBefore = previous != null && !writer.isAtLineStart)
          previous = token
          continue
        }
      }

      // Template delimiters and atoms are opaque: their inner layout must not be touched.
      when (type) {
        JavaScriptLexer.Tokens.BackTick -> {
          // Opening tick is spaced like any token; a closing tick must stay glued to the atom.
          val closing = previous?.type in templateBodyTokens
          writer.writeRaw(text, spaceBefore = !closing && previous != null && needsSpace(previous.type, type))
          previous = token
          continue
        }

        JavaScriptLexer.Tokens.TemplateStringAtom -> {
          writer.writeRaw(text)
          previous = token
          continue
        }

        JavaScriptLexer.Tokens.TemplateStringStartExpression -> {
          writer.writeRaw(text)
          previous = token
          continue
        }

        JavaScriptLexer.Tokens.TemplateCloseBrace -> {
          writer.trimTrailingSpace()
          writer.writeRaw(text)
          previous = token
          continue
        }
      }

      flushPending(type)
      if (lineAfterBlock) {
        if (type !in continuationKeywords) writer.newline()
        lineAfterBlock = false
      }

      when (type) {
        JavaScriptLexer.Tokens.OpenBrace -> {
          val block = isBlockBrace(previous)
          braces.addLast(block)
          if (!block) {
            writer.write("{", spaceBefore = previous != null && needsSpace(previous.type, type))
          } else if (nextIs(tokens, index, JavaScriptLexer.Tokens.CloseBrace)) {
            writer.write("{", spaceBefore = previous != null && needsSpace(previous.type, type))
            writer.write("}") // `{}` stays on one line
          } else {
            if (config.braceStyle == BraceStyle.NEXT_LINE && !writer.isAtLineStart) writer.newline()
            writer.write("{", spaceBefore = previous != null && needsSpace(previous.type, type))
            writer.newline()
            writer.indentMore()
          }
        }

        JavaScriptLexer.Tokens.CloseBrace -> {
          val block = braces.removeLastOrNull() ?: true
          if (block) {
            writer.indentLess()
            writer.newline()
            writer.write("}")
            lineAfterBlock = true
          } else {
            writer.write("}")
          }
        }

        JavaScriptLexer.Tokens.SemiColon -> {
          writer.write(";")
          if (parenDepth == 0) writer.newline() else writer.writeRaw(" ")
        }

        JavaScriptLexer.Tokens.Comma -> writer.write(",")

        JavaScriptLexer.Tokens.Colon -> {
          // Object keys and ternaries both want `: `, but a ternary's `:` needs a leading space.
          val inObject = braces.lastOrNull() == false
          writer.write(":", spaceBefore = !inObject)
        }

        JavaScriptLexer.Tokens.OpenParen -> {
          writer.write("(", spaceBefore = previous != null && needsSpace(previous.type, type))
          parenDepth++
        }

        JavaScriptLexer.Tokens.CloseParen -> {
          parenDepth = (parenDepth - 1).coerceAtLeast(0)
          writer.write(")")
        }

        JavaScriptLexer.Tokens.OpenBracket ->
          writer.write("[", spaceBefore = previous != null && needsSpace(previous.type, type))

        JavaScriptLexer.Tokens.CloseBracket -> writer.write("]")

        JavaScriptLexer.Tokens.Dot,
        JavaScriptLexer.Tokens.QuestionMarkDot -> writer.write(text)

        else -> writer.write(text, spaceBefore = previous != null && needsSpace(previous.type, type))
      }

      previous = token
    }

    // A trailing line may still be open when the source ends without `;`.
    if (pendingNewlines > 0) writer.newline(minOf(pendingNewlines, config.maxBlankLines + 1))
    return writer.finish()
  }

  // -----------------------------------------------------------------------------------
  // Token stream helpers
  // -----------------------------------------------------------------------------------

  private fun lex(code: String): List<Token> {
    val lexer = JavaScriptLexer(CharStreams.fromString(code, "<format>"))
    lexer.removeErrorListeners()
    lexer.addErrorListener(SilentErrorListener)

    val tokens = ArrayList<Token>()
    var token = lexer.nextToken()
    while (token.type != Token.EOF) {
      tokens.add(token)
      token = lexer.nextToken()
    }
    return tokens
  }

  /** Whether the `{` after [previous] opens a block rather than an object literal. */
  private fun isBlockBrace(previous: Token?): Boolean {
    if (previous == null) return true
    return previous.type !in objectLiteralPrefixes
  }

  /** Tokens after which `{` starts an object literal (or a destructuring pattern). */
  private val objectLiteralPrefixes =
    setOf(
      JavaScriptLexer.Tokens.Assign,
      JavaScriptLexer.Tokens.OpenParen,
      JavaScriptLexer.Tokens.OpenBracket,
      JavaScriptLexer.Tokens.Comma,
      JavaScriptLexer.Tokens.Colon,
      JavaScriptLexer.Tokens.Return,
      JavaScriptLexer.Tokens.QuestionMark,
      JavaScriptLexer.Tokens.NullCoalesce,
      JavaScriptLexer.Tokens.And,
      JavaScriptLexer.Tokens.Or,
    )

  /** Whether the next non-trivia token at [index] is of [type]. */
  private fun nextIs(tokens: List<Token>, index: Int, type: Int): Boolean {
    for (i in index + 1 until tokens.size) {
      if (tokens[i].type in triviaTokens) continue
      return tokens[i].type == type
    }
    return false
  }

  /** Tokens that are the body of a template literal; a `` ` `` after them closes it. */
  private val templateBodyTokens =
    setOf(
      JavaScriptLexer.Tokens.TemplateStringAtom,
      JavaScriptLexer.Tokens.TemplateCloseBrace,
    )

  private val triviaTokens =
    setOf(
      JavaScriptLexer.Tokens.WhiteSpaces,
      JavaScriptLexer.Tokens.LineTerminator,
    )

  /**
   * Tokens that continue the statement a `}` belongs to, so a block close must not force a line
   * break before them (`} else {`, `} catch (e) {`, `};`, `}.then(...)`).
   */
  private val continuationKeywords =
    setOf(
      JavaScriptLexer.Tokens.Else,
      JavaScriptLexer.Tokens.Catch,
      JavaScriptLexer.Tokens.Finally,
      JavaScriptLexer.Tokens.While,
      JavaScriptLexer.Tokens.SemiColon,
      JavaScriptLexer.Tokens.Comma,
      JavaScriptLexer.Tokens.CloseParen,
      JavaScriptLexer.Tokens.CloseBracket,
      JavaScriptLexer.Tokens.CloseBrace,
      JavaScriptLexer.Tokens.Dot,
      JavaScriptLexer.Tokens.QuestionMarkDot,
    )

  // -----------------------------------------------------------------------------------
  // Spacing
  // -----------------------------------------------------------------------------------

  /** Whether [current] should be separated from [previous] by a single space. */
  private fun needsSpace(previous: Int, current: Int): Boolean {
    if (previous in tightAfter || current in tightBefore) return false

    // `foo(` stays glued; `if (` / `while (` keep the separating space.
    if (current == JavaScriptLexer.Tokens.OpenParen) return previous in controlKeywords

    return true
  }

  /** Tokens that glue to what follows them. */
  private val tightAfter =
    setOf(
      JavaScriptLexer.Tokens.Hashtag,
      JavaScriptLexer.Tokens.Ellipsis,
      JavaScriptLexer.Tokens.BitNot,
      JavaScriptLexer.Tokens.Not,
      JavaScriptLexer.Tokens.Dot,
      JavaScriptLexer.Tokens.QuestionMarkDot,
      JavaScriptLexer.Tokens.PlusPlus,
      JavaScriptLexer.Tokens.MinusMinus,
      JavaScriptLexer.Tokens.OpenParen,
      JavaScriptLexer.Tokens.OpenBracket,
      JavaScriptLexer.Tokens.OpenBrace,
      JavaScriptLexer.Tokens.TemplateStringStartExpression,
    )

  /** Tokens that glue to what precedes them. */
  private val tightBefore =
    setOf(
      JavaScriptLexer.Tokens.PlusPlus,
      JavaScriptLexer.Tokens.MinusMinus,
      JavaScriptLexer.Tokens.Dot,
      JavaScriptLexer.Tokens.QuestionMarkDot,
      JavaScriptLexer.Tokens.Comma,
      JavaScriptLexer.Tokens.SemiColon,
      JavaScriptLexer.Tokens.CloseParen,
      JavaScriptLexer.Tokens.CloseBracket,
    )

  /** Keywords that read like `name (expr)`. */
  private val controlKeywords =
    setOf(
      JavaScriptLexer.Tokens.If,
      JavaScriptLexer.Tokens.For,
      JavaScriptLexer.Tokens.While,
      JavaScriptLexer.Tokens.Switch,
      JavaScriptLexer.Tokens.Catch,
      JavaScriptLexer.Tokens.With,
      JavaScriptLexer.Tokens.Return,
      JavaScriptLexer.Tokens.Typeof,
      JavaScriptLexer.Tokens.Void,
      JavaScriptLexer.Tokens.Delete,
      JavaScriptLexer.Tokens.Function_,
    )

  private object SilentErrorListener : BaseErrorListener()
}
