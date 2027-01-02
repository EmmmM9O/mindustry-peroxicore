package peroxicore.ciallo.host

import peroxicore.ciallo.*
import peroxicore.ciallo.value.*

/**
 * How a host parameter accepts script values.
 *
 * The set is intentionally small: everything else is a [Host] parameter checked
 * with `is` against a real class.  That keeps dispatch free of reflection and
 * makes the sandbox irrelevant for host bindings.
 */
enum class CialloParamKind {
  Int,
  Float,
  Str,
  Bool,
  Byte,
  Any,
  Block,
  Host,
}

/**
 * One parameter of a host function.
 *
 * [default] is the value used when the caller omits the parameter; `null` means
 * it is required.  A `Float` parameter also accepts `Int` and [CialloTime] (in
 * game ticks), which is how `duration 1s` reaches a `Float` parameter.
 */
class CialloHostParam(
  val name: String,
  val kind: CialloParamKind,
  val hostType: Class<*>? = null,
  val nullable: Boolean = false,
  val default: (() -> Any?)? = null,
) {
  val hasDefault: Boolean get() = default != null

  /** `null` when [value] does not fit, `2` for an exact fit, `1` when coerced. */
  fun match(value: CialloValue): Int? =
    when (kind) {
      CialloParamKind.Int -> if (value is CialloInt) 2 else null
      CialloParamKind.Float ->
        when (value) {
          is CialloFloat -> 2
          is CialloInt -> 1
          is CialloTime -> 1
          else -> null
        }
      CialloParamKind.Str ->
        when {
          value is CialloStr -> 2
          value === CialloNil.INSTANCE && nullable -> 2
          else -> null
        }
      CialloParamKind.Bool -> if (value is CialloBool) 2 else null
      CialloParamKind.Byte -> if (value is CialloInt) 2 else null
      CialloParamKind.Any -> 2
      CialloParamKind.Block -> if (value is CialloBlockValue) 2 else null
      CialloParamKind.Host ->
        when {
          value === CialloNil.INSTANCE -> if (nullable) 2 else null
          hostType != null && hostType.isInstance(value.hostValue) -> 2
          else -> null
        }
    }

  fun convert(value: CialloValue): Any? =
    when (kind) {
      CialloParamKind.Int -> (value as? CialloInt)?.value ?: mismatch(value)
      CialloParamKind.Float ->
        when (value) {
          is CialloFloat -> value.value
          is CialloInt -> value.value.toFloat()
          is CialloTime -> value.ticks
          else -> mismatch(value)
        }
      CialloParamKind.Str ->
        when (value) {
          is CialloStr -> value.value
          CialloNil.INSTANCE -> null
          else -> mismatch(value)
        }
      CialloParamKind.Bool -> (value as? CialloBool)?.value ?: mismatch(value)
      CialloParamKind.Byte -> (value as? CialloInt)?.value?.toByte() ?: mismatch(value)
      CialloParamKind.Any -> unwrapped(value)
      CialloParamKind.Block -> value as? CialloBlockValue ?: mismatch(value)
      CialloParamKind.Host -> if (value === CialloNil.INSTANCE) null else value.hostValue
    }

  /** The raw JVM value of a script value, used by `Any` parameters. */
  private fun unwrapped(value: CialloValue): Any? =
    when (value) {
      CialloNil.INSTANCE -> null
      is CialloInt -> value.value
      is CialloFloat -> value.value
      is CialloStr -> value.value
      is CialloBool -> value.value
      is CialloTime -> value.ticks
      is CialloArr -> value.items.map { unwrapped(it) }
      else -> value.hostValue
    }

  private fun mismatch(value: CialloValue): Nothing =
    throw CialloRuntimeException("argument '$name' expects ${describe()}, got ${value.kind.displayName}")

  fun describe(): String =
    when (kind) {
      CialloParamKind.Int -> "Int"
      CialloParamKind.Float -> "Float or Time"
      CialloParamKind.Str -> "String"
      CialloParamKind.Bool -> "Bool"
      CialloParamKind.Byte -> "Int"
      CialloParamKind.Any -> "Any"
      CialloParamKind.Block -> "Block"
      CialloParamKind.Host -> hostType?.simpleName ?: "Host"
    }
}

/** Shorthands used by generated bindings. */
object CialloParams {
  fun int(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Int, default = default)

  fun float(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Float, default = default)

  fun str(
    name: String,
    nullable: Boolean = false,
    default: (() -> Any?)? = null,
  ) = CialloHostParam(name, CialloParamKind.Str, nullable = nullable, default = default)

  fun bool(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Bool, default = default)

  fun byte(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Byte, default = default)

