package peroxicore.ciallo

import peroxicore.ciallo.value.*
import kotlin.test.*

/**
 * Receiver-first variable assignment: `value localTo @x`, `mountTo`, `setTo`.
 *
 * They exist so an expression can be assigned without a temporary: `at(5, 5) mountTo @center`
 * instead of `@center mount(at(5, 5))`.
 */
class CialloReceiverAssignmentTest {
  private fun run(source: String): List<String> {
    val lines = mutableListOf<String>()
    CialloEngine(CialloEnvironment(output = { lines += it })).execute(source)
    return lines
  }

  @Test
  fun mountToAssignsTheReceiver() {
    assertEquals(listOf("42"), run("42 mountTo @x\nprint(@x)"))
  }

  @Test
  fun localToAssignsTheReceiver() {
    assertEquals(listOf("7"), run("\"7\" localTo @s\nprint(@s)"))
  }

  @Test
  fun setToUpdatesAnExistingVariable() {
    assertEquals(listOf("2", "5"), run("@n mount 2\nprint(@n)\n5 setTo @n\nprint(@n)"))
  }

  @Test
  fun worksWithADottedMemberForm() {
    // `value.mountTo(@x)` is the same operation, spelled like a normal member call.
    assertEquals(listOf("3"), run("[1, 2, 3] mountTo @a\nprint(@a.size)"))
    assertEquals(listOf("3"), run("[1, 2, 3].mountTo(@a)\nprint(@a.size)"))
  }

  @Test
  fun assignsAnExpressionResult() {
    // The receiver may be a whole chain; the resolved result is what gets stored.
    assertEquals(listOf("3"), run("[10, 20, 30] localTo @list\nprint(@list.size)"))
    // A literal call result works the same way.
    assertEquals(listOf("3"), run("1.add(2) localTo @sum\nprint(@sum)"))
  }
  @Test
  fun localToUsesTheCurrentScope() {
    // `local` inside a block stays in the block scope.
    val lines = mutableListOf<String>()
    CialloEngine(CialloEnvironment(output = { lines += it }))
      .execute("run {\n  5 localTo @inner\n  print(@inner)\n}")
    assertEquals(listOf("5"), lines)
  }

  @Test
  fun mountToWritesToTheGlobalScope() {
    val lines = mutableListOf<String>()
    CialloEngine(CialloEnvironment(output = { lines += it }))
      .execute("run {\n  5 mountTo @out\n}\nprint(@out)")
    assertEquals(listOf("5"), lines)
  }

  @Test
  fun setToFailsForAnUndefinedVariable() {
    assertFailsWith<CialloRuntimeException> { run("1 setTo @missing") }
  }

  @Test
  fun targetMustBeANameLiteral() {
    assertFailsWith<CialloRuntimeException> { run("1 mountTo 2") }
  }

  @Test
  fun dottedPathTargetIsRejected() {
    assertFailsWith<CialloRuntimeException> { run("@obj local 0\n1 mountTo @obj.field") }
  }
}
