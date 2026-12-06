package peroxicore.ui

import kotlin.test.*

class JavaScriptCodeHighlighterTest {
  private fun highlight(source: String) = JavaScriptCodeHighlighter.highlight(source)

  private fun typeAt(source: String, needle: String): CodeTokenType? {
    val at = source.indexOf(needle)
    return highlight(source).firstOrNull { at >= it.start && at < it.end }?.type
  }

  @Test
  fun coversSourceWithoutOverlap() {
    val source =
      """
      class Foo {
        bar(y) {
          return [1, 2].map(x => x * y);
        }
      }
      """.trimIndent()
    val tokens = highlight(source)

    assertTrue(tokens.isNotEmpty())
    assertTrue(tokens.all { it.end <= source.length && it.start < it.end })
    for (i in 1 until tokens.size) {
      assertTrue(tokens[i - 1].end <= tokens[i].start, "tokens must not overlap")
    }
  }

  @Test
  fun classifiesKeywordsAndLiterals() {
    val source = "const s = \"text\" + `raw` + 42 + 0xFF + 1n + true + null"
    assertEquals(CodeTokenType.KEYWORD, typeAt(source, "const"))
    assertEquals(CodeTokenType.STRING, typeAt(source, "\"text\""))
    assertEquals(CodeTokenType.STRING, typeAt(source, "`raw`"))
    assertEquals(CodeTokenType.NUMBER, typeAt(source, "42"))
    assertEquals(CodeTokenType.NUMBER, typeAt(source, "0xFF"))
    assertEquals(CodeTokenType.NUMBER, typeAt(source, "1n"))
    assertEquals(CodeTokenType.KEYWORD, typeAt(source, "true"))
    assertEquals(CodeTokenType.KEYWORD, typeAt(source, "null"))
  }

  @Test
  fun classifiesComments() {
    val source = "// line\n/* block */ let a = 1"
    assertEquals(CodeTokenType.COMMENT, typeAt(source, "// line"))
    assertEquals(CodeTokenType.COMMENT, typeAt(source, "/* block */"))
  }

  @Test
  fun classifiesFunctionsAndConstructors() {
    val source = "function compute(x) { return helper(x) } new Array(3)"
    assertEquals(CodeTokenType.KEYWORD, typeAt(source, "function"))
    assertEquals(CodeTokenType.FUNCTION, typeAt(source, "compute"))
    assertEquals(CodeTokenType.FUNCTION, typeAt(source, "helper"))
    assertEquals(CodeTokenType.KEYWORD, typeAt(source, "new"))
    assertEquals(CodeTokenType.SYMBOL, typeAt(source, "Array"))
  }

  @Test
  fun classifiesMemberAccessAndObjectKeys() {
    val source = "obj.member = { key: 1 }"
    assertEquals(CodeTokenType.SYMBOL, typeAt(source, "member"))
    assertEquals(CodeTokenType.SYMBOL, typeAt(source, "key"))
  }

  @Test
  fun classifiesRegularExpressionLiterals() {
    val source = "const re = /ab+c/g"
    assertEquals(CodeTokenType.STRING, typeAt(source, "/ab+c/g"))
  }

  @Test
  fun templateInterpolationSplitsAroundExpression() {
    val source = "const s = `x \${1 + 2} y`"
    // The interpolation is lexed in the default mode, so its numbers are highlighted as code
    // while the template text and `` ` `` stay string-colored.
    assertEquals(CodeTokenType.NUMBER, typeAt(source, "1"))
    assertEquals(CodeTokenType.NUMBER, typeAt(source, "2"))
    assertEquals(CodeTokenType.STRING, typeAt(source, "x"))
  }

  @Test
  fun malformedSourceStillHighlights() {
    val source = "class Broken { foo("
    assertTrue(highlight(source).isNotEmpty())
  }
}
