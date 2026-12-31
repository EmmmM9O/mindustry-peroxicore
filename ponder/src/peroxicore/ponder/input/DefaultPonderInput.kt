package peroxicore.ponder.input

import arc.*
import arc.func.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.input.*
import arc.input.GestureDetector.*
import arc.math.geom.*
import arc.struct.*
import arc.util.*
import arc.util.pooling.*
import arc.scene.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.*
import mindustry.gen.*
import mindustry.Vars.*
import mindustry.content.*
import mindustry.core.*
import mindustry.entities.units.*
import mindustry.graphics.*
import mindustry.input.*
import mindustry.input.InputHandler.*
import mindustry.ui.*
import mindustry.ui.fragments.*
import mindustry.world.*
import peroxicore.ponder.*
import peroxicore.scene.*
import universe.util.reflect.*

var InputHandler.playerPlanTree: QuadTree<BuildPlan> by accessField("playerPlanTree")
var InputHandler.selectPlanTree: QuadTree<BuildPlan> by accessField("selectPlanTree")
var InputHandler.allPlans: Eachable<BuildPlan> by accessField("allPlans")
var InputHandler.allSelectLines: Eachable<BuildPlan> by accessField("allSelectLines")
var InputHandler.allRenderPlansConfig: Eachable<BuildPlan> by accessField("allRenderPlansConfig")

var BlockConfigFragment.table_: Table by accessField("table")

/** The config table of [fragment], or null when the fragment isn't usable yet. */
fun configTableOf(fragment: BlockConfigFragment?): Table? =
  try {
    fragment?.table_
  } catch (_: Throwable) {
    null
  }

class DefaultPonderInput : PonderInput {
  val tmpVec = Vec2()
  override val camRect = Rect()
  override var camSpeed = 0.1f
  override var camControl = false
  override var active = false
  override var isBuilding = true
  lateinit var input: InputHandler
  lateinit var inputHandler: DefaultPonderInputHandler
  lateinit var arcInput: DefaultPonderArcInput
  val taskPool = Pools.get(InputTask::class.java, ::InputTask)!!
  val tasks = Seq<InputTask>()
  lateinit var config: BlockConfigFragment
  lateinit var configTable: Table

  fun task(
    x: Float,
    y: Float,
    func: InputTask.Function,
  ) {
    tasks.add(
      taskPool.obtain().apply {
        this.input = inputHandler
        this.x = x
        this.y = y
        this.function = func
      }
    )
  }

  fun updateTasks() {
    tasks.each {
      it.invoke()
      taskPool.free(it)
    }
    tasks.clear()
  }

  override fun hovered(): Displayable? {
    if (!inputHandler.hit) return null
    val pos = inputHandler.mouseWorld
    val hoverTile = PonderCore.tiles.get(World.toTile(pos.x), World.toTile(pos.y))
    if (hoverTile != null && hoverTile.inMapArea()) {
      if (hoverTile.build != null && hoverTile.build.displayable() && hoverTile.build.inMapArea()) {
        return hoverTile.build
      }
      if (
        (hoverTile.drop() != null && hoverTile.block() == Blocks.air) ||
          hoverTile.wallDrop() != null ||
          hoverTile.floor().liquidDrop != null
      ) {
        return hoverTile
      }
    }
    return null
  }

  override fun setup() {}

  override fun init() {
    config = BlockConfigFragment()
    configTable = config.table_
    input = control.input
    inputHandler = DefaultPonderInputHandler(this)
    inputHandler.add()
    arcInput = DefaultPonderArcInput(Core.input)
    configTable.visible = false
  }

  override fun onWorldRebuild() {
    PonderCore.ponder.world.addChild(configTable)
  }

