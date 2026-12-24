package peroxicore.ciallo

import peroxicore.ciallo.value.*

/** A map-like backing store for a scope; used by object-backed and host-backed blocks. */
interface CialloScopeBacking {
  fun get(name: String): CialloValue?

  fun contains(name: String): Boolean

  fun set(name: String, value: CialloValue): Boolean

  /**
   * Names this backing can answer, for completion.
   *
   * Backings that cannot enumerate (a reflected JVM object, for example) return an empty list;
   * completion then simply has nothing extra to offer.
   */
  fun names(): Collection<String> = emptyList()
}

/** Exposes the fields of a Ciallo object as the variables of a scope. */
class CialloObjScopeBacking(private val obj: CialloObj) : CialloScopeBacking {
  override fun get(name: String): CialloValue? = obj.fields[name]

  override fun contains(name: String): Boolean = obj.fields.containsKey(name)

  override fun set(name: String, value: CialloValue): Boolean {
    if (!obj.fields.containsKey(name)) return false
    obj.fields[name] = value
    return true
  }

  override fun names(): Collection<String> = obj.fields.keys
}

/**
 * Exposes the fields of a host JVM object as the variables of a scope.
 *
 * The backing is not enumerable: its names are whatever reflection finds, so completion omits them
 * rather than guessing.
 */
class CialloJavaScopeBacking(
  private val target: Any,
  private val sandbox: CialloSandbox,
  private val bridge: CialloJavaBridge,
) : CialloScopeBacking {
  override fun get(name: String): CialloValue? =
    if (bridge.hasField(target, name)) {
      bridge.getMember(target, name, sandbox)
    } else {
      null
    }

  override fun contains(name: String): Boolean = bridge.hasField(target, name)

  override fun set(name: String, value: CialloValue): Boolean {
    if (!bridge.hasField(target, name)) return false
    bridge.setMember(target, name, value, sandbox)
    return true
  }
}

/**
 * Lexical scope used by the Ciallo interpreter.
 *
 * The root scope is the global scope.  [local] definitions live in the scope
 * where they are executed; [mount] definitions always go to the root.  A scope
 * may also be backed by an object or a host object, in which case its members
 * behave like local variables for that block.
 */
class CialloScope private constructor(
  val parent: CialloScope?,
  val global: Boolean,
  private val backing: CialloScopeBacking?,
) {
  private val values = LinkedHashMap<String, CialloValue>()

  companion object {
    val reserved: Set<String> = setOf("local", "mount", "set")

    fun global(): CialloScope = CialloScope(null, true, null)

    fun checkName(name: String) {
      if (name in reserved) {
        throw CialloRuntimeException("'$name' is a keyword and cannot be used as a variable name")
      }
    }
  }

  fun child(backing: CialloScopeBacking? = null): CialloScope = CialloScope(this, false, backing)

  /**
   * A nested *global* scope: lookups still reach this scope's variables, but `mount` writes here
   * instead of the true root.
   *
   * A host that re-runs a script body repeatedly (a Ponder scene loops) needs the mounts of one
   * round to be invisible and clearable in the next; this is the scope to pass as the interpreter's
   * global scope, then [clearLocals] between rounds.
   */
  fun isolated(): CialloScope = CialloScope(this, true, null)

  /** The nearest scope (self included) marked [global]; `mount` writes into it. */
  fun root(): CialloScope {
    var scope: CialloScope = this
    while (!scope.global && scope.parent != null) scope = scope.parent!!
    return scope
  }

  /** Drops every variable defined directly here; a nested global uses this to reset per round. */
  fun clearLocals() {
    values.clear()
  }

  fun containsLocal(name: String): Boolean =
    values.containsKey(name) || backing?.contains(name) == true

  /**
   * Resolves [name] from this scope outwards.  The scope's own variables win;
   * otherwise its backing (an object's fields) is consulted before the parent,
   * so a custom scope shadows the block's closure.
   */
  fun lookup(name: String): CialloValue? {
    var scope: CialloScope? = this
    while (scope != null) {
      scope.values[name]?.let { return it }
      val backing = scope.backing
      if (backing != null && backing.contains(name)) return backing.get(name)
      scope = scope.parent
    }
    return null
  }

  fun defineLocal(name: String, value: CialloValue) {
    checkName(name)
    if (containsLocal(name)) {
      throw CialloRuntimeException("local '$name' is already defined in this scope")
    }
    values[name] = value
  }

  fun defineGlobal(name: String, value: CialloValue) {
    checkName(name)
    val root = root()
    if (root.containsLocal(name)) {
      throw CialloRuntimeException("global '$name' is already defined")
    }
    root.values[name] = value
  }

  fun assign(name: String, value: CialloValue) {
    if (!assignExisting(name, value)) {
      throw CialloRuntimeException("cannot set undefined variable '$name'")
    }
  }

  /** Like [assign] but returns `false` instead of throwing when the name is undefined. */
  fun assignExisting(name: String, value: CialloValue): Boolean {
    checkName(name)
    var scope: CialloScope? = this
    while (scope != null) {
      if (scope.values.containsKey(name)) {
        scope.values[name] = value
        return true
      }
      val backing = scope.backing
      if (backing != null && backing.set(name, value)) {
        return true
      }
      scope = scope.parent
    }
    return false
  }

  fun validateAll(values: Map<String, CialloValue>) {
    values.forEach { (name, _) ->
      if (containsLocal(name)) {
        throw CialloRuntimeException("binding '$name' is already defined in this scope")
      }
    }
  }

  fun defineAll(values: Map<String, CialloValue>) {
    values.forEach { (name, value) ->
      if (containsLocal(name)) {
        throw CialloRuntimeException("binding '$name' is already defined in this scope")
      }
      this.values[name] = value
    }
  }

  fun localValues(): Map<String, CialloValue> = values

  /** Every name readable from this scope outwards, nearest definition winning. For completion. */
  fun visibleNames(): Set<String> {
    val names = LinkedHashSet<String>()
    var scope: CialloScope? = this
    while (scope != null) {
      names += scope.values.keys
      scope.backing?.let { names += it.names() }
      scope = scope.parent
    }
    return names
  }

  /** Names defined directly here, including the backing's enumerable names. */
  fun localNames(): Set<String> {
    val names = LinkedHashSet<String>()
    names += values.keys
    backing?.let { names += it.names() }
    return names
  }
}
