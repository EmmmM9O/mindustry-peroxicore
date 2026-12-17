package peroxicore.ciallo

import kotlin.test.*

class CialloDiagnosticsTest {
  @Test
  fun validSourceHasNoDiagnostics() {
    val source = "target @Blocks.x\n@x local 3\nprint @x"
    assertTrue(CialloDiagnostics.diagnose(source).isEmpty())
  }

  @Test
  fun emptySourceIsClean() {
    assertTrue(CialloDiagnostics.diagnose("").isEmpty())
    assertTrue(CialloDiagnostics.diagnose("   \n  ").isEmpty())
  }

  @Test
  fun malformedTokenIsReportedAtItsLine() {
    val problems = CialloDiagnostics.diagnose("print 1\n@x local $\nprint 2")
    assertTrue(problems.isNotEmpty())
    assertEquals(1, problems.first().line)
  }

  @Test
  fun unclosedBlockIsReported() {
    val problems = CialloDiagnostics.diagnose("world(11, 11) {\n  fillFloor @Blocks.stone\n")
    assertTrue(problems.isNotEmpty())
  }

  @Test
  fun unterminatedStringIsReported() {
    val problems = CialloDiagnostics.diagnose("print \"oops")
    assertTrue(problems.isNotEmpty())
  }

  @Test
  fun cialloLanguageIsWiredToDiagnostics() {
    assertSame(CialloDiagnostics, peroxicore.ui.CodeLanguage.CIALLO.diagnostics)
    val environment = CialloEnvironment(output = { })
    assertSame(CialloDiagnostics, CialloCodeLanguage.of(environment).diagnostics)
  }
}

class CialloStructureTest {
  @Test
  fun topLevelStatementShowsItsHead() {
    val result = CialloStructure.structureAt("print 1\n@x local 2", 0)
    assertEquals(listOf("print"), result)
  }

  @Test
  fun nestedBlockShowsEnclosingChain() {
    val source = "frame(1s) {\n  ifTrue(true) {\n    at(1, 2) build @Blocks.duo\n  }\n}"
    val result = CialloStructure.structureAt(source, 2)
    assertEquals(listOf("frame", "ifTrue", "at"), result)
  }

  @Test
  fun unclosedBlockStillReportsEnclosingChain() {
    val source = "world(11, 11) {\n  fillFloor @Blocks.stone\n"
    val result = CialloStructure.structureAt(source, 1)
    assertEquals(listOf("world", "fillFloor"), result)
  }

  @Test
  fun blankLineInsideBlockShowsOnlyEnclosingBlocks() {
    val source = "world(11, 11) {\n\n  fillFloor @Blocks.stone\n}"
    val result = CialloStructure.structureAt(source, 1)
    assertEquals(listOf("world"), result)
  }
}