  override fun showConfig(tile: Building) : Table{
    config.showConfig(tile)
    // BlockConfigFragment starts with scaleTo(0f, 1f) -> scaleTo(1f, 1f); during replay the action
    // can stall at scale 0, leaving an invisible table. Pin it and drop the auto-hide hook while
    // Ponder drives the config UI (the recorded script decides when to hide it).
    if (configTable.visible) {
      configTable.setScale(1f, 1f)
      configTable.clearActions()
      // Position synchronously: a recorded keyframe may click a button in this table in the same
      // frame, before the config table's own update() gets a chance to align it.
      tile.updateTableAlign(configTable)
      keepConfigVisible()
    }
    return configTable
  }

  /** Keeps the shown config table alive instead of letting BlockConfigFragment auto-hide it. */
  private fun keepConfigVisible() {
    configTable.update {
      val selected = config.getSelected() ?: return@update
      val build = selected.tile?.build
      if (build != null && build.isValid()) {
        selected.updateTableAlign(configTable)
      }
    }
  }

  override fun hideConfig() {
    config.hideConfig()
  }

  override fun clickConfig(x: Float, y: Float): Boolean {
    if (!config.isShown()) return false
    return ElementInteraction.clickAt(configTable, x, y)
  }

  override fun configElement(): arc.scene.Element? =
    if (config.isShown()) configTable else null

  override fun render() {}

  override fun update() {
    if (camControl) {
      tmpVec.set(camRect.x + camRect.width / 2f, camRect.y + camRect.height / 2f)
      val f1 = camera.position.dst2(tmpVec) <= 1f
      camera.position.lerpDelta(tmpVec, camSpeed)
      tmpVec.set(camera.width, camera.height)
      val f2 = tmpVec.dst2(camRect.width, camRect.height) <= 1f
      tmpVec.lerpDelta(camRect.width, camRect.height, camSpeed)
      camera.width = tmpVec.x
      camera.height = tmpVec.y
      if (f1 && f2) {
        camControl = false
      }
    }
    inputHandler.update()
    updateTasks()
  }

  override fun begin() {
    active = true
    arcInput.begin()
    inputHandler.begin()
  }

  override fun end() {
    active = false
    inputHandler.end()
    arcInput.end()
  }

  override fun beginWorld() {}

  override fun beforeWorld() {
    camControl = false
    camRect.set(-4f, -4f, camera.width, camera.height)
    config.forceHide()
  }

  override fun endWorld() {
    inputHandler.endWorld()
  }

  override fun drawBottom() {
    // Render Ponder's own build plans the same way the game shows placement plans.  We cannot
    // use `input.drawBuildPlans()`: it reads the global InputHandler's private plan tree which is
    // not updated while the Ponder world is running.
    val unit = PonderCore.ponderer ?: return
    val plans = unit.plans
    if (plans.size == 0) return
    val list = Seq<BuildPlan>()
    plans.each { plan -> if (plan != null) list.add(plan) }
    if (list.size == 0) return
    val eachable = InputHandler.QueryEachable(null, list)

    Draw.reset()
    for (plan in list) {
      if (plan.progress > 0.01f) continue
      plan.animScale = 1f
      if (plan.breaking) {
        Drawf.selected(plan.x, plan.y, plan.block, Pal.remove)
      } else {
        val block = plan.block ?: continue
        val valid =
          input.validPlace(plan.x, plan.y, block, plan.rotation, plan) || input.planMatches(plan)
        block.drawPlan(plan, eachable, valid, 1f)
      }
    }
    for (plan in list) {
      if (plan.progress > 0.01f || plan.breaking) continue
      val block = plan.block ?: continue
      Draw.mixcol(Color.white, 0.24f + Mathf.absin(Time.globalTime, 6f, 0.28f))
      block.drawPlanConfigTop(plan, eachable)
      Draw.reset()
    }
    Draw.reset()
  }

