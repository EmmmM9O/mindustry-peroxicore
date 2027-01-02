package peroxicore.ponder.api.ciallo

import arc.scene.style.*
import arc.util.*
import mindustry.ctype.*
import mindustry.world.*
import peroxicore.ciallo.*
import peroxicore.ciallo.host.*
import peroxicore.ciallo.value.*
import peroxicore.ponder.PonderCore
import peroxicore.ponder.api.dsl.*
import peroxicore.ponder.scene.*
import peroxicore.ponder.world.*
import peroxicore.scene.*

/**
 * A Ponder scene written in Ciallo.
 *
 * A script is a flat document: the first `target @Blocks.x` names the content, and the remaining
 * top-level statements configure and record it.
 *
 * ```
 * target @Blocks.itemSource
 * tag "blocks"
 * duration 10s
 * world(11, 11) {
 *   fillFloor @Blocks.stone
 * }
 *
 * frame(1s) {
 *   at(2, 5) build @Blocks.itemSource
 * }
 * ```
 *
 * The body runs once, when the scene is defined, in **recording** mode: timeline settings
 * (`target`, `tag`, `loop`, `speed`, `duration`, `world`, `frame`) take effect immediately, while
 * world actions such as `build @Blocks.duo at(4, 4)` are captured by the binder's recorder.  The
 * captured steps, the `world` body and every `frame` body replay later in **live** mode — when
 * Ponder starts the timeline or reaches a keyframe — against [PonderCore].
 *
 * This gives scripts the same lifecycle as the Kotlin DSL, while the action surface stays
 * generated from the Ponder templates by KSP.
 *
 * The `@Blocks.x scene { ... }` block form is still accepted: it is the documented shorthand for
 * inline scripts, and [define] maps it onto the same recording pass.
 */
