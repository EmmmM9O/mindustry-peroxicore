package peroxicore.ciallo.ops

import peroxicore.ciallo.*
import peroxicore.ciallo.value.*

/**
 * Receiver-first forms of the variable operations: `value localTo @x`.
 *
 * `@x local 1` writes the value into the name; these flip it around so a whole expression can be
 * assigned without a temporary:
 *
 * ```
 * at(5, 5) mountTo @center
 * region(0, 0, 4, 4) localTo @area
 * "long label" setTo @caption
 * ```
 *
 * They are handled before any value's own member table, because the receiver may be *any* value —
 * a host object, a number, a string. The target must be a name literal (`@x`), which is what
 * distinguishes them from a normal member call.
 */
object CialloReceiverAssignment : CialloMemberHandler, CialloMemberPredicate {
  override val label: String get() = "receiver assignment"

  /** Only the three names are claimed; every other member request falls through untouched. */
  override fun accepts(receiver: CialloValue, name: String): Boolean = name in operationNames

  override fun call(
    context: CialloCallContext,
    receiver: CialloValue,
    name: String,
    args: List<CialloValue>?,
  ): CialloValue? {
    if (name !in operationNames) return null
    // A property read (`value.mountTo` with no call) is not an assignment; let the value answer.
    val argument = args?.singleOrNull() ?: return null
    val symbol =
      argument as? CialloSymbol
        ?: throw CialloRuntimeException(
          "'$name' expects a name literal, as in 'value $name @target'; got ${argument.display()}"
        )
    val value = context.resolve(receiver)
    when (name) {
      "localTo" -> {
        context.interpreter.localScopeFor(symbol).defineLocal(simpleName(name, symbol), value)
      }
      "mountTo" -> {
        context.interpreter.globalScopeOf(symbol).defineGlobal(simpleName(name, symbol), value)
      }
      else -> context.interpreter.assignSymbol(symbol, value)
    }
    return value
  }

  private fun simpleName(operation: String, symbol: CialloSymbol): String {
    if (symbol.path.size != 1) {
      throw CialloRuntimeException("'$operation' needs a simple name, got @" + symbol.name)
    }
    return symbol.path[0]
  }

  private val operationNames = setOf("localTo", "mountTo", "setTo")
}