  override fun drawTop() {
    // Mirror Mindustry's OverlayRenderer: while a building's config panel is open, let the
    // building draw its own configure overlay (a power node's range and connectable links,
    // a bridge's link arrows, ...). The world in scope is the Ponder world, so `world.build`
    // inside those overrides sees Ponder's tiles.
    if (config.isShown()) {
      val selected = config.getSelected()
      if (selected != null && selected.isValid()) {
        selected.drawConfigure()
        Draw.reset()
      }
    }
    // World-space click indicators (`at(x, y).clickIndicator()`) are drawn after the config
    // overlay at the same Layer.overlayUI pass, in the Ponder world's camera projection.
    PonderCore.drawClickIndicators()
  }

  override fun validPlace(
    x: Int,
    y: Int,
    type: Block,
    rotation: Int,
  ) = input.validPlace(x, y, type, rotation)
}

open class DefaultPonderArcInput(private val delegate: Input) : Input() {
  val view get() = PonderCore.ponder.world
  fun begin() {
    Core.input = this
  }

  fun end() {
    Core.input = delegate
  }

  override fun mouseScreen(x: Float, y: Float): Vec2 =
    Core.camera.project(mouseReturn.set(x, y), 0f, 0f, view.width, view.height)

  override fun mouseX(): Int = delegate.mouseX()

  override fun mouseX(pointer: Int): Int = delegate.mouseX(pointer)

  override fun mouseY(): Int = delegate.mouseY()

  override fun mouseY(pointer: Int): Int = delegate.mouseY(pointer)

  override fun deltaX(): Int = delegate.deltaX()

  override fun deltaX(pointer: Int): Int = delegate.deltaX(pointer)

  override fun deltaY(): Int = delegate.deltaY()

  override fun deltaY(pointer: Int): Int = delegate.deltaY(pointer)

  override fun isTouched(): Boolean = delegate.isTouched()

  override fun isTouched(pointer: Int): Boolean = delegate.isTouched(pointer)

  override fun justTouched(): Boolean = delegate.justTouched()

  override fun getCurrentEventTime(): Long = delegate.getCurrentEventTime()

  override fun keyDown(key: KeyCode): Boolean = delegate.keyDown(key)

  override fun keyTap(key: KeyCode): Boolean = delegate.keyTap(key)

  override fun keyRelease(key: KeyCode): Boolean = delegate.keyRelease(key)

  override fun axis(key: KeyCode): Float = delegate.axis(key)

  override fun getKeyboard() = delegate.keyboard

  override fun getInputMultiplexer() = delegate.inputMultiplexer

  override fun getInputProcessors() = delegate.inputProcessors

  override fun setCatch(code: KeyCode, c: Boolean) = delegate.setCatch(code, c)

  override fun isCatch(code: KeyCode): Boolean = delegate.isCatch(code)

  override fun vibrate(milliseconds: Int) = delegate.vibrate(milliseconds)

  override fun vibrate(pattern: LongArray, repeat: Int) = delegate.vibrate(pattern, repeat)

  override fun cancelVibrate() = delegate.cancelVibrate()

  override fun getPressure(): Float = delegate.getPressure()

  override fun getPressure(pointer: Int): Float = delegate.getPressure(pointer)

  override fun isPeripheralAvailable(peripheral: Input.Peripheral): Boolean =
    delegate.isPeripheralAvailable(peripheral)

  override fun getRotation(): Int = delegate.getRotation()

  override fun getNativeOrientation(): Input.Orientation = delegate.getNativeOrientation()

  override fun getTextInput(input: Input.TextInput) = delegate.getTextInput(input)

  override fun isShowingTextInput(): Boolean = delegate.isShowingTextInput()

  override fun setOnscreenKeyboardVisible(visible: Boolean) =
    delegate.setOnscreenKeyboardVisible(visible)

  override fun setUseKeyboard(useKeyboard: Boolean) = delegate.setUseKeyboard(useKeyboard)

  override fun useKeyboard(): Boolean = delegate.useKeyboard()
}

open class InputTask : Pool.Poolable {
  typealias Function = DefaultPonderInputHandler.(Float, Float) -> Unit

  lateinit var input: DefaultPonderInputHandler
  var x = 0f
  var y = 0f
  var function: Function? = null

