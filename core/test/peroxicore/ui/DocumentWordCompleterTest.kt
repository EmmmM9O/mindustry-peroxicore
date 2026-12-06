package peroxicore.ui

import kotlin.test.*

class DocumentWordCompleterTest {
  private fun complete(
    text: String,
    completer: DocumentWordCompleter,
    cursor: Int = text.length,
  ): List<CodeCompletion> = completer.complete(CodeCompletionContext.of(text, cursor))

  // -----------------------------------------------------------------------
  // CodeCompletionContext
  // -----------------------------------------------------------------------

  @Test
  fun contextSplitsLineAndWord() {
    val text = "val answer = 42\nprint(ans)"
    val context = CodeCompletionContext.of(text, text.length - 1)
    assertEquals(1, context.line)
    assertEquals("print(ans", context.linePrefix)
    assertEquals("ans", context.prefix)
    assertEquals(9, context.column)
    assertEquals('s', context.charBefore)
  }

  @Test
  fun contextTracksMemberAndSymbolCaret() {
    val dot = CodeCompletionContext.of("foo.bar.ba", 10)
    assertEquals("ba", dot.prefix)
    assertFalse(dot.afterDot, "the caret is inside the word, not right after the dot")

    val afterDot = CodeCompletionContext.of("foo.", 4)
    assertTrue(afterDot.afterDot)
    assertEquals("", afterDot.prefix)

    val at = CodeCompletionContext.of("@Blo", 4)
    assertEquals("Blo", at.prefix)
    assertFalse(at.afterAt)

    val afterAt = CodeCompletionContext.of("@", 1)
    assertTrue(afterAt.afterAt)
    assertEquals("", afterAt.prefix)

    val start = CodeCompletionContext.of("", 0)
    assertNull(start.charBefore)
    assertEquals(0, start.line)
    assertEquals("", start.prefix)
  }

  @Test
  fun wordCharsAreLettersDigitsUnderscoreAndDollar() {
    assertTrue(CodeCompletionContext.isWordChar('a'))
    assertTrue(CodeCompletionContext.isWordChar('9'))
    assertTrue(CodeCompletionContext.isWordChar('_'))
    assertTrue(CodeCompletionContext.isWordChar('$'))
    assertFalse(CodeCompletionContext.isWordChar('.'))
    assertFalse(CodeCompletionContext.isWordChar(' '))
  }

  @Test
  fun contextAtZeroWithLeadingNewlineStaysOnFirstLine() {
    val context = CodeCompletionContext.of("\nabc", 0)
    assertEquals(0, context.line)
    assertEquals(0, context.lineStart)
    assertEquals(0, context.column)
    assertEquals("", context.linePrefix)
  }

  // -----------------------------------------------------------------------
  // CodeCompletionMatcher
  // -----------------------------------------------------------------------

  @Test
  fun matcherPrefersExactPrefixThenInnerSegment() {
    val prefix = CodeCompletionMatcher.score("println", "prin")
    val inner = CodeCompletionMatcher.score("getPrint", "Print")
    assertEquals(CodeCompletionMatcher.NO_MATCH, CodeCompletionMatcher.score("read", "prin"))
    assertTrue(prefix > inner, "$prefix should outrank $inner")
  }

  @Test
  fun matcherIsCaseSensitiveUnlessToldOtherwise() {
    assertEquals(CodeCompletionMatcher.NO_MATCH, CodeCompletionMatcher.score("Print", "pri"))
    assertTrue(CodeCompletionMatcher.score("Print", "pri", caseSensitive = false) > 0)
  }

  // -----------------------------------------------------------------------
  // DocumentWordCompleter
  // -----------------------------------------------------------------------

  private val document = "val answer = 42\nfun answerOf() = answer + 1\nprint(ans"

  @Test
  fun completesWordsAlreadyInTheDocument() {
    val completer = DocumentWordCompleter()
    val result = complete(document, completer)
    assertEquals(listOf("answer", "answerOf"), result.map { it.label })
    assertTrue(result.all { it.replaceStart == document.length - 3 && it.replaceEnd == document.length })
  }

  @Test
  fun preselectsTheBestCandidate() {
    val completer = DocumentWordCompleter()
    val result = complete(document, completer)
    assertTrue(result.first().preselect)
    assertTrue(result.drop(1).none { it.preselect })
  }

  @Test
  fun neverOffersTheWordBeingTyped() {
    val completer = DocumentWordCompleter()
    // Both tokens are `count`; the one under the caret is skipped, and the earlier one collapses
    // into the same candidate.
    assertTrue(complete("count count", completer).none { it.label == "count" })
  }

  @Test
  fun templatesAreOfferedAndCarryTheirCaret() {
    val template = CodeTemplate.at("log", "console.log(", ")", "console.log")
    val completer = DocumentWordCompleter(listOf(template), caseSensitive = true)
    val result = complete("lo", completer)

    val pick = result.single()
    assertEquals("log", pick.label)
    assertEquals("console.log()", pick.text)
    assertEquals("console.log(".length, pick.caretOffset)
    assertEquals(CodeCompletionKind.SNIPPET, pick.kind)
  }

  @Test
  fun blankPrefixOffersOnlyTemplates() {
    val completer = DocumentWordCompleter(listOf(CodeTemplate("if", "if () {}", "if block")))
    val result = complete("", completer)
    assertEquals(listOf("if"), result.map { it.label })
  }

  @Test
  fun keywordsAreOfferedWithTheirOwnKind() {
    val completer = DocumentWordCompleter(keywords = listOf("return", "while"))
    val result = complete("ret", completer)
    assertEquals("return", result.single().label)
    assertEquals(CodeCompletionKind.KEYWORD, result.single().kind)
  }

  @Test
  fun memberAccessCompletesDocumentWords() {
    val completer = DocumentWordCompleter()
    val text = "obj.length = 1\ntext.len"
    val result = complete(text, completer)
    assertEquals(listOf("length"), result.map { it.label })
    assertEquals(text.length - 3, result.single().replaceStart)
    assertEquals(text.length, result.single().replaceEnd)
  }

  @Test
  fun contextOverloadMatchesPlainOverload() {
    val completer = DocumentWordCompleter(keywords = listOf("print"))
    val text = "prin"
    assertEquals(
      completer.complete(text, text.length).map { it.text },
      completer.complete(CodeCompletionContext.of(text, text.length)).map { it.text },
    )
  }
}
