package peroxicore.ciallo

import arc.graphics.*
import kotlin.test.*
import peroxicore.ui.*

/**
 * Guards the hot paths a keystroke runs on a long Ciallo script (hundreds of lines): structure
 * lookup, rainbow bracket coloring and highlighting must stay proportional to the buffer size,
 * never quadratic in it.
 *
 * The thresholds are deliberately loose — they only catch an accidental O(n²) regression such as
 * rescanning the token list for every character, not JIT warm-up noise.
 */
class CialloPerformanceProbeTest {
  private fun frames(count: Int = 120): String =
    buildString {
      repeat(count) { i ->
        appendLine("frame(${i + 1}s) {")
        appendLine("  at(2, 5) build @Blocks.itemSource config @Items.copper rotation 1")
        appendLine("  at(3, 5) build @Blocks.titaniumConveyor")
        appendLine("  at(4, 5) build @Blocks.duo")
        appendLine("}")
      }
      appendLine("print \"tail\"")
    }

  private val pairs = mapOf('(' to ')', '[' to ']', '{' to '}', '"' to '"')
  private val colors = arrayOf(Color.white, Color.red)

  private fun warmUp(text: String, tokens: List<CodeToken>) {
    repeat(3) {
      CialloStructure.structureAt(text, 200)
      CialloCodeHighlighter.highlight(text)
      CialloDiagnostics.diagnose(text)
      PCodeArea.rainbowOverridesOf(text, pairs, colors, tokens)
    }
  }

  private fun millis(afterWarmUp: () -> Unit): Double {
    val start = System.nanoTime()
    afterWarmUp()
    return (System.nanoTime() - start) / 1e6
  }

  /** Rainbow bracket overrides must be linear: 500 lines stay well under a few hundred ms. */
  @Test
  fun rainbowBracketsScaleLinearlyOnLongBuffers() {
    val small = frames(20)
    val large = frames(120)
    val smallTokens = CialloCodeHighlighter.highlight(small)
    val largeTokens = CialloCodeHighlighter.highlight(large)
    warmUp(large, largeTokens)

    val smallMs = millis { PCodeArea.rainbowOverridesOf(small, pairs, colors, smallTokens) }
    val largeMs = millis { PCodeArea.rainbowOverridesOf(large, pairs, colors, largeTokens) }
    val ratio = largeMs / smallMs.coerceAtLeast(0.01)

    // Linear would be ~6x (size ratio); quadratic would be ~36x. Allow generous JIT/GC slack.
    assertTrue(ratio < 15.0, "rainbow overrides scaled super-linearly: ${smallMs}ms -> ${largeMs}ms (${ratio}x)")
  }

  @Test
  fun longBufferRainbowStaysCheap() {
    val text = frames(120)
    val tokens = CialloCodeHighlighter.highlight(text)
    warmUp(text, tokens)
    val ms = millis { PCodeArea.rainbowOverridesOf(text, pairs, colors, tokens) }
    assertTrue(ms < 250.0, "rainbow overrides on 600 lines took ${ms}ms")
  }

  @Test
  fun structureStopsAtRequestedLine() {
    // Asking for line 2 of a huge file should be much cheaper than asking for the last line: the
    // scan is allowed to stop once the requested line has been captured.
    val text = frames(120)
    warmUp(text, CialloCodeHighlighter.highlight(text))
    val early = millis { CialloStructure.structureAt(text, 2) }
    val late = millis { CialloStructure.structureAt(text, 590) }
    assertTrue(early <= late + 5.0, "structure early line ${early}ms should not exceed late ${late}ms")
  }

  @Test
  fun structureStillCorrectAfterStreamingRewrite() {
    val source = "frame(1s) {\n  ifTrue(true) {\n    at(1, 2) build @Blocks.duo\n  }\n}\nprint 1"
    assertEquals(listOf("frame", "ifTrue", "at"), CialloStructure.structureAt(source, 2))
    assertEquals(listOf("print"), CialloStructure.structureAt(source, 5))
    assertEquals(listOf("world"), CialloStructure.structureAt("world(11, 11) {\n\n  fillFloor @Blocks.stone\n}", 1))
  }
}
