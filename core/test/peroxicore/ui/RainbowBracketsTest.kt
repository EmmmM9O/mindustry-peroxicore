package peroxicore.ui

import arc.graphics.*
import kotlin.test.*

class RainbowBracketsTest {
  private val pairs = mapOf('(' to ')', '[' to ']', '{' to '}')
  private val colors = arrayOf(
    Color.valueOf("ff0000ff"),
    Color.valueOf("00ff00ff"),
    Color.valueOf("0000ffff"),
  )

  private fun overrides(text: String) = PCodeArea.rainbowOverridesOf(text, pairs, colors)!!

  private fun colorAt(text: String, index: Int): Float? {
    val v = overrides(text)[index]
    return if (v.isNaN()) null else v
  }

  @Test
  fun matchingPairSharesAColor() {
    val text = "()"
    val open = colorAt(text, 0)
    val close = colorAt(text, 1)
    assertNotNull(open)
    assertEquals(open, close)
  }

  @Test
  fun nestingCyclesThroughColors() {
    val text = "([{}])"
    // depth 0 -> color0, depth 1 -> color1, depth 2 -> color2, then back down.
    assertEquals(colors[0].toFloatBits(), colorAt(text, 0))
    assertEquals(colors[1].toFloatBits(), colorAt(text, 1))
    assertEquals(colors[2].toFloatBits(), colorAt(text, 2))
    assertEquals(colors[2].toFloatBits(), colorAt(text, 3))
    assertEquals(colors[1].toFloatBits(), colorAt(text, 4))
    assertEquals(colors[0].toFloatBits(), colorAt(text, 5))
  }

  @Test
  fun nonBracketsAreNotOverridden() {
    val text = "a(b)c"
    assertNull(colorAt(text, 0))
    assertNull(colorAt(text, 2))
    assertNull(colorAt(text, 4))
    assertNotNull(colorAt(text, 1))
  }

  @Test
  fun unmatchedCloserIsNotOverridden() {
    val text = ")"
    assertNull(colorAt(text, 0))
  }

  @Test
  fun extraOpenersDoNotOverflow() {
    // More openers than closers: the trailing opener is still colored, nothing crashes.
    val text = "((("
    assertNotNull(colorAt(text, 0))
    assertNotNull(colorAt(text, 1))
    assertNotNull(colorAt(text, 2))
  }

  @Test
  fun emptyColorListDisablesOverrides() {
    assertNull(PCodeArea.rainbowOverridesOf("()", pairs, emptyArray()))
  }

  @Test
  fun mismatchedBracketsStillCountAsNesting() {
    // A simplified depth counter: `(` then `]` pops, so they pair up visually. This documents the
    // current behaviour: rainbow coloring follows depth, not bracket kind.
    val text = "(]"
    assertEquals(colorAt(text, 0), colorAt(text, 1))
  }

  @Test
  fun outputLengthMatchesText() {
    val text = "val x = (1 + [2])"
    assertEquals(text.length, overrides(text).size)
  }
}
