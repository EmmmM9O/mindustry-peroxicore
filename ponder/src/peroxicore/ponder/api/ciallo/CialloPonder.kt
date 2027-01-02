package peroxicore.ponder.api.ciallo

import arc.files.*
import arc.util.*
import mindustry.ctype.*
import peroxicore.ciallo.*
import peroxicore.ciallo.value.*
import peroxicore.ponder.api.*
import peroxicore.ponder.api.dsl.*
import peroxicore.ponder.scene.*
import peroxicore.scene.*

/**
 * Entry point for Ponder scenes written in Ciallo.
 *
 * The documented form is a flat document: `target @Blocks.x` names the content and the rest of the
 * file configures and records the scene.
 *
 * ```
 * target @Blocks.itemSource
 * tag "blocks"
 * duration 8s
 * world(11, 11) {
 *   fillFloor @Blocks.stone
 * }
 *
 * frame(1s) {
 *   at(2, 5) build @Blocks.itemSource
 * }
 * frame(2s) {
 *   at(5, 5) showConfig()
 * }
 * ```
 *
 * Passing it to [run] records the scene and registers it, exactly like the `@Blocks.x scene { }`
 * block form (still supported for inline scripts).
 *
 * Use [environment] (or call [install]) to get a [CialloEnvironment] where
 * `@Blocks`, `@Items`, ... resolve; [run] and [loadScripts] execute scripts
 * against it.
 */
object CialloPonder {
  private val installed = linkedSetOf<CialloEnvironment>()

  /** The shared environment used by [run] and [loadScripts]; created on first use. */
  val environment: CialloEnvironment by lazy {
    CialloEnvironment(output = { Log.info("[Ciallo] $it") }).also(::install)
  }

  /** Teaches [environment] about Ponder. Idempotent. */
  fun install(environment: CialloEnvironment) {
    if (!installed.add(environment)) return
    environment.operation(CialloPonderResolver())
    // `ui("next").click()` returns an Element; its children/icon/text lookups come from here.
    CialloElementQueries.install(environment)
    // World actions and timeline functions are discovered at runtime; list the ones an editor
    // should complete even before any scene has been defined against this environment.
    environment.completionHints.putAll(SCENE_HINTS)
    // `config` / `dialog` are scene variables whose value is a UI query; record the alias so
    // completion can expand `config let { @it. }` even before the editor language is built.
    environment.completionTypes["config"] = listOf("ElementQuery")
    environment.completionTypes["dialog"] = listOf("ElementQuery")
    // Scene replay runs inside PonderCore.update; a Ciallo failure in a block or promise callback
    // must be logged, never left to crash the game.
    environment.errorHandler = { error, what ->
      if (error is CialloException) {
        Log.err("[Ciallo] 场景脚本运行失败 (@): @", what, error.message ?: error.toString())
      } else {
        Log.err("[Ciallo] 场景脚本运行失败 (@)", what, error)
      }
    }
  }

  /** Runs [source] against [environment], registering every scene it defines. */
  fun run(
    source: String,
    sourceName: String = "<ciallo>",
    environment: CialloEnvironment = this.environment,
  ): CialloValue {
    install(environment)
    // A flat `target @Blocks.x` document defines a scene without any outer call, so it is handled
    // here instead of being executed as a plain program.
    if (isFlatScene(source)) {
      define(source, sourceName, environment)
      return CialloNil.INSTANCE
    }
    return CialloEngine(environment).execute(source, sourceName)
  }

  /** Runs a `.ciallo` file against [environment]. */
  fun runFile(
    file: Fi,
    environment: CialloEnvironment = this.environment,
  ): CialloValue = run(file.readString(), file.name(), environment)

  /**
   * Records and registers the flat document [source] (`target @Blocks.x` + top-level settings).
   *
   * Returns the built scene so callers can inspect it before it is shown.
   */
  fun define(
    source: String,
    sourceName: String = "<ciallo>",
    environment: CialloEnvironment = this.environment,
  ): UnlockableContentPonder {
    install(environment)
    val scope = CialloSceneScope(content = null, environment)
    scope.define(source, sourceName)
    val scene = scope.build()
    PonderRegistry.contentScenes.put(scene.content, scene)
    return scene
  }