class CialloSceneScope(
  /** The content this scene documents; also the scene title. `null` until `target` runs. */
  var content: UnlockableContent? = null,
  private val environment: CialloEnvironment,
) {
  /** The action surface, shared by the generated bindings and the recorded steps. */
  val api: WorldPonderActionScopeApi = WorldPonderActionScope(peroxicore.ponder.PonderCore)

  internal val natives = CialloNatives()
  private val binder = CialloHostBinder(natives.target())

  val tags: MutableSet<PonderTag> = linkedSetOf()

  /** Whether the timeline restarts after its last frame. A Ciallo scene loops by default. */
  var loop = true
  var speed = 1f
  var duration = 600f
  var width = 0
  var height = 0

  var worldBlock: CialloBlockValue? = null
  val frames = mutableListOf<CialloFrame>()

  /** World actions captured while the body ran, in source order. */
  val steps = mutableListOf<CialloRecordedStep>()

  /** Source line of the statement currently replaying, 0-based, or `null` while idle. */
  var currentLine: Int? = null
    private set

  /** The line listener installed for this scene; [environment] may be shared between scenes. */
  private val lineListener: (Int) -> Unit = { line ->
    currentLine = line
    PonderCore.notifyExecutionLine(line)
  }

  internal fun clearCurrentLine() {
    currentLine = null
    PonderCore.notifyExecutionLine(null)
  }

  /** Reports [line] as the executing source line, notifying [PonderCore.onExecutionLine]. */
  internal fun reportLine(line: Int) {
    currentLine = line
    PonderCore.notifyExecutionLine(line)
  }

  /**
   * The scope a replay round runs in: a fresh child of the environment's globals, so `mount`s made
   * by one round never leak into the next (and never into other scenes sharing the environment).
   *
   * Created lazily and reset by [beginRound]; [local] variables of the scene body live in the
   * block closures captured while recording, not here.
   */
  private var roundScope: CialloScope? = null

  /**
   * Scene-wide global scope for this script: `mount` writes here during the recording pass and
   * replay rounds derive their per-round scope from it, so scene-level mounts stay visible across
   * frames while a new [define] run starts with a clean slate.
   */
  private var sceneGlobal: CialloScope = environment.globalScope.isolated()

  private fun resetSceneGlobal() {
    sceneGlobal = environment.globalScope.isolated()
    roundScope = null
  }

  /**
   * Starts a new replay round: drops the mounts of the previous one.
   *
   * A scene loop replays `world` + every recorded step again; anything the script `mount`ed while
   * running (a counter, a cached block, …) must start from scratch, otherwise `mount` reports
   * "already defined" on the second pass.
   */
  fun beginRound() {
    cancelScripts()
    // `isolated()` is a nested *global* scope: `mount` writes here instead of the parent, so
    // replacing it drops every variable the previous round mounted while still seeing scene-level
    // mounts (`@x mount null` at top level) through the parent chain.
    roundScope = sceneGlobal.isolated()
    // A new round may fail on a different line of the same statement, so start reporting again.
    reportedFailures.clear()
  }

  private fun currentRoundScope(): CialloScope =
    roundScope ?: sceneGlobal.isolated().also { roundScope = it }

  /** Error keys already reported, so a looping scene logs each distinct failure once. */
  private val reportedFailures = linkedSetOf<String>()

  /**
   * Installs the scene's surface: the generated template actions plus the
   * timeline functions the template does not declare.
   *
   * The timeline functions are registered last, so `speed`/`duration` here mean
   * the timeline settings, not the template's live playback multiplier.
   */
  fun prepare() {
    environment.lineListener = lineListener
    binder.includeMembers(arc.scene.Element::class.java, CialloElementQueries.members)
    WorldPonderActionScopeCiallo.bind(api, binder)
    registerTimelineFunctions()
    // Structural UI queries: `config child 5 child 5 click()` and `dialog child 2 click()` walk
    // the live UI at replay time instead of capturing a concrete element.
    val clickIntercept: (CialloElementQuery, Float?, Float?) -> Boolean = { query, x, y ->
      val element = query.resolve()
      if (element != null) PonderCore.clickUiElement(element, x, y)
      true
    }
    natives.value(
      "config",
      elementQuery({ peroxicore.ponder.PonderCore.input.configElement() }, binder, clickIntercept),
    )
    natives.value(
      "dialog",
      elementQuery({ peroxicore.ponder.PonderCore.activeDialog() }, binder, clickIntercept),
    )
    // `config` / `dialog` are plain natives (not binder actions), so completion cannot infer their
    // result type from `hostSurface`; record the query alias so `config let { @it. }` completes.
    environment.completionTypes["config"] = listOf("ElementQuery")
    environment.completionTypes["dialog"] = listOf("ElementQuery")
    // Publish the scene's surface so an editor completing against this environment offers
    // `build`/`at`/`frame`/`world` with signatures, even though the binder wrote into a block
    // scope that the environment's global scope cannot enumerate. Several scenes share one
    // environment, so surfaces merge instead of replacing one another.
    environment.publishHostSurface(binder.surface())
    environment.completionWords += timelineNames
    environment.completionHints.putAll(timelineHints)
    binder.recorder = CialloActionRecorder { step -> steps += step }
  }

  /**
   * Runs the flat scene document (`target @Blocks.x` + top-level settings) in recording mode.
   *
   * The document is parsed and executed in a scope backed by [natives], so timeline functions
   * and the generated action surface are visible without touching the environment's globals.
   * Blocks (`world`/`frame` bodies and recorded actions) capture that scope, so [CialloTimeline]
   * can replay them later.
   *
   * @throws CialloRuntimeException when the document never sets `target`
   */
  fun define(source: String, sourceName: String = "<ciallo>") {
    val engine = CialloEngine(environment)
    val program = engine.parse(source, sourceName)
    resetSceneGlobal()
    prepare()
    // Defining a scene records its actions; execute it without reporting source lines so an
    // editor showing a previous run does not jump while this script is merely being captured.
    val previousLineListener = environment.lineListener
    environment.lineListener = null
    try {
      // Top-level `mount`s belong to this scene only; a fresh scene global per define drops the
      // mounts of the previous run so re-running the script never reports "already defined".
      engine.executeInScope(program, sceneGlobal.child(CialloNativesBacking(natives)), sceneGlobal)
    } finally {
      environment.lineListener = previousLineListener
      clearCurrentLine()
      // Recording is over: later replays run the captured steps live.
      binder.recorder = null
    }
    if (content == null) {
      throw CialloRuntimeException("scene script needs 'target @Blocks.x' before any other statement")
    }
  }

  /** Runs an inline scene body (the `@Blocks.x scene { ... }` form) in recording mode. */
  fun define(body: CialloBlockValue) {
    resetSceneGlobal()
    prepare()
    val previousLineListener = environment.lineListener
    environment.lineListener = null
    try {
      environment.runInScope(body, natives, globalScope = sceneGlobal)
    } finally {
      environment.lineListener = previousLineListener
      clearCurrentLine()
      binder.recorder = null
    }
  }

  /** Script blocks currently suspended on `await` / `runEach` / per-update scheduling. */
  private val scripts = mutableListOf<CialloCoroutine>()

  /** Drops every suspended script, e.g. when a round restarts or the scene ends. */
  internal fun cancelScripts() {
    for (script in scripts) script.cancel()
    scripts.clear()
  }

  /**
   * Runs one statement of [script] against the live surface; a failure is logged and the script
   * is dropped, so a broken frame never takes down the Ponder dialog.
   */
  private fun stepScript(script: CialloCoroutine, clock: Float, drain: Boolean = false) {
    val previousRecorder = binder.recorder
    binder.recorder = null
    environment.lineListener = lineListener
    try {
      script.step(clock, drain)
    } catch (error: Throwable) {
      report(error)
      script.cancel()
    } finally {
      binder.recorder = previousRecorder
    }
  }

  /** Advances every scheduled script for the scene clock; called once per timeline update. */
  internal fun updateScripts(clock: Float, drain: Boolean = false) {
    if (scripts.isEmpty()) return
    for (script in scripts.toList()) {
      if (!script.finished) stepScript(script, clock, drain)
    }
    scripts.removeAll { it.finished }
  }

  /** Builds a coroutine for [block], running in its closure with the scene surface visible. */
  private fun coroutineFor(block: CialloBlockValue, perTick: Boolean): CialloCoroutine {
    val globalScope = currentRoundScope()
    val interpreter = CialloInterpreter(environment, globalScope)
    val scope = block.block.closure.child(CialloNativesBacking(natives))
    return CialloCoroutine(interpreter, block.block, scope, perTick)
  }

  /**
   * Runs a `world { }` body (or any setup block) to completion immediately.
   *
   * Awaits are skipped: the world setup is not part of the animated timeline.
   */
  internal fun runSync(action: CialloBlockValue) {
    val coroutine = coroutineFor(action, perTick = false)
    stepScript(coroutine, PonderCore.currentTick, drain = true)
  }

  /**
   * Schedules a `frame { }` body so its statements run one per timeline update
   * (and `await`/`runEach` suspend without blocking).
   */
  internal fun replay(action: CialloBlockValue) {
    scripts += coroutineFor(action, perTick = true)
  }

  /** Replays one recorded step against the live action surface. A failure is logged and skipped. */
  internal fun replay(step: CialloRecordedStep) {
    val scope = currentRoundScope()
    val previousRecorder = binder.recorder
    binder.recorder = null
    environment.lineListener = lineListener
    step.line?.let(::reportLine)
    try {
      val interpreter = CialloInterpreter(environment, scope)
      step.replay(CialloCallContext(interpreter, environment, scope))
    } catch (error: Throwable) {
      report(error)
    } finally {
      binder.recorder = previousRecorder
    }
  }

  /**
   * Logs a runtime failure without interrupting the scene.
   *
   * Ciallo exceptions carry their source location, so the message is already useful; anything
   * else keeps its stack trace. Repeated identical errors inside one round are logged once, so a
   * looping scene does not flood the log with the same line.
   */
  private fun report(error: Throwable) {
    val key = error.javaClass.name + ":" + (error.message ?: "")
    if (!reportedFailures.add(key)) return
    if (error is CialloException) {
      Log.err("[Ciallo] 场景脚本运行失败: @", error.message ?: error.toString())
    } else {
      Log.err("[Ciallo] 场景脚本运行失败", error)
    }
  }

  private fun registerTimelineFunctions() {
    natives.function("target") { context, args ->
      val value = context.resolve(args.firstOrNull() ?: throw CialloRuntimeException("target expects a content value"))
      val resolved = (value as? CialloHostObject)?.host ?: value.hostValue
      content =
        resolved as? UnlockableContent
          ?: throw CialloRuntimeException("target expects unlockable content, got ${value.display()}")
      CialloNil.INSTANCE
    }

    natives.function("tag") { context, args ->
      tags += PonderTag(context.resolve(args[0]).render())
      CialloNil.INSTANCE
    }

    natives.function("loop") { context, args ->
      loop = context.bool(args[0], "loop")
      CialloNil.INSTANCE
    }

    natives.function("speed") { context, args ->
      speed = context.floatOrTime(args[0], "speed")
      CialloNil.INSTANCE
    }

    natives.function("duration") { context, args ->
      duration = context.floatOrTime(args[0], "duration")
      CialloNil.INSTANCE
    }

    natives.function("world") { context, args ->
      val numbers = args.map { context.resolve(it) }.filterIsInstance<CialloNumber>()
      if (numbers.size < 2) {
        throw CialloRuntimeException("world expects <width> <height>, optionally with a block")
      }
      width = numbers[0].asDouble().toInt()
      height = numbers[1].asDouble().toInt()
      (args.lastOrNull() as? CialloBlockValue)?.let { worldBlock = it }
      CialloNil.INSTANCE
    }

    natives.function("frame") { context, args ->
      val block =
        args.lastOrNull() as? CialloBlockValue
          ?: throw CialloRuntimeException("frame expects a block")
      val tick = context.floatOrTime(args.first(), "frame")
      frames += CialloFrame(tick, block, context.interpreter.currentLine.takeIf { it >= 0 })
      CialloNil.INSTANCE
    }
  }

  /** Names of the timeline functions [registerTimelineFunctions] installs. */
  private val timelineNames: Set<String>
    get() = timelineHints.keys

  /** Signatures shown by the editor for the timeline functions. */
  private val timelineHints: Map<String, String>
    get() =
      linkedMapOf(
        "target" to "target(@Blocks.x)",
        "tag" to "tag(name: String)",
        "loop" to "loop(enabled: Bool)",
        "speed" to "speed(rate: Float|Time)",
        "duration" to "duration(length: Float|Time)",
        "world" to "world(width: Int, height: Int) { ... }",
        "frame" to "frame(time: Float|Time) { ... }",
        "config" to "config child 5 child 5 click()",
        "dialog" to "dialog child 5 click()",
        "clickIndicator" to "at(4, 4).clickIndicator()",
        "playEffect" to "at(4, 4) playEffect @Fx.placeBlock",
        "playSound" to "playSound @Sounds.uiButton",
        "loopSound" to "loopSound @Sounds.loopSmelter",
        "stopSound" to "stopSound @Sounds.loopSmelter",
        "label" to "ui(\"next\") label \"说明\"",
        "delay" to "delay(5s) then { ... }",
        "await" to "await 5s",
        "runEach" to "runEach(1s) { ... }",
      )

  /** Builds the Ponder scene; requires `target` to have run. */
  fun build(): UnlockableContentPonder {
    val target =
      content
        ?: throw CialloRuntimeException("scene script needs 'target @Blocks.x' before any other statement")
    return UnlockableContentPonder(target, CialloTimeline(this), tags)
  }
}

