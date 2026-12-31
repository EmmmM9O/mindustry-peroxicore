package peroxicore.ponder

import arc.*
import arc.files.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.scene.*
import arc.struct.*
import arc.util.*
import mindustry.*
import mindustry.ai.*
import mindustry.content.*
import mindustry.core.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.net.*
import mindustry.ui.*
import mindustry.world.*
import peroxicore.*
import peroxicore.scene.*
import peroxicore.ponder.api.*
import peroxicore.ponder.api.ciallo.*
import peroxicore.ponder.input.*
import peroxicore.ponder.render.*
import peroxicore.ponder.record.PonderRecorder
import peroxicore.ponder.scene.*
import peroxicore.ponder.ui.*
import universe.util.reflect.*

// import peroxicore.struct.AttachedProperty
// var Player.pondering: Boolean by AttachedProperty { false }
var Net.active by accessBoolean("active")
var Player.unit_: mindustry.gen.Unit? by accessField("unit")

fun scaleToMax(
  width: Float,
  height: Float,
  max: Float,
): Pair<Float, Float> {
  val scale = if (width > height) max / width else max / height
  return width * scale to height * scale
}

fun scaleToMin(
  width: Float,
  height: Float,
  min: Float,
): Pair<Float, Float> {
  val scale = if (width > height) min / height else min / width
  return width * scale to height * scale
}

class PonderTask(
  var id: Int,
  var duration: Float,
  var run: TimelineContext.() -> Unit,
  var endRun: (TimelineContext.() -> Unit)? = null,
)

fun PonderTask.end(block: TimelineContext.() -> Unit): PonderTask {
  endRun = block
  return this
}

inline fun PonderTask.endThen(crossinline block: TimelineContext.() -> Unit): PonderTask {
  val origin = endRun
  endRun = {
    origin?.invoke(this)
    block()
  }
  return this
}

fun Tiles.unitWidth() = Vars.tilesize * width

fun Tiles.unitHeight() = Vars.tilesize * height

object PonderCore : ApplicationListener, TimelineContext {
  lateinit var originIndexer: BlockIndexer
  var indexer = PonderBlockIndexer()
  lateinit var originTiles: Tiles
  lateinit var ponder: PonderDialog
  var sceneEnd = false
  var rendering = false
  var renderer: PonderRenderer = OriginPonderRenderer()
  var ui: PonderUI = DefaultPonderUI()
  override var input: PonderInput = DefaultPonderInput()
  override var tiles: Tiles = Vars.world.tiles
  override var currentTick = 0f
  override var speed = 1f
  override val team: Team
    get() = Vars.player?.team() ?: Team.sharded
  val state =
    GameState().apply {
      rules.infiniteResources = true
      rules.disableUnitCap = true
    }
  lateinit var originState: GameState
  var originDelta = 1f
  var originActive = false
  val tasks = Seq<PonderTask>()
  val freeTasks = IntQueue()
  var ponderer: mindustry.gen.Unit? = null
  var originUnit: mindustry.gen.Unit? = null
  override val builder by this::ponderer
  override val camera by renderer::camera
  override val camRect by input::camRect
  override var camSpeed by input::camSpeed
  override var camControl by input::camControl
  override val ratio
    get() = tiles.width.toFloat() / tiles.height
  override var isBuilding by input::isBuilding
  val view
    get() = ponder.image

  val renderScl = 0.9f

  var ponderEnv = false

  /** 世界坐标上的点击指示动画（`at(x, y).clickIndicator()`），由 [update] 推进、渲染时绘制。 */
  private val clickIndicators = Seq<WorldClickIndicator>()

  /**
   * 在演示世界坐标 ([worldX], [worldY]) 处播放一次点击指示动画。
   *
   * 同一个点重复调用只刷新计时，不叠加；返回的 [WorldClickIndicator] 支持 `onFinish`。
   */
  fun clickIndicator(
    worldX: Float,
    worldY: Float,
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    size: Float = Vars.tilesize * 3f,
    interp: Interp = Interp.smooth,
    onFinish: (() -> Unit)? = null,
  ): WorldClickIndicator {
    val existing = clickIndicators.find { it.x == worldX && it.y == worldY }
    if (existing != null) {
      existing.elapsed = 0f
      existing.color.set(color)
      existing.hold = hold
      existing.fade = fade
      existing.size = size
      existing.interp = interp
      if (onFinish != null) existing.onFinish(onFinish)
      return existing
    }
    val indicator = WorldClickIndicator(worldX, worldY, Color(color), hold, fade, size, interp)
    if (onFinish != null) indicator.onFinish(onFinish)
    clickIndicators.add(indicator)
    return indicator
  }