  fun invoke() {
    function?.invoke(input, x, y)
  }

  override fun reset() {
    function = null
  }
}

class DefaultPonderInputHandler(val input: DefaultPonderInput) : InputProcessor, GestureListener {
  lateinit var detector: GestureDetector
  val mouseWorld = Vec2()
  val mouseVec = Vec2()
  var hit = false
  val camera
    get() = PonderCore.camera

  val view
    get() = PonderCore.view

  val tiles
    get() = PonderCore.tiles

  val active
    get() = PonderCore.ponder.display

  val origin = input.input
  val linePlans = Seq<BuildPlan>()
  val selectPlans = Seq<BuildPlan>()
  val lastPlans = Queue<BuildPlan>()
  var playerPlanTree = QuadTree<BuildPlan>(Rect())
  var selectPlanTree = QuadTree<BuildPlan>(Rect())
  lateinit var allPlans: Eachable<BuildPlan>
  lateinit var allSelectLines: Eachable<BuildPlan>
  lateinit var allRenderPlansConfig: Eachable<BuildPlan>
  lateinit var originLinePlans: Seq<BuildPlan>
  lateinit var originSelectPlans: Seq<BuildPlan>
  lateinit var originLastPlans: Queue<BuildPlan>
  lateinit var originPlayerPlanTree: QuadTree<BuildPlan>
  lateinit var originSelectPlanTree: QuadTree<BuildPlan>
  lateinit var originAllPlans: Eachable<BuildPlan>
  lateinit var originAllSelectLines: Eachable<BuildPlan>
  lateinit var originAllRenderPlansConfig: Eachable<BuildPlan>
  var needReset = true

  init {
    reset()
    needReset = true
  }

  fun endWorld() {
    needReset = true
  }

  fun begin() {
    if (needReset) {
      reset()
    }
    originLinePlans = origin.linePlans
    originSelectPlans = origin.selectPlans
    originLastPlans = origin.lastPlans
    originPlayerPlanTree = origin.playerPlanTree
    originSelectPlanTree = origin.selectPlanTree
    originAllPlans = origin.allPlans
    originAllSelectLines = origin.allSelectLines
    originAllRenderPlansConfig = origin.allRenderPlansConfig

    origin.linePlans = linePlans
    origin.selectPlans = selectPlans
    origin.lastPlans = lastPlans
    origin.playerPlanTree = playerPlanTree
    origin.selectPlanTree = selectPlanTree
    origin.allPlans = allPlans
    origin.allSelectLines = allSelectLines
    origin.allRenderPlansConfig = allRenderPlansConfig
  }

  fun end() {
    origin.linePlans = originLinePlans
    origin.selectPlans = originSelectPlans
    origin.lastPlans = originLastPlans
    origin.playerPlanTree = originPlayerPlanTree
    origin.selectPlanTree = originSelectPlanTree
    origin.allPlans = originAllPlans
    origin.allSelectLines = originAllSelectLines
    origin.allRenderPlansConfig = originAllRenderPlansConfig
  }

  fun reset() {
    playerPlanTree =
      QuadTree<BuildPlan>(
        Rect(
          0f,
          0f,
          tiles.unitWidth().toFloat(),
          tiles.unitHeight().toFloat(),
        )
      )
    selectPlanTree =
      QuadTree<BuildPlan>(
        Rect(
          0f,
          0f,
          tiles.unitWidth().toFloat(),
          tiles.unitHeight().toFloat(),
        )
      )
    createPlanLists()
    needReset = false
  }

  fun updateSelectQuadtree() {
    selectPlanTree.clear()
    selectPlans.each(selectPlanTree::insert)
  }