  fun any(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Any, default = default)

  fun block(name: String, default: (() -> Any?)? = null) =
    CialloHostParam(name, CialloParamKind.Block, default = default)

  fun host(
    name: String,
    type: Class<*>,
    nullable: Boolean = false,
    default: (() -> Any?)? = null,
  ) = CialloHostParam(name, CialloParamKind.Host, type, nullable, default)
}

/** One host overload: its parameters and how to call the host side with converted values. */
class CialloHostOverload(
  val params: List<CialloHostParam>,
  val invoke: (CialloCallContext, Any?, List<Any?>) -> Any?,
  /** Whether the call is a world action, so a recorder should defer it. */
  val record: Boolean = false,
  /**
   * The host class the overload returns, or `null` for `Unit`/scalars.
   *
   * Completion uses it to answer `at(1, 3).` — the call's result type decides which members are
   * offered. It is informational only; dispatch never reads it.
   */
  val returns: Class<*>? = null,
  /**
   * The host class a thenable result resolves to (`Promise<Self, Building?>` -> `Building`).
   *
   * Completion uses it inside `then { @it. }` to offer the resolved value's members. Informational
   * only, like [returns].
   */
  val resolvedReturns: Class<*>? = null,
  /** Free-form documentation shown by the editor's completion detail tip. */
  val doc: String = "",
)

/**
 * A world action captured by a [CialloActionRecorder].
 *
 * [replay] performs the host call later, against the scene that is live at that
 * moment.  Receiver and arguments are already resolved, so no re-parsing is
 * involved.
 */
interface CialloRecordedStep {
  /** 0-based source line that produced this step, when the host knows it. */
  val line: Int? get() = null

  fun replay(context: CialloCallContext): CialloValue
}

/**
 * A host result that finishes later and can run a callback when it does.
 *
 * Ponder's `promise` returned by `build` implements it so `build ... at(x, y) then { ... }` can
 * defer the block until the building finishes constructing.
 */
fun interface CialloThenable {
  /**
   * Attaches [action] to run when the value is ready.
   *
   * The callback receives the resolved host value (for Ponder's `build` this is the constructed
   * [mindustry.gen.Building], or null when nothing was produced), so Ciallo `then { ... }` can
   * expose it as `@it`.
   */
  fun cialloThen(action: (Any?) -> Unit)
}

/**
 * A chainable promise exposed to Ciallo by `then { ... }`.
 *
 * When the source finishes, [block] runs with `it` bound to the completed value. If the block's
 * last value is itself a thenable (another `build`, `highlight`, `click`, ...) this promise waits
 * for that and resolves with its value, so `then { ... } then { ... }` runs sequentially.
 */
class CialloChainedPromise(
  private val promiseContext: CialloCallContext,
  private val wrap: (Any?) -> CialloValue,
  source: CialloThenable,
  private val block: CialloBlockValue,
) : CialloValue, CialloThenable {
  private var settled = false
  private var settledValue: CialloValue = CialloNil.INSTANCE
  private val waiters = mutableListOf<(CialloValue) -> Unit>()

  init {
    source.cialloThen { resolved -> runBlockWith(wrap(resolved)) }
  }

  private fun runBlockWith(value: CialloValue) {
    val result =
      try {
        CialloInterpreter(promiseContext.environment, promiseContext.interpreter.globalScope)
          .executeBlock(block.block, mapOf("it" to value))
      } catch (error: Throwable) {
        // A continuation runs from a host callback (a promise resolving inside the game's update
        // loop); letting the error escape would crash the game. The host's error handler logs it
        // and the chain settles with nil so later `then` blocks still get a chance to run.
        if (!promiseContext.environment.reportError(error, "then { ... }")) {
          settle(CialloNil.INSTANCE)
          throw error
        }
        CialloNil.INSTANCE
      }
    val nested = result.hostValue as? CialloThenable
    if (nested != null && nested !== this) {
      nested.cialloThen { resolved -> settle(wrap(resolved)) }
    } else {
      settle(result)
    }
  }

  private fun settle(value: CialloValue) {
    if (settled) return
    settled = true
    settledValue = value
    if (waiters.isNotEmpty()) {
      val pending = waiters.toList()
      waiters.clear()
      for (waiter in pending) waiter(value)
    }
  }

  override fun cialloThen(action: (Any?) -> Unit) {
    if (settled) {
      action(settledValue)
    } else {
      waiters += { value -> action(value) }
    }
  }

  override val kind: CialloKind get() = CialloKind.Host

  internal val wrapFn: (Any?) -> CialloValue get() = wrap

  override fun display(): String = if (settled) settledValue.display() else "<promise>"

  /** Members of a chained promise: chaining another `then { ... }`. */
  override val members: CialloMembers get() = chainedPromiseMembers
}

