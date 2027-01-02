package peroxicore.ciallo

import peroxicore.ciallo.ops.*
import peroxicore.ciallo.value.*

/**
 * Controls what a Ciallo script may reach.
 *
 * In safe mode scripts can only use builtins and symbols registered by the host.
 * Full access additionally allows JVM fields and methods through UniverseKit's
 * reflection layer.  [allowedPackages] limits which classes may be reflected on;
 * an empty list means "no package restriction" (full access only).
 */
private val cialloDefaultPackages =
  listOf("mindustry.content", "mindustry", "arc", "arc.util", "peroxicore")

data class CialloSandbox(
  val allowJvmAccess: Boolean = false,
  val allowedPackages: List<String> = cialloDefaultPackages,
  val allowFunc: ((String) -> Boolean)? = null
) {
  fun permitsClass(className: String): Boolean =
    (allowedPackages.isEmpty() ||
      allowedPackages.any { className == it || className.startsWith(it + ".") }) &&
      (allowFunc?.invoke(className) ?: true)

  companion object {
    val SAFE: CialloSandbox = CialloSandbox()
    val FULL: CialloSandbox = CialloSandbox(allowJvmAccess = true, allowedPackages = cialloDefaultPackages)
  }
}

/** How a [CialloJavaValue] reaches the host JVM.  Installed with [CialloEnvironment.javaBridge]. */
interface CialloJavaBridge {
  fun hasField(target: Any, name: String): Boolean

  fun getMember(target: Any, name: String, sandbox: CialloSandbox): CialloValue

  fun setMember(target: Any, name: String, value: CialloValue, sandbox: CialloSandbox)

  fun callMember(target: Any, name: String, args: List<CialloValue>, sandbox: CialloSandbox): CialloValue

  fun toJava(value: CialloValue): Any?

  fun fromJava(value: Any?): CialloValue

  /** Resolves `@com.example.Type.field`. */
  fun resolveStatic(sandbox: CialloSandbox, path: List<String>): CialloValue?

  fun applyBlock(
    context: CialloCallContext,
    target: Any,
    block: CialloBlockValue,
  ): CialloValue? = null
}

/**
 * Host configuration for the interpreter.
 *
 * [symbols] are named host values (for example "Blocks.duo"), [natives] are
 * host functions.  The standard Ciallo builtins are installed automatically.
 *
 * Extensibility hooks:
 * - [operations] holds the operator, free-function and name-resolution components;
 * - [values] maps a class to the value that wraps it (for host value families);
 * - [javaBridge] exposes host JVM objects.
 */
