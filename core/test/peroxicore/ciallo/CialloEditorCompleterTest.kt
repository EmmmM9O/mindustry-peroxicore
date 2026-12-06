package peroxicore.ciallo

import peroxicore.ciallo.host.*
import peroxicore.ciallo.value.*
import peroxicore.ui.*
import kotlin.test.*

class CialloEditorCompleterTest {
  private fun complete(completer: CodeCompleter, text: String): List<CodeCompletion> =
    completer.complete(CodeCompletionContext.of(text, text.length))

  private fun environment() =
    CialloEnvironment(output = { })
      .also { environment ->
        environment.global("alpha", CialloInt(1))
        environment.symbol("obj", CialloObj(linkedMapOf("field" to CialloInt(2))))
        environment.native(
          "at",
          listOf(CialloType.Int, CialloType.Int),
        ) { _, _ -> CialloStr("point") }
      }

  // -----------------------------------------------------------------------
  // Base surface
  // -----------------------------------------------------------------------

  @Test
  fun offersNativesWithTheirSignatures() {
    val completer = CialloEditorCompleter(environment())
    val at = complete(completer, "at").single()
    assertEquals("at", at.label)
    assertEquals("at(Int, Int)", at.detail)
  }

  @Test
  fun offersGlobalsSymbolsAndMembers() {
    val completer = CialloEditorCompleter(environment())
    assertTrue(complete(completer, "alph").any { it.label == "alpha" })
    assertTrue(complete(completer, "@alp").any { it.label == "@alpha" })
    assertTrue(complete(completer, "obj.fi").any { it.label == "obj.field" })
    assertTrue(complete(completer, "@obj.fi").any { it.label == "@obj.field" })
  }

  @Test
  fun templatesAreOfferedWithTheirCaret() {
    val completer = CialloEditorCompleter(environment())
    val repeat = complete(completer, "rep").single { it.label == "repeat" }
    assertEquals(CodeCompletionKind.SNIPPET, repeat.kind)
    // The snippet inserts `repeat (...) { ... }` and leaves the caret inside the parentheses.
    assertEquals("repeat (".length, repeat.caretOffset)
    assertTrue(repeat.text.startsWith("repeat ("))
  }

  // -----------------------------------------------------------------------
  // Host surface
  // -----------------------------------------------------------------------

  private class Point(val x: Int, val y: Int)

  private fun hostEnvironment(): Pair<CialloEnvironment, CialloHostBinder> {
    val environment = environment()
    val binder = CialloHostBinder(CialloNativeTarget { name, function -> environment.native(name, function) })
    binder.alias(Point::class.java, "Point")
    binder.free("build", listOf(CialloParams.host("block", Point::class.java))) { _, args -> args[0] }
    binder.member(Point::class.java, "shift", listOf(CialloParams.int("dx"), CialloParams.int("dy"))) {
        _,
        receiver,
        _ ->
      receiver
    }
    environment.symbol("point", binder.wrap(Point(1, 2)))
    environment.hostSurface = binder.surface()
    return environment to binder
  }

  @Test
  fun offersHostFunctionsWithSignatures() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    val build = complete(completer, "bui").single { it.label == "build" }
    assertEquals("(block: Point)", build.detail)
    assertEquals(CodeCompletionKind.FUNCTION, build.kind)
  }

  @Test
  fun offersHostMembersOfAValue() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    val shift = complete(completer, "point.shi").single()
    assertEquals("point.shift", shift.label)
    assertEquals("(dx: Int, dy: Int)", shift.detail)
  }

  @Test
  fun hostMembersNeedTheAliasedReceiver() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // `alpha` is an Int, so the Point members must not leak into its completion.
    assertTrue(complete(completer, "alpha.shi").isEmpty())
  }

  @Test
  fun scopeNamesAreOffered() {
    val environment = environment()
    val completer = CialloEditorCompleter(environment)
    // A host Natives map published into a block scope is enumerable through CialloScope.
    val natives = CialloNatives().apply { function("showConfig") { _, _ -> CialloNil.INSTANCE } }
    val scope = CialloScope.global().child(CialloNativesBacking(natives))
    val scoped = CialloEditorCompleter(environment, scope)
    assertTrue(complete(scoped, "show").any { it.label == "showConfig" })
    assertTrue(complete(completer, "show").isEmpty())
  }

  @Test
  fun offersActionModifiersAfterTheActionName() {
    val environment = environment()
    val binder = CialloHostBinder(CialloNativeTarget { name, function -> environment.native(name, function) })
    binder.alias(Point::class.java, "Point")
    binder.free("at", listOf(CialloParams.int("x"), CialloParams.int("y"))) { _, args -> args[0] }
    binder.positionFunction = "at"
    binder.action(
      Point::class.java,
      "build",
      listOf(CialloParams.host("block", Point::class.java), CialloParams.int("rotation", { 0 })),
    ) { _, receiver, _ -> receiver }
    environment.hostSurface = binder.surface()

    val completer = CialloEditorCompleter(environment)
    // The line starts with `build`, so its modifiers are offered; nothing else would be.
    val modifier = complete(completer, "build @Blocks.duo rot").singleOrNull { it.label == "rotation" }
    assertNotNull(modifier)
    assertEquals("modifier of build", modifier.detail)

    // A different statement head must not offer them.
    assertTrue(complete(completer, "print rot").none { it.label == "rotation" })
  }

  @Test
  fun completionHintsAreOfferedAsFunctions() {
    val environment = environment()
    environment.completionHints["frame"] = "frame(time: Float|Time) { ... }"
    val completer = CialloEditorCompleter(environment)
    val frame = complete(completer, "fra").single { it.label == "frame" }
    assertEquals(CodeCompletionKind.FUNCTION, frame.kind)
    assertEquals("frame(time: Float|Time) { ... }", frame.detail)
  }

  @Test
  fun caretAtZeroWithLeadingNewlineDoesNotThrow() {
    val completer = CialloEditorCompleter(environment())
    // Regression: `lineStart` used to be computed with `lastIndexOf('\n', 0)`, which found the
    // leading newline and made `substring` start after the caret.
    assertNotNull(completer.complete(CodeCompletionContext.of("\nprint", 0)))
  }

  @Test
  fun bestMatchIsPreselected() {
    val environment = CialloEnvironment(output = { })
    environment.global("alpha", CialloInt(1))
    environment.global("alphabet", CialloInt(1))
    val completer = CialloEditorCompleter(environment)
    val result = complete(completer, "alph")
    assertTrue(result.first().preselect)
    assertTrue(result.drop(1).none { it.preselect })
  }
}