private val chainedPromiseMembers: CialloMembers =
  memberTable {
    method("then") { context, value, args ->
      val chained = value as CialloChainedPromise
      val next =
        args.lastOrNull() as? CialloBlockValue
          ?: throw CialloRuntimeException("then expects a block")
      CialloChainedPromise(context, chained.wrapFn, chained, next)
    }
  }

/**
 * Value returned while a world action is being recorded.
 *
 * Continuing the chain with `then { ... }` attaches the block as a continuation of the recorded
 * action; at replay the block runs when the action's result finishes (or immediately when the
 * result is not [CialloThenable]).
 */
class CialloRecordedActionValue(
  val continuations: MutableList<CialloBlockValue> = mutableListOf(),
) : CialloValue {
  /** The live result once the step replayed; before that the placeholder itself answers `then`. */
  var resolved: CialloValue? = null

  override val kind: CialloKind get() = CialloKind.Host

  override val members: CialloMembers
    get() = resolved?.members ?: RecordedActionMembers

  override fun memberTarget(): CialloValue = resolved ?: this

  override fun display(): String = resolved?.display() ?: "<recorded-action>"
}

private val recordedActionTable: CialloMemberTable = memberTable {
  method("then") { _, value, args ->
    val block =
      args.lastOrNull() as? CialloBlockValue
        ?: throw CialloRuntimeException("then expects a block")
    (value as CialloRecordedActionValue).continuations += block
    value
  }
}

object RecordedActionMembers : CialloMembers by recordedActionTable

/** Receives the steps a script produces while it is being recorded. */
fun interface CialloActionRecorder {
  fun record(step: CialloRecordedStep)
}

/**
 * A named group of host overloads with Ciallo's resolution rules.
 *
 * Dispatch picks the exact match first (`Int` over `Float` for an `Int`
 * argument), then a coerced one, preferring the overload that exposes the most
 * parameters so optional modifiers stay available.
 *
 * An overload marked [pending] returns a [CialloPendingAction] instead of calling
 * the host: that is what lets `build @Blocks.duo config @Items.copper at(4, 4)`
 * be written as one sentence.
 */