  fun createPlanLists() {
    allPlans =
      object : QueryEachable(playerPlanTree, linePlans) {
        override fun find(
          x: Int,
          y: Int,
          size: Int,
          check: Boolf<BuildPlan>,
        ): BuildPlan? {
          val plan = super.find(x, y, size, check)
          if (plan != null) return plan

          return selectPlanTree.find(
            x * tilesize - tilesize / 2f * size,
            y * tilesize - tilesize / 2f * size,
            size * tilesize.toFloat(),
            size * tilesize.toFloat(),
            check,
          )
        }
      }

    allSelectLines = QueryEachable(null, selectPlans, linePlans)
    allRenderPlansConfig = QueryEachable(playerPlanTree, selectPlans)
  }

  fun add() {
    detector = GestureDetector(20f, 0.5f, 0.3f, 0.15f, this)
    Core.input.inputMultiplexer.addProcessor(0, this)
    Core.input.inputMultiplexer.addProcessor(0, detector)
  }

  fun update() {
    val local = view.stageToLocalCoordinates(Core.input.mouse())
    if (view.hit(local.x, local.y, false) != null) {
      camera.unproject(mouseWorld.set(local), 0f, 0f, view.width, view.height)
      hit = true
    } else {
      hit = false
    }

    updateSelectQuadtree()
    playerPlanTree.clear()
    val unit = PonderCore.ponderer ?: return
    if (unit.isValid) {
      unit.plans.each(playerPlanTree::insert)
    }
    if (unit.canBuild()) {
      // While a recorded Ponder plan is waiting to be built by an animated `build` step, the
      // builder must not run its own logic: infinite resources would finish the plan in one tick.
      unit.updateBuilding(input.isBuilding && PonderCore.animatedPlanCount <= 0)
    }
  }

  fun world(vec: Vec2) =
    camera.unproject(
      vec.set(view.stageToLocalCoordinates(vec)),
      0f,
      0f,
      view.width,
      view.height,
    )

  fun tileAt(vec: Vec2): Tile? {
    val pos = world(vec)
    return tiles.get(World.toTile(pos.x), World.toTile(pos.y))
  }

  override fun longPress(
    x: Float,
    y: Float,
  ): Boolean {
    if (!active) return false
    input.task(x, y) { x, y ->
      val tile = tileAt(mouseVec.set(x, y))
      val pos = mouseVec
      if (tile == null) return@task
      Fx.select.at(pos)
    }
    return hit
  }

  override fun keyDown(keycode: KeyCode): Boolean = false

  override fun keyUp(keycode: KeyCode): Boolean = false

  override fun keyTyped(character: Char): Boolean = false

  override fun touchDown(
    screenX: Int,
    screenY: Int,
    pointer: Int,
    button: KeyCode,
  ): Boolean = false

  override fun touchUp(
    screenX: Int,
    screenY: Int,
    pointer: Int,
    button: KeyCode,
  ): Boolean = false

  override fun touchDragged(
    screenX: Int,
    screenY: Int,
    pointer: Int,
  ): Boolean = false

  override fun mouseMoved(
    screenX: Int,
    screenY: Int,
  ): Boolean = false

  override fun scrolled(
    amountX: Float,
    amountY: Float,
  ): Boolean = false

  override fun touchDown(
    x: Float,
    y: Float,
    pointer: Int,
    button: KeyCode,
  ): Boolean = false

  override fun tap(
    x: Float,
    y: Float,
    count: Int,
    button: KeyCode,
  ): Boolean = false

  override fun fling(
    velocityX: Float,
    velocityY: Float,
    button: KeyCode,
  ): Boolean = false

  override fun pan(
    x: Float,
    y: Float,
    deltaX: Float,
    deltaY: Float,
  ): Boolean = false

  override fun panStop(
    x: Float,
    y: Float,
    pointer: Int,
    button: KeyCode,
  ): Boolean = false

  override fun zoom(
    initialDistance: Float,
    distance: Float,
  ): Boolean = false

  override fun pinch(
    initialPointer1: Vec2,
    initialPointer2: Vec2,
    pointer1: Vec2,
    pointer2: Vec2,
  ): Boolean = false

  override fun pinchStop() {}
}