class CialloEnvironment(
  val output: (String) -> Unit = { println(it) },
  val sandbox: CialloSandbox = CialloSandbox.SAFE,
  /** Optional host components notified about the values a script produces. */
  val outputComp: CialloOutputComp? = null,
) {
  /** Global variables mounted by scripts run in this environment. */
  val globalScope: CialloScope = CialloScope.global()

  val symbols: MutableMap<String, CialloValue> = linkedMapOf()
  val natives: MutableMap<String, CialloNative> = linkedMapOf()

  /** The operator, free-function and resolution components of this environment. */
  val operations: CialloOperations = CialloOperations.standard()

  /**
   * Snapshot of the host's bindings, for editor completion.
   *
   * Generated bindings publish through [peroxicore.ciallo.host.CialloHostBinder], which writes into
   * a scope only scripts see. Assign `binder.surface()` here so the completer can offer those
   * names with their signatures.
   */
  var hostSurface: peroxicore.ciallo.host.CialloHostSurface =
    peroxicore.ciallo.host.CialloHostSurface.EMPTY

  /** Extra names a host wants completed even though no value or binding describes them. */
  val completionWords: MutableSet<String> = linkedSetOf()

  /**
   * Static completion types for free names that are not published through a binder alias.
   *
   * `config()` / `dialog()` are scene variables injected as [CialloCallableValue]s rather than
   * binder actions, so completion would otherwise not know their result type; recording the alias
   * here lets `@it.` and chained calls complete the query's members.
   */
  val completionTypes: MutableMap<String, List<String>> = linkedMapOf()

  /**
   * 宿主提供的运行时错误处理器。
   *
   * 场景脚本的回放发生在游戏每帧的 update 里，异常如果冒到宿主就会直接崩溃；宿主设置这个回调后，
   * 作用域函数（`apply`/`also`/`let`/`then`）和协程步骤的错误都交给它记录，脚本本身继续往下走。
   * 默认 `null` 时保持抛出异常，单测和 CLI 仍然能拿到错误。
   */
  var errorHandler: ((Throwable, String) -> Unit)? = null

  /**
   * Reports a failed block or continuation to [errorHandler], or rethrows when no handler is set.
   *
   * Returns `true` when the error was handled (the caller should continue with a fallback value).
   */
  fun reportError(error: Throwable, what: String): Boolean {
    if (error is CialloAwaitSignal) throw error
    val handler = errorHandler ?: return false
    try {
      handler(error, what)
    } catch (_: Throwable) {
      // A broken error handler must not take the game down either.
    }
    return true
  }

  /** Host-defined modules importable by name with `import "name"`. */
  val modules: MutableMap<String, CialloModule> = linkedMapOf()

  /** Registers [module] under [name] (defaults to the module's own name). */
  fun module(name: String, block: CialloModuleBuilder.() -> Unit): CialloModule {
    val built = CialloModule.builder(name, block)
    modules[name] = built
    return built
  }

  /** Looks up an importable module by name. */
  fun resolveModule(name: String): CialloModule? = modules[name]

  /**
   * Called with the 0-based source line of every statement the interpreter executes.
   *
   * Hosts use it to show which part of a script is currently running (for example a Ponder scene
   * editor highlighting the active keyframe). `null` disables the notification.
   */
  var lineListener: ((Int) -> Unit)? = null

  /**
   * Extra names with a description, offered as functions.
   *
   * Useful for host functions that live in a block scope (`frame`, `world`, ...): the editor can
   * list them with a hint, but nothing in the environment can enumerate them.
   */
  val completionHints: MutableMap<String, String> = linkedMapOf()

  /**
   * Publishes a binder's surface, merging with whatever was registered before.
   *
   * Hosts that install several binders into one environment (one per script family, or one per
   * Ponder scene) call this instead of assigning [hostSurface], so no earlier binding disappears.
   */
  fun publishHostSurface(surface: peroxicore.ciallo.host.CialloHostSurface) {
    hostSurface = hostSurface.mergedWith(surface)
  }

  /** Host value families, consulted by [wrapHost]; the most specific registered type wins. */
  val values: MutableMap<Class<*>, (Any) -> CialloValue?> = linkedMapOf()

  /** Reads JVM members of [CialloJavaValue]s and resolves static names. */
  var javaBridge: CialloJavaBridge = CialloJavaAccess(this)

  init {
    operations.addAll(CialloBuiltins.components)
    // `@Align.topLeft` and friends, usable wherever a host expects an `arc.util.Align` flag.
    symbol("Align", CialloAlign.value)
    // `@Fx.placeBlock` and friends, usable wherever a host expects a `mindustry.entities.Effect`.
    symbol("Fx", CialloFx)
    // `@Sounds.uiButton` and friends, usable wherever a host expects an `arc.audio.Sound`.
    symbol("Sounds", CialloSounds)
  }

  fun symbol(path: String, value: CialloValue) {
    symbols[path] = value
  }

  /** Registers an untyped overload; raw arguments are passed to [function]. */
  fun native(name: String, function: CialloNativeFunction) {
    natives.getOrPut(name) { CialloNative(name) }.add(function)
  }

  /** Registers a strict overload requiring exactly [parameters] after symbol resolution. */
  fun native(name: String, parameters: List<CialloType>, function: CialloNativeFunction) {
    natives.getOrPut(name) { CialloNative(name) }.add(parameters, function)
  }

  /**
   * Registers a typed overload of a *free function* (a [CialloFreeFunction] component) without
   * replacing the existing function of the same name.
   *
   * Use this for overloads of the builtins (`print`, `run`, ...) or of any component; use
   * [native] for host functions looked up as names.
   */
  fun freeFunction(
    name: String,
    parameters: List<CialloType>,
    function: (CialloCallContext, List<CialloValue>) -> CialloValue?,
  ) {
    operations.freeFunction(name, parameters, function)
  }

  /** Seeds a global variable for scripts run in this environment. */
  fun global(name: String, value: CialloValue) {
    globalScope.defineGlobal(name, value)
  }

  fun global(name: String): CialloValue? = globalScope.lookup(name)

  /** Registers a component: operator, free function, member handler, suffix parser or resolver. */
  fun operation(component: CialloOperation) {
    operations.add(component)
  }

  /**
   * Wraps host objects of [type] in a custom value family.
   *
   * [wrapper] receives the host object; return `null` to fall back to
   * [CialloJavaValue].
   */
  fun <T : Any> value(type: Class<T>, wrapper: (T) -> CialloValue?) {
    values[type] = { target -> @Suppress("UNCHECKED_CAST") wrapper(target as T) }
  }

  /** Wraps a host value through the registered value families, else as [CialloJavaValue]. */
  fun fromJava(value: Any?): CialloValue = wrapHost(value) ?: CialloNil.INSTANCE

  /** The value family registered for the class of [value], if any. */
  fun wrapHost(value: Any?): CialloValue? {
    if (value == null) return null
    if (value is CialloValue) return value
    values.entries
      .lastOrNull { (type, _) -> type.isInstance(value) }
      ?.value
      ?.invoke(value)
      ?.let { return it }
    return null
  }

  fun printLine(text: String) {
    output(text)
    outputComp?.printed(text)
  }
}