class CialloHostFunctions(
  val name: String,
  private val wrap: (Any?) -> CialloValue,
) {
  private val overloads = mutableListOf<CialloHostOverload>()
  private val pending = mutableSetOf<Int>()

  /** Resolves the position receiver for a pending action. */
  var position: (() -> CialloHostFunctions)? = null

  val size: Int get() = overloads.size

  fun add(
    params: List<CialloHostParam>,
    record: Boolean = false,
    invoke: (CialloCallContext, Any?, List<Any?>) -> Any?,
    returns: Class<*>? = null,
    resolvedReturns: Class<*>? = null,
    doc: String = "",
  ): Int {
    overloads += CialloHostOverload(params, invoke, record, returns, resolvedReturns, doc)
    return overloads.size - 1
  }

  /** Non-null while actions are captured instead of run. */
  var recorder: CialloActionRecorder? = null

  fun markPending(index: Int) {
    pending += index
  }

  fun params(index: Int): List<CialloHostParam> = overloads[index].params

  /** The host class overload [index] returns, if one was declared. */
  fun returns(index: Int): Class<*>? = overloads[index].returns

  /** The host class a thenable result resolves to, if one was declared (`Promise<Self, Building?>`). */
  fun resolvedReturns(index: Int): Class<*>? = overloads[index].resolvedReturns

  /** Documentation of overload [index], or `""`. */
  fun doc(index: Int): String = overloads[index].doc

  /** Every parameter name across the overloads; used by pending-action modifiers. */
  fun paramNames(): Set<String> = overloads.flatMapTo(linkedSetOf()) { overload -> overload.params.map { it.name } }

  fun isPending(index: Int): Boolean = index in pending

  /** True when at least one overload is a deferred action. */
  val hasPending: Boolean get() = pending.isNotEmpty()

  /**
   * Picks the overload for [args].
   *
   * [named] lists modifier names the caller intends to set, so an overload that declares them wins
   * even when the positional arguments alone would fit a shorter signature.  Remaining parameters
   * must have defaults.
   */
  fun select(
    context: CialloCallContext,
    args: List<CialloValue>,
    named: Set<String> = emptySet(),
  ): Int = selectResolved(args.map { context.resolve(it) }, named)

  private fun selectResolved(
    args: List<CialloValue>,
    named: Set<String>,
  ): Int {
    var best = -1
    var bestScore = -1
    var bestSize = -1
    overloads.forEachIndexed { index, overload ->
      if (args.size > overload.params.size) return@forEachIndexed
      var score = 0
      for (position in args.indices) {
        val match = overload.params[position].match(args[position]) ?: return@forEachIndexed
        score += match
      }
      for (position in args.size until overload.params.size) {
        val param = overload.params[position]
        if (param.name in named) continue
        if (!param.hasDefault) return@forEachIndexed
      }
      if (named.any { name -> overload.params.none { it.name == name } }) return@forEachIndexed
      if (score > bestScore || (score == bestScore && overload.params.size > bestSize)) {
        best = index
        bestScore = score
        bestSize = overload.params.size
      }
    }
    if (best < 0) throw CialloRuntimeException(noOverloadMessage(args))
    return best
  }

  private fun noOverloadMessage(args: List<CialloValue>): String {
    val actual = args.joinToString(", ") { it.kind.displayName }
    val expected =
      overloads.joinToString(" or ") { overload ->
        overload.params.joinToString(", ", "(", ")") { it.describe() }
      }
    val suffix = if (expected.isEmpty()) "" else "; expected $expected"
    return "function '$name' has no overload for ($actual)$suffix"
  }

  /** Calls an overload, filling [positional] and then param [named] overrides. */
  fun invokeRaw(
    context: CialloCallContext,
    receiver: Any?,
    positional: List<CialloValue>,
    named: Map<String, CialloValue> = emptyMap(),
    overload: Int = select(context, positional),
  ): Any? {
    val params = overloads[overload].params
    val resolved = positional.map { context.resolve(it) }
    val values = ArrayList<Any?>(params.size)
    params.forEachIndexed { index, param ->
      val override = named[param.name]
      val value = override ?: resolved.getOrNull(index)
      values +=
        when {
          value != null -> param.convert(context.resolve(value))
          param.default != null -> param.default.invoke()
          else -> throw CialloRuntimeException("'$name' is missing argument '${param.name}'")
        }
    }
    return overloads[overload].invoke(context, receiver, values)
  }

  fun invoke(
    context: CialloCallContext,
    receiver: Any?,
    positional: List<CialloValue>,
    named: Map<String, CialloValue> = emptyMap(),
    overload: Int = select(context, positional),
  ): CialloValue {
    if (isPending(overload)) {
      val position =
        position?.invoke()
          ?: throw CialloRuntimeException("'$name' cannot be positioned here")
      return CialloPendingAction(name, this, overload, positional, position)
    }
    return call(context, receiver, positional, named, overload)
  }

  /**
   * Runs an overload even when it is marked pending; used by member handlers and
   * [CialloPendingAction.invokeAt].
   *
   * With a [recorder] installed, an overload marked `record` is deferred instead.
   */
  fun call(
    context: CialloCallContext,
    receiver: Any?,
    positional: List<CialloValue>,
    named: Map<String, CialloValue> = emptyMap(),
    overload: Int = select(context, positional, named.keys),
  ): CialloValue {
    val positionalValues = positional.map { context.resolve(it) }
    val namedValues = named.mapValues { (_, value) -> context.resolve(value) }
    val recorder = recorder
    if (recorder != null && overloads[overload].record) {
      val recorded = CialloRecordedActionValue()
      val sourceLine = context.interpreter.currentLine.takeIf { it >= 0 }
      recorder.record(
        object : CialloRecordedStep {
          override val line: Int? get() = sourceLine

          override fun replay(replay: CialloCallContext): CialloValue {
            val result = wrap(invokeRaw(replay, receiver, positionalValues, namedValues, overload))
            recorded.resolved = result
            val continuations = recorded.continuations.toList()
            if (continuations.isEmpty()) return result
            lateinit var runChain: (Int, CialloValue) -> Unit
            runChain = { index, value ->
              if (index < continuations.size) {
                val block = continuations[index]
                val blockResult =
                  replay.guarded("then { ... }", CialloNil.INSTANCE) {
                    CialloInterpreter(replay.environment, replay.interpreter.globalScope)
                      .executeBlock(block.block, mapOf("it" to value))
                  }
                val nested = blockResult.hostValue as? CialloThenable
                if (nested != null) {
                  nested.cialloThen { resolved -> runChain(index + 1, wrap(resolved)) }
                } else {
                  runChain(index + 1, blockResult)
                }
              }
            }
            val thenable = result.hostValue as? CialloThenable
            if (thenable != null) {
              thenable.cialloThen { resolved -> runChain(0, wrap(resolved)) }
            } else {
              runChain(0, result)
            }
            return result
          }
        }
      )
      return recorded
    }
    return wrap(invokeRaw(context, receiver, positionalValues, namedValues, overload))
  }

  /** Runs a refined receiver action (after `at`) with the recorder active. */
  fun callMember(
    context: CialloCallContext,
    receiver: Any?,
    positional: List<CialloValue>,
    named: Map<String, CialloValue> = emptyMap(),
    overload: Int = select(context, positional, named.keys),
  ): CialloValue {
    val positionalValues = positional.map { context.resolve(it) }
    val namedValues = named.mapValues { (_, value) -> context.resolve(value) }
    val recorder = recorder
    if (recorder != null && overloads[overload].record) {
      val recorded = CialloRecordedActionValue()
      val sourceLine = context.interpreter.currentLine.takeIf { it >= 0 }
      recorder.record(
        object : CialloRecordedStep {
          override val line: Int? get() = sourceLine

          override fun replay(replay: CialloCallContext): CialloValue {
            val result = wrap(invokeRaw(replay, receiver, positionalValues, namedValues, overload))
            recorded.resolved = result
            val continuations = recorded.continuations.toList()
            if (continuations.isEmpty()) return result
            lateinit var runChain: (Int, CialloValue) -> Unit
            runChain = { index, value ->
              if (index < continuations.size) {
                val block = continuations[index]
                val blockResult =
                  replay.guarded("then { ... }", CialloNil.INSTANCE) {
                    CialloInterpreter(replay.environment, replay.interpreter.globalScope)
                      .executeBlock(block.block, mapOf("it" to value))
                  }
                val nested = blockResult.hostValue as? CialloThenable
                if (nested != null) {
                  nested.cialloThen { resolved -> runChain(index + 1, wrap(resolved)) }
                } else {
                  runChain(index + 1, blockResult)
                }
              }
            }
            val thenable = result.hostValue as? CialloThenable
            if (thenable != null) {
              thenable.cialloThen { resolved -> runChain(0, wrap(resolved)) }
            } else {
              runChain(0, result)
            }
            return result
          }
        }
      )
      return recorded
    }
    return wrap(invokeRaw(context, receiver, positionalValues, namedValues, overload))
  }
}

