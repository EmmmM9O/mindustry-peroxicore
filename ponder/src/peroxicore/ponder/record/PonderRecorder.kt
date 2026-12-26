package peroxicore.ponder.record

import arc.*
import arc.graphics.*
import arc.input.*
import arc.math.geom.*
import arc.scene.style.*
import arc.util.*
import java.util.*
import mindustry.*
import mindustry.content.*
import mindustry.core.*
import mindustry.ctype.*
import mindustry.entities.units.*
import mindustry.game.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.input.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.*
import mindustry.world.blocks.environment.*
import peroxicore.*
import peroxicore.scene.*
import peroxicore.ponder.*
import peroxicore.ponder.api.dsl.*
import peroxicore.ponder.scene.*
import peroxicore.ponder.world.*
import peroxicore.util.*

/**
 * 一次录制中的单个改动。
 *
 * [x] / [y] 是相对框选区域左上角的 tile 坐标，因此预览与导出时可以直接当作
 * `world(width, height)` 内的局部坐标使用。
 */
sealed class RecordedAction(open val x: Int, open val y: Int) {
  data class Place(
    override val x: Int,
    override val y: Int,
    val block: String,
    val rotation: Int,
    val config: Any? = null,
  ) : RecordedAction(x, y)

  data class Remove(override val x: Int, override val y: Int) : RecordedAction(x, y)

  data class Configure(override val x: Int, override val y: Int, val value: Any?) :
    RecordedAction(x, y)

  /** A build plan added by the player (`Point.plan`). */
  data class PlanAdd(
    override val x: Int,
    override val y: Int,
    val block: String,
    val rotation: Int,
    val config: Any? = null,
  ) : RecordedAction(x, y)

  /** A build plan's config changed (`Point.configurePlan`); `null` is the empty config. */
  data class PlanConfigure(override val x: Int, override val y: Int, val value: Any?) :
    RecordedAction(x, y)

  /** Building config UI opened at a tile (`Point.showConfig`). */
  data class ShowConfig(override val x: Int, override val y: Int, val block: String? = null) :
    RecordedAction(x, y)

  /** Building config UI closed (`hideConfig`). */
  data object HideConfig : RecordedAction(0, 0)

  /**
   * A UI click on an element reached through a structural path:
   * `config child 5 child 5 click()`.
   *
   * [path] is the root (`config` / `dialog` / `ui`) plus child/find steps; [name] is the named
   * Ponder control when the target was a named UI element. Local coordinates are only a fallback
   * for elements that cannot be addressed structurally.
   */
  data class Click(
    override val x: Int,
    override val y: Int,
    val root: String? = null,
    val path: List<ClickStep> = emptyList(),
    val name: String? = null,
    val stageX: Float = 0f,
    val stageY: Float = 0f,
    val localX: Float = 0f,
    val localY: Float = 0f,
    val configLocal: Boolean = false,
  ) : RecordedAction(x, y)

  /** One structural step towards a clicked element. `kind`: `child`, `find`, `imageButton`, `textButton`. */
  data class ClickStep(val kind: String, val index: Int = -1, val text: String? = null)

  /**
   * A drag on a UI element (a canvas stroke, a slider, ...): from ([fromX], [fromY]) to
   * ([toX], [toY]) in the element's local coordinates, ending with a release.
   *
   * Addressed the same way as [Click] (`root` + [path]) with coordinates relative to the target
   * element, so replay does not depend on its position on screen at capture time.
   */
  data class Drag(
    override val x: Int,
    override val y: Int,
    val root: String? = null,
    val path: List<ClickStep> = emptyList(),
    val fromX: Float = 0f,
    val fromY: Float = 0f,
    val toX: Float = 0f,
    val toY: Float = 0f,
    val steps: Int = 1,
  ) : RecordedAction(x, y)
}

/** 一个关键帧：在 [tick] 时刻瞬间发生的一组改动。设置面板可以直接修改 [tick] 与 [icon]。 */
data class PonderKeyframe(
  var tick: Float,
  val actions: MutableList<RecordedAction>,
  var icon: Drawable? = null,
)

/** 合并后的地形矩形，坐标相对框选区域左上角，[right] / [bottom] 为不包含的右/下边界。 */
data class TileRect(
  val x: Int,
  val y: Int,
  val width: Int,
  val height: Int,
  val data: Short,
) {
  val right: Int
    get() = x + width
  val bottom: Int
    get() = y + height
}

/** 合并后的建筑矩形；只描述同 id、同朝向、同配置的建筑中心格。 */
data class BlockRect(
  val x: Int,
  val y: Int,
  val width: Int,
  val height: Int,
  val id: Int,
  val rotation: Int,
  val config: Any? = null,
) {
  val right: Int
    get() = x + width
  val bottom: Int
    get() = y + height
}

/** 录制区域的初始地图。 */
data class RecordedMap(
  val width: Int,
  val height: Int,
  val floors: List<TileRect>,
  val overlays: List<TileRect>,
  val blocks: List<BlockRect>,
)

/**
 * Ponder 录制器。
 *
 * 工作流：
 * 1. [start]：通过 `PeroxiCore.input` 框选一个区域，区域内容作为场景初始地图；
 * 2. [pause]：冻结游戏时间（暂停游戏），此后的规划会记录进同一个关键帧；
 * 3. 玩家在暂停期间规划建筑、修改 config；
 * 4. [resume]：提交关键帧（建筑计划留在队列里让建造器慢慢造）并恢复游戏时间；
 * 5. 重复 2~4 多次后再次按 record，[end] 结束录制；
 * 6. [preview] 预览；[exporters] 负责导出（Kotlin 之外可以自由新增实现）。
 *
 * 冻结期间时间不前进，因此同一关键帧里的所有改动都发生在同一时刻。
 */
object PonderRecorder {
  private val col1 = Color.valueOf("#BBFF99")
  private val col2 = Color.valueOf("#99FFDD")
  private const val selectText = "Ponder"

  /** 框选边长上限，同时也是 [TileChunk] 单边允许的最大值。 */
  private const val MAX_SELECTION = 1024

  /** 最后一个关键帧之后额外保留的 tick 数。 */
  var tailTicks = 60f

  /** A pointer moving fewer stage units than this between down and up still counts as a click. */
  private const val DRAG_THRESHOLD = 12f

  /** Distance between recorded drag samples, in element-local pixels. */
  private const val DRAG_STEP_PIXELS = 8f

  /** 所有可用的导出器；新增格式只需要往这里加一个实现。 */
  val exporters = mutableListOf<SceneExporter>(KotlinSceneExporter, CialloSceneExporter)

  /** 初始地图使用的合并器，可换成 [GreedyTileMerger] / [IncrementalTileMerger]。 */
  var merger: TileMerger = ScanlineTileMerger()

  private var initialized = false
  private var rendererRegistered = false

  /** 把计划写进地图时置位，用来忽略由此产生的 config 事件。 */
  private var applying = false

  /** 已录制的游戏时间。 */
  private var time = 0f
  private var passTick = 0f
  private var wasPaused = false

  /** 冻结期间新出现的建造计划；提交时一起结算。 */
  private val pendingPlans = LinkedHashSet<BuildPlan>()

