package peroxicore.ui

import kotlin.test.*

class CodeTextRendererTest {

  // -----------------------------------------------------------------------
  // Line splitting, shared by both renderers
  // -----------------------------------------------------------------------

  @Test
  fun splitsOnNewlines() {
    assertEquals(listOf("a", "b", "c"), SimpleCodeLayout.splitLines("a\nb\nc"))
  }

  @Test
  fun keepsEmptyLines() {
    assertEquals(listOf("a", "", "b"), SimpleCodeLayout.splitLines("a\n\nb"))
  }

  @Test
  fun trailingNewlineProducesAnEmptyLastLine() {
    assertEquals(listOf("a", ""), SimpleCodeLayout.splitLines("a\n"))
  }

  @Test
  fun emptyTextIsOneEmptyLine() {
    assertEquals(listOf(""), SimpleCodeLayout.splitLines(""))
  }

  @Test
  fun stripsCarriageReturns() {
    // Windows line endings must not leave a stray '\r' that shifts caret columns.
    assertEquals(listOf("a", "b"), SimpleCodeLayout.splitLines("a\r\nb"))
  }

  // -----------------------------------------------------------------------
  // CodeLanguage renderer-agnostic contract
  // -----------------------------------------------------------------------

  @Test
  fun lineCountMatchesSplitLines() {
    val layout = object : SimpleCodeLayout() {
      init {
        lineTexts = splitLines("x\ny")
      }
    }
    assertEquals(2, layout.lineCount)
    assertTrue(layout.valid)
  }
}
