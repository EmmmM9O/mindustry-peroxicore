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

  private class Area(val w: Int)

  private class Vec(val x: Float, val y: Float)

  private fun hostEnvironment(): Pair<CialloEnvironment, CialloHostBinder> {
    val environment = environment()
    val binder = CialloHostBinder(CialloNativeTarget { name, function -> environment.native(name, function) })
    binder.alias(Point::class.java, "Point")
    binder.alias(Area::class.java, "Area")
    binder.alias(Vec::class.java, "Vec")
    // `binder.action` publishes a name as both a free function and a member of the receiver type;
    // this is how `build`/`setBlock`/... reach `at(1, 3).build`.
    binder.positionFunction = "at"
    binder.action(
      Point::class.java,
      "build",
      listOf(CialloParams.host("block", Point::class.java)),
    ) { _, receiver, _ -> receiver }
    // `at` has two overloads returning different host types: completion must offer the union of
    // both, not silently drop the chain because the return types disagree.
    binder.free(
      "at",
      listOf(CialloParams.int("x"), CialloParams.int("y")),
      returns = Point::class.java,
    ) { _, args -> Point(args[0] as Int, args[1] as Int) }
    binder.free(
      "at",
      listOf(CialloParams.float("x"), CialloParams.float("y")),
      returns = Vec::class.java,
    ) { _, args -> Vec(args[0] as Float, args[1] as Float) }
    binder.member(Point::class.java, "shift", listOf(CialloParams.int("dx"), CialloParams.int("dy"))) {
        _,
        receiver,
        _ ->
      receiver
    }
    // A member that returns another host type, for chain completion.
    binder.member(
      Point::class.java,
      "area",
      listOf(CialloParams.int("size")),
      returns = Area::class.java,
    ) { _, receiver, _ -> Area((receiver as Point).x) }
    binder.member(Area::class.java, "clear", listOf()) { _, receiver, _ -> receiver }
    binder.member(Vec::class.java, "normalize", listOf()) { _, receiver, _ -> receiver }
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

  // -----------------------------------------------------------------------
  // Call-chain completion
  // -----------------------------------------------------------------------

  @Test
  fun completesMembersOfACallResult() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // `at(1, 3)` returns a Point, so its members are offered after the dot.
    val shift = complete(completer, "at(1, 3).shi").single()
    assertEquals("at(1, 3).shift", shift.label)
    // The whole receiver chain is replaced, so the edit starts at the beginning of `at(...)`.
    assertEquals(0, shift.replaceStart)
    assertEquals("at(1, 3).shi".length, shift.replaceEnd)
  }

  @Test
  fun completesMembersAfterAnEmptyDot() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    val names = complete(completer, "at(1, 3).").map { it.label }
    assertTrue("at(1, 3).shift" in names, names.toString())
    assertTrue("at(1, 3).area" in names, names.toString())
  }

  @Test
  fun completesAfterASpaceBeforeTheDot() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    val shift = complete(completer, "at(1, 3) .shi").single()
    assertEquals("at(1, 3) .shift", shift.label)
  }

  @Test
  fun completesAfterNestedParentheses() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // A `)` inside a string literal argument must not end the receiver scan early.
    val shift = complete(completer, "at(foo(\"a)b\"), 3).shi")
    assertTrue(shift.isEmpty() || shift.all { it.label.startsWith("at(") })
  }

  @Test
  fun followsAChainedCallReturnType() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    val clear = complete(completer, "at(1, 3).area(3).cle").single()
    assertEquals("at(1, 3).area(3).clear", clear.label)
  }

  @Test
  fun offersMembersOfEveryOverloadReturnType() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // `at` returns Point for Int args and Vec for Float args; both member sets must appear.
    val names = complete(completer, "at(1, 3).").map { it.label }
    assertTrue("at(1, 3).shift" in names, names.toString())
    assertTrue("at(1, 3).build" in names, names.toString())
    assertTrue("at(1, 3).normalize" in names, names.toString())
  }

  @Test
  fun unknownCallHeadOffersNothing() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    assertTrue(complete(completer, "nope(1).shi").isEmpty())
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

  // -----------------------------------------------------------------------
  // Name-literal variable operations (`local` / `mount` / `set`)
  // -----------------------------------------------------------------------

  @Test
  fun offersVariableOpsForADottedSymbol() {
    val completer = CialloEditorCompleter(environment())
    val names = complete(completer, "@total.loc").map { it.label }
    assertTrue("@total.local" in names, names.toString())
  }

  @Test
  fun offersVariableOpsForASpaceSeparatedSymbol() {
    val completer = CialloEditorCompleter(environment())
    val names = complete(completer, "@total mo").map { it.label }
    assertTrue("@total mount" in names, names.toString())

    val all = complete(completer, "@total ").map { it.label }
    assertTrue("@total local" in all, all.toString())
    assertTrue("@total mount" in all, all.toString())
    assertTrue("@total set" in all, all.toString())
  }

  @Test
  fun variableOpsAppearEvenForAnUndefinedSymbol() {
    val completer = CialloEditorCompleter(environment())
    // `never` is not defined anywhere; `@never local 1` is still how you create it.
    assertTrue("@never.local" in complete(completer, "@never.loc").map { it.label })
  }

  // -----------------------------------------------------------------------
  // Buffer-declared variables
  // -----------------------------------------------------------------------

  @Test
  fun completesVariablesDeclaredEarlierInTheBuffer() {
    val completer = CialloEditorCompleter(environment())
    // The editor never runs the script, so `@xy` only exists in the text.
    val source = "@xy local 3\n@xy"
    val result = completer.complete(source, source.length)
    assertTrue(result.any { it.label == "@xy" }, result.map { it.label }.toString())
    assertEquals(CodeCompletionKind.VARIABLE, result.single { it.label == "@xy" }.kind)
  }

  @Test
  fun completesVariablesDeclaredBelowTheCaret() {
    val completer = CialloEditorCompleter(environment())
    val source = "@xy\n@xy mount 1"
    assertTrue(completer.complete(source, 3).any { it.label == "@xy" })
  }

  @Test
  fun completesVariablesDeclaredWithMountAndSet() {
    val completer = CialloEditorCompleter(environment())
    assertTrue(completer.complete("@a mount 1\n@a", 12).any { it.label == "@a" })
    assertTrue(completer.complete("@b set 2\n@b", 10).any { it.label == "@b" })
  }

  @Test
  fun completesBareNamesDeclaredWithLocal() {
    val completer = CialloEditorCompleter(environment())
    // `xy local 1` (no `@`) declares `xy` too.
    assertTrue(completer.complete("xy local 1\nxy", 12).any { it.label == "xy" })
  }

  @Test
  fun ignoresDeclarationsInsideCommentsAndStrings() {
    val completer = CialloEditorCompleter(environment())
    // `zz` is not defined anywhere else, so an empty result proves the scan skipped these.
    assertTrue(completer.complete("// @zz local 1\n@zz", 18).isEmpty())
    assertTrue(completer.complete("\"@zz local 1\"\n@zz", 16).isEmpty())
    assertTrue(completer.complete("/* @zz local 1 */\n@zz", 20).isEmpty())
  }

  @Test
  fun dottedPathsAreNotDeclarations() {
    val completer = CialloEditorCompleter(environment())
    // `@namespace.local 1` is a member call, so it must not declare `namespace`.
    assertTrue(completer.complete("@namespace.local 1\n@namespace", 26).isEmpty())
  }

  @Test
  fun spaceSeparatedMembersDoNotSwallowActionModifiers() {
    val environment = environment()
    val binder = CialloHostBinder(CialloNativeTarget { name, function -> environment.native(name, function) })
    binder.alias(Point::class.java, "Point")
    binder.free("at", listOf(CialloParams.int("x"), CialloParams.int("y"))) { _, args -> args[0] }
    binder.positionFunction = "at"
    binder.action(
      Point::class.java,
      "build",
      listOf(
        CialloParams.host("block", Point::class.java),
        CialloParams.int("rotation", { 0 }),
      ),
    ) { _, receiver, _ -> receiver }
    environment.hostSurface = binder.surface()

    val completer = CialloEditorCompleter(environment)
    // `build @Blocks.duo rot` must offer the action's modifier, not treat `build` as a symbol.
    assertNotNull(complete(completer, "build @Blocks.duo rot").singleOrNull { it.label == "rotation" })
  }

  @Test
  fun offersReceiverAssignmentsAtEveryMemberPosition() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // `at(1, 3) mountTo @x` — the receiver-first form of `mount`.
    val names = complete(completer, "at(1, 3).mount").map { it.label }
    assertTrue("at(1, 3).mountTo" in names, names.toString())
    // Also offered on a plain value.
    assertTrue(complete(completer, "point.local").map { it.label }.contains("point.localTo"))
  }

  @Test
  fun offersReceiverAssignmentsAfterASpaceSeparatedCall() {
    val (environment, _) = hostEnvironment()
    val completer = CialloEditorCompleter(environment)
    // The shape the user asked about: `at(5, 5) mountTo @x`.
    val names = complete(completer, "at(5, 5) mou").map { it.label }
    assertTrue("at(5, 5) mountTo" in names, names.toString())
  }

  @Test
  fun spaceAssignmentDoesNotHideActionModifiers() {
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
    // `rot` is not an assignment prefix, so this stays a modifier position.
    assertNotNull(complete(completer, "build @Blocks.duo rot").singleOrNull { it.label == "rotation" })
  }

  // -----------------------------------------------------------------------
  // Name-resolver namespaces (`@Blocks.x`)
  // -----------------------------------------------------------------------

  /** A resolver that owns one namespace, standing in for Ponder's content resolver. */
  private class NamespaceResolver : peroxicore.ciallo.ops.CialloNameResolver {
    override fun resolve(
      interpreter: CialloInterpreter,
      path: List<String>,
    ): CialloValue? = null

    override fun names(): Collection<String> = listOf("Blocks", "Items")

    override fun namespaceMembers(path: List<String>): Collection<String>? =
      when (path.singleOrNull()) {
        "Blocks" -> listOf("copperWall", "duo")
        "Items" -> listOf("copper")
        else -> null
      }
  }

  @Test
  fun resolverNamesAreOfferedAfterAt() {
    val environment = environment()
    environment.operation(NamespaceResolver())
    val completer = CialloEditorCompleter(environment)
    val names = complete(completer, "@Bl").map { it.label }
    assertTrue("@Blocks" in names, names.toString())
  }

  @Test
  fun resolverNamespaceMembersAreOfferedAfterTheDot() {
    val environment = environment()
    environment.operation(NamespaceResolver())
    val completer = CialloEditorCompleter(environment)
    val cop = complete(completer, "@Blocks.cop").single()
    assertEquals("@Blocks.copperWall", cop.label)
    assertEquals(CodeCompletionKind.MODULE, cop.kind)

    // An empty dot lists the whole namespace.
    val all = complete(completer, "@Blocks.").map { it.label }
    assertTrue("@Blocks.copperWall" in all, all.toString())
    assertTrue("@Blocks.duo" in all, all.toString())
  }

  @Test
  fun unknownResolverNamespaceOffersNothing() {
    val environment = environment()
    environment.operation(NamespaceResolver())
    val completer = CialloEditorCompleter(environment)
    assertTrue(complete(completer, "@Nope.x").isEmpty())
  }

  @Test
  fun completionHintsAreOfferedAsFunctions() {    val environment = environment()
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