  /** 提前结束某个点的点击指示（立刻消失）。 */
  fun clearClickIndicator(indicator: WorldClickIndicator): Boolean {
    indicator.notifyFinished()
    return clickIndicators.remove(indicator, true)
  }

  /** 结束所有世界点击指示。 */
  fun clearClickIndicators() {
    for (indicator in clickIndicators) indicator.notifyFinished()
    clickIndicators.clear()
  }

  /** 推进世界点击指示并按 delta 摘掉播完的；时间按秒计，跟随场景速度。 */
  private fun updateClickIndicators(deltaTicks: Float) {
    if (clickIndicators.isEmpty) return
    val delta = deltaTicks / Time.toSeconds
    for (i in clickIndicators.size - 1 downTo 0) {
      val indicator = clickIndicators[i]
      indicator.update(delta)
      if (indicator.finished) {
        indicator.notifyFinished()
        clickIndicators.remove(i)
      }
    }
  }

  /** 在世界渲染阶段绘制所有点击指示（由 [PonderRenderer] 在相机投影下调用）。 */
  fun drawClickIndicators() {
    if (clickIndicators.isEmpty) return
    for (i in 0 until clickIndicators.size) {
      clickIndicators[i].draw()
    }
    Draw.color()
  }

  /** 演示界面是否已创建并正在显示。 */
  val displaying: Boolean
    get() = this::ponder.isInitialized && ponder.display

  /**
   * 回调正在执行的场景脚本行（0-based），结束/停止时为 `null`。
   *
   * 由 [peroxicore.ponder.api.ciallo.CialloSceneScope] 在回放语句时触发，供
   * [peroxicore.ponder.ui.CialloSceneEditor] 实时高亮。
   */
  private val executionLineListeners = mutableListOf<(Int?) -> Unit>()

  /** Registers a listener for the line the running scene script is currently executing. */
  fun addExecutionLineListener(listener: (Int?) -> Unit) {
    executionLineListeners.add(listener)
  }

  /**
   * Number of plans currently animating their construction.
   *
   * While positive, the Ponder builder unit must not run its own build logic: `plan()` drives the
   * ConstructBuild progress itself so the recorded scene builds slowly like `build()` does.
   */
  var animatedPlanCount: Int = 0

  /**
   * The topmost dialog currently relevant to a scene script.
   *
   * Dialogs embedded in the Ponder world win (logic/message/color-picker dialogs opened by a
   * building), so `dialog child 5 click()` reaches the live building dialog rather than a floating
   * editor window that happens to be on top of the screen.
   */
  fun activeDialog(): Element? {
    if (this::ponder.isInitialized) {
      val children = ponder.world.children
      for (i in children.size - 1 downTo 0) {
        val child = children[i]
        if (child is arc.scene.ui.Dialog && child.visible) return child
      }
    }
    val root = Core.scene?.root ?: return null
    val children = root.children
    for (i in children.size - 1 downTo 0) {
      val child = children[i]
      if (child !is arc.scene.ui.Dialog || !child.visible) continue
      if (this::ponder.isInitialized && child === ponder) continue
      // Floating non-modal windows (editors, record tools) are not scene dialogs.
      if (!child.isModal) continue
      return child
    }
    return null
  }

  /** Notifies every execution-line listener; `null` means the scene stopped/idled. */
  fun notifyExecutionLine(line: Int?) {
    for (listener in executionLineListeners.toList()) listener(line)
  }

  /**
   * 当前对话框里名为 [name] 的元素；对话框还没创建、或找不到时返回 null。
   *
   * 名字来自 `PonderDialog` 给控件设置的 `name`（`timeline` / `previous` / `next` /
   * `restart` / `info` / `exit`），供脚本按名字高亮、点击、拖动。
   */
  fun findUi(name: String): Element? {
    if(this::ponder.isInitialized){
      (ponder.find(name) as? Element)?.let { return it }
    }
    return Core.scene?.find(name) as? Element
  }

