@file:Suppress("UNCHECKED_CAST")

package peroxicore.ponder.api.template

import arc.*
import arc.audio.*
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
import mindustry.type.*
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

@TemplateDoc(
  dir = "docs/ponder",
  title = "Ponder 世界动作",
)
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

  @ApiDoc(
    summary = "直接操作当前场景的 Tiles。",
    params = [
      "action: 接收 Tiles 的代码块",
    ],
    exampleKt = "tiles { get(4, 4).setFloor(Blocks.stone as Floor) }",
    exampleCiallo = "tiles { }",
  )
  fun tiles(action: Tiles.() -> Unit) {
    tiles.action()
  }

  @ApiDoc(
    summary = "把整个场景地面铺成 floor 方块。",
    params = [
      "floor: 要铺的地板方块",
    ],
    exampleKt = "fillFloor(Blocks.stone)",
    exampleCiallo = "fillFloor @Blocks.stone",
  )
  fun fillFloor(floor: Block) {
    tiles {
      for (i in 0 until width * height) {
        geti(i).setFloor(floor as Floor)
      }
    }
  }

  @ApiDoc(
    summary = "遍历这个区域里的每个 tile 坐标。",
    params = [
      "block: 接收 (x, y) 的代码块",
    ],
    exampleKt = "region(2, 2, 5, 5).each { x, y -> }",
  )
  fun Region.each(block: TimelineContext.(Int, Int) -> Unit) {
    for (x in xRange) {
      for (y in yRange) {
        block(x, y)
      }
    }
  }

  @ApiDoc(
    summary = "把这个区域里的每个 tile 地面铺成 floor。",
    params = [
      "floor: 要铺的地板方块",
    ],
    exampleKt = "region(2, 2, 5, 5).fillFloor(Blocks.stone)",
    exampleCiallo = "region(2, 2, 5, 5) fillFloor @Blocks.stone",
  )
  fun Region.fillFloor(floor: Block) {
    each { x, y ->
      tiles.get(x, y).setFloor(floor as Floor)
    }
  }

  @ApiDoc(
    summary = "把这个区域里的每个 tile 覆盖层设为 overlay。",
    params = [
      "overlay: 覆盖层方块",
    ],
    exampleKt = "region(2, 2, 5, 5).fillOverlay(Blocks.oreCopper)",
    exampleCiallo = "region(2, 2, 5, 5) fillOverlay @Blocks.oreCopper",
  )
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

  @ApiDoc(
    summary = "用 block 填充整个区域（地板会走 fillFloor）。",
    params = [
      "block: 要填充的方块",
      "rotation: 旋转（0..3）",
      "team: 所属队伍，默认当前队伍",
    ],
    exampleKt = "region(2, 2, 5, 5).fill(Blocks.stone)",
    exampleCiallo = "region(2, 2, 5, 5) fill @Blocks.stone",
  )
  fun Region.fill(
    block: Block,
    rotation: Int = 0,
    team: Team? = null,
  ) {
    if (block is Floor) fillFloor(block)
  }

  /** Fills every tile in this region with [block]; only meaningful for 1x1 blocks. */
  fun Region.fillBlock(block: Block): Unit = this.fillBlock(block, 0)

  @ApiDoc(
    summary = "在这个区域的每个 tile 上放置 block。",
    params = [
      "block: 要放置的方块",
      "rotation: 旋转（0..3）",
    ],
    exampleKt = "region(2, 2, 5, 5).fillBlock(Blocks.duo)",
    exampleCiallo = "region(2, 2, 5, 5) fillBlock @Blocks.duo",
  )
  fun Region.fillBlock(
    block: Block,
    rotation: Int,
  ) {
    each { x, y ->
      tiles.get(x, y)?.setBlock(block, team, rotation)
    }
  }

  @ApiDoc(
    summary = "把这个 tile 的地面设为 floor 方块。",
    params = [
      "floor: 地板方块",
    ],
    exampleKt = "at(4, 4).setFloor(Blocks.stone)",
    exampleCiallo = "at(4, 4) setFloor @Blocks.stone",
  )
  @ToAction
  fun Point.setFloor(floor: Floor) {
    tiles.get(x, y).setFloor(floor)
  }

  @ApiDoc(
    summary = "把这个 tile 的覆盖层设为 overlay 方块。",
    params = [
      "overlay: 覆盖层方块",
    ],
    exampleKt = "at(4, 4).setOverlay(Blocks.oreCopper)",
    exampleCiallo = "at(4, 4) setOverlay @Blocks.oreCopper",
  )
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

  @ApiDoc(
    summary = "在这个 tile 上直接放置方块。",
    params = [
      "block: 要放置的方块",
      "rotation: 旋转（0..3）",
      "team: 所属队伍，默认当前队伍",
    ],
    exampleKt = "at(4, 4).setBlock(Blocks.duo, 0)",
    exampleCiallo = "at(4, 4) setBlock @Blocks.duo",
  )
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

  @ApiDoc(
    summary = "在这个 tile 上放置方块；地板方块会走 setFloor，其余走 setBlock。",
    params = [
      "block: 要放置的方块",
      "rotation: 旋转（0..3）",
      "team: 所属队伍，默认当前队伍",
    ],
    exampleKt = "at(4, 4).set(Blocks.duo)",
    exampleCiallo = "at(4, 4) set @Blocks.duo",
  )
  @ToAction(defaults = ["", "0", "null"])
  fun Point.set(
    block: Block,
    rotation: Int = 0,
    team: Team? = null,
  ) {
    if (block is Floor) setFloor(block) else setBlock(block, rotation, team)
  }

  @ApiDoc(
    summary = "把录制器捕获的配置应用到当前位置的建筑上。",
    params = [
      "value: 要应用的配置对象",
    ],
    exampleKt = "at(4, 4).configure(config)",
    exampleCiallo = "at(4, 4).configure(@it)",
  )
  /** Applies a building configuration captured by the recorder. */
  @ToAction
  fun Point.configure(value: Any?) {
    ensurePonderBuilding(tiles, builder, team, this)?.configure(value)
  }

  @ApiDoc(
    summary = "修改当前位置待建造计划的配置（录制计划配置时使用）。",
    params = [
      "value: 新的配置对象",
    ],
    exampleKt = "at(4, 4).configurePlan(config)",
    exampleCiallo = "at(4, 4).configurePlan(@it)",
  )
  /** Changes the config of a pending plan at this position (recorded from plan configuration). */
  @ToAction
  fun Point.configurePlan(value: Any?) {
    builder?.plans?.each { plan ->
      if (plan != null && plan.x == x && plan.y == y) {
        plan.config = value
      }
    }
  }

  @ApiDoc(
    summary = "取消当前位置的待建造计划。",
    exampleKt = "at(4, 4).cancelPlan()",
    exampleCiallo = "at(4, 4).cancelPlan()",
  )
  /** Cancels a pending plan at this position. */
  @ToAction
  fun Point.cancelPlan() {
    removePlansAt(builder, x, y)
  }

  @ApiDoc(
    summary = "解析 `\$`/`@` 开头的本地化键，否则原样返回文本。",
    params = [
      "newText: 文本或本地化键",
    ],
    returns = "解析后的文本",
    exampleKt = "text(\"\$next\")",
    exampleCiallo = "text \"\$next\"",
  )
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

  @ApiDoc(
    summary = "在世界坐标处显示一条带描边的文字标签。",
    params = [
      "info: 标签文本",
      "duration: 显示时长（秒）",
      "flags: WorldLabel 标志",
    ],
    exampleKt = "Vec(80f, 80f).label(\"电解机\", 2f)",
    exampleCiallo = "at(4, 4) label \"电解机\"",
  )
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

  @ApiDoc(
    summary = "在这个 tile 上显示一条世界标签。",
    params = [
      "info: 标签文本",
      "duration: 显示时长（秒）",
      "flags: WorldLabel 标志",
    ],
    exampleKt = "at(4, 4).label(\"电解机\", 2f)",
    exampleCiallo = "at(4, 4) label \"电解机\"",
  )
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
  @ApiDoc(
    summary = "在地图上的这个点播放一次点击指示动画，播完后 resolve。",
    params = [
      "color: 指示颜色",
      "hold: 保持时长（秒）",
      "fade: 淡出时长（秒）",
      "size: 世界单位大小",
    ],
    returns = "播完后 resolve 的 Promise",
    exampleKt = "at(4, 4).clickIndicator()",
    exampleCiallo = "at(4, 4).clickIndicator()",
  )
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

  @ApiDoc(
    summary = "设置当前场景的播放速度倍率。",
    params = [
      "value: 速度倍率",
    ],
    exampleKt = "speed(2f)",
    exampleCiallo = "speed 2",
  )
  fun speed(value: Float) {
    this.speed = value
  }

  @ToAction
  fun Point.placeEffect(): Unit = this.placeEffect(-1)

  @ApiDoc(
    summary = "在当前位置的建筑或空地上播放放置特效。",
    params = [
      "size: 特效大小（-1 用建筑自身大小）",
    ],
    exampleKt = "at(4, 4).placeEffect()",
    exampleCiallo = "at(4, 4) placeEffect",
  )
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

  @ApiDoc(
    summary = "在当前位置的建筑上播放治疗特效。",
    params = [
      "color: 特效颜色",
    ],
    exampleKt = "at(4, 4).healEffect()",
    exampleCiallo = "at(4, 4) healEffect",
  )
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

  @ApiDoc(
    summary = "在这个格子的中心播放一次任意 Effect。",
    params = [
      "effect: 要播放的特效",
      "rotation: 旋转角度",
      "color: 特效颜色",
    ],
    exampleKt = "at(4, 5).playEffect(Fx.placeBlock)",
    exampleCiallo = "at(4, 5) playEffect @Fx.placeBlock",
  )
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

  @ApiDoc(
    summary = "播放一个声音（非定位）。",
    params = [
      "sound: 要播放的声音",
      "volume: 音量（0..1）",
      "pitch: 音高倍率（1 为原始音高）",
      "pan: 声像（-1 左 .. 1 右）",
    ],
    exampleKt = "playSound(Sounds.uiButton)",
    exampleCiallo = "playSound @Sounds.uiButton",
  )
  @ToAction(defaults = ["", "1f", "1f", "0f"])
  fun playSound(
    sound: Sound,
    volume: Float = 1f,
    pitch: Float = 1f,
    pan: Float = 0f,
  ) {
    sound.play(volume, pitch, pan)
  }

  @ApiDoc(
    summary = "在这个 tile 的位置播放一个声音（带距离衰减与声像）。",
    params = [
      "sound: 要播放的声音",
      "volume: 音量（0..1）",
      "pitch: 音高倍率（1 为原始音高）",
    ],
    exampleKt = "at(5, 5).playSound(Sounds.uiButton)",
    exampleCiallo = "at(5, 5) playSound @Sounds.uiButton",
  )
  @ToAction(defaults = ["", "1f", "1f"])
  fun Point.playSound(
    sound: Sound,
    volume: Float = 1f,
    pitch: Float = 1f,
  ) {
    sound.at(
      x * Vars.tilesize + Vars.tilesize / 2f,
      y * Vars.tilesize + Vars.tilesize / 2f,
      pitch,
      volume,
    )
  }

  @ApiDoc(
    summary = "循环播放一个声音，返回循环 id。",
    params = [
      "sound: 要循环播放的声音",
      "volume: 音量（0..1）",
      "pitch: 音高倍率（1 为原始音高）",
      "pan: 声像（-1 左 .. 1 右）",
    ],
    returns = "循环 id，用于 stopSound",
    exampleKt = "loopSound(Sounds.ambient)",
    exampleCiallo = "loopSound @Sounds.loopSmelter",
  )
  @ToAction(defaults = ["", "1f", "1f", "0f"])
  fun loopSound(
    sound: Sound,
    volume: Float = 1f,
    pitch: Float = 1f,
    pan: Float = 0f,
  ): Int = sound.play(volume, pitch, pan, true)

  @ApiDoc(
    summary = "停止播放一个声音。",
    params = [
      "sound: 要停止的声音",
    ],
    exampleKt = "stopSound(Sounds.ambient)",
    exampleCiallo = "stopSound @Sounds.loopSmelter",
  )
  fun stopSound(sound: Sound) {
    sound.stop()
  }

  @ApiDoc(
    summary = "在指定 tile 坐标生成一个单位。",
    params = [
      "type: 要生成的单位类型",
      "x: tile 横坐标",
      "y: tile 纵坐标",
      "team: 所属队伍，默认当前队伍",
      "rotation: 初始朝向（度）",
    ],
    returns = "生成的单位",
    exampleKt = "spawnUnit(UnitTypes.flare, 5, 5)",
    exampleCiallo = "spawnUnit(Units.flare, 5, 5)",
  )
  @ToAction(defaults = ["", "", "", "null", "0f"])
  fun spawnUnit(
    type: UnitType,
    x: Int,
    y: Int,
    team: Team? = null,
    rotation: Float = 0f,
  ): mindustry.gen.Unit {
    val unitTeam = team ?: this.team
    val worldX = x * Vars.tilesize + Vars.tilesize / 2f
    val worldY = y * Vars.tilesize + Vars.tilesize / 2f
    return type.spawn(unitTeam, worldX, worldY, rotation)
  }

  @ApiDoc(
    summary = "在这个 tile 上生成一个单位。",
    params = [
      "type: 要生成的单位类型",
      "team: 所属队伍，默认当前队伍",
      "rotation: 初始朝向（度）",
    ],
    returns = "生成的单位",
    exampleKt = "at(5, 5).spawnUnit(UnitTypes.flare)",
    exampleCiallo = "at(5, 5) spawnUnit @Units.flare",
  )
  @ToAction(defaults = ["", "null", "0f"])
  fun Point.spawnUnit(
    type: UnitType,
    team: Team? = null,
    rotation: Float = 0f,
  ): mindustry.gen.Unit =
    spawnUnit(
      type,
      x,
      y,
      team,
      rotation,
    )

  @ApiDoc(
    summary = "切换当前场景的天气：清除正在生效的天气并启用 weather。",
    params = [
      "weather: 要启用的天气类型",
      "intensity: 天气强度（0..1）",
      "duration: 持续时长（tick）",
    ],
    returns = "天气状态实体",
    exampleKt = "setWeather(Weathers.rain)",
    exampleCiallo = "setWeather @Weathers.rain",
  )
  @ToAction(defaults = ["", "1f", "600f"])
  fun setWeather(
    weather: Weather,
    intensity: Float = 1f,
    duration: Float = 600f,
  ): WeatherState {
    val states = Groups.weather.copy()
    states.each { it.remove() }
    return weather.create(intensity, duration)
  }

  @ApiDoc(
    summary = "关闭当前场景里所有正在生效的天气。",
    exampleKt = "clearWeather()",
    exampleCiallo = "clearWeather()",
  )
  fun clearWeather() {
    val states = Groups.weather.copy()
    states.each { it.remove() }
  }

  @ApiDoc(
    summary = "关闭当前场景里指定类型的天气。",
    params = [
      "weather: 要关闭的天气类型",
    ],
    exampleKt = "clearWeather(Weathers.rain)",
    exampleCiallo = "clearWeather @Weathers.rain",
  )
  fun clearWeather(weather: Weather) {
    weather.remove()
  }

  @ApiDoc(
    summary = "设置场景是否处于“建造中”状态。",
    params = [
      "value: true 表示建造中",
    ],
    exampleKt = "building(true)",
    exampleCiallo = "building true",
  )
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

  @ApiDoc(
    summary = "在这个位置排入一个待建造计划（BuildPlan）。",
    params = [
      "block: 要计划建造的方块",
      "rotation: 旋转（0..3）",
      "config: 计划配置",
    ],
    exampleKt = "at(4, 4).plan(Blocks.duo)",
    exampleCiallo = "at(4, 4) plan @Blocks.duo",
  )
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

  @ApiDoc(
    summary = "在这个位置等待建造完成，返回建造结果的 Promise。",
    params = [
      "block: 要建造的方块",
      "rotation: 旋转（0..3）",
      "duration: 建造时长（tick）",
      "team: 所属队伍，默认当前队伍",
      "config: 建筑配置",
    ],
    returns = "建成后 resolve 出 Building 的 Promise",
    exampleKt = "at(4, 4).build(Blocks.duo)",
    exampleCiallo = "at(4, 4) build @Blocks.duo",
  )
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

  @ApiDoc(
    summary = "设置相机移动速度。",
    params = [
      "value: 相机速度",
    ],
    exampleKt = "camSpeed(2f)",
    exampleCiallo = "camSpeed 2",
  )
  fun camSpeed(value: Float) {
    this.camSpeed = value
  }

  @ApiDoc(
    summary = "设置相机矩形。",
    params = [
      "value: 相机矩形",
    ],
    exampleKt = "camRect(rect)",
    exampleCiallo = "camRect @rect",
  )
  fun camRect(value: Rect) {
    beginCam()
    this.camRect.set(value)
  }

  @ApiDoc(
    summary = "按当前屏幕比例计算不超过 max 的宽高。",
    params = [
      "max: 最大边长",
    ],
    returns = "等比缩放后的宽高数对",
    exampleKt = "screenMax(120f)",
    exampleCiallo = "screenMax 120",
  )
  fun screenMax(max: Float): Pair<Float, Float> = toMax(ratio, 1f, max)

  @ApiDoc(
    summary = "按当前屏幕比例计算不小于 min 的宽高。",
    params = [
      "min: 最小边长",
    ],
    returns = "等比缩放后的宽高数对",
    exampleKt = "screenMin(40f)",
    exampleCiallo = "screenMin 40",
  )
  fun screenMin(min: Float): Pair<Float, Float> = toMin(ratio, 1f, min)

  @ApiDoc(
    summary = "开始手动控制相机。",
    exampleKt = "beginCam()",
    exampleCiallo = "beginCam()",
  )
  fun beginCam() {
    camControl = true
  }

  @ApiDoc(
    summary = "结束手动控制相机。",
    exampleKt = "endCam()",
    exampleCiallo = "endCam()",
  )
  fun endCam() {
    camControl = false
  }

  @ApiDoc(
    summary = "把相机聚焦到这个点周围 range 格的区域。",
    params = [
      "range: 聚焦范围（格）",
    ],
    returns = "当前点",
    exampleKt = "at(8, 5).focus(5)",
    exampleCiallo = "at(8, 5).focus(5)",
  )
  @ToAction
  fun Point.focus(range: Int): Point =
    apply {
      val (w, h) = screenMin(range.unit())
      camRect(unit().center(w, h))
    }

  @ApiDoc(
    summary = "返回整个地图的世界单位矩形。",
    returns = "地图大小的 Rect",
    exampleKt = "fullTiles()",
    exampleCiallo = "fullTiles()",
  )
  fun fullTiles(): Rect =
    Rect(0f, 0f, Vars.world.unitWidth().toFloat(), Vars.world.unitHeight().toFloat())

  @ApiDoc(
    summary = "让相机显示整张地图。",
    exampleKt = "full()",
    exampleCiallo = "full()",
  )
  fun full() {
    camRect(fullTiles().camera())
  }

  @ApiDoc(
    summary = "按该计划的方块、旋转与配置建造它。",
    params = [
      "team: 所属队伍，默认当前队伍",
      "duration: 建造时长（tick）",
    ],
    exampleKt = "plan.build()",
  )
  fun BuildPlan.build(team: Team? = null, duration: Float = 30f) {
    at(x, y).build(block, rotation, duration, team, config)
  }

  @ApiDoc(
    summary = "按该计划直接放置方块并应用配置。",
    params = [
      "team: 所属队伍，默认当前队伍",
    ],
    exampleKt = "plan.set()",
  )
  fun BuildPlan.set(team: Team? = null) {
    at(x, y).also {
      it.set(block, rotation, team)
      it.configure(config)
    }
  }

  @ApiDoc(
    summary = "在这个位置放置 schematic 中的全部建筑。",
    params = [
      "schematic: 要放置的蓝图",
    ],
    exampleKt = "at(4, 4).set(schematic)",
    exampleCiallo = "at(4, 4) set @schematic",
  )
  @ToAction
  fun Point.set(schematic: Schematic) {
    Vars.schematics.toPlans(schematic, x, y, false).each { it.set() }
  }

  @ApiDoc(
    summary = "在这个位置建造 schematic 中的全部建筑（带动画）。",
    params = [
      "schematic: 要建造的蓝图",
    ],
    exampleKt = "at(4, 4).build(schematic)",
    exampleCiallo = "at(4, 4) build @schematic",
  )
  @ToAction
  fun Point.build(schematic: Schematic) {
    Vars.schematics.toPlans(schematic, x, y, false).each { it.build() }
  }

  @ApiDoc(
    summary = "以点为中心建造 schematic（按蓝图尺寸偏移）。",
    params = [
      "schematic: 要建造的蓝图",
    ],
    exampleKt = "at(4, 4).lbBuild(schematic)",
    exampleCiallo = "at(4, 4) lbBuild @schematic",
  )
  @ToAction
  fun Point.lbBuild(schematic: Schematic) {
    at(x + schematic.width / 2, y + schematic.height / 2).build(schematic)
  }

  @ApiDoc(
    summary = "以场景中心放置 schematic。",
    params = [
      "schematic: 要放置的蓝图",
    ],
    exampleKt = "fill(schematic)",
    exampleCiallo = "fill @schematic",
  )
  fun fill(schematic: Schematic) {
    at(schematic.width / 2, schematic.height / 2).set(schematic)
  }

  @ApiDoc(
    summary = "在当前位置弹出建筑配置面板。",
    returns = "配置面板 Table",
    exampleKt = "at(5, 5).showConfig()",
    exampleCiallo = "at(5, 5).showConfig()",
  )
  @ToAction
  fun Point.showConfig(): Table =
    ensurePonderBuilding(tiles, builder, team, this)?.let { input.showConfig(it) } ?: Table()

  @ApiDoc(
    summary = "为这个建筑弹出配置面板。",
    returns = "配置面板 Table",
    exampleKt = "building.showConfig()",
    exampleCiallo = "building.showConfig()",
  )
  @ToAction
  fun Building.showConfig(): Table = input.showConfig(this)

  @ApiDoc(
    summary = "关闭当前建筑配置面板。",
    exampleKt = "hideConfig()",
    exampleCiallo = "hideConfig()",
  )
  fun hideConfig() {
    input.hideConfig()
  }

  @ApiDoc(
    summary = "启用玩家输入。",
    exampleKt = "enableInput()",
    exampleCiallo = "enableInput()",
  )
  fun enableInput() {
    PonderCore.enableInput()
  }

  @ApiDoc(
    summary = "禁用玩家输入。",
    exampleKt = "disableInput()",
    exampleCiallo = "disableInput()",
  )
  fun disableInput() {
    PonderCore.disableInput()
  }

  @ApiDoc(
    summary = "暂停场景播放。",
    exampleKt = "pause()",
    exampleCiallo = "pause()",
  )
  fun pause() {
    speed(0f)
  }

  @ApiDoc(
    summary = "恢复场景播放。",
    exampleKt = "play()",
    exampleCiallo = "play()",
  )
  fun play() {
    speed(1f)
  }

  /**
   * Waits [duration] scene ticks and returns a Promise that resolves when the wait is over.
   *
   * `delay 5s then { ... }` lets the script continue after the delay without blocking the scene
   * update; the wait advances with the scene timeline (and is skipped when jumping to a keyframe).
   */
  @ApiDoc(
    summary = "等待指定时长，在等待结束后 resolve。",
    params = [
      "duration: 等待时长（tick）",
    ],
    returns = "等待结束后 resolve 的 Promise",
    exampleKt = "delay(5f).then { }",
    exampleCiallo = "delay 5s then { }",
  )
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

  @ApiDoc(
    summary = "暂停场景直到 func 返回 true。",
    params = [
      "func: 条件判断",
    ],
    exampleKt = "waitUtil { true }",
  )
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

  @ApiDoc(
    summary = "按名称查找对话框里的控件。",
    params = [
      "name: 控件名（timeline / previous / next / restart / info / exit）",
    ],
    returns = "找到的 Element，找不到为 null",
    exampleKt = "ui(\"next\")",
    exampleCiallo = "ui(\"next\")",
  )
  /** 对话框里名为 [name] 的控件，见 [PonderCore.findUi]。 */
  fun ui(name: String): Element? = PonderCore.findUi(name)

  @ApiDoc(
    summary = "返回场景舞台坐标处最上层的控件。",
    params = [
      "x: 舞台横坐标",
      "y: 舞台纵坐标",
    ],
    returns = "最上层的 Element，找不到为 null",
    exampleKt = "screenHit(100f, 100f)",
    exampleCiallo = "screenHit(100, 100)",
  )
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
  @ApiDoc(
    summary = "在当前建筑配置面板的局部坐标处点击。",
    params = [
      "x: 面板局部横坐标",
      "y: 面板局部纵坐标",
    ],
    exampleKt = "clickConfig(12f, 16f)",
    exampleCiallo = "clickConfig(12, 16)",
  )
  fun clickConfig(x: Float, y: Float) {
    val element = input.configElement() ?: return
    PonderCore.interactWithElement(element) { input.clickConfig(x, y) }
  }

  /** Clicks the named Ponder dialog control (`timeline` / `next` / ...) at replay time. */
  @ApiDoc(
    summary = "回放时点击指定名称的 Ponder 对话框控件。",
    params = [
      "name: 控件名",
    ],
    exampleKt = "clickUi(\"next\")",
    exampleCiallo = "clickUi \"next\"",
  )
  fun clickUi(name: String) {
    val element = PonderCore.findUi(name) ?: return
    PonderCore.clickUiElement(element)
  }

  /** Clicks the topmost scene element at stage coordinates (unnamed config buttons) at replay time. */
  @ApiDoc(
    summary = "回放时点击舞台坐标处最上层的控件。",
    params = [
      "x: 舞台横坐标",
      "y: 舞台纵坐标",
    ],
    exampleKt = "clickScreen(100f, 100f)",
    exampleCiallo = "clickScreen(100, 100)",
  )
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
  @ApiDoc(
    summary = "返回当前显示的建筑配置表。",
    returns = "配置表 Element，没有打开时为 null",
    exampleKt = "config()",
    exampleCiallo = "config child 5 click()",
  )
  fun config(): Element? = input.configElement()

  /**
   * The topmost dialog currently shown (the Ponder dialog, a building dialog, ...).
   *
   * Lets a script highlight or click controls inside a dialog without naming them by
   * coordinates: `dialog() find("ok") click()`.
   */
  @ApiDoc(
    summary = "返回当前最上层的对话框。",
    returns = "最上层的对话框 Element，没有时为 null",
    exampleKt = "dialog()",
    exampleCiallo = "dialog child 5 click()",
  )
  fun dialog(): Element? = PonderCore.activeDialog()

  /**
   * 把自己闪一下并返回一个 Promise；高亮播完后 Promise 才 resolve。
   *
   * 跳到标记的快速播放阶段不触发高亮，直接 resolve。配合 `then { }` 可以让后续操作排在高亮
   * 之后：`ui("ok") highlight() then { ... }`。
   *
   * [label] 非空时在元素旁同时显示说明框和引导线（与 [POCScene.highlight] 的标签一致）。
   */
  @ApiDoc(
    summary = "让元素闪一下并返回 Promise，高亮播完后 resolve。",
    params = [
      "color: 高亮颜色",
      "hold: 保持时长（秒）",
      "fade: 淡出时长（秒）",
      "label: 可选的旁注文本",
      "labelSide: 旁注方位",
      "showBox: 是否描绘元素框",
    ],
    returns = "高亮播完后 resolve 的 Promise",
    exampleKt = "ui(\"ok\").highlight()",
    exampleCiallo = "ui(\"ok\") highlight()",
  )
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
  @ApiDoc(
    summary = "在元素旁显示一条带引导线的说明标签，播完后 resolve。",
    params = [
      "text: 标签文本",
      "color: 标签颜色",
      "hold: 保持时长（秒）",
      "fade: 淡出时长（秒）",
      "side: Align 方位",
    ],
    returns = "播完后 resolve 的 Promise",
    exampleKt = "ui(\"next\").label(\"下一步\")",
    exampleCiallo = "ui(\"next\") label \"下一步\"",
  )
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
  @ApiDoc(
    summary = "在元素上播放一次点击指示动画，播完后 resolve。",
    params = [
      "hold: 保持时长（秒）",
      "fade: 淡出时长（秒）",
      "size: UI 大小",
      "anchor: Align 锚点",
      "color: 指示颜色",
    ],
    returns = "播完后 resolve 的 Promise",
    exampleKt = "ui(\"next\").clickIndicator()",
    exampleCiallo = "ui(\"next\").clickIndicator()",
  )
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
  @ApiDoc(
    summary = "在元素中心模拟一次点击，返回已 resolve 的 Promise。",
    returns = "Promise",
    exampleKt = "ui(\"next\").click()",
    exampleCiallo = "ui(\"next\").click()",
  )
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
  @ApiDoc(
    summary = "在元素局部坐标处模拟一次点击。",
    params = [
      "x: 局部横坐标",
      "y: 局部纵坐标",
    ],
    returns = "Promise",
    exampleKt = "ui(\"next\").clickAt(4f, 4f)",
    exampleCiallo = "ui(\"next\").clickAt(4, 4)",
  )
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
  @ApiDoc(
    summary = "在元素上模拟一次拖动。",
    params = [
      "fromX: 起点局部横坐标",
      "fromY: 起点局部纵坐标",
      "toX: 终点局部横坐标",
      "toY: 终点局部纵坐标",
      "steps: 拖动步数",
    ],
    exampleKt = "ui(\"timeline\").drag(0f, 0f, 50f, 0f, 10)",
    exampleCiallo = "ui(\"timeline\").drag(0, 0, 50, 0, 10)",
  )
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
  @ApiDoc(
    summary = "把滑块拖到指定百分比。",
    params = [
      "percent: 目标百分比（0..1）",
      "steps: 拖动步数",
    ],
    exampleKt = "slider.slideTo(0.5f)",
    exampleCiallo = "ui(\"speed\").slideTo(0.5)",
  )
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