/** A number or a time in game ticks. */
internal fun CialloCallContext.floatOrTime(
  value: CialloValue,
  what: String,
): Float =
  when (val resolved = resolve(value)) {
    is CialloTime -> resolved.ticks
    is CialloInt -> resolved.value.toFloat()
    is CialloFloat -> resolved.value
    else -> throw CialloRuntimeException("$what expects a number or a time")
  }

/** One scripted keyframe. */
class CialloFrame(
  val tick: Float,
  val action: CialloBlockValue,
  /** 0-based source line of the `frame(...)` statement, for editor execution tracking. */
  val line: Int? = null,
)

/**
 * The timeline of a [CialloSceneScope].
 *
 * `create` builds the grid, `init` replays the world body and the recorded steps,
 * and every mark replays one frame body.  `loop`/`speed`/`duration` read from
 * the scope, so the script's settings drive the real timeline.
 */
class CialloTimeline(
  val scope: CialloSceneScope,
) : Timeline,
  InitializerComp {
  override val initializer: TimelineInitializer =
    object : TimelineInitializer {
      override fun create(context: TimelineContext): Tiles =
        Tiles(scope.width.coerceAtLeast(1), scope.height.coerceAtLeast(1)).apply { fillPonder() }

      override fun init(context: TimelineContext) {
        // Every `init` is a fresh replay round (first show, restart, or a loop wrapping around),
        // so the mounts of the previous round are dropped before the world body runs again.
        scope.beginRound()
        scope.worldBlock?.let { scope.runSync(it) }
        scope.steps.toList().forEach { scope.replay(it) }
      }
    }

  override val marks: List<TimeMark> = scope.frames.map { CialloTimeMark(it, scope) }

  override var index = 0

  override var loop: Boolean
    get() = scope.loop
    set(value) {
      scope.loop = value
    }
  override val speed: Float get() = scope.speed
  override var duration: Float
    get() = scope.duration
    set(value) {
      scope.duration = value
    }

  override fun create() {
    callCreate(context)
  }

  override fun init() {
    index = 0
    callInit(context)
  }

  override fun update() {
    if (index < marks.size) {
      val mark = marks[index]
      if (currentTick >= mark.tick) {
        (mark as? CialloTimeMark)?.frame?.line?.let { scope.reportLine(it) }
        mark.pass()
        index++
      }
    }
    // One step per update: a `frame` body runs one statement now, the next on the next update,
    // and `await`/`runEach` resume when the timeline clock reaches their deadline.
    scope.updateScripts(currentTick, drain = PonderCore.jump)
  }

  override fun end() {
    scope.cancelScripts()
  }
}

/** A keyframe that replays its script block against the live scene. */
class CialloTimeMark(
  val frame: CialloFrame,
  private val scope: CialloSceneScope,
) : TimeMark {
  override val tick: Float get() = frame.tick

  override val icon: Drawable? get() = null

  override fun pass() {
    scope.replay(frame.action)
  }
}
