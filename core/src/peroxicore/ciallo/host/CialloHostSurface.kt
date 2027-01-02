package peroxicore.ciallo.host

/**
 * Host-visible description of everything a [CialloHostBinder] registered, for completion and
 * documentation.
 *
 * The binder publishes functions into a scope that only scripts see, and member tables travel with
 * wrapped values, so neither is enumerable from [CialloEnvironment] alone. Hosts that want the
 * editor to complete their surface publish a snapshot here:
 *
 * ```kotlin
 * binder.install()
 * environment.publishHostSurface(binder.surface())
 * ```
 *
 * Keys are the same names scripts use: free-function names, receiver type aliases and action
 * names. The surface is a plain value snapshot; call [peroxicore.ciallo.host.CialloHostBinder.surface]
 * again after adding more bindings.
 */
class CialloHostSurface @JvmOverloads constructor(
  /** Free function name to its overload parameter lists. */
  val functions: Map<String, List<List<CialloHostParam>>> = emptyMap(),
  /** Receiver type alias (`Point`) to member name to overload parameter lists. */
  val members: Map<String, Map<String, List<List<CialloHostParam>>>> = emptyMap(),
  /** Deferred action name to the modifier names its overloads accept (`build` -> `config`, ...). */
  val actions: Map<String, Set<String>> = emptyMap(),
  /** Receiver type alias to the host class it wraps, so a value can be matched to [members]. */
  val aliases: Map<String, Class<*>> = emptyMap(),
  /**
   * Free function name to every alias its overloads return.
   *
   * A name may have several overloads with different result types (`at(Int, Int)` returns `Point`,
   * `at(Float, Float)` returns `Vec`); completion offers the union of their members, so no
   * overload's surface is lost.
   */
  val functionReturns: Map<String, List<String>> = emptyMap(),
  /** Receiver type alias to member name to every alias that member's overloads return. */
  val memberReturns: Map<String, Map<String, List<String>>> = emptyMap(),
  /** Free function name to its documentation text, shown in the completion detail tip. */
  val functionDocs: Map<String, String> = emptyMap(),
  /** Receiver type alias to member name to its documentation text. */
  val memberDocs: Map<String, Map<String, String>> = emptyMap(),
  /**
   * Free function name to every alias its thenable result resolves to.
   *
   * A `Promise<Self, Building?>` action (`build`, `highlight`, ...) resolves in `then { @it ... }`;
   * completion uses this alias to offer the resolved value's members.
   */
  val functionResolvedReturns: Map<String, List<String>> = emptyMap(),
  /** Receiver type alias to member name to every alias it resolves to when thenable. */
  val memberResolvedReturns: Map<String, Map<String, List<String>>> = emptyMap(),
) {
  /** Rendered signatures for a host free function, e.g. `at(x, y)`. */
  fun functionSignatures(name: String): List<String> = render(functions[name].orEmpty())

  /** Rendered signatures for a member of [typeName], e.g. `setBlock(block)`. */
  fun memberSignatures(typeName: String, name: String): List<String> =
    render(members[typeName]?.get(name).orEmpty())

  /** Every member name [typeName] exposes, across all tables the host registered. */
  fun memberNames(typeName: String): Collection<String> = members[typeName]?.keys.orEmpty()

  /** Every alias [name] may return, or an empty list for a command/scalar. */
  fun functionReturnAliases(name: String): List<String> = functionReturns[name].orEmpty()

  /** Every alias `typeName.name` may return. */
  fun memberReturnAliases(
    typeName: String,
    name: String,
  ): List<String> = memberReturns[typeName]?.get(name).orEmpty()

  /** Every alias a free function's thenable result resolves to, or empty for non-thenables. */
  fun functionResolvedAliases(name: String): List<String> =
    functionResolvedReturns[name].orEmpty()

  /** Every alias `typeName.name`'s thenable result resolves to. */
  fun memberResolvedAliases(
    typeName: String,
    name: String,
  ): List<String> = memberResolvedReturns[typeName]?.get(name).orEmpty()

  /** The [CialloHostParam]s of one overload, for tooltips. */
  fun functionParams(name: String): List<List<CialloHostParam>> = functions[name].orEmpty()

  /** Documentation of a host free function, or `""`. */
  fun functionDoc(name: String): String = functionDocs[name].orEmpty()

  /** Documentation of a member, or `""`. */
  fun memberDoc(typeName: String, name: String): String = memberDocs[typeName]?.get(name).orEmpty()

  /**
   * This surface plus [other], later entries winning per name.
   *
   * Hosts that register several independent surfaces (one per Ponder scene, say) merge them into
   * [peroxicore.ciallo.CialloEnvironment.hostSurface] so no binding disappears.
   */
  fun mergedWith(other: CialloHostSurface): CialloHostSurface =
    CialloHostSurface(
      functions = functions + other.functions,
      members =
        (members.keys + other.members.keys).associateWith { typeName ->
          members[typeName].orEmpty() + other.members[typeName].orEmpty()
        },
      actions = actions + other.actions,
      aliases = aliases + other.aliases,
      functionReturns = mergeAliasLists(functionReturns, other.functionReturns),
      memberReturns =
        (memberReturns.keys + other.memberReturns.keys).associateWith { typeName ->
          mergeByName(memberReturns[typeName].orEmpty(), other.memberReturns[typeName].orEmpty())
        },
      functionDocs = functionDocs + other.functionDocs,
      memberDocs =
        (memberDocs.keys + other.memberDocs.keys).associateWith { typeName ->
          memberDocs[typeName].orEmpty() + other.memberDocs[typeName].orEmpty()
        },
      functionResolvedReturns = mergeAliasLists(functionResolvedReturns, other.functionResolvedReturns),
      memberResolvedReturns =
        (memberResolvedReturns.keys + other.memberResolvedReturns.keys).associateWith { typeName ->
          mergeByName(memberResolvedReturns[typeName].orEmpty(), other.memberResolvedReturns[typeName].orEmpty())
        },
    )

  private fun mergeAliasLists(
    left: Map<String, List<String>>,
    right: Map<String, List<String>>,
  ): Map<String, List<String>> =
    (left.keys + right.keys).associateWith { key ->
      (left[key].orEmpty() + right[key].orEmpty()).distinct()
    }

  private fun mergeByName(
    left: Map<String, List<String>>,
    right: Map<String, List<String>>,
  ): Map<String, List<String>> =
    (left.keys + right.keys).associateWith { key ->
      (left[key].orEmpty() + right[key].orEmpty()).distinct()
    }

  private fun render(overloads: List<List<CialloHostParam>>): List<String> =
    overloads.map { params ->
      params.joinToString(", ", "(", ")") { param -> param.name + ": " + param.describe() }
    }

  companion object {
    val EMPTY: CialloHostSurface = CialloHostSurface()
  }
}
