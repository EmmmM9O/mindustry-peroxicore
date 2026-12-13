package peroxicore.ciallo

import peroxicore.ciallo.value.*
import kotlin.test.*

/**
 * Per-round mount isolation.
 *
 * A Ponder scene replays its world + steps on every loop; `mount`ed variables must start fresh
 * each round instead of failing with "already defined" on the second pass.
 */
class CialloScopeIsolationTest {
  /**
   * Runs [source] the way a Ponder round does: a child scope of [Round.global] as the executing
   * scope, and [Round.global] as the destination of `mount`.
   */
  private fun run(
    engine: CialloEngine,
    source: String,
    round: Round,
  ) {
    engine.executeInScope(engine.parse(source), round.global.child(), round.global)
  }

  /** A Ponder-like replay round: an isolated global scope replaced on every loop. */
  private class Round(environment: CialloEnvironment) {
    val global: CialloScope = environment.globalScope.isolated()
  }

  @Test
  fun isolatedScopeStartsEmpty() {
    val environment = CialloEnvironment(output = { })
    environment.global("base", CialloInt(1))
    val isolated = environment.globalScope.isolated()
    // Its own variables start empty, but reads still fall through to the parent globals.
    assertTrue(isolated.localValues().isEmpty())
    assertEquals(CialloInt(1), isolated.lookup("base"))
  }

  @Test
  fun mountGoesIntoTheIsolatedScope() {
    val engine = CialloEngine(CialloEnvironment(output = { }))
    val round = Round(engine.environment)
    run(engine, "@counter mount 1", round)
    // The mount is visible from the round scope but not in the true environment globals.
    assertEquals(CialloInt(1), round.global.lookup("counter"))
    assertNull(engine.globalScope.lookup("counter"))
  }

  @Test
  fun clearLocalsDropsMountedVariables() {
    val engine = CialloEngine(CialloEnvironment(output = { }))
    val round = Round(engine.environment)
    run(engine, "@counter mount 1", round)
    round.global.clearLocals()
    assertNull(round.global.lookup("counter"))
    // Mounting again after the reset must not report "already defined".
    run(engine, "@counter mount 2", round)
    assertEquals(CialloInt(2), round.global.lookup("counter"))
  }

  @Test
  fun isolatedMountIsInvisibleToSiblingRounds() {
    val engine = CialloEngine(CialloEnvironment(output = { }))
    val first = Round(engine.environment)
    val second = Round(engine.environment)
    run(engine, "@value mount 7", first)
    // A second round sees nothing from the first one.
    assertNull(second.global.lookup("value"))
    // ...and can mount the same name without a duplicate error.
    run(engine, "@value mount 9", second)
    assertEquals(CialloInt(9), second.global.lookup("value"))
    assertEquals(CialloInt(7), first.global.lookup("value"))
  }

  @Test
  fun localStillStaysInTheExecutingScope() {
    val engine = CialloEngine(CialloEnvironment(output = { }))
    val round = Round(engine.environment)
    // `local` at the top level of a script lands in the scope it ran in, not the round globals.
    run(engine, "@thing local 3", round)
    assertNull(round.global.lookup("thing"))
    assertNull(engine.globalScope.lookup("thing"))
  }
}