/**
 * A deferred host call: values are collected first, then applied at a position.
 *
 * Calling a modifier returns the same pending action, so modifiers chain; `at`
 * resolves the position and finally runs the host call.  Reading it without a
 * position reports what is missing.
 */
class CialloPendingAction(
  val label: String,
  private val group: CialloHostFunctions,
  private val overload: Int,
  val positional: List<CialloValue>,
  private val position: CialloHostFunctions,
) : CialloValue {
  val named: MutableMap<String, CialloValue> = linkedMapOf()

  override val kind: CialloKind get() = CialloKind.Host

  override val members: CialloMembers get() = CialloPendingMembers

  override fun display(): String = "<action:$label>"

  fun accepts(name: String): Boolean = name in group.paramNames()

  fun modifierNames(): List<String> = group.paramNames().toList()

  /** `at(x, y)`: computes the receiver position, then runs the action on it. */
  fun invokeAt(
    context: CialloCallContext,
    args: List<CialloValue>,
  ): CialloValue {
    val receiver = position.invokeRaw(context, null, args)
    val selected = group.select(context, positional, named.keys)
    return group.callMember(context, receiver, positional, named, selected)
  }
}

/** Members of [CialloPendingAction]: its modifiers, plus `at`. */
object CialloPendingMembers : CialloMembers by pendingTable()

private fun pendingTable(): CialloMemberTable =
  memberTable {
    property("action") { _, value -> CialloStr((value as CialloPendingAction).label) }

    property("modifiers") { _, value ->
      CialloArr((value as CialloPendingAction).modifierNames().mapTo(mutableListOf()) { CialloStr(it) })
    }

    callFallback { context, value, name, args ->
      val pending = value as? CialloPendingAction ?: return@callFallback null
      if (name == "at") {
        if (args.size != 2) {
          throw CialloRuntimeException("'at' expects 2 arguments, got ${args.size}")
        }
        return@callFallback pending.invokeAt(context, args)
      }
      if (!pending.accepts(name)) return@callFallback null
      if (args.isEmpty()) return@callFallback value
      if (args.size != 1) {
        throw CialloRuntimeException("modifier '$name' takes exactly one argument")
      }
      pending.named[name] = args[0]
      value
    }
  }

/** Where a [CialloHostBinder] publishes its free functions. */
fun interface CialloNativeTarget {
  fun native(name: String, function: CialloNativeFunction)
}