  /** True when [source] starts with a top-level `target` statement (a flat scene document). */
  fun isFlatScene(source: String): Boolean {
    val first = source.lineSequence()
      .map { it.trim() }
      .firstOrNull { it.isNotEmpty() && !it.startsWith("//") && !it.startsWith("/*") }
      ?: return false
    if (!first.startsWith("target")) return false
    val rest = first.removePrefix("target")
    return rest.isEmpty() || rest.first().isWhitespace() || rest.first() == '('
  }

  /**
   * The Ciallo language pack an editor uses to write Ponder scenes.
   *
   * Building a full [CialloSceneScope] just to obtain its surface would record a scene, so this
   * publishes the generated action surface on a throwaway binder that runs no script: completion
   * then knows `build`, `at`, `fillFloor`, ... before the first scene is defined.
   */
  fun editorLanguage(
    environment: CialloEnvironment = this.environment,
  ): peroxicore.ui.CodeLanguage {
    install(environment)
    if (environment.hostSurface.functions.isEmpty()) {
      // A binder needs a native target; nothing is ever installed from this one.
      val sink = peroxicore.ciallo.host.CialloHostBinder(
        peroxicore.ciallo.host.CialloNativeTarget { _, _ -> },
      )
      WorldPonderActionScopeCiallo.bind(WorldPonderActionScope(peroxicore.ponder.PonderCore), sink)
      environment.publishHostSurface(sink.surface())
      environment.completionHints.putAll(SCENE_HINTS)
    }
    return CialloCodeLanguage.of(environment)
  }

  /** Functions and signatures a Ponder scene script can call, shown by the editor. */
  private val SCENE_HINTS: Map<String, String> =
    linkedMapOf(
      "target" to "target(@Blocks.x)",
      "tag" to "tag(name: String)",
      "loop" to "loop(enabled: Bool)",
      "speed" to "speed(rate: Float|Time)",
      "duration" to "duration(length: Float|Time)",
      "world" to "world(width: Int, height: Int) { ... }",
      "frame" to "frame(time: Float|Time) { ... }",
      "ui" to "ui(name: String)  // timeline / previous / next / restart / info / exit",
      "click" to "ui(\"next\").click()",
      "highlight" to "ui(\"next\").highlight()",
      "clickIndicator" to "at(4, 4).clickIndicator() / ui(\"next\").clickIndicator()",
      "playEffect" to "at(4, 4) playEffect @Fx.placeBlock",
      "playSound" to "playSound @Sounds.uiButton",
      "loopSound" to "loopSound @Sounds.loopSmelter",
      "stopSound" to "stopSound @Sounds.loopSmelter",
      "label" to "ui(\"next\") label \"说明\"",
      "slideTo" to "ui(\"speed\").slideTo(0.5)",
      "config" to "config child 5 child 5 click()",
      "dialog" to "dialog child 5 click()",
      "delay" to "delay(5s) then { ... }",
      "await" to "await 5s",
      "runEach" to "runEach(1s) { ... }",
    )

  /**
   * Runs every scene script directly inside [directory], in name order.
   *
   * `.ciallo` and `.ponder` files are both accepted. A missing directory is ignored, so callers
   * need no existence check; a script that throws is logged and skipped.
   */
  fun loadScripts(
    directory: Fi,
    environment: CialloEnvironment = this.environment,
  ): Int {
    if (!directory.exists() || !directory.isDirectory) return 0
    var count = 0
    directory
      .list()
      .filter { it.extension().lowercase() in SCENE_EXTENSIONS }
      .sortedBy { it.name() }
      .forEach { file ->
        try {
          runFile(file, environment)
          count++
        } catch (error: Throwable) {
          Log.err("Ciallo Ponder: failed to load ${file.name()}", error)
        }
      }
    return count
  }

  private val SCENE_EXTENSIONS = setOf("ciallo", "ponder")

  /**
   * Runs [body] with [content] as the scene target and returns the built scene.
   * Registration is up to the caller; [register] does both.
   */
  fun scene(
    environment: CialloEnvironment,
    content: UnlockableContent,
    body: CialloBlockValue,
  ): UnlockableContentPonder {
    install(environment)
    val scope = CialloSceneScope(content, environment)
    scope.define(body)
    return scope.build()
  }

  /** Runs [body] and registers the scene in [PonderRegistry]. */
  fun register(
    environment: CialloEnvironment,
    content: UnlockableContent,
    body: CialloBlockValue,
  ): UnlockableContentPonder {
    val scene = scene(environment, content, body)
    PonderRegistry.contentScenes.put(content, scene)
    return scene
  }
}
