package peroxicore.ui

import kotlin.test.*

class JavaScriptFormatterTest {
  private fun format(source: String, config: FormatterConfig = FormatterConfig()) =
    JavaScriptFormatter.format(source, config)

  @Test
  fun formatsBlocksAndStatements() {
    val source = "function f(a){if(a){return 1;}else{return 2;}}"
    val expected =
      """
      function f(a) {
        if (a) {
          return 1;
        } else {
          return 2;
        }
      }
      """.trimIndent() + "\n"
    assertEquals(expected, format(source))
  }

  @Test
  fun keepsObjectLiteralsInline() {
    assertEquals("const o = {a: 1, b: 2}\n", format("const o={a:1,b:2}"))
  }

  @Test
  fun spacesOperatorsAndCommas() {
    assertEquals("const x = a + b * c\n", format("const x=a+b*c"))
    assertEquals("f(a, b)\n", format("f(a,b)"))
  }

  @Test
  fun gluesCallsAndMembers() {
    assertEquals("obj.method(x).other\n", format("obj . method ( x ) . other"))
  }

  @Test
  fun keepsTemplateLiteralsVerbatim() {
    val source = "const s=`a \${ x + 1 } b`;"
    val out = format(source)
    // The template body keeps its spacing; the interpolation is formatted as code.
    assertTrue(out.contains("`a \${x + 1} b`"), out)
  }

  @Test
  fun preservesComments() {
    val source = "// top\nconst a = 1; // trailing"
    val out = format(source)
    assertTrue(out.contains("// top"), out)
    assertTrue(out.contains("// trailing"), out)
  }

  @Test
  fun honoursConfig() {
    val config = FormatterConfig(indentUnit = "    ", maxBlankLines = 0, trailingNewline = false)
    val out = format("function f(){return 1;}", config)
    assertEquals("function f() {\n    return 1;\n}", out)
  }

  @Test
  fun isIdempotent() {
    val source = "class A{foo(){return [1,2].map(x=>x*2);}}"
    val once = format(source)
    assertEquals(once, format(once))
  }

  @Test
  fun emptySourceStaysEmpty() {
    assertEquals("", format("   \n\t "))
  }
}