  /** 冻结开始时已存在的计划，不参与本次录制。 */
  private val baselinePlans = HashSet<BuildPlan>()

  /** Baseline plans and their config at freeze start, so config edits on them are recorded. */
  private val baselineConfigs = LinkedHashMap<BuildPlan, Any?>()

  /** Plan set sampled on the previous update, for detecting additions and config changes. */
  private val knownPlans = LinkedHashMap<BuildPlan, Any?>()

  /** Config a new pending plan had when first observed, so later edits become PlanConfigure. */
  private val initialPlanConfigs = LinkedHashMap<BuildPlan, Any?>()

  /** UI operations captured while frozen (showConfig/hideConfig/clicks). */
  private val passUiActions = mutableListOf<RecordedAction>()

  /** Actions that happened while time was running (e.g. plans finished by the builder unit). */
  private val resumedActions = mutableListOf<RecordedAction>()

  /**
   * Continuous (unfrozen) recording: actions captured while game time runs are appended straight
   * into [keyframes] at their recording tick, so a long session becomes a timed action stream.
   */
  private var continuousSession = false

  /**
   * 连续录制开关（工具栏按钮）：开启后框选完区域就按游戏时间实时记录操作，不用每次 pause/resume。
   * 关闭时沿用原来的「冻结关键帧」流程。
   */
  var continuous = false
    set(value) {
      field = value
      if (active && hasArea) applyContinuousMode(value)
    }

  /** 当前会话是否正以连续模式录制。 */
  val continuousRecording: Boolean
    get() = continuousSession

  /** Plans already seen by the live (continuous) recorder, so only new plans become `PlanAdd`. */
  private val livePlans = LinkedHashMap<BuildPlan, Any?>()

  /** Plans recorded in an earlier pass, waiting for the builder unit to finish them. */
  private val awaitingBuilds = LinkedHashMap<Long, PendingPlanBuild>()

  private data class PendingPlanBuild(
    val x: Int,
    val y: Int,
    val block: String,
    val rotation: Int,
    val config: Any?,
  )

  /** Whether a building config panel is open (tracked to detect showConfig/hideConfig). */
  private var uiConfigOpen = false

  /** Modal dialogs opened while a config panel is open (building logic/message dialogs). */
  private val trackedDialogs = java.util.IdentityHashMap<arc.scene.Element, Boolean>()

  /**
   * Pointer state between touchDown and touchUp, so a drag is distinguished from a click: a
   * gesture that moved past [DRAG_THRESHOLD] in stage units records a [RecordedAction.Drag] (and
   * not a click), while a short press records the existing [RecordedAction.Click].
   */
  private class PointerCapture(
    val target: arc.scene.Element,
    val downStageX: Float,
    val downStageY: Float,
    val downLocalX: Float,
    val downLocalY: Float,
  ) {
    var lastLocalX: Float = downLocalX
    var lastLocalY: Float = downLocalY
    var moved: Boolean = false
    var dragRoot: String? = null
  }

  private val pointers = HashMap<Int, PointerCapture>()

