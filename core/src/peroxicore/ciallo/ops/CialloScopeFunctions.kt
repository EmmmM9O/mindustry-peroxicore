package peroxicore.ciallo.ops

import peroxicore.ciallo.*
import peroxicore.ciallo.value.*

/**
 * Universal scope functions mirroring Kotlin's:
 *
 * - `value.apply { ... }`: block receiver is the value, returns the value.
 * - `value.also { ... }`: block receiver (`it`) is the value, returns the value.
 * - `value.let { ... }`: block receiver (`it`) is the value, returns the block result.
 *
 * Ciallo has no implicit `this`, so `apply`/`also` also bind `it`; the block scope is backed by
 * the value's member table, letting `[1, 2].apply { add(3) }` call `add` unqualified. `apply`
 * keeps its receiver-specific forms for objects/arrays/blocks/Java fields by consulting the
 * receiver's own member table first.
 *
 * A block that throws is handed to [CialloEnvironment.errorHandler] when the host installed one:
 * these functions run inside scene replay from the game's update loop, so an uncaught error would
 * crash the game instead of failing just that statement. Without a handler the error propagates.
 */
object CialloScopeFunctions : CialloMemberHandler, CialloMemberPredicate {
  override val label: String get() = "scope functions"

  private val names = setOf("apply", "also", "let")

  override fun accepts(receiver: CialloValue, name: String): Boolean = name in names

  override fun call(
    context: CialloCallContext,
    receiver: CialloValue,
    name: String,
    args: List<CialloValue>?,
  ): CialloValue? {
    if (name !in names) return null
    val callArgs = args ?: return null
    val target = context.resolve(receiver)
    if (name == "apply") {
      // Preserve existing receiver-specific apply (obj field scope / array / block / Java fields).
      val native = target.members.call(context, target, "apply", callArgs)
      if (native != null) return native
    }
    val block =
      callArgs.singleOrNull() as? CialloBlockValue
        ?: throw CialloRuntimeException("'$name' expects a block, as in 'value $name { ... }'")
    // Ciallo has no implicit `this`; the block scope is backed by the value's member table so
    // `[1, 2].apply { add(3) }` resolves `add` on the array, with `it` also bound to the value.
    val valueBacking = CialloValueScopeBacking(target)
    val scope = block.block.closure.child(valueBacking)
    scope.defineLocal("it", target)
    val result =
      context.guarded("value $name { ... }", CialloNil.INSTANCE) {
        context.interpreter.executeBlockInScope(block.block, scope)
      }
    return if (name == "let") result else target
  }
}

/**
 * Exposes a value's member table as variables of a block scope, so unqualified calls inside
 * `value.apply { add(3) }` dispatch to the value's members.
 */
class CialloValueScopeBacking(private val value: CialloValue) : CialloScopeBacking {
  override fun get(name: String): CialloValue? =
    if (!memberNames().contains(name)) null else CialloMemberValue(value, name)

  override fun contains(name: String): Boolean = memberNames().contains(name)

  override fun set(name: String, value: CialloValue): Boolean = false

  /** The value's member names, so the editor can complete them inside `apply` blocks. */
  override fun names(): Collection<String> = memberNames()

  /**
   * Everything the value answers as a member name.
   *
   * A table's explicit entries are listed by [CialloMemberTable.exposedNames]; an open table whose
   * fallback answers names it cannot enumerate (the query table of `config()`/`dialog()`) advertises
   * them through [CialloMembers.acceptedNames]. Both sources together are what unqualified calls
   * inside `apply { ... }` may resolve.
   */
  private fun memberNames(): Collection<String> {
    val table = value.memberTableView()
    val explicit = table?.exposedNames().orEmpty()
    val dynamic = value.memberTarget().members.acceptedNames()
    return (explicit + dynamic).distinct()
  }
}

/** A member name exposed as a scope variable: reading returns the property, calling invokes it. */
class CialloMemberValue(
  private val receiver: CialloValue,
  private val name: String,
) : CialloCallableValue {
  override val kind: CialloKind get() = CialloKind.Host

  override val members: CialloMembers get() = emptyMembers

  override fun display(): String = name

  override fun call(context: CialloCallContext, args: List<CialloValue>): CialloValue =
    context.interpreter.callMember(receiver, name, args)
}

private val emptyMembers = object : CialloMembers {}