  /**
   * Installs the dialog interceptor on the current scene.
   *
   * When the Ponder window is showing, full-screen modal dialogs opened while running inside the
   * Ponder environment (the logic editor, message editor, color picker, ...) are hosted inside the
   * Ponder world instead of the scene root.
   *
   * [setup] can run before [peroxicore.scene.POCScene.install] replaces the scene, so this is
   * called again whenever the Ponder dialog is shown.
   */
  fun ensureDialogInterceptor() {
    (Core.scene as? peroxicore.scene.POCScene)?.addInterceptor = ::interceptDialog
  }

  /** True when [element] is this module's host Ponder dialog (not a scene-hosted building dialog). */
  fun isHostDialog(element: Element): Boolean = this::ponder.isInitialized && element === ponder

  private fun interceptDialog(actor: Element): Boolean {
    if (actor !is arc.scene.ui.Dialog) return false
    if (!this::ponder.isInitialized || !ponder.isShown) return false
    // Only full-screen modal dialogs (logic editor, message editor, color picker) are absorbed
    // into the Ponder world; floating non-modal windows stay independent.
    if (!actor.isModal) return false
    return ponder.embedDialog(actor)
  }

  /**
   * Highlights [element] and clicks it (or at local [x], [y]) immediately.
   *
   * The highlight is purely visual: it must not delay the click, otherwise a recorded keyframe
   * that opens a dialog and a later keyframe that clicks inside it run out of order with the
   * scene timeline.
   */
  fun clickUiElement(element: Element, x: Float? = null, y: Float? = null) {
    (Core.scene as? peroxicore.scene.POCScene)?.highlight(element)
    if (x != null && y != null) ElementInteraction.clickAt(element, x, y) else ElementInteraction.click(element)
  }

  /** Highlights [element] and runs [action] immediately. */
  fun interactWithElement(element: Element, action: () -> Unit) {
    (Core.scene as? peroxicore.scene.POCScene)?.highlight(element)
    action()
  }

  fun hovered(): Displayable? = input.hovered()

  var scene: PonderScene? = null
    set(value) {
      if (field != null && !sceneEnd) endScene()
      if (value != null) beginScene(value)
      field = value
    }

  override fun init() {}

  override fun resize(
    width: Int,
    height: Int,
  ) {}

  override fun pause() {}

  override fun resume() {}

  override fun dispose() {}

  override fun exit() {}

  override fun fileDropped(file: Fi) {}

  override fun task(
    duration: Float,
    block: TimelineContext.() -> Unit,
  ): PonderTask =
    if (freeTasks.isEmpty) {
      PonderTask(0, duration, block).also {
        tasks.add(it)
        it.id = tasks.size - 1
      }
    } else {
      val id = freeTasks.removeFirst()
      tasks.get(id).apply {
        this.duration = duration
        this.run = block
      }
    }

  fun updateTasks() {
    for (task in tasks) {
      if (task.duration >= 0f) {
        task.duration -= Time.delta
        task.run(this)
        if (task.duration <= 0f) {
          task.endRun?.let { it(this) }
          task.endRun = null
          freeTasks.addLast(task.id)
        }
      }
    }
  }

  fun reloadTasks() {
    tasks.clear()
    freeTasks.clear()
  }

  fun beginScene(scene: PonderScene) {
    currentTick = 0f
    speed = 1f
    clearClickIndicators()
    if (this::ponder.isInitialized) ponder.clearEmbeddedDialogs()
    notifyExecutionLine(null)
    scene.timeline.create()
    begin()
    Draw.flush()
    PonderGroups.clear()
    reloadTasks()
    PonderCore.ui.reload()
    renderer.beforeWorld()
    input.beforeWorld()
    Vars.world.isGenerating = true
    animatedPlanCount = 0
    scene.timeline.init()
    Vars.world.isGenerating = false
    for (build in PonderGroups.build) {
      build.checkAllowUpdate()
    }
    for (tile in tiles) {
      if (tile.build != null) {
        tile.build.updateProximity()
      }
    }
    PonderGroups.resize(
      -Vars.finalWorldBounds,
      -Vars.finalWorldBounds,
      tiles.width * Vars.tilesize + Vars.finalWorldBounds * 2,
      tiles.height * Vars.tilesize + Vars.finalWorldBounds * 2
    )
    renderer.reload()
    ponderer = UnitTypes.alpha.spawn(team, 16f, 16f)
    renderer.beginWorld()
    input.beginWorld()
    indexer.reload()
    Events.fire(PonderTrigger.worldLoad)
    end()
    sceneEnd = false
  }

