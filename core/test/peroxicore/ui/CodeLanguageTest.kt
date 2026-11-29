package peroxicore.ui

import kotlin.test.*

class CodeLanguageTest {
  // -----------------------------------------------------------------------
  // WordListCompleter
  // -----------------------------------------------------------------------

  private val words =
    WordListCompleter(listOf("print", "printf", "println", "build", "@Blocks.duo"))

  @Test
  fun completesByPrefix() {
    val result = words.complete("prin", 4)
    assertEquals(listOf("print", "printf", "println"), result.map { it.text })
    assertTrue(result.all { it.replaceStart == 0 && it.replaceEnd == 4 })
  }

  @Test
  fun completesOnlyInsideCurrentWord() {
    val text = "val x = prin"
    val result = words.complete(text, text.length)
    assertTrue(result.isNotEmpty())
    assertTrue(result.all { it.replaceStart == "val x = ".length })
  }

  @Test
  fun completesAtSymbolsAsWholeWord() {
    val text = "@Blocks.d"
    val result = words.complete(text, text.length)
    assertEquals(listOf("@Blocks.duo"), result.map { it.text })
    assertEquals(0, result.first().replaceStart)
  }

  @Test
  fun exactMatchIsNotOffered() {
    assertTrue(words.complete("print", 5).none { it.text == "print" })
  }

  @Test
  fun emptyPrefixOffersNothing() {
    assertTrue(words.complete("val ", 4).isEmpty())
  }

  @Test
  fun wordListIsSortedAndDeduplicated() {
    // "cat" completes "c"; "a" is excluded because an exact match is never offered.
    val completer = WordListCompleter(listOf("cat", "a", "cat", "ab"))
    assertEquals(listOf("cat"), completer.complete("c", 1).map { it.text })
    assertEquals(listOf("ab"), completer.complete("a", 1).map { it.text })
  }

  @Test
  fun caseInsensitiveMode() {
    val completer = WordListCompleter(listOf("Print"), caseSensitive = false)
    assertEquals(listOf("Print"), completer.complete("pri", 3).map { it.text })
  }

  // -----------------------------------------------------------------------
  // CodeIndentation
  // -----------------------------------------------------------------------

  private val unit = "    "
  private val pairs = CodeLanguage.DEFAULT_PAIRS

  private fun indent(text: String, cursor: Int) =
    CodeIndentation.BRACES.indentFor(text, cursor, unit, pairs)

  @Test
  fun noneInsertsNothing() {
    assertEquals("", CodeIndentation.NONE.indentFor("a\n", 2, unit, pairs))
  }

  @Test
  fun bracesCopiesPreviousIndent() {
    val text = "    val a = 1\n"
    assertEquals("    ", indent(text, text.length))
  }

  @Test
  fun bracesAddsLevelAfterOpener() {
    val text = "fun f() {\n"
    assertEquals(unit, indent(text, text.length))
  }

  @Test
  fun bracesAddsLevelAfterNestedOpener() {
    val text = "    if (x) {\n"
    assertEquals("    $unit", indent(text, text.length))
  }

  @Test
  fun bracesSplitsCloserOntoItsOwnLine() {
    // Typing Enter between `{` and `}` should produce an indented blank line plus the closer.
    val text = "fun f() {\n}"
    val caret = text.indexOf('}')
    assertEquals(unit + "\n", indent(text, caret))
  }

  @Test
  fun bracesDedentsBeforeCloser() {
    // A closer already on the new line drops one level, without adding another line.
    val text = "fun f() {\n    }"
    val caret = text.indexOf('}')
    assertEquals("", indent(text, caret))
  }

  @Test
  fun bracesHandlesFirstLine() {
    assertEquals("", indent("\n", 1))
  }

  @Test
  fun bracesHandlesNestedDedent() {
    // Previous line is a normal statement, so the closer just drops one level.
    val text = "fun f() {\n    if (x) {\n        foo()\n        }"
    val caret = text.indexOf('}')
    assertEquals("    ", indent(text, caret))
  }

  @Test
  fun bracesRequiresAnEmptyLineStart() {
    // Caret in the middle of content: nothing is inserted.
    assertEquals("", indent("abc", 2))
  }

  // -----------------------------------------------------------------------
  // CodeLanguage
  // -----------------------------------------------------------------------

  @Test
  fun presetsAreWired() {
    assertEquals(KotlinCodeHighlighter, CodeLanguage.KOTLIN.highlighter)
    assertNotNull(CodeLanguage.CIALLO.highlighter)
    assertNull(CodeLanguage.PLAIN.highlighter)
    assertNull(CodeLanguage.PLAIN.completer)
    assertEquals(CodeIndentation.NONE, CodeLanguage.PLAIN.indentation)
  }

  @Test
  fun defaultPairsAreBalanced() {
    val pairs = CodeLanguage.DEFAULT_PAIRS
    assertEquals(')', pairs['('])
    assertEquals(']', pairs['['])
    assertEquals('}', pairs['{'])
    assertEquals('"', pairs['"'])
  }
}
