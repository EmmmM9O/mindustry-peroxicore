package peroxicore.font

import kotlin.test.*

/**
 * Pure-logic checks for the cluster bookkeeping an editor needs.
 *
 * These never touch a [PFreeTypeFont] instance: everything here works on cluster values and
 * hand-built glyph lists, so no native FreeType/HarfBuzz library is required.
 */
class PFreeTypeFontCaretTest {

  private fun glyph(x: Float, advance: Float, cluster: Int) =
    PFreeTypeFont.ShapedGlyph(glyph = 0, cluster = cluster, x = x, y = 0f, advanceX = advance, advanceY = 0f)

  // -----------------------------------------------------------------------
  // byteToCharIndices
  // -----------------------------------------------------------------------

  @Test
  fun asciiMapsOneBytePerChar() {
    val map = PFreeTypeFont.byteToCharIndices("abc")
    // 3 bytes + 1 sentinel entry.
    assertEquals(4, map.size)
    assertEquals(listOf(0, 1, 2, 3), map.toList())
  }

  @Test
  fun sentinelEntryIsTextLength() {
    val map = PFreeTypeFont.byteToCharIndices("ab")
    assertEquals(2, map.last())
  }

  @Test
  fun twoByteCharactersShareTheirCharIndex() {
    // "é" is 2 bytes in UTF-8 and 1 char.
    val map = PFreeTypeFont.byteToCharIndices("é")
    assertEquals(3, map.size) // 2 bytes + sentinel
    assertEquals(0, map[0])
    assertEquals(0, map[1])
    assertEquals(1, map[2])
  }

  @Test
  fun threeByteCharactersMapEveryByteToTheSameChar() {
    // "中" is 3 bytes and 1 char.
    val map = PFreeTypeFont.byteToCharIndices("中")
    assertEquals(4, map.size)
    assertEquals(0, map[0])
    assertEquals(0, map[1])
    assertEquals(0, map[2])
    assertEquals(1, map[3])
  }

  @Test
  fun surrogatePairsMapToTheHighSurrogateIndex() {
    // "😀" is 4 UTF-8 bytes and 2 chars (a surrogate pair).
    val text = "😀"
    val map = PFreeTypeFont.byteToCharIndices(text)
    assertEquals(5, map.size) // 4 bytes + sentinel
    assertEquals(0, map[0])
    assertEquals(0, map[1])
    assertEquals(0, map[2])
    assertEquals(0, map[3])
    assertEquals(2, map[4]) // after the pair
  }

  @Test
  fun mixedAsciiAndMultibyteStaysAligned() {
    val text = "aé中"
    val map = PFreeTypeFont.byteToCharIndices(text)
    // a (1) + é (2) + 中 (3) = 6 bytes + sentinel
    assertEquals(7, map.size)
    assertEquals(0, map[0]) // 'a'
    assertEquals(1, map[1]) // 'é' first byte
    assertEquals(1, map[2]) // 'é' second byte
    assertEquals(2, map[3]) // '中' first byte
    assertEquals(3, map[6]) // sentinel
  }

  // -----------------------------------------------------------------------
  // glyphCharIndices
  // -----------------------------------------------------------------------

  @Test
  fun glyphCharIndicesFollowsClusters() {
    val text = "abc"
    val glyphs = listOf(glyph(0f, 5f, 0), glyph(5f, 5f, 1), glyph(10f, 5f, 2))
    assertContentEquals(intArrayOf(0, 1, 2), PFreeTypeFont.glyphCharIndicesOf(text, glyphs))
  }

  @Test
  fun glyphCharIndicesWithLigatureSharesTheFirstChar() {
    // "->" shaped as one glyph: cluster 0 covers both chars.
    val text = "->"
    val glyphs = listOf(glyph(0f, 10f, 0))
    assertContentEquals(intArrayOf(0), PFreeTypeFont.glyphCharIndicesOf(text, glyphs))
  }

  @Test
  fun emptyGlyphListGivesEmptyIndices() {
    assertContentEquals(intArrayOf(), PFreeTypeFont.glyphCharIndicesOf("abc", emptyList()))
  }

  // -----------------------------------------------------------------------
  // caretPositionsOf
  // -----------------------------------------------------------------------

  @Test
  fun caretPositionsMarkEveryCharacterBoundary() {
    val text = "abc"
    val glyphs = listOf(glyph(0f, 5f, 0), glyph(5f, 5f, 1), glyph(10f, 5f, 2))
    val positions = PFreeTypeFont.caretPositionsOf(text, glyphs)
    assertEquals(4, positions.size)
    assertContentEquals(floatArrayOf(0f, 5f, 10f, 15f), positions)
  }

  @Test
  fun emptyTextGivesASingleZeroBoundary() {
    assertContentEquals(floatArrayOf(0f), PFreeTypeFont.caretPositionsOf("", emptyList()))
  }

  @Test
  fun trailingSpacesSitAtLineEnd() {
    // Trailing spaces produce no glyphs, so their boundaries must snap to the end of the line.
    val text = "ab  "
    val glyphs = listOf(glyph(0f, 5f, 0), glyph(5f, 5f, 1))
    val positions = PFreeTypeFont.caretPositionsOf(text, glyphs)
    assertEquals(5, positions.size)
    assertEquals(10f, positions[4], 0.001f)
    assertEquals(10f, positions[3], 0.001f)
  }

  @Test
  fun caretPositionsAreMonotonic() {
    val text = "val x = 1"
    val glyphs = text.indices.map { glyph(it * 5f, 5f, it) }
    val positions = PFreeTypeFont.caretPositionsOf(text, glyphs)
    for (i in 1 until positions.size) {
      assertTrue(positions[i] >= positions[i - 1], "boundary $i went backwards")
    }
  }
}
