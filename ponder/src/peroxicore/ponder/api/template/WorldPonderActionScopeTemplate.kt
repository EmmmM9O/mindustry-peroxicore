@file:Suppress("UNCHECKED_CAST")

package peroxicore.ponder.api.template

import arc.*
import arc.graphics.*
import arc.input.*
import arc.math.geom.Point2
import arc.math.geom.Rect
import arc.math.geom.Vec2
import arc.scene.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.*
import mindustry.content.*
import mindustry.entities.*
import mindustry.entities.units.*
import mindustry.game.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.world.*
import mindustry.world.blocks.*
import mindustry.world.blocks.environment.*
import peroxicore.annotations.*
import peroxicore.ponder.*
import peroxicore.ponder.api.dsl.*
import peroxicore.ponder.scene.*
import peroxicore.ponder.ui.*
import peroxicore.scene.*

/** Returns the building at [point], realizing a pending plan or finishing a construction first. */
fun ensurePonderBuilding(
  tiles: Tiles,
  builder: mindustry.gen.Unit?,
  team: Team,
  point: Point2,
): Building? {
  val x = point.x
  val y = point.y
  val tile = tiles.get(x, y) ?: return null
  val current = tile.build
  if (current is ConstructBlock.ConstructBuild) {
    ConstructBlock.constructed(
      tile,
      current.current,
      builder,
      current.rotation.toByte(),
      team,
      current.lastConfig,
    )
    return tile.build
  }
  if (current != null) return current
  var found: BuildPlan? = null
  builder?.plans?.each { candidate ->
    if (found == null && candidate != null && !candidate.breaking && candidate.x == x && candidate.y == y) {
      found = candidate
    }
  }
  val plan = found ?: return null
  val block = plan.block ?: return null
  builder?.plans?.remove(plan, true)
  ConstructBlock.constructed(tile, block, builder, plan.rotation.toByte(), team, plan.config)
  return tile.build
}