  fun endScene() {
    val current = scene ?: return
    clearClickIndicators()
    if (this::ponder.isInitialized) ponder.clearEmbeddedDialogs()
    begin()
    current.timeline.end()
    renderer.endWorld()
    input.endWorld()
    end()
    PonderGroups.clear()
    currentTick = 0f
    sceneEnd = true
    notifyExecutionLine(null)
  }

  fun setup() {
    input.setup()
    renderer.setup()
    PonderGroups.setup()
    ensureDialogInterceptor()
  }

  fun initPonder() {
    PonderRecorder.init()
    input.init()
    renderer.init()
    ponder = PonderDialog()
    PonderRegistry.load()
    ui.load()
    ensureDialogInterceptor()
    Events.fire(PonderTrigger.load)
    Time.run(1f) {
//      PonderRegistry.show(Blocks.electrolyzer)
    }
  }

  fun beginDialog() {
    restart()
  }

  fun endDialog() {
    endScene()
  }

  var skipDelta = 10f

  fun restart() {
    val current = scene ?: return
    if (!sceneEnd) endScene()
    beginScene(current)
  }

  fun next() {
    val current = scene ?: return
    if (sceneEnd) restart() else jumpTo(current.timeline.index + 1)
  }

  fun jumpTo(index: Int) {
    val current = scene ?: return
    val timeline = current.timeline
    if (timeline.index == index) return
    if (timeline.index > index) restart()
    if (index >= timeline.marks.size + 1 || index <= 0) {
      restart()
      return
    }
    val ori = Time.delta
    Time.delta = skipDelta
    begin()
    jump = true
    while (timeline.index < index) {
      update()
    }
    jump = false
    end()
    Time.delta = ori
  }

  fun previous() {
    val current = scene ?: return
    val index = current.timeline.index
    if (index <= 1) {
      restart()
    } else {
      if (sceneEnd) restart()
      jumpTo(index - 1)
    }
  }

  override var jump = false

  override fun update() {
    if (!this::ponder.isInitialized) return
    val current = scene
    if (!ponder.display || current == null) {
//      Vars.player.pondering = false
      return
    }
    if (rendering) return
//    Vars.player.pondering = true
    val timeline = current.timeline
    rendering = true
    if (!jump) {
      begin()
      originDelta = Time.delta
      Time.delta = originDelta * timeline.speed * speed
    }

    if (!sceneEnd) {
      currentTick += Time.delta

      PonderGroups.update()
      Events.fire(PonderTrigger.update)

      timeline.update()
    }
    updateClickIndicators(Time.delta)
    updateTasks()
    ponderer?.apply {
      x = 16f
      y = 16f
    }

    input.update()
    input.render()
    renderer.render()
    rendering = false
    Draw.flush()
    if (!jump) {
      Time.delta = originDelta
      end()
    }

    if (!sceneEnd) {
      if (currentTick >= timeline.duration) {
        endScene()
        if (timeline.loop) {
          beginScene(current)
        }
      }
    }
  }

  fun begin() {
    if(ponderEnv) return
    ponderEnv = true
    if (Vars.state != state) originState = Vars.state
    if (Vars.world.tiles != tiles) originTiles = Vars.world.tiles
    if (Vars.player?.unit() != ponderer) originUnit = Vars.player?.unit()
    if (ponderer != null) Vars.player?.apply { unit_ = ponderer }
    if (Vars.indexer != indexer) originIndexer = Vars.indexer
    Vars.world.tiles = tiles
    Vars.indexer = indexer
    Vars.state = state
    originActive = Vars.net.active
    Vars.net.active = false
    input.begin()
    renderer.begin()
    PonderGroups.begin()
    ponder.begin()
    Events.fire(PonderTrigger.begin)
  }

  fun end() {
    ponderEnv = false
    Vars.state = originState
    Vars.world.tiles = originTiles
    Vars.indexer = originIndexer
    Vars.net.active = originActive
    Vars.player?.apply { unit_ = originUnit }
    input.end()
    renderer.end()
    PonderGroups.end()
    ponder.end()
    Events.fire(PonderTrigger.end)
  }

  fun enableInput() {
    ponder.worldTouchable = true
  }

  fun disableInput() {
    ponder.worldTouchable = false
  }
}