  private val touchObserver =
    object : peroxicore.scene.SceneTouchObserver {
      override fun touchDown(
        target: arc.scene.Element,
        stageX: Float,
        stageY: Float,
        pointer: Int,
        button: KeyCode,
      ) {
        if (!active || PonderCore.ponderEnv || (!frozen && !continuousSession)) return
        val resolved = resolveUiTarget(target) ?: return
        val local = resolved.target.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY))
        pointers[pointer] =
          PointerCapture(
            resolved.target,
            stageX,
            stageY,
            local.x,
            local.y,
          ).also {
            it.dragRoot = resolved.root
          }
      }

      override fun touchDragged(
        target: arc.scene.Element,
        stageX: Float,
        stageY: Float,
        pointer: Int,
      ) {
        if (!active || PonderCore.ponderEnv || (!frozen && !continuousSession)) return
        val capture = pointers[pointer] ?: return
        if (!capture.moved && !isDrag(capture, stageX, stageY)) return
        capture.moved = true
        val local = capture.target.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY))
        emitDragSegment(capture, local.x, local.y)
      }

      override fun touchUp(
        target: arc.scene.Element,
        stageX: Float,
        stageY: Float,
        pointer: Int,
        button: KeyCode,
      ) {
        if (!active || PonderCore.ponderEnv) return
        val capture = pointers.remove(pointer) ?: return
        if (!capture.moved) {
          recordClick(capture.target, stageX, stageY)
          return
        }
        val local = capture.target.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY))
        emitDragSegment(capture, local.x, local.y, force = true)
      }
    }

  private fun isDrag(capture: PointerCapture, stageX: Float, stageY: Float): Boolean =
    Math.abs(stageX - capture.downStageX) + Math.abs(stageY - capture.downStageY) >= DRAG_THRESHOLD

  /**
   * Emits one [RecordedAction.Drag] segment from the last emitted point to ([localX], [localY])
   * once the pointer moved at least [DRAG_STEP_PIXELS] (or [force]d on release).
   *
   * Recording the polyline as short straight drags keeps freehand strokes (canvas painting) intact
   * while reusing the existing single-drag replay/export surface.
   */
  private fun emitDragSegment(
    capture: PointerCapture,
    localX: Float,
    localY: Float,
    force: Boolean = true,
  ) {
    val dx = localX - capture.lastLocalX
    val dy = localY - capture.lastLocalY
    if (!force && Math.hypot(dx.toDouble(), dy.toDouble()) < DRAG_STEP_PIXELS) return
    if (Math.abs(dx) < 0.01f && Math.abs(dy) < 0.01f) return
    val root = capture.dragRoot ?: "dialog"
    val path = uiPath(root, capture.target)
    recordUi(
      RecordedAction.Drag(
        0,
        0,
        root = root,
        path = path.orEmpty(),
        fromX = capture.lastLocalX,
        fromY = capture.lastLocalY,
        toX = localX,
        toY = localY,
        steps = 1,
      )
    )
    capture.lastLocalX = localX
    capture.lastLocalY = localY
  }

  /** Which addressable root [target] belongs to and the resolved element; null for unrelated UI. */
  private class ResolvedUiTarget(val root: String, val target: arc.scene.Element)

  private fun resolveUiTarget(target: arc.scene.Element): ResolvedUiTarget? {
    val configTable = peroxicore.ponder.input.configTableOf(Vars.control.input.config)
    if (configTable != null && target.isDescendantOf(configTable)) {
      return ResolvedUiTarget("config", controlTarget(configTable, target))
    }
    val activeDialog = trackedDialogOf(target) ?: return null
    return ResolvedUiTarget("dialog", controlTarget(activeDialog, target))
  }

  /** Nearest button/listener element under [target] else [target] itself. */
  private fun controlTarget(root: arc.scene.Element, target: arc.scene.Element): arc.scene.Element {
    var probe: arc.scene.Element? = target
    while (probe != null && probe !== root) {
      if (probe is arc.scene.ui.Slider) return probe
      probe = probe.parent
    }
    return target
  }

  /** Structural path of [target] from [root], or null when the element is not reachable by path. */
  private fun uiPath(rootName: String, target: arc.scene.Element): List<RecordedAction.ClickStep>? {
    val root =
      when (rootName) {
        "config" -> peroxicore.ponder.input.configTableOf(Vars.control.input.config)
        "dialog" -> trackedDialogOf(target)
        else -> null
      } ?: return null
    val path = structuralPath(root, target)
    return path?.takeIf { it.isNotEmpty() }
  }

  /** 冻结期间直接捕获的 config 改动。 */
  private val passActions = mutableListOf<RecordedAction>()

  /** 当前是否有录制会话。 */
  var active = false
    private set

  /** 当前关键帧是否处于冻结（暂停规划）状态。 */
  var frozen = false
    private set

  /** 框选区域，闭区间 tile 坐标。 */
  var x1 = 0
    private set
  var y1 = 0
    private set
  var x2 = -1
    private set
  var y2 = -1
    private set

  val width: Int
    get() = x2 - x1 + 1
  val height: Int
    get() = y2 - y1 + 1
  val hasArea: Boolean
    get() = width > 0 && height > 0

  /** 已提交的关键帧，按录制顺序排列；设置面板可以直接修改。 */
  val keyframes = mutableListOf<PonderKeyframe>()

  /** 所有关键帧按时刻排序后的视图（连续录制与手动调整时刻后都保持单调）。 */
  fun orderedKeyframes(): List<PonderKeyframe> = keyframes.sortedBy { it.tick }

  /** 录制区域初始地图，`null` 表示尚未框选。 */
  var initial: RecordedMap? = null
    private set

  /** 用作场景标题的内容；开始录制时从当前 Ponder 场景继承。 */
  var content: UnlockableContent? = null

  val hasRecording: Boolean
    get() = initial != null

  /** 时间轴长度。 */
  val duration: Float
    get() = (keyframes.maxOfOrNull { it.tick } ?: 0f) + tailTicks

  fun init() {
    if (initialized) return
    initialized = true
    Events.run(Trigger.update) { update() }
    Events.on(ConfigEvent::class.java) { event -> onConfig(event) }
    Events.on(BlockBuildEndEvent::class.java) { event -> onBuildEnd(event) }
    installObserver()
  }

  /**
   * Appends a live action at the current recording tick (quantised to a whole tick).
   *
   * Actions that land on the same tick share one keyframe, so a long continuous session becomes a
   * sorted stream of timed keyframes instead of one giant instant keyframe.
   */
  private fun recordLive(action: RecordedAction) {
    val tick = time.toInt().toFloat()
    val existing = keyframes.firstOrNull { it.tick == tick }
    if (existing != null) {
      existing.actions.add(action)
      return
    }
    keyframes += PonderKeyframe(tick, mutableListOf(action))
    if (keyframes.size > 1 && keyframes[keyframes.lastIndex - 1].tick > tick) keyframes.sortBy { it.tick }
  }

  /** Records a UI action at the current tick: into the open pass when frozen, else live. */
  private fun recordUi(action: RecordedAction) {
    if (frozen) passUiActions += action else if (continuousSession) recordLive(action)
  }

  /** Records a world action at the current tick: into the open pass when frozen, else live. */
  private fun recordWorld(action: RecordedAction) {
    if (frozen) passActions += action else if (continuousSession) recordLive(action)
  }

  /**
   * Rewrites a config value that refers to absolute world positions (power node links, logic
   * links, ...) into the scene's local coordinates, so replaying it inside the Ponder world
   * reaches the same local tile.
   *
   * An `Int` config on a block that declares an `Integer` config handler is a packed tile
   * position; one that lands inside the selection area is shifted by the selection origin.
   * Relative `Point2` values are already local and stay untouched.
   */
  private fun localizeConfig(block: Block?, value: Any?): Any? {
    if (block == null || value == null) return value
    return when {
      value is Int && block.configurations.containsKey(Integer::class.java) -> {
        val point = Point2.unpack(value)
        if (inArea(point.x, point.y)) Point2.pack(point.x - x1, point.y - y1) else value
      }
      value is IntArray && block.configurations.containsKey(IntArray::class.java) -> {
        IntArray(value.size) { index ->
          val point = Point2.unpack(value[index])
          if (inArea(point.x, point.y)) Point2.pack(point.x - x1, point.y - y1) else value[index]
        }
      }
      else -> value
    }
  }

  /** Blocks finished or broken by the local player while the game runs. */
  private fun onBuildEnd(event: BlockBuildEndEvent) {
    if (!active || frozen || PonderCore.ponderEnv) return
    val player = Vars.player ?: return
    if (event.team != player.team()) return
    val tile = event.tile ?: return
    val tx = tile.x.toInt()
    val ty = tile.y.toInt()
    if (!inArea(tx, ty)) return
    if (event.breaking) {
      recordWorld(RecordedAction.Remove(tx - x1, ty - y1))
    } else {
      val config = localizeConfig(tile.block(), event.config ?: tile.build?.config())
      recordWorld(
        RecordedAction.Place(
          tx - x1,
          ty - y1,
          tile.block().name,
          tile.build?.rotation ?: 0,
          config,
        )
      )
    }
  }

  private fun installObserver() {
    // `POCScene.addTouchObserver` is idempotent; retry until the scene replacement has happened.
    (Core.scene as? peroxicore.scene.POCScene)?.addTouchObserver(touchObserver)
  }

  /**
   * Records a click on [target] only when it belongs to Ponder-related UI: the currently shown
   * building config table, a Ponder dialog control, or a dialog hosted inside the Ponder world.
   * HUD clicks (resource bar, menus, blocks in the hotbar, ...) are ignored.
   */
  private fun recordClick(
    target: arc.scene.Element,
    stageX: Float,
    stageY: Float,
  ) {
    val configTable = peroxicore.ponder.input.configTableOf(Vars.control.input.config)
    if (configTable != null && target.isDescendantOf(configTable)) {
      val path = structuralPath(configTable, target)
      recordUi(
        if (path != null && path.isNotEmpty()) {
          RecordedAction.Click(0, 0, root = "config", path = path)
        } else {
          // The config table is rebuilt on every show, so child indices are usually stable; the
          // local fallback still works for tables whose structure cannot be walked (scrolled).
          val local = configTable.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY))
          RecordedAction.Click(
            0,
            0,
            root = "config",
            configLocal = true,
            localX = local.x,
            localY = local.y,
          )
        }
      )
      return
    }
    val activeDialog = trackedDialogOf(target)
    if (activeDialog != null) {
      val path = structuralPath(activeDialog, target)
      if (path != null && path.isNotEmpty()) {
        recordUi(RecordedAction.Click(0, 0, root = "dialog", path = path))
        return
      }
      val local = activeDialog.stageToLocalCoordinates(Tmp.v2.set(stageX, stageY))
      recordUi(
        RecordedAction.Click(
          0,
          0,
          root = "dialog",
          configLocal = true,
          localX = local.x,
          localY = local.y,
        )
      )
      return
    }
    // A control of the Ponder dialog itself (timeline / previous / next / restart / info / exit),
    // addressed by its name rather than a path.
    val named = namedPonderUi(target)
    if (named != null) {
      recordUi(RecordedAction.Click(0, 0, root = "ui", name = named))
    }
  }

  /** The tracked modal dialog containing [target], or null when [target] is HUD/unrelated. */
  private fun trackedDialogOf(target: arc.scene.Element): arc.scene.Element? {
    var current: arc.scene.Element? = target
    while (current != null) {
      if (trackedDialogs.containsKey(current)) return current
      current = current.parent
    }
    return null
  }

  /** Name of a Ponder dialog control, or null when [target] is not inside the Ponder dialog. */
  private fun namedPonderUi(target: arc.scene.Element): String? {
    for (name in ponderControlNames) {
      val control = PonderCore.findUi(name) ?: continue
      if (target === control || target.isDescendantOf(control)) return name
    }
    return null
  }

  private val ponderControlNames = setOf("timeline", "previous", "next", "restart", "info", "exit")

  /**
   * Walks the parent chain from [target] up to [root], encoding each step as `child N` (or
   * `imageButton icon` / `textButton text` when the child class is identifiable).
   */
  private fun structuralPath(root: arc.scene.Element, target: arc.scene.Element): List<RecordedAction.ClickStep>? {
    val steps = ArrayList<RecordedAction.ClickStep>()
    // A click on a button often lands on its inner Image/Label child (those are touchable
    // too). Address the button itself so replay can click it directly even if layout/hit falls
    // back to fireClick (an Image has no ClickListener of its own).
    var start = target
    var probe: arc.scene.Element? = target
    while (probe != null && probe !== root) {
      if (probe is arc.scene.ui.ImageButton || probe is arc.scene.ui.TextButton) {
        start = probe
        break
      }
      probe = probe.parent
    }
    var current: arc.scene.Element = start
    while (current !== root) {
      val parent = current.parent as? arc.scene.Group ?: return null
      val index = parent.children.indexOf(current, true)
      if (index < 0) return null
      val step =
        when (val node = current) {
          is arc.scene.ui.ImageButton -> {
            var iconName: String? = null
            val iterator = Icon.icons.iterator()
            while (iterator.hasNext()) {
              val entry = iterator.next()
              if (node.matchesIconDrawable(entry.value)) {
                iconName = entry.key
                break
              }
            }
            if (iconName != null) RecordedAction.ClickStep(kind = "imageButton", text = iconName)
            else RecordedAction.ClickStep(kind = "child", index = index)
          }
          is arc.scene.ui.TextButton -> {
            val text = node.getText()?.toString()?.trim()
            if (!text.isNullOrEmpty()) RecordedAction.ClickStep(kind = "textButton", text = text)
            else RecordedAction.ClickStep(kind = "child", index = index)
          }
          else -> RecordedAction.ClickStep(kind = "child", index = index)
        }
      steps += step
      current = parent
    }
    return if (current === root) steps.asReversed() else null
  }

  private fun arc.scene.ui.ImageButton.matchesIconDrawable(icon: arc.scene.style.Drawable): Boolean {
    val currentDrawable = getImage()?.getDrawable()
    if (currentDrawable != null && sameDrawable(currentDrawable, icon)) return true
    val style = getStyle() ?: return false
    return listOf(
      style.imageUp, style.imageDown, style.imageOver,
      style.imageChecked, style.imageCheckedOver, style.imageDisabled,
    ).any { it != null && sameDrawable(it, icon) }
  }

  private fun sameDrawable(a: arc.scene.style.Drawable, b: arc.scene.style.Drawable): Boolean {
    if (a === b) return true
    if (a !is arc.scene.style.TextureRegionDrawable || b !is arc.scene.style.TextureRegionDrawable) return false
    val ra = a.region
    val rb = b.region
    if (ra === rb) return true
    if (ra == null || rb == null) return false
    return ra.texture === rb.texture && ra.u == rb.u && ra.v == rb.v && ra.u2 == rb.u2 && ra.v2 == rb.v2
  }

  /** Detects the config fragment opening/closing and tracks dialogs opened from it. */
  private fun scanUi() {
    val root = Core.scene?.root
    if (root != null) {
      // Forget closed dialogs so a reused singleton (ui.logic, ...) and unrelated later dialogs
      // are tracked accurately.
      trackedDialogs.keys.removeAll { it.scene == null || !it.visible }
      // Dialogs opened by buildings are embedded inside `PonderDialog.world`, not direct root
      // children, so walk the whole tree and skip the host Ponder dialog itself.
      scanDialogs(root)
    }
    val config = Vars.control.input.config
    val shown = config.isShown()
    if (shown && !uiConfigOpen) {
      uiConfigOpen = true
      val build = config.getSelected() ?: return
      val tx = build.tileX()
      val ty = build.tileY()
      if (inArea(tx, ty)) {
        recordUi(RecordedAction.ShowConfig(tx - x1, ty - y1, build.block.name))
      }
    } else if (!shown && uiConfigOpen) {
      uiConfigOpen = false
      // Closing the config UI happens because the player clicked an item (which triggers
      // `hideConfig()` in the game). Do not record an explicit hide here: the exported scene keeps
      // the config panel visible so its click can be replayed on a live table.
    }
  }

  private fun scanDialogs(group: arc.scene.Group) {
    val children = group.children
    for (i in children.size - 1 downTo 0) {
      val child = children[i]
      if (child !is arc.scene.Group) continue
      if (child is arc.scene.ui.Dialog) {
        if (PonderCore.isHostDialog(child)) continue
        if (child.isModal && child.visible && !trackedDialogs.containsKey(child)) {
          // A modal dialog appearing while the config table is open — or nested inside a tracked
          // dialog — belongs to the recorded scene UI.
          if (uiConfigOpen || trackedDialogs.isNotEmpty()) trackedDialogs[child] = true
        }
      }
      scanDialogs(child)
    }
  }

  private fun update() {
    if (!active || PonderCore.ponderEnv) return
    if (frozen) {
      scanPlans()
      scanPlanConfigs()
      scanUi()
    } else {
      if (!Vars.state.isPaused() && !Vars.state.isMenu()) time += Time.delta
      scanResumedBuilds()
      if (continuousSession) scanLive()
      scanUi()
    }
  }

  /**
   * Continuous recording while the game runs: new plans become timed `PlanAdd`s, plan config
   * edits become `PlanConfigure`s, and opened config panels become `ShowConfig`s — all at the
   * tick they happened.
   */
  private fun scanLive() {
    val plans = Vars.player?.unit()?.plans ?: return
    val seen = HashSet<BuildPlan>()
    plans.each { plan ->
      if (plan == null) return@each
      seen += plan
      val previous = livePlans[plan]
      if (!livePlans.containsKey(plan)) {
        livePlans[plan] = plan.config
        if (inArea(plan.x, plan.y)) {
          if (plan.breaking) recordLive(RecordedAction.Remove(plan.x - x1, plan.y - y1))
          else {
            plan.block?.let {
              recordLive(RecordedAction.PlanAdd(plan.x - x1, plan.y - y1, it.name, plan.rotation, plan.config))
            }
          }
        }
      } else if (previous !== plan.config) {
        livePlans[plan] = plan.config
        if (inArea(plan.x, plan.y)) {
          recordLive(RecordedAction.PlanConfigure(plan.x - x1, plan.y - y1, plan.config))
        }
      }
    }
    livePlans.keys.removeAll { it !in seen }
  }

  /** Records plans from earlier passes once the builder unit has finished constructing them. */
  private fun scanResumedBuilds() {
    if (awaitingBuilds.isEmpty()) return
    val tiles = Vars.world.tiles
    val iterator = awaitingBuilds.entries.iterator()
    while (iterator.hasNext()) {
      val entry = iterator.next()
      val pending = entry.value
      val tile = tiles.get(pending.x, pending.y) ?: continue
      val build = tile.build
      if (build is ConstructBlock.ConstructBuild) continue
      if (build != null && tile.block() !== Blocks.air) {
        // Completed: the real game shows the block now; in Ponder this becomes a slow `build`.
        if (!inArea(pending.x, pending.y)) {
          iterator.remove()
          continue
        }
        // With continuous recording, `onBuildEnd` records the completion at its real tick; this
        // pass only exists to retire the waiting plan entry.
        if (!continuousSession) {
          resumedActions +=
            RecordedAction.Place(
              pending.x - x1,
              pending.y - y1,
              tile.block().name,
              build.rotation,
              localizeConfig(tile.block(), build.config()),
            )
        }
        iterator.remove()
      } else if (build == null && !planStillQueued(pending.x, pending.y)) {
        // The plan was cancelled before being built; nothing to record.
        iterator.remove()
      }
    }
  }

  private fun planStillQueued(x: Int, y: Int): Boolean {
    var found = false
    Vars.player?.unit()?.plans?.each { plan ->
      if (plan != null && !plan.breaking && plan.x == x && plan.y == y) found = true
    }
    return found
  }

  /** 冻结期间把新建造计划记下来；内容在提交时读取，以便捕获之后修改的 config。 */
  private fun scanPlans() {
    val plans = Vars.player?.unit()?.plans ?: return
    plans.each { plan ->
      if (plan == null || plan in baselinePlans) return@each
      if (!inArea(plan.x, plan.y)) return@each
      if (pendingPlans.add(plan)) initialPlanConfigs[plan] = plan.config
    }
  }

  /**
   * Tracks config edits on plans that existed before the freeze (pending plans are read at
   * commit time). Plan configs live on the [BuildPlan] and do not fire [ConfigEvent], so they
   * are diffed here against the previous frame.
   */
  private fun scanPlanConfigs() {
    val plans = Vars.player?.unit()?.plans ?: return
    val seen = LinkedHashSet<BuildPlan>()
    plans.each { plan ->
      if (plan == null) return@each
      seen.add(plan)
      val now = plan.config
      if (!knownPlans.containsKey(plan)) {
        knownPlans[plan] = now
      } else if (knownPlans[plan] !== now) {
        knownPlans[plan] = now
        if (plan in baselinePlans) recordPlanConfigure(plan)
      }
    }
    knownPlans.keys.removeAll { it !in seen }
  }

  private fun recordPlanConfigure(plan: BuildPlan) {
    if (!inArea(plan.x, plan.y)) return
    recordUi(RecordedAction.PlanConfigure(plan.x - x1, plan.y - y1, plan.config))
  }

  private fun onConfig(event: ConfigEvent) {
    if (!active || applying) return
    if (event.player != null && event.player != Vars.player) return
    val tile = event.tile.tile ?: return
    val tx = tile.x.toInt()
    val ty = tile.y.toInt()
    if (!inArea(tx, ty)) return
    recordWorld(RecordedAction.Configure(tx - x1, ty - y1, localizeConfig(tile.block(), event.value)))
  }

  fun inArea(
    x: Int,
    y: Int,
  ) = hasArea && x >= x1 && x <= x2 && y >= y1 && y <= y2

  /** 开始录制：重置会话并进入框选。 */
  fun start() {
    init()
    if (active) return
    active = true
    continuousSession = false
    keyframes.clear()
    livePlans.clear()
    initial = null
    passActions.clear()
    passUiActions.clear()
    resumedActions.clear()
    awaitingBuilds.clear()
    trackedDialogs.clear()
    pendingPlans.clear()
    baselinePlans.clear()
    baselineConfigs.clear()
    initialPlanConfigs.clear()
    knownPlans.clear()
    uiConfigOpen = false
    time = 0f
    frozen = false
    x1 = 0
    y1 = 0
    x2 = -1
    y2 = -1
    installObserver()
    registerRenderer()
    Core.app.post {
      if (!active) return@post
      PeroxiCore.input.selectionTask(col1, col2, selectText, MAX_SELECTION) { ax, ay, bx, by ->
        select(ax, ay, bx, by)
        if (active && hasArea) beginSession()
      }
    }
  }

  /** 会话进行中切换连续模式：打开时快照当前计划，避免把旧计划当成新放置。 */
  private fun applyContinuousMode(enabled: Boolean) {
    if (continuousSession == enabled) return
    continuousSession = enabled
    livePlans.clear()
    if (enabled) {
      Vars.player?.unit()?.plans?.each { plan ->
        if (plan != null) livePlans[plan] = plan.config
      }
    }
  }

  /** 把框选结果规整为合法区域。 */
  fun select(
    ax: Int,
    ay: Int,
    bx: Int,
    by: Int,
  ) {
    val result = Placement.normalizeArea(ax, ay, bx, by, 0, false, MAX_SELECTION)
    x1 = result.x
    y1 = result.y
    x2 = result.x2
    y2 = result.y2
  }

  private fun beginSession() {
    content = (PonderCore.scene as? UnlockableContentPonder)?.content
    continuousSession = continuous
    livePlans.clear()
    if (continuousSession) {
      Vars.player?.unit()?.plans?.each { plan ->
        if (plan != null) livePlans[plan] = plan.config
      }
    }
    captureInitial()
    val map = initial
    Log.info(
      "Ponder 录制开始: ($x1, $y1)..($x2, $y2) = ${width}x$height, " +
        "矩形 地面=${map?.floors?.size ?: 0} 覆盖=${map?.overlays?.size ?: 0} 建筑=${map?.blocks?.size ?: 0}"
    )
  }

  /**
   * 捕获框选区域并合并成矩形。
   *
   * 地面/覆盖层各用一个 [TileChunk] 合并；建筑先按方块 id 合并，再按朝向与 config 切成行段，
   * 因为 [TileData] 只有 16 位，无法同时容纳 id、rotation 与 config。
   */
  fun captureInitial() {
    if (!hasArea) return
    val tiles = Vars.world.tiles
    val floors = TileChunk(width, height)
    val overlays = TileChunk(width, height)
    val blocks = TileChunk(width, height)
    val rotations = ShortArray(width * height)
    val configs = arrayOfNulls<Any?>(width * height)
    for (lx in 0 until width) {
      for (ly in 0 until height) {
        val tile = tiles.get(x1 + lx, y1 + ly) ?: continue
        floors.setData(lx, ly, tile.floor().id)
        overlays.setData(lx, ly, tile.overlay().id)
        if (tile.isCenter() && tile.block() !== Blocks.air) {
          blocks.setData(lx, ly, tile.block().id)
          val build = tile.build
          rotations[ly * width + lx] = (build?.rotation ?: 0).toShort()
          configs[ly * width + lx] = localizeConfig(tile.block(), build?.config())
        }
      }
    }
    initial =
      RecordedMap(
        width,
        height,
        tileRects(floors),
        tileRects(overlays),
        blockRects(blocks, rotations, configs),
      )
  }

  private fun tileRects(chunk: TileChunk): List<TileRect> =
    chunk
      .merged(merger)
      .asSequence()
      .filter { it.data.toInt() != 0 }
      // MergedTile 会被合并器复用，必须立刻拷贝。
      .map { TileRect(it.x, it.y, it.width.toInt(), it.height.toInt(), it.data) }
      .toList()

  private fun blockRects(
    chunk: TileChunk,
    rotations: ShortArray,
    configs: Array<Any?>,
  ): List<BlockRect> {
    val out = mutableListOf<BlockRect>()
    chunk.merged(merger).forEach { merged ->
      val id = merged.data.toInt()
      if (id == 0) return@forEach
      val block = Vars.content.block(id)
      // 多格方块每个矩形格都是独立中心，不能按行合并，否则会漏掉相邻的同种多格建筑。
      if (block != null && block.size > 1) {
        for (y in merged.y until merged.y + merged.height.toInt()) {
          for (x in merged.x until merged.x + merged.width.toInt()) {
            val i = y * width + x
            out += BlockRect(x, y, 1, 1, id, rotations[i].toInt(), configs[i])
          }
        }
        return@forEach
      }
      val right = merged.x + merged.width.toInt()
      for (y in merged.y until merged.y + merged.height.toInt()) {
        var x = merged.x
        while (x < right) {
          val start = y * width + x
          val rotation = rotations[start].toInt()
          val config = configs[start]
          var end = x + 1
          while (
            end < right &&
              rotations[y * width + end].toInt() == rotation &&
              configs[y * width + end] == config
          ) {
            end++
          }
          out += BlockRect(x, y, end - x, 1, id, rotation, config)
          x = end
        }
      }
    }
    return out
  }

  /** 冻结时间并开启一个新关键帧。 */
  fun pause() {
    if (!active || frozen || !hasArea) return
    frozen = true
    passTick = time
    passActions.clear()
    passUiActions.clear()
    pendingPlans.clear()
    baselinePlans.clear()
    baselineConfigs.clear()
    initialPlanConfigs.clear()
    knownPlans.clear()
    uiConfigOpen = Vars.control.input.config.isShown()
    Vars.player?.unit()?.plans?.each {
      baselinePlans.add(it)
      baselineConfigs[it] = it.config
      knownPlans[it] = it.config
    }
    wasPaused = Vars.state.isPaused()
    if (!wasPaused) {
      if (Vars.net.active() || Vars.state.rules.pauseDisabled) {
        // 游戏时间无法暂停，但录制 tick 仍冻结，因此关键帧仍然只包含同一个时刻。
        Log.warn("当前规则不允许暂停游戏，关键帧期间世界会继续运行")
      } else {
        Vars.state.set(GameState.State.paused)
      }
    }
  }

  /** 提交当前关键帧、把计划写进地图并恢复时间。 */
  fun resume() {
    if (!active || !frozen) return
    commitPass()
    frozen = false
    if (!wasPaused && Vars.state.isPaused()) Vars.state.set(GameState.State.playing)
  }

  /** 结束整个录制会话。 */
  fun end() {
    if (frozen) resume()
    active = false
    continuousSession = false
    frozen = false
    passActions.clear()
    pendingPlans.clear()
    baselinePlans.clear()
    resumedActions.clear()
    awaitingBuilds.clear()
    livePlans.clear()
  }

  /** 清空所有录制数据。 */
  fun clear() {
    if (frozen) resume()
    active = false
    continuousSession = false
    frozen = false
    keyframes.clear()
    livePlans.clear()
    initial = null
    passActions.clear()
    passUiActions.clear()
    resumedActions.clear()
    awaitingBuilds.clear()
    trackedDialogs.clear()
    pendingPlans.clear()
    baselinePlans.clear()
    baselineConfigs.clear()
    initialPlanConfigs.clear()
    knownPlans.clear()
    uiConfigOpen = false
    time = 0f
    x1 = 0
    y1 = 0
    x2 = -1
    y2 = -1
  }

  private fun commitPass() {
    val actions = mutableListOf<RecordedAction>()
    actions += resumedActions
    actions += passActions
    actions += passUiActions
    // 提交时读取计划当前状态，这样冻结期间补上的 config 也能被记录。
    pendingPlans.forEach { plan ->
      val lx = plan.x - x1
      val ly = plan.y - y1
      if (plan.breaking) {
        actions += RecordedAction.Remove(lx, ly)
      } else {
        plan.block?.let {
          val first = initialPlanConfigs[plan]
          actions += RecordedAction.PlanAdd(lx, ly, it.name, plan.rotation, first)
          if (plan.config != first) {
            actions += RecordedAction.PlanConfigure(lx, ly, plan.config)
          }
          // Keep the plan queued so, once time resumes, the builder unit constructs it slowly;
          // the completion pass records a `Place` that becomes an animated `build` in Ponder.
          awaitingBuilds[planKey(plan.x, plan.y)] =
            PendingPlanBuild(plan.x, plan.y, it.name, plan.rotation, plan.config)
        }
      }
    }
    if (actions.isNotEmpty()) {
      // 关键帧时刻取自冻结时的录制时间，并保证严格递增，避免快速连按时两帧重合。
      val last = keyframes.maxOfOrNull { it.tick } ?: -1f
      keyframes += PonderKeyframe(passTick.coerceAtLeast(last + 1f), actions)
      keyframes.sortBy { it.tick }
    }
    passActions.clear()
    passUiActions.clear()
    resumedActions.clear()
    applyBreakPlans()
    pendingPlans.clear()
    baselinePlans.clear()
    baselineConfigs.clear()
    initialPlanConfigs.clear()
    knownPlans.clear()
  }

  private fun planKey(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xffffffffL)

  /**
   * Completes deconstruction plans directly.
   *
   * Placement plans are intentionally left in the builder's queue: when time resumes the unit
   * constructs them over time, and the recorder turns that completion into an animated `build`
   * keyframe instead of popping the block in instantly.
   */
  private fun applyBreakPlans() {
    val breaking = pendingPlans.filter { it.breaking }
    if (breaking.isEmpty()) return
    val unit = Vars.player?.unit()
    val tiles = Vars.world.tiles
    applying = true
    try {
      breaking.forEach { plan ->
        if (unit != null) unit.plans.remove(plan, true)
        tiles.get(plan.x, plan.y)?.setBlock(Blocks.air)
        awaitingBuilds.remove(planKey(plan.x, plan.y))
      }
    } finally {
      applying = false
    }
  }

  private fun registerRenderer() {
    if (rendererRegistered) return
    rendererRegistered = true
    PeroxiCore.input.topRenderers.add { drawTop() }
  }

  fun drawTop() {
    if (!active || !hasArea) return
    PeroxiCore.input.drawSelection(x1, y1, x2, y2, col1, col2, selectText)
  }

  /** 用录制结果构建一个 Ponder 场景并显示。 */
  fun preview() {
    val map = initial
    if (map == null) {
      Vars.ui.showInfoFade("还没有框选录制区域")
      return
    }
    val sceneContent =
      content ?: (PonderCore.scene as? UnlockableContentPonder)?.content ?: Blocks.itemSource
    val frames = orderedKeyframes()
    val timeline =
      KeyframeTimelineScope()
        .apply {
          loop(false)
          duration(PonderRecorder.duration)
          initializer(
            object : TimelineInitializer {
              override fun create(context: TimelineContext) =
                Tiles(map.width, map.height).apply(Tiles::fillPonder)

              override fun init(context: TimelineContext) {
                applyMap(context, map)
              }
            }
          )
          frames.forEach { keyframe ->
            frame(keyframe.tick, keyframe.icon) {
              val scope = this
              keyframe.actions.forEach { scope.emit(it) }
            }
          }
        }
        .build()
    PonderCore.scene = UnlockableContentPonder(sceneContent, timeline)
    Core.app.post {
      PonderCore.ponder.load()
      PonderCore.ponder.setup()
      PonderCore.ponder.show()
    }
  }

  private fun applyMap(
    context: TimelineContext,
    map: RecordedMap,
  ) {
    val tiles = context.tiles
    val team = context.team
    map.floors.forEach { rect ->
      val floor = Vars.content.block(rect.data.toInt()).asFloor()
      fillRect(rect) { x, y -> tiles.get(x, y)?.setFloor(floor) }
    }
    map.overlays.forEach { rect ->
      val overlay = Vars.content.block(rect.data.toInt())
      fillRect(rect) { x, y -> tiles.get(x, y)?.setOverlay(overlay) }
    }
    map.blocks.forEach { rect ->
      val block = Vars.content.block(rect.id) ?: return@forEach
      if (block.size > 1 || rect.width * rect.height == 1) {
        tiles.get(rect.x, rect.y)?.setBlock(block, team, rect.rotation)
        rect.config?.let { config -> tiles.get(rect.x, rect.y)?.build?.configureAny(config) }
      } else {
        for (x in rect.x until rect.right) {
          for (y in rect.y until rect.bottom) {
            val tile = tiles.get(x, y) ?: continue
            tile.setBlock(block, team, rect.rotation)
            rect.config?.let { config -> tile.build?.configureAny(config) }
          }
        }
      }
    }
  }

  private inline fun fillRect(
    rect: TileRect,
    action: (Int, Int) -> Unit,
  ) {
    for (x in rect.x until rect.right) {
      for (y in rect.y until rect.bottom) action(x, y)
    }
  }

  private fun WorldPonderActionScope.emit(action: RecordedAction) {
    when (action) {
      is RecordedAction.Place -> {
        at(action.x, action.y).build(
          Vars.content.block(action.block),
          action.rotation,
          30f,
          null,
          action.config,
        )
      }
      is RecordedAction.Remove -> at(action.x, action.y).setBlock(Blocks.air)
      is RecordedAction.Configure -> at(action.x, action.y).configure(action.value)
      is RecordedAction.PlanAdd -> {
        at(action.x, action.y).plan(Vars.content.block(action.block), action.rotation, action.config)
      }
      is RecordedAction.PlanConfigure -> {
        at(action.x, action.y).configurePlan(action.value)
      }
      is RecordedAction.ShowConfig -> at(action.x, action.y).showConfig()
      RecordedAction.HideConfig -> hideConfig()
      is RecordedAction.Click -> {
        if (action.root != null && action.path.isNotEmpty()) {
          clickTarget(action.root, action.path)?.let { PonderCore.clickUiElement(it) }
        } else if (action.root != null && action.configLocal) {
          val root =
            when (action.root) {
              "config" -> PonderCore.input.configElement()
              "dialog" -> PonderCore.activeDialog()
              else -> null
            } ?: return
          PonderCore.clickUiElement(root, action.localX, action.localY)
        } else if (action.name != null) {
          if (action.root == "ui") PonderCore.findUi(action.name)?.let { PonderCore.clickUiElement(it) }
          else clickUi(action.name)
        } else {
          clickScreen(action.stageX, action.stageY)
        }
      }
      is RecordedAction.Drag -> {
        val target = dragTarget(action.root ?: "dialog", action.path) ?: return
        (Core.scene as? POCScene)?.highlight(target)
        ElementInteraction.drag(target, action.fromX, action.fromY, action.toX, action.toY, action.steps)
      }
    }
  }

  /** Resolves a structured click path (`config`/`dialog` + child steps) against the live UI. */
  private fun clickTarget(rootName: String, path: List<RecordedAction.ClickStep>): arc.scene.Element? {
    var current: arc.scene.Element =
      when (rootName) {
        "config" -> PonderCore.input.configElement()
        "dialog" -> PonderCore.activeDialog()
        else -> null
      } ?: return null
    for (step in path) {
      val group = current as? arc.scene.Group ?: return null
      current =
        when (step.kind) {
          "imageButton" -> ElementQuery.imageButtonOrNull(group, step.text ?: "") ?: return null
          "textButton" -> ElementQuery.textButtonOrNull(group, step.text ?: "") ?: return null
          else -> ElementQuery.childOrNull(group, step.index) ?: return null
        }
    }
    return current
  }

  /** Resolves the element a recorded drag started on (`config`/`dialog` + child steps). */
  private fun dragTarget(rootName: String, path: List<RecordedAction.ClickStep>): arc.scene.Element? {
    val root =
      when (rootName) {
        "config" -> PonderCore.input.configElement()
        "dialog" -> PonderCore.activeDialog()
        else -> null
      } ?: return null
    if (path.isEmpty()) return root
    return clickTarget(rootName, path)
  }

  /** 生成可直接粘贴的 Kotlin DSL 场景代码。 */
  fun buildKotlinDsl(): String {
    val map = initial ?: return "// 还没有框选录制区域\n"
    val out = StringBuilder()
    val sceneContent = content
    if (sceneContent !is Block) {
      out.append("// 原场景内容不是方块: ${sceneContent?.name ?: "unknown"}，请自行替换 header\n")
    }
    out.append("import arc.math.geom.*\n")
    out.append("import arc.scene.*\n")
    out.append("import mindustry.content.*\n")
    out.append("import mindustry.type.*\n")
    out.append("import peroxicore.ponder.api.dsl.*\n")
    out.append("\n")
    val head =
      if (sceneContent is Block) "Blocks.${contentName(sceneContent.name)}" else "Blocks.itemSource"
    out.append("$head.scene {\n")
    out.append("  keyframes {\n")
    out.append("    world(${map.width}, ${map.height}) {\n")
    appendMapDsl(out, map)
    out.append("    }\n")
    keyframes
      .forEach { keyframe ->
        out.append("    frame(${formatFloat(keyframe.tick)}) {\n")
        keyframe.actions.forEach { appendActionDsl(out, it) }
        out.append("    }\n")
      }
    out.append("    duration(${formatFloat(duration)})\n")
    out.append("  }\n")
    out.append("}\n")
    return out.toString()
  }

  private fun appendMapDsl(
    out: StringBuilder,
    map: RecordedMap,
  ) {
    val indent = "      "
    val floorArea = HashMap<Int, Int>()
    map.floors.forEach { rect ->
      val id = rect.data.toInt()
      floorArea[id] = (floorArea[id] ?: 0) + rect.width * rect.height
    }
    val common =
      floorArea.entries
        .maxByOrNull { it.value }
        ?.takeIf { it.value == map.width * map.height }
        ?.key
    if (common != null) out.append(indent).append("fillFloor(${blockRef(common)})\n")
    map.floors.forEach { rect ->
      if (rect.data.toInt() == common) return@forEach
      out
        .append(indent)
        .append(regionCall(rect))
        .append(".fillFloor(${blockRef(rect.data.toInt())})\n")
    }
    map.overlays.forEach { rect ->
      out
        .append(indent)
        .append(regionCall(rect))
        .append(".each { x, y -> tiles.get(x, y).setOverlay(${blockRef(rect.data.toInt())}) }\n")
    }
    map.blocks.forEach { rect ->
      val block = Vars.content.block(rect.id) ?: return@forEach
      if (block === Blocks.air) return@forEach
      val config = rect.config?.let { "configure(${configExpression(it)})" }
      if (block.size > 1 || rect.width * rect.height == 1) {
        out
          .append(indent)
          .append("at(${rect.x}, ${rect.y}).setBlock(${blockRef(rect.id)}, ${rect.rotation})\n")
        if (config != null) out.append(indent).append("at(${rect.x}, ${rect.y}).$config\n")
      } else {
        out
          .append(indent)
          .append(regionCall(rect.x, rect.y, rect.right, rect.bottom))
          .append(
            ".each { x, y -> tiles.get(x, y).setBlock(${blockRef(rect.id)}, team, ${rect.rotation}) }\n"
          )
        if (config != null) {
          out
            .append(indent)
            .append(regionCall(rect.x, rect.y, rect.right, rect.bottom))
            .append(".each { x, y -> tiles.get(x, y).build?.configureAny(${configExpression(rect.config)}) }\n")
        }
      }
    }
  }

  private fun regionCall(
    x: Int,
    y: Int,
    right: Int,
    bottom: Int,
  ) = "region($x, $y, ${right - 1}, ${bottom - 1})"

  private fun regionCall(rect: TileRect) = regionCall(rect.x, rect.y, rect.right, rect.bottom)

  private fun appendActionDsl(
    out: StringBuilder,
    action: RecordedAction,
  ) {
    val indent = "      "
    when (action) {
      is RecordedAction.Place -> {
        out
          .append(indent)
          .append(
            "at(${action.x}, ${action.y}).build(${blockRef(action.block)}, ${action.rotation}, 30f, null, ${configExpression(action.config)})\n"
          )
      }
      is RecordedAction.Remove ->
        out.append(indent).append("at(${action.x}, ${action.y}).setBlock(Blocks.air)\n")
      is RecordedAction.Configure ->
        out
          .append(indent)
          .append("at(${action.x}, ${action.y}).configure(${configExpression(action.value)})\n")
      is RecordedAction.PlanAdd -> {
        out
          .append(indent)
          .append("at(${action.x}, ${action.y}).plan(${blockRef(action.block)}, ${action.rotation}")
        action.config?.let { out.append(", ${configExpression(it)}") }
        out.append(")\n")
      }
      is RecordedAction.PlanConfigure ->
        out
          .append(indent)
          .append("at(${action.x}, ${action.y}).configurePlan(${configExpression(action.value)})\n")
      is RecordedAction.ShowConfig ->
        out.append(indent).append("at(${action.x}, ${action.y}).showConfig()\n")
      RecordedAction.HideConfig -> out.append(indent).append("hideConfig()\n")
      is RecordedAction.Click -> {
        val name = action.name
        if (action.root != null && action.path.isNotEmpty()) {
          out.append(indent).append(action.root)
          action.path.forEach { step ->
            when (step.kind) {
              "imageButton" ->
                out.append(".imageButton(${quote(step.text ?: "")})")
              "textButton" ->
                out.append(".textButton(${quote(step.text ?: "")})")
              else -> out.append(".child(${step.index})")
            }
          }
          out.append(".click()\n")
        } else if (action.root != null && action.configLocal) {
          out
            .append(indent)
            .append(action.root)
            .append(".element().clickAt(${formatFloat(action.localX)}, ${formatFloat(action.localY)})\n")
        } else if (name != null) {
          if (action.root == "ui") out.append(indent).append("ui(${quote(name)}).click()\n")
          else out.append(indent).append("clickUi(${quote(name)})\n")
        } else {
          out
            .append(indent)
            .append("clickScreen(${formatFloat(action.stageX)}, ${formatFloat(action.stageY)})\n")
        }
      }
      is RecordedAction.Drag -> {
        val root = action.root ?: "dialog"
        out.append(indent).append(root)
        action.path.forEach { step ->
          when (step.kind) {
            "imageButton" -> out.append(".imageButton(${quote(step.text ?: "")})")
            "textButton" -> out.append(".textButton(${quote(step.text ?: "")})")
            else -> out.append(".child(${step.index})")
          }
        }
        out
          .append(".element().drag(")
          .append("${formatFloat(action.fromX)}, ${formatFloat(action.fromY)}, ")
          .append("${formatFloat(action.toX)}, ${formatFloat(action.toY)}, ")
          .append("${action.steps})\n")
      }
    }
  }

  private fun blockRef(id: Int): String = contentRef(Vars.content.block(id))

  private fun blockRef(name: String): String = "Blocks.${contentName(name)}"

  /** 把内容名转成 Kotlin 标识符，例如 `titanium-conveyor` -> `titaniumConveyor`。 */
  fun contentName(name: String): String = Strings.kebabToCamel(name)

  /** 把内容引用转成导出代码，不认识的类型会退化为 null 并留下注释。 */
  fun contentRef(content: UnlockableContent?): String =
    when (content) {
      null -> "null"
      is Block -> "Blocks.${contentName(content.name)}"
      is Item -> "Items.${contentName(content.name)}"
      is Liquid -> "Liquids.${contentName(content.name)}"
      is UnitType -> "UnitTypes.${contentName(content.name)}"
      is StatusEffect -> "StatusEffects.${contentName(content.name)}"
      else -> "null /* unsupported content: ${content.name} */"
    }

  /** 把任意 config 值转成导出代码。 */
  fun configExpression(value: Any?): String =
    when (value) {
      null -> "null"
      is String -> quote(value)
      is Boolean,
      is Int,
      is Double -> value.toString()
      is Float -> "${value}f"
      is Long -> "${value}L"
      is ItemStack -> "ItemStack(${contentRef(value.item)}, ${value.amount})"
      is IntArray -> "intArrayOf(${value.joinToString(", ")})"
      is ByteArray -> "byteArrayOf(${value.joinToString(", ")})"
      is Array<*> -> "arrayOf(${value.joinToString(", ") { configExpression(it) }})"
      is UnlockableContent -> contentRef(value)
      is Point2 -> "Point2(${value.x}, ${value.y})"
      else -> "null /* unsupported config: ${value.javaClass.simpleName} */"
    }

  private fun quote(value: String): String =
    buildString {
      append('"')
      value.forEach { c ->
        when (c) {
          '\\' -> append("\\\\")
          '"' -> append("\\\"")
          '$' -> append("\\$")
          '\n' -> append("\\n")
          '\t' -> append("\\t")
          else -> append(c)
        }
      }
      append('"')
    }

  fun formatFloat(value: Float): String =
    if (value == value.toInt().toFloat()) "${value.toInt()}f"
    else String.format(Locale.ROOT, "%.2ff", value)
}