/** Registers into an environment, so the names are visible to every script it runs. */
fun CialloEnvironment.nativeTarget(): CialloNativeTarget =
  CialloNativeTarget { name, function -> native(name, function) }

/**
 * Registers host functions, receiver members and deferred actions.
 *
 * Free functions go to a [CialloNativeTarget]; members travel with the host
 * values [wrap] produces, so the same binder serves either a whole environment
 * or one block scope.  Generated Ciallo bindings drive this class.
 */
class CialloHostBinder(
  private val target: CialloNativeTarget,
) {
  private val aliases = linkedMapOf<Class<*>, String>()
  private val tables = linkedMapOf<Class<*>, CialloMemberTableBuilder>()
  private val functions = linkedMapOf<String, CialloHostFunctions>()
  private val members = linkedMapOf<Class<*>, MutableMap<String, CialloHostFunctions>>()
  private val skipped = linkedSetOf<String>()

  /** Name of the free function a pending action uses to compute its position. */
  var positionFunction: String = "at"

  /**
   * Captures world actions instead of running them.
   *
   * Set while a scene body is read; the captured steps replay later against the
   * live scene.  Non-action functions (setting the timeline rate, tags, ...) still
   * run immediately.
   */
  var recorder: CialloActionRecorder? = null
    set(value) {
      field = value
      functions.values.forEach { it.recorder = value }
      members.values.forEach { groups -> groups.values.forEach { it.recorder = value } }
    }

  /**
   * Names the binding must not install.
   *
   * Let a host take over a name the template also declares (Ponder, for example, uses `speed` for
   * the timeline rate while the template's `speed` changes the live playback multiplier).
   */
  fun skip(vararg names: String) {
    skipped += names
  }

  fun alias(
    type: Class<*>,
    name: String = type.simpleName,
  ) {
    aliases[type] = name
    tables.getOrPut(type) { CialloMemberTableBuilder() }
  }

  /**
   * Alias name for [type], or the alias of a registered superclass (`Table` -> `Element`).
   *
   * A template function returning `Table` (the config panel of `showConfig()`) has no alias of its
   * own, but its members are the `Element` surface; mapping it to that alias lets completion offer
   * `click`/`highlight`/child queries on the returned value.
   */
  private fun aliasName(type: Class<*>): String =
    aliases[type]
      ?: aliases.entries.lastOrNull { (registered, _) -> registered.isAssignableFrom(type) }?.value
      ?: type.simpleName

  /** Member tables are frozen after [install], so wrapping per frame allocates no tables. */
  private val frozenTables = linkedMapOf<Class<*>, CialloMembers>()

  /**
   * Members of a host result that finishes later: `then { ... }`.
   *
   * Built per binder so the resolved value can be wrapped with this binder's aliases (a Ponder
   * `Building` keeps its host member table and becomes `@it` in Ciallo).
   */
  private val thenableMembers: CialloMembers by lazy {
    memberTable {
      method("then") { context, value, args ->
        val block =
          args.lastOrNull() as? CialloBlockValue
            ?: throw CialloRuntimeException("then expects a block")
        val thenable = value.hostValue as? CialloThenable
          ?: throw CialloRuntimeException("then needs a value that finishes later")
        CialloChainedPromise(context, ::wrap, thenable, block)
      }
    }
  }

  /** Extra member table merged after the generated members of a host type (`Element` queries). */
  private val extraMembers = linkedMapOf<Class<*>, CialloMembers>()

  /** Registers [members] as a fallback member surface for [type] before [install]. */
  fun includeMembers(type: Class<*>, members: CialloMembers) {
    alias(type)
    extraMembers[type] = members
  }


  fun wrap(value: Any?): CialloValue {
    if (value == null) return CialloNil.INSTANCE
    if (value is CialloValue) return value
    val alias = aliases.entries.lastOrNull { (type, _) -> type.isInstance(value) }
    if (alias != null) {
      val table = frozenTables[alias.key] ?: tables.getValue(alias.key).build()
      return CialloHostValue(value, alias.value, table)
    }
    if (value is CialloThenable) return CialloHostValue(value, "Thenable", thenableMembers)
    // `Element?` results (ui/screenHit) wrap with the element query members. The binder's own
    // members (click/highlight/...) shadow the query ones when both are present.
    if (value is arc.scene.Element) {
      val table = frozenTables[arc.scene.Element::class.java]
        ?: tables[arc.scene.Element::class.java]?.build()
        ?: peroxicore.scene.CialloElementQueries.members
      return CialloHostValue(value, "Element", table)
    }
    return CialloHostValues.of(value)
  }

  private fun functionGroup(name: String): CialloHostFunctions =
    functions.getOrPut(name) { CialloHostFunctions(name, ::wrap).also { it.recorder = recorder } }

  /**
   * Registers a free function overload, e.g. `at(Int, Int)`.
   *
   * [record] marks a world action: with a [recorder] installed the call is
   * deferred instead of executed, which is how a scene body stores its work.
   */
  fun free(
    name: String,
    params: List<CialloHostParam>,
    record: Boolean = false,
    returns: Class<*>? = null,
    resolvedReturns: Class<*>? = null,
    doc: String = "",
    body: (CialloCallContext, List<Any?>) -> Any?,
  ): Int = functionGroup(name).add(params, record, { context, _, args -> body(context, args) }, returns, resolvedReturns, doc)

  /** Registers a member overload, e.g. `Point.setBlock(block)`. */
  fun member(
    type: Class<*>,
    name: String,
    params: List<CialloHostParam>,
    record: Boolean = false,
    returns: Class<*>? = null,
    resolvedReturns: Class<*>? = null,
    doc: String = "",
    body: (CialloCallContext, Any, List<Any?>) -> Any?,
  ): Int = memberGroup(type, name).add(params, record, { context, receiver, args ->
    body(context, receiver ?: throw CialloRuntimeException("'$name' needs a receiver"), args)
  }, returns, resolvedReturns, doc)

  /** Every host class a free function may return, across its overloads. */
  fun returnTypes(name: String): List<Class<*>> = overloadReturnTypes(functions[name])

  /** Every host class a member may return, across its overloads. */
  fun memberReturnTypes(
    type: Class<*>,
    name: String,
  ): List<Class<*>> = overloadReturnTypes(members[type]?.get(name))

  private fun overloadReturnTypes(group: CialloHostFunctions?): List<Class<*>> =
    group?.let { functions -> (0 until functions.size).mapNotNull { functions.returns(it) }.distinct() }
      ?: emptyList()

  private fun memberGroup(
    type: Class<*>,
    name: String,
  ): CialloHostFunctions {
    alias(type)
    return members.getOrPut(type) { linkedMapOf() }.getOrPut(name) {
      CialloHostFunctions("$name on ${aliasName(type)}", ::wrap).also { it.recorder = recorder }
    }
  }

  /**
   * Registers a deferred action: callable as a free function that returns a
   * [CialloPendingAction], and directly as a member of [type].
   */
  fun action(
    type: Class<*>,
    name: String,
    params: List<CialloHostParam>,
    returns: Class<*>? = null,
    resolvedReturns: Class<*>? = null,
    doc: String = "",
    body: (CialloCallContext, Any, List<Any?>) -> Any?,
  ): Int {
    val free = functionGroup(name)
    val freeIndex =
      free.add(params, record = true, invoke = { context, receiver, args ->
        body(context, receiver ?: throw CialloRuntimeException("'$name' needs a receiver"), args)
      }, returns = returns, resolvedReturns = resolvedReturns, doc = doc)
    free.markPending(freeIndex)
    if (free.position == null) {
      free.position = {
        functions[positionFunction]
          ?: throw CialloRuntimeException("host binding has no position function '$positionFunction'")
      }
    }
    return member(
      type,
      name,
      params,
      record = true,
      returns = returns,
      resolvedReturns = resolvedReturns,
      doc = doc,
      body = body,
    )
  }

  /** Publishes every registered free function; member tables travel with wrapped values. */
  fun install() {
    functions.forEach { (name, group) ->
      if (name in skipped) return@forEach
      target.native(name) { context, args -> group.invoke(context, null, args) }
    }
    // Register member handlers on the builders before freezing them: building first and adding
    // methods afterwards left every frozen table empty.
    members.forEach { (type, groups) ->
      val table = tables.getValue(type)
      groups.forEach { (name, group) ->
        if (name in skipped) return@forEach
        table.method(name) { context, value, args ->
          val host =
            (value as? CialloHostValue)?.value
              ?: throw CialloRuntimeException("'$name' needs a ${aliasName(type)}")
          group.invoke(context, host, args)
        }
      }
    }
    tables.forEach { (type, builder) ->
      val base = builder.build()
      val extra = extraMembers[type]
      frozenTables[type] = if (extra != null) CompositeMembers(base, extra) else base
    }
  }

  private class CompositeMembers(
    private val primary: CialloMembers,
    private val extra: CialloMembers,
  ) : CialloMembers {
    override fun member(context: CialloCallContext, value: CialloValue, name: String): CialloValue? =
      primary.member(context, value, name) ?: extra.member(context, value, name)

    override fun call(
      context: CialloCallContext,
      value: CialloValue,
      name: String,
      args: List<CialloValue>,
    ): CialloValue? = primary.call(context, value, name, args) ?: extra.call(context, value, name, args)

    override fun acceptedNames(): Collection<String> =
      (primary.acceptedNames() + extra.acceptedNames()).distinct()
  }

  /**
   * A snapshot of everything [install] publishes, for editor completion.
   *
   * Hosts assign it to [peroxicore.ciallo.CialloEnvironment.hostSurface]; the surface is not
   * updated afterwards, so take a new snapshot when bindings change.
   */
  fun surface(): CialloHostSurface {
    val functions = linkedMapOf<String, List<List<CialloHostParam>>>()
    val actions = linkedMapOf<String, Set<String>>()
    val functionReturns = linkedMapOf<String, List<String>>()
    val functionResolved = linkedMapOf<String, List<String>>()
    val functionDocs = linkedMapOf<String, String>()
    this.functions.forEach { (name, group) ->
      if (name in skipped) return@forEach
      functions[name] = (0 until group.size).map { group.params(it) }
      // `action()` marks the *free* group pending and the member group is a separate instance, so
      // a deferred action's modifiers are discovered here, from the free function.
      if (group.hasPending) actions[name] = group.paramNames()
      val returns = returnTypes(name).map(::aliasName)
      if (returns.isNotEmpty()) functionReturns[name] = returns
      val resolved =
        (0 until group.size).mapNotNull { group.resolvedReturns(it) }.map(::aliasName).distinct()
      if (resolved.isNotEmpty()) functionResolved[name] = resolved
      val doc = (0 until group.size).map { group.doc(it) }.firstOrNull { it.isNotEmpty() }
      if (doc != null) functionDocs[name] = doc
    }

    val members = linkedMapOf<String, MutableMap<String, List<List<CialloHostParam>>>>()
    val memberReturns = linkedMapOf<String, MutableMap<String, List<String>>>()
    val memberResolved = linkedMapOf<String, MutableMap<String, List<String>>>()
    val memberDocs = linkedMapOf<String, MutableMap<String, String>>()
    this.members.forEach { (type, groups) ->
      val typeName = aliasName(type)
      val table = members.getOrPut(typeName) { linkedMapOf() }
      val returns = memberReturns.getOrPut(typeName) { linkedMapOf() }
      val resolvedTable = memberResolved.getOrPut(typeName) { linkedMapOf() }
      val docs = memberDocs.getOrPut(typeName) { linkedMapOf() }
      groups.forEach { (name, group) ->
        if (name in skipped) return@forEach
        table[name] = (0 until group.size).map { group.params(it) }
        // A member-only pending group (a host that built the action by hand) still counts.
        if (group.hasPending) actions[name] = group.paramNames()
        val memberAliases = memberReturnTypes(type, name).map(::aliasName)
        if (memberAliases.isNotEmpty()) returns[name] = memberAliases
        val resolved =
          (0 until group.size).mapNotNull { group.resolvedReturns(it) }.map(::aliasName).distinct()
        if (resolved.isNotEmpty()) resolvedTable[name] = resolved
        val doc = (0 until group.size).map { group.doc(it) }.firstOrNull { it.isNotEmpty() }
        if (doc != null) docs[name] = doc
      }
    }

    return CialloHostSurface(
      functions = functions,
      members = members,
      actions = actions,
      aliases = aliases.entries.associate { (type, name) -> name to type },
      functionReturns = functionReturns,
      memberReturns = memberReturns,
      functionDocs = functionDocs,
      memberDocs = memberDocs,
      functionResolvedReturns = functionResolved,
      memberResolvedReturns = memberResolved,
    )
  }
}


/** Wraps plain returns; host objects fall back to an opaque [CialloHostValue]. */
object CialloHostValues {
  private val opaque: CialloMembers by lazy { memberTable {} }

  fun of(value: Any?): CialloValue =
    when (value) {
      null -> CialloNil.INSTANCE
      is CialloValue -> value
      is Boolean -> CialloBool(value)
      is Int -> CialloInt(value)
      is Float -> CialloFloat(value)
      is Double -> CialloFloat(value.toFloat())
      is Long -> CialloInt(value.toInt())
      is Short -> CialloInt(value.toInt())
      is Byte -> CialloInt(value.toInt())
      is String -> CialloStr(value)
      is Char -> CialloStr(value.toString())
      is Unit -> CialloNil.INSTANCE
      is CialloTime -> value
      is Iterable<*> -> CialloArr(value.map { of(it) }.toMutableList())
      else -> CialloHostValue(value, value.javaClass.simpleName, opaque)
    }
}