@ApiTemplate(
  targetPackage = "peroxicore.ponder.api.dsl",
  name = "WorldPonderActionScopeApi",
  generateJava = true,
  javaPackage = "peroxicore.ponder.api.java",
  javaName = "PonderJavaWorld",
  annotations = ["peroxicore.ponder.api.dsl.PonderDslMarker"],
  ciallo = true,
  cialloPackage = "peroxicore.ponder.api.ciallo",
  cialloName = "WorldPonderActionScopeCiallo",
)
@PonderDslMarker
interface WorldPonderActionScopeTemplate<Self : WorldPonderActionScopeTemplate<Self>> :
  PositionScopeTemplate,
  TimelineContext {
  @Actionable(
    javaName = "Tile",
  )
  typealias Point = Point2

  @Actionable(
    javaName = "Vec",
  )
  typealias Vec = Vec2

  @Actionable(
    javaName = "Region",
  )
  typealias Region = peroxicore.ponder.api.geom.Region

  fun tiles(action: Tiles.() -> Unit) {
    tiles.action()
  }

  fun fillFloor(floor: Block) {
    tiles {
      for (i in 0 until width * height) {
        geti(i).setFloor(floor as Floor)
      }
    }
  }

  fun Region.each(block: TimelineContext.(Int, Int) -> Unit) {
    for (x in xRange) {
      for (y in yRange) {
        block(x, y)
      }
    }
  }

  fun Region.fillFloor(floor: Block) {
    each { x, y ->
      tiles.get(x, y).setFloor(floor as Floor)
    }
  }

  fun Region.fillOverlay(overlay: Block) {
    each { x, y ->
      tiles.get(x, y).setOverlay(overlay)
    }
  }

  fun Region.fill(block: Block): Unit = this.fill(block, 0, null)

  fun Region.fill(
    block: Block,
    rotation: Int,
  ): Unit = this.fill(block, rotation, null)

  fun Region.fill(
    block: Block,
    rotation: Int = 0,
    team: Team? = null,
  ) {
    if (block is Floor) fillFloor(block)
  }

  /** Fills every tile in this region with [block]; only meaningful for 1x1 blocks. */
  fun Region.fillBlock(block: Block): Unit = this.fillBlock(block, 0)

  fun Region.fillBlock(
    block: Block,
    rotation: Int,
  ) {
    each { x, y ->
      tiles.get(x, y)?.setBlock(block, team, rotation)
    }
  }

  @ToAction
  fun Point.setFloor(floor: Floor) {
    tiles.get(x, y).setFloor(floor)
  }

  @ToAction
  fun Point.setOverlay(overlay: Block) {
    tiles.get(x, y).setOverlay(overlay)
  }

  @ToAction
  fun Point.setBlock(block: Block): Unit = this.setBlock(block, 0, null)

  @ToAction
  fun Point.setBlock(
    block: Block,
    rotation: Int,
  ): Unit = this.setBlock(block, rotation, null)

  @ToAction(defaults = ["", "0", "null"])
  fun Point.setBlock(
    block: Block,
    rotation: Int = 0,
    team: Team? = null,
  ) {
    tiles.get(x, y).setBlock(block, team ?: this@WorldPonderActionScopeTemplate.team, rotation)
  }

  @ToAction
  fun Point.set(block: Block): Unit = this.set(block, 0, null)

  @ToAction
  fun Point.set(
    block: Block,
    rotation: Int,
  ): Unit = this.set(block, rotation, null)

  @ToAction(defaults = ["", "0", "null"])
  fun Point.set(
    block: Block,
    rotation: Int = 0,
    team: Team? = null,
  ) {
    if (block is Floor) setFloor(block) else setBlock(block, rotation, team)
  }

  /** Applies a building configuration captured by the recorder. */
  @ToAction
  fun Point.configure(value: Any?) {
    ensurePonderBuilding(tiles, builder, team, this)?.configure(value)
  }

  /** Changes the config of a pending plan at this position (recorded from plan configuration). */
  @ToAction
  fun Point.configurePlan(value: Any?) {
    builder?.plans?.each { plan ->
      if (plan != null && plan.x == x && plan.y == y) {
        plan.config = value
      }
    }
  }

  /** Cancels a pending plan at this position. */
  @ToAction
  fun Point.cancelPlan() {
    removePlansAt(builder, x, y)
  }

  fun text(newText: String): String =
    newText
      .takeIf { it.isNotEmpty() && it[0] in "$@" }
      ?.let { Core.bundle.get(it.substring(1), it) }
      ?: newText

  fun Vec.label(info: String): Unit = this.label(info, 2f, WorldLabel.flagOutline)

  fun Vec.label(
    info: String,
    duration: Float,
  ): Unit = this.label(info, duration, WorldLabel.flagOutline)

  fun Vec.label(
    info: String,
    duration: Float = 2f,
    flags: Byte = WorldLabel.flagOutline,
  ) {
    if (jump) return
    PonderCore.ui.showLabel(
      text(info),
      duration,
      x,
      y,
      flags
    )
  }

  @ToAction
  fun Point.label(info: String): Unit = this.label(info, 2f, WorldLabel.flagOutline)

  @ToAction
  fun Point.label(
    info: String,
    duration: Float,
  ): Unit = this.label(info, duration, WorldLabel.flagOutline)

  @ToAction(defaults = ["", "2f", "mindustry.gen.WorldLabel.flagOutline"])
  fun Point.label(
    info: String,
    duration: Float = 2f,
    flags: Byte = WorldLabel.flagOutline,
  ) {
    unit().label(info, duration, flags)
  }

  /**
   * 在地图上的这个点播放一次点击指示动画：画出 `ponder/click` 点击贴图，保持后淡出。
   *
   * 坐标是 tile 坐标（与 `build` / `label` 的 `at(x, y)` 一致），贴图中心落在该格中心；
   * [size] 是世界单位大小。返回的 Promise 在指示播完后 resolve，可以直接串
   * `then { ... }`；跳到标记的快速播放阶段不显示，直接 resolve。
   *
   * 例：`at(4, 4).clickIndicator() then { at(4, 4).build @Blocks.duo }`。
   */
  @ToAction(defaults = ["mindustry.graphics.Pal.accent", "0.12f", "0.9f", "24f"])
  fun Point.clickIndicator(
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    size: Float = 24f,
  ): Promise<Self, Point> {
    val promise = Promise<Self, Point>()
    if (jump) {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
      return promise
    }
    val finish = {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
    }
    PonderCore.clickIndicator(
      x * Vars.tilesize + Vars.tilesize / 2f,
      y * Vars.tilesize + Vars.tilesize / 2f,
      color,
      hold,
      fade,
      size,
      onFinish = finish,
    )
    return promise
  }

  fun speed(value: Float) {
    this.speed = value
  }

  @ToAction
  fun Point.placeEffect(): Unit = this.placeEffect(-1)

  @ToAction(defaults = ["-1"])
  fun Point.placeEffect(size: Int = -1) {
    if (jump) return
    tiles.get(x, y)?.build?.also {
      it.block.placeEffect.at(
        it.x,
        it.y,
        (if (size == -1) it.block.size else size).toFloat()
      )
    }
      ?: run {
        val rsize = if (size == -1) 1 else size
        val offset = ((rsize + 1) % 2) * 8f / 2f
        Fx.placeBlock.at(unit().add(offset, offset), rsize.toFloat())
      }
  }

  @ToAction
  fun Point.healEffect(): Unit = this.healEffect(Pal.accent)

  @ToAction(defaults = ["mindustry.graphics.Pal.accent"])
  fun Point.healEffect(color: Color = Pal.accent) {
    if (jump) return
    tiles.get(x, y)?.build?.also {
      Fx.healBlockFull.at(it.x, it.y, it.block.size.toFloat(), color, it.block)
    }
  }

  /**
   * 在这个格子的中心播放一次任意 [Effect]（例如 `@Fx.placeBlock` / `@Fx.spawn`）。
   *
   * 坐标与 `build` / `label` 的 `at(x, y)` 一致，取格子的中心点；[rotation] 与 [color] 透传给
   * `Effect.at(...)`，默认不旋转、白色。示例：`at(4, 5) playEffect @Fx.placeBlock`。
   */
  @ToAction
  fun Point.playEffect(effect: Effect) {
    if (jump) return
    effect.at(
      x * Vars.tilesize + Vars.tilesize / 2f,
      y * Vars.tilesize + Vars.tilesize / 2f,
    )
  }

  @ToAction(defaults = ["", "0f", "arc.graphics.Color.white"])
  fun Point.playEffect(
    effect: Effect,
    rotation: Float = 0f,
    color: Color = Color.white,
  ) {
    if (jump) return
    effect.at(
      x * Vars.tilesize + Vars.tilesize / 2f,
      y * Vars.tilesize + Vars.tilesize / 2f,
      rotation,
      color,
    )
  }

  fun building(value: Boolean) {
    isBuilding = value
  }

  @ToAction
  fun Point.plan(block: Block): Unit = this.plan(block, 0, null)

  @ToAction
  fun Point.plan(
    block: Block,
    rotation: Int,
  ): Unit = this.plan(block, rotation, null)

  @ToAction(defaults = ["", "0", "null"])
  fun Point.plan(
    block: Block,
    rotation: Int = 0,
    config: Any? = null,
  ) {
    // Player-shaped plan: queue a real BuildPlan for the builder unit. While it waits, Ponder's
    // builder must not run its own logic (infinite resources would finish it in one frame); the
    // next `build` at this position animates the construction slowly like build() does.
    val unit = builder ?: return
    removePlansAt(unit, x, y)
    unit.plans.add(BuildPlan(x, y, rotation, block, config ?: block.nextConfig()))
    PonderCore.animatedPlanCount++
  }

  @ToAction
  fun Point.build(block: Block): Promise<Self, Building?> =
    this.build(block, 0, 30f, null, null)

  @ToAction
  fun Point.build(
    block: Block,
    rotation: Int,
  ): Promise<Self, Building?> =
    this.build(block, rotation, 30f, null, null)

  @ToAction
  fun Point.build(
    block: Block,
    rotation: Int,
    duration: Float,
  ): Promise<Self, Building?> =
    this.build(block, rotation, duration, null, null)

  @ToAction
  fun Point.build(
    block: Block,
    rotation: Int,
    duration: Float,
    team: Team?,
  ): Promise<Self, Building?> =
    this.build(block, rotation, duration, team, null)

  @ToAction(defaults = ["", "0", "30f", "null", "null"])
  fun Point.build(
    block: Block,
    rotation: Int = 0,
    duration: Float = 30f,
    team: Team? = null,
    config: Any? = null,
  ): Promise<Self, Building?> {
    val promise = Promise<Self, Building?>()
    val teamv = team ?: this@WorldPonderActionScopeTemplate.team
    // A recorded scene places a plan first and builds it at a later keyframe: drop that plan so
    // the builder unit does not construct it in the same tick (infinite resources) and only the
    // animated task below advances the ConstructBuild.
    val pendingConfig = removePlansAt(builder, x, y)
    val effectiveConfig = config ?: pendingConfig
    Build.beginPlace(builder, block, teamv, x, y, rotation, effectiveConfig)
    (tiles.get(x, y).build as? ConstructBlock.ConstructBuild)?.let { target ->
      if (jump) {
        ConstructBlock.constructed(
          tiles.get(x, y),
          block,
          builder,
          rotation.toByte(),
          teamv,
          effectiveConfig
        )
        promise.resolve(this@WorldPonderActionScopeTemplate as Self, tiles.get(x, y).build)
      } else {
        val step = 1.1f / duration
        task(duration) {
          if (target.isAdded) target.progress += Time.delta * step
        }.end {
          if (target.isAdded) {
            ConstructBlock.constructed(
              tiles.get(x, y),
              block,
              builder,
              rotation.toByte(),
              teamv,
              effectiveConfig
            )
          }
          promise.resolve(this@WorldPonderActionScopeTemplate as Self, tiles.get(x, y).build)
        }
      }
    }
      ?: run {
        Log.warn("Could not place at $x,$y with $block")
      }
    return promise
  }

  fun camSpeed(value: Float) {
    this.camSpeed = value
  }

  fun camRect(value: Rect) {
    beginCam()
    this.camRect.set(value)
  }

  fun screenMax(max: Float): Pair<Float, Float> = toMax(ratio, 1f, max)

  fun screenMin(min: Float): Pair<Float, Float> = toMin(ratio, 1f, min)

  fun beginCam() {
    camControl = true
  }

  fun endCam() {
    camControl = false
  }

  @ToAction
  fun Point.focus(range: Int): Point =
    apply {
      val (w, h) = screenMin(range.unit())
      camRect(unit().center(w, h))
    }

  fun fullTiles(): Rect =
    Rect(0f, 0f, Vars.world.unitWidth().toFloat(), Vars.world.unitHeight().toFloat())

  fun full() {
    camRect(fullTiles().camera())
  }

  fun BuildPlan.build(team: Team? = null, duration: Float = 30f) {
    at(x, y).build(block, rotation, duration, team, config)
  }

  fun BuildPlan.set(team: Team? = null) {
    at(x, y).also {
      it.set(block, rotation, team)
      it.configure(config)
    }
  }

  @ToAction
  fun Point.set(schematic: Schematic) {
    Vars.schematics.toPlans(schematic, x, y, false).each { it.set() }
  }

  @ToAction
  fun Point.build(schematic: Schematic) {
    Vars.schematics.toPlans(schematic, x, y, false).each { it.build() }
  }

  @ToAction
  fun Point.lbBuild(schematic: Schematic) {
    at(x + schematic.width / 2, y + schematic.height / 2).build(schematic)
  }

  fun fill(schematic: Schematic) {
    at(schematic.width / 2, schematic.height / 2).set(schematic)
  }

  @ToAction
  fun Point.showConfig(): Table =
    ensurePonderBuilding(tiles, builder, team, this)?.let { input.showConfig(it) } ?: Table()

  fun Building.showConfig() {
    input.showConfig(this)
  }

  fun hideConfig() {
    input.hideConfig()
  }

  fun enableInput() {
    PonderCore.enableInput()
  }

  fun disableInput() {
    PonderCore.disableInput()
  }

  fun pause() {
    speed(0f)
  }

  fun play() {
    speed(1f)
  }

  /**
   * Waits [duration] scene ticks and returns a Promise that resolves when the wait is over.
   *
   * `delay 5s then { ... }` lets the script continue after the delay without blocking the scene
   * update; the wait advances with the scene timeline (and is skipped when jumping to a keyframe).
   */
  @ToAction
  fun delay(duration: Float): Promise<Self, Unit> {
    val promise = Promise<Self, Unit>()
    if (jump) {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, Unit)
      return promise
    }
    task(duration) {}.end {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, Unit)
    }
    return promise
  }

  fun waitUtil(func: () -> Boolean) {
    val origin = this.speed
    speed(0f)
    task(1f) {
      if(func()) speed(origin)
    }
  }

  // ---------------------------------------------------------------------------------------------
  // UI 演示：高亮 / 模拟点击 / 模拟拖动
  //
  // 成员形式挂在 arc 的控件类型上，脚本里直接写 `ui("next").click()`。
  // `ui(name)` 按 PonderDialog 给控件设置的 name 查找：timeline / previous / next / restart /
  // info / exit。它们都是 Unit 返回值的动作，脚本里的调用会被记录、播放到对应时刻再执行。
  // ---------------------------------------------------------------------------------------------

  /** 对话框里名为 [name] 的控件，见 [PonderCore.findUi]。 */
  fun ui(name: String): Element? = PonderCore.findUi(name)

  /**
   * 场景舞台坐标 ([x], [y]) 处最上层的控件。
   *
   * 录制器用它重放无名控件的点击（如建筑配置表里的图标按钮）。
   */
  fun screenHit(x: Float, y: Float): Element? = Core.scene?.hit(x, y, true)

  /**
   * 在当前打开的建筑配置面板里点击局部坐标 ([x], [y])。
   *
   * 录制器把配置面板里的点击记成面板局部坐标，回放时不受窗口缩放/布局影响。返回 Unit，因此
   * 在录制期被记录成回放步骤而不是立即执行。
   */
  fun clickConfig(x: Float, y: Float) {
    val element = input.configElement() ?: return
    PonderCore.interactWithElement(element) { input.clickConfig(x, y) }
  }

  /** Clicks the named Ponder dialog control (`timeline` / `next` / ...) at replay time. */
  fun clickUi(name: String) {
    val element = PonderCore.findUi(name) ?: return
    PonderCore.clickUiElement(element)
  }

  /** Clicks the topmost scene element at stage coordinates (unnamed config buttons) at replay time. */
  fun clickScreen(x: Float, y: Float) {
    val element = Core.scene?.hit(x, y, true) ?: return
    val local = element.stageToLocalCoordinates(Tmp.v2.set(x, y))
    PonderCore.clickUiElement(element, local.x, local.y)
  }

  /**
   * The building config table that is currently shown.
   *
   * Scripts chain structural clicks through it: `config() child(5) child(5) click()`.
   */
  fun config(): Element? = input.configElement()

  /**
   * The topmost dialog currently shown (the Ponder dialog, a building dialog, ...).
   *
   * Lets a script highlight or click controls inside a dialog without naming them by
   * coordinates: `dialog() find("ok") click()`.
   */
  fun dialog(): Element? = PonderCore.activeDialog()

  /**
   * 把自己闪一下并返回一个 Promise；高亮播完后 Promise 才 resolve。
   *
   * 跳到标记的快速播放阶段不触发高亮，直接 resolve。配合 `then { }` 可以让后续操作排在高亮
   * 之后：`ui("ok") highlight() then { ... }`。
   *
   * [label] 非空时在元素旁同时显示说明框和引导线（与 [POCScene.highlight] 的标签一致）。
   */
  @ToAction(defaults = ["mindustry.graphics.Pal.accent", "0.12f", "0.9f", "null", "arc.util.Align.center", "true"])
  fun Element.highlight(
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    label: String? = null,
    labelSide: Int = Align.center,
    showBox: Boolean = true,
  ): Promise<Self, Element> {
    val promise = Promise<Self, Element>()
    if (jump) {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
      return promise
    }
    val finish = {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
    }
    val scene = Core.scene as? POCScene
    if (scene == null) {
      finish()
    } else {
      scene.highlight(
        this,
        color,
        hold,
        fade,
        onFinish = finish,
        label = label,
        labelSide = labelSide,
        showBox = showBox,
      )
    }
    return promise
  }

  /**
   * 在元素旁显示一条带引导线的说明标签（不描元素框），播完淡出后 resolve。
   *
   * 例：`ui("next") label "下一步"`；[side] 取 `Align.top` / `Align.bottom` / `Align.left` /
   * `Align.right`，默认 [Align.center] 自动挑边。
   */
  @ToAction(defaults = ["", "mindustry.graphics.Pal.accent", "0.12f", "0.9f", "arc.util.Align.center"])
  fun Element.label(
    text: String,
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    side: Int = Align.center,
  ): Promise<Self, Element> {
    val promise = Promise<Self, Element>()
    if (jump) {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
      return promise
    }
    val finish = {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
    }
    val scene = Core.scene as? POCScene
    if (scene == null) {
      finish()
    } else {
      scene.label(this, text, color, hold, fade, side, onFinish = finish)
    }
    return promise
  }

  /**
   * 在自己身上播放一次点击指示动画（`ponder/click` 贴图），返回 Promise，播完淡出后 resolve。
   *
   * 与 [Element.highlight] 的提醒语义一致（[hold] 保持、[fade] 淡出、`jump` 时直接 resolve），
   * 但画的是点击贴图而不是描框；贴图跟随元素当前边界，[anchor] 指定落在元素内的方位
   * （[Align] 位标志，如 `Align.center` / `Align.topLeft` ...），[size] 是 UI 大小。
   *
   * 例：`ui("next").clickIndicator()`；`config child 5 clickIndicator()`。
   */
  @ToAction(defaults = ["0.12f", "0.9f", "48f", "arc.util.Align.center", "mindustry.graphics.Pal.accent"])
  fun Element.clickIndicator(
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    size: Float = 48f,
    anchor: Int = Align.center,
    color: Color = Pal.accent,
  ): Promise<Self, Element> {
    val promise = Promise<Self, Element>()
    if (jump) {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
      return promise
    }
    val finish = {
      promise.resolve(this@WorldPonderActionScopeTemplate as Self, this)
    }
    val scene = Core.scene as? POCScene
    if (scene == null) {
      finish()
    } else {
      scene.clickIndicator(this, hold, fade, size, anchor, color, onFinish = finish)
    }
    return promise
  }

  /**
   * 在自己中心模拟一次点击：先高亮（视觉提示，不阻塞），立即触发点击。
   *
   * 返回已 resolve 的 Promise；`then { }` 可以接在点击之后执行。
   */
  @ToAction
  fun Element.click(): Promise<Self, Unit> {
    val promise = Promise<Self, Unit>()
    (Core.scene as? POCScene)?.highlight(this)
    ElementInteraction.click(this)
    promise.resolve(this@WorldPonderActionScopeTemplate as Self, Unit)
    return promise
  }

  /**
   * 在自己的局部坐标 ([x], [y]) 处模拟一次点击：同样先高亮、立即点击。
   */
  @ToAction(defaults = ["0f", "0f"])
  fun Element.clickAt(
    x: Float = 0f,
    y: Float = 0f,
  ): Promise<Self, Unit> {
    val promise = Promise<Self, Unit>()
    (Core.scene as? POCScene)?.highlight(this)
    ElementInteraction.clickAt(this, x, y)
    promise.resolve(this@WorldPonderActionScopeTemplate as Self, Unit)
    return promise
  }

  /**
   * 在自己身上模拟一次拖动：从局部坐标 ([fromX], [fromY]) 按下，分 [steps] 步移到
   * ([toX], [toY]) 后松开。
   */
  @ToAction(defaults = ["0f", "0f", "0f", "0f", "1"])
  fun Element.drag(
    fromX: Float = 0f,
    fromY: Float = 0f,
    toX: Float = 0f,
    toY: Float = 0f,
    steps: Int = 1,
  ) {
    if (jump) return
    ElementInteraction.drag(this, fromX, fromY, toX, toY, steps)
  }

  /** 把自己这个滑块拖到 [percent]（0..1）。 */
  @ToAction(defaults = ["0f", "1"])
  fun Slider.slideTo(
    percent: Float = 0f,
    steps: Int = 1,
  ) {
    if (jump) return
    ElementInteraction.slide(this, percent, steps)
  }
}


/**
 * Removes pending BuildPlans at ([x], [y]) and updates [PonderCore.animatedPlanCount].
 *
 * Returns the removed plan's config (if any) so `build` can inherit the config a recorded
 * `configurePlan` set on the plan before it is built.
 */
private fun removePlansAt(
  builder: mindustry.gen.Unit?,
  x: Int,
  y: Int,
): Any? {
  val unit = builder ?: return null
  val matches = unit.plans.toList().filter { it != null && it.x == x && it.y == y }
  val config = matches.lastOrNull()?.config
  matches.forEach { unit.plans.remove(it, true) }
  if (matches.isNotEmpty()) {
    PonderCore.animatedPlanCount = (PonderCore.animatedPlanCount - matches.size).coerceAtLeast(0)
  }
  return config
}
