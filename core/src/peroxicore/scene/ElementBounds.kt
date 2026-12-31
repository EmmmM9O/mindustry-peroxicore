package peroxicore.scene

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.scene.*
import arc.scene.ui.layout.*
import arc.util.*
import arc.util.pooling.*
import mindustry.graphics.*
import mindustry.ui.*
import peroxicore.*

/**
 * [Element] 范围的查询与绘制。
 *
 * 涉及两个坐标系：
 * - 舞台坐标：原点在左下、y 向上，与 [Element.x] / [Element.y] 一致；
 * - 屏幕坐标：原点在左上、y 向下，与 [Scene.stageToScreenCoordinates] 及输入事件一致。
 *
 * 尺寸取自元素自身（未布局时为 0 则退回首选尺寸），位置取左下角在舞台坐标中的位置——
 * 与 `tmp/mod-tools` 的 `TopGroup.drawFocus` 一致。祖先的旋转/缩放不会换算进尺寸，
 * 但常规 UI 都是轴对齐的，这种情况下结果就是精确的。
 */
object ElementBounds{
  /**
   * 不传 `out` 时的默认输出矩形，复用同一个实例以免每次调用都新建 [Rect]。
   *
   * 代价是**不可重入**：默认返回值在下次调用前有效，要嵌套调用或长期保存结果时请自己传 `out`。
   */
  private val tmp = Rect()

  /** 元素自身尺寸；未布局时为 0，退回首选尺寸（与 `FloatingTable.clampToParent` 的约定一致）。 */
  private fun widthOf(element: Element): Float =
    if(element.width > 0f) element.width else element.getPrefWidth()

  private fun heightOf(element: Element): Float =
    if(element.height > 0f) element.height else element.getPrefHeight()

  /** 元素左下角在舞台坐标中的位置。 */
  @JvmStatic
  fun stagePosition(element: Element, out: Vec2 = Tmp.v1): Vec2 =
    element.localToStageCoordinates(out.set(0f, 0f))

  /** 元素在舞台坐标下的矩形（左下角 + 自身尺寸）。 */
  @JvmStatic
  @JvmOverloads
  fun stageBounds(element: Element, out: Rect = tmp): Rect{
    val pos = stagePosition(element, Tmp.v1)
    return out.set(pos.x, pos.y, widthOf(element), heightOf(element))
  }

  /**
   * 元素在屏幕坐标（原点左上、y 向下）下的轴对齐包围盒。
   *
   * 元素还没有挂到场景上（[Element.getScene] 为 null）时无法换算屏幕位置，返回 null。
   */
  @JvmStatic
  @JvmOverloads
  fun screenBounds(element: Element, out: Rect = tmp): Rect?{
    val scene = element.scene ?: return null
    val stage = stageBounds(element, Tmp.r2)

    val topLeft = scene.stageToScreenCoordinates(Tmp.v1.set(stage.x, stage.y + stage.height))
    val bottomRight = scene.stageToScreenCoordinates(Tmp.v2.set(stage.x + stage.width, stage.y))

    return out.set(
      topLeft.x, topLeft.y,
      bottomRight.x - topLeft.x, bottomRight.y - topLeft.y,
    )
  }

  /** 在舞台空间描出 [element] 的矩形；尺寸为 0 时跳过。 */
  @JvmStatic
  @JvmOverloads
  fun draw(
    element: Element,
    color: Color = Pal.accent,
    thickness: Float = 2f,
    fillAlpha: Float = 0f,
  ){
    draw(stageBounds(element, Tmp.r1), color, thickness, fillAlpha)
  }

  /**
   * 在舞台空间描出给定矩形（与 [stageBounds] 的输出同一坐标系）。
   *
   * 不切换投影：调用方必须处在场景的常规绘制阶段（批次投影就是舞台坐标、y 向上），
   * 例如 `POCScene.draw()` 里 `root.draw()` 之后。
   *
   * [fillAlpha] 大于 0 时先在框内铺一层同色半透明底（用来做「亮一下」的提醒效果）。
   */
  @JvmStatic
  @JvmOverloads
  fun draw(
    bounds: Rect,
    color: Color = Color.scarlet,
    thickness: Float = 2f,
    fillAlpha: Float = 0f,
  ){
    if(bounds.width <= 0f || bounds.height <= 0f) return

    val stroke = Lines.getStroke()
    val previousColor = Tmp.c1.set(Draw.getColor())

    if(fillAlpha > 0f){
      // Fill.crect 的 x/y 是左下角，正好对上舞台矩形的 (x, y)。
      Draw.color(Tmp.c3.set(color).a(color.a * Mathf.clamp(fillAlpha)))
      Fill.crect(bounds.x, bounds.y, bounds.width, bounds.height)
    }

    Draw.color(color)
    Lines.stroke(thickness)
    Lines.rect(bounds.x, bounds.y, bounds.width, bounds.height)

    Lines.stroke(stroke)
    Draw.color(previousColor)
  }
}

/**
 * 一次性的元素提醒高亮：瞬间亮起，保持 [hold] 秒后于 [fade] 秒内逐渐淡出。
 *
 * 只是数据与绘制，不负责计时；由 [POCScene] 在 `act` 里推进、在 `draw` 里渲染。
 * 元素中途被移出场景时依旧会走完淡出，只是不再绘制。
 *
 * 可选 [label] 会在元素旁画一个带黑底的说明框，并用一条细引导线把说明框连到元素边缘
 * （[labelSide] 指定放在哪一侧，默认自动挑空间较大的一边）。[showBox] 为 false 时可只显示
 * 标签和引导线，不描元素的框。
 */
class ElementHighlight(
  val element: Element,
  val color: Color = Color(Pal.accent),
  var thickness: Float = 2f,
  var hold: Float = 0.12f,
  var fade: Float = 0.9f,
  /** 淡出曲线，默认 [Interp.smooth]（smoothstep）。 */
  var interp: Interp = Interp.smooth,
  /** 可选的说明文字；非空时在元素旁绘制标签与引导线。 */
  var label: String? = null,
  /** 说明框相对元素的方向：`top` / `bottom` / `left` / `right` / `auto`。 */
  var labelSide: String = "auto",
  /** 是否同时描元素外框。只想要「标签 + 引导线」时设为 false。 */
  var showBox: Boolean = true,
){
  var elapsed = 0f

  /** Callbacks run once when the highlight finishes (or is cleared early). */
  private val finishCallbacks = mutableListOf<() -> Unit>()
  private var finishNotified = false

  val duration: Float
    get() = hold + fade

  val finished: Boolean
    get() = elapsed >= duration

  /** Registers [callback] to run when this highlight finishes. If already done, runs immediately. */
  fun onFinish(callback: () -> Unit) {
    if (finishNotified) callback() else finishCallbacks += callback
  }

  /** Invokes every registered finish callback once. */
  fun notifyFinished() {
    if (finishNotified) return
    finishNotified = true
    if (finishCallbacks.isEmpty()) return
    val callbacks = finishCallbacks.toList()
    finishCallbacks.clear()
    for (callback in callbacks) callback()
  }

  /** 当前不透明度：保持段为 1，淡出段按 [interp] 降到 0；[fade] 为 0 时保持段结束即消失。 */
  val alpha: Float
    get() =
      when{
        elapsed < hold -> 1f
        fade <= 0f -> 0f
        // fade 是淡入方向，淡出要反过来用。
        else -> 1f - interp.apply(Mathf.clamp((elapsed - hold) / fade))
      }

  fun update(delta: Float){
    elapsed += delta
  }

  fun draw(){
    if(!isShown(element)) return
    val a = alpha
    if(a <= 0f) return
    val bounds = ElementBounds.stageBounds(element, Tmp.r2)
    if(showBox){
      ElementBounds.draw(
        bounds,
        Tmp.c2.set(color).a(color.a * a),
        thickness,
        fillAlpha = 0.18f * a,
      )
    }
    val text = label
    if(!text.isNullOrEmpty()) drawLabel(bounds, text, a)
  }

  /**
   * 在元素旁画说明标签和引导线。
   *
   * 标签框画在 [bounds] 外侧（按 [labelSide] 选边，夹在场景范围内），引导线从标签框边缘
   * 连到元素边框上最近的点，并在元素端画一个小圆点。全部用 [Fonts.outline] 与舞台坐标直接绘制，
   * 与 [ElementBounds.draw] 处于同一阶段。
   */
  private fun drawLabel(bounds: Rect, text: String, fadeAlpha: Float){
    val scene = element.scene ?: return
    val font = Fonts.outline
    val oldScale = font.data.scaleX
    val oldInt = font.usesIntegerPositions()
    val oldColor = Tmp.c3.set(font.color)
    val layout = GlyphLayout()
    val drawColor = Tmp.c2.set(color).a(color.a * fadeAlpha)
    try{
      font.setUseIntegerPositions(false)
      font.data.setScale(1f / Scl.scl(1f))
      layout.setText(font, text, drawColor, 0f, Align.left, false)

      val padX = Scl.scl(8f)
      val padY = Scl.scl(6f)
      val boxW = layout.width + padX * 2f
      val boxH = layout.height + padY * 2f
      val gap = Scl.scl(14f)

      val sides = when(labelSide.lowercase()){
        "top", "bottom", "left", "right" -> listOf(labelSide.lowercase())
        else -> listOf("right", "left", "top", "bottom")
      }
      var side = sides.first()
      var box = Rect()
      for(candidate in sides){
        box = labelBox(bounds, boxW, boxH, gap, candidate)
        val inside = box.x >= Scl.scl(2f) && box.y >= Scl.scl(2f) &&
          box.x + box.width <= scene.width - Scl.scl(2f) &&
          box.y + box.height <= scene.height - Scl.scl(2f)
        if(inside || candidate == sides.last()){
          side = candidate
          break
        }
      }
      // 仍越界时夹回可视区，避免标签被裁在屏幕外。
      box.x = box.x.coerceIn(Scl.scl(2f), (scene.width - box.width - Scl.scl(2f)).coerceAtLeast(Scl.scl(2f)))
      box.y = box.y.coerceIn(Scl.scl(2f), (scene.height - box.height - Scl.scl(2f)).coerceAtLeast(Scl.scl(2f)))

      // 引导线：标签框朝向元素一侧的边缘中点 → 元素边框上的对应点。
      val anchor = Tmp.v1
      val border = Tmp.v2
      when(side){
        "top" -> {
          anchor.set(box.x + box.width / 2f, box.y)
          border.set(bounds.x + bounds.width / 2f, bounds.y + bounds.height)
        }
        "bottom" -> {
          anchor.set(box.x + box.width / 2f, box.y + box.height)
          border.set(bounds.x + bounds.width / 2f, bounds.y)
        }
        "left" -> {
          anchor.set(box.x + box.width, box.y + box.height / 2f)
          border.set(bounds.x, bounds.y + bounds.height / 2f)
        }
        else -> {
          anchor.set(box.x, box.y + box.height / 2f)
          border.set(bounds.x + bounds.width, bounds.y + bounds.height / 2f)
        }
      }
      Draw.color(drawColor)
      Lines.stroke(Scl.scl(1.5f))
      Lines.line(anchor.x, anchor.y, border.x, border.y)
      Fill.circle(border.x, border.y, Scl.scl(2.5f))

      // 标签背景与文字。
      Draw.color(0f, 0f, 0f, 0.82f * fadeAlpha)
      Fill.rect(box.x + box.width / 2f, box.y + box.height / 2f, box.width, box.height)
      Draw.color(drawColor)
      Lines.stroke(Scl.scl(1f))
      Lines.rect(box.x, box.y, box.width, box.height)
      font.setColor(drawColor)
      font.draw(text, box.x + padX, box.y + padY + layout.height)
    }finally{
      font.setColor(oldColor)
      font.data.setScale(oldScale)
      font.setUseIntegerPositions(oldInt)
      Pools.free(layout)
      Draw.color()
    }
  }

  /** 标签框位置（舞台坐标，左下角），放在 [bounds] 的 [side] 一侧。 */
  private fun labelBox(bounds: Rect, width: Float, height: Float, gap: Float, side: String): Rect =
    when(side){
      "top" -> Rect(bounds.x + bounds.width / 2f - width / 2f, bounds.y + bounds.height + gap, width, height)
      "bottom" -> Rect(bounds.x + bounds.width / 2f - width / 2f, bounds.y - gap - height, width, height)
      "left" -> Rect(bounds.x - gap - width, bounds.y + bounds.height / 2f - height / 2f, width, height)
      else -> Rect(bounds.x + bounds.width + gap, bounds.y + bounds.height / 2f - height / 2f, width, height)
    }

  /** 元素自己和所有祖先都可见才画；隐藏的控件不该冒出框来。 */
  private fun isShown(element: Element): Boolean{
    var current: Element? = element
    while(current != null){
      if(!current.visible) return false
      current = current.parent
    }
    return true
  }
}

/**
 * "点击指示" 精灵（`ponder/click`）的共享资源与绘制。
 *
 * 舞台空间的 Element 指示器和 Ponder 世界空间的 Point 指示器都复用同一张图，
 * 保证两边看起来是同一个东西。区域在第一次绘制时从 `Core.atlas` 解析并按 mod 名兜底
 * （Mindustry 会给 mod 的 `sprites/ui/...` 贴图加 `<modname>-` 前缀，直接按文件名找不到）。
 * 图片本身缺失时不抛异常，只是不画。
 */
object ClickIndicatorSprite{

  /** 贴图文件名（不含目录与后缀；Mindustry 打包 mod 贴图时只用文件名，不带目录）。 */
  const val NAME = "click"

  /** 候选 atlas 区域名：带 mod 前缀的优先，其次是原始名。 */
  private val candidates = listOf("${PeroxiCore.MOD_NAME}-$NAME")

  /** 缓存解析结果，惰性初始化；贴图缺失时记一次 null，避免每帧重复查表。 */
  private var resolved = false
  private var regionCache: TextureRegion? = null

  /** 解析到的贴图区域，缺失时返回 null。 */
  @JvmStatic
  fun region(): TextureRegion?{
    if(!resolved){
      val atlas = Core.atlas ?: return null
      resolved = true
      regionCache =
        candidates.firstNotNullOfOrNull { name ->
          if(atlas.has(name)) atlas.find(name)?.takeIf { it.found() } else null
        }
    }
    return regionCache
  }

  /** 贴图不可用时清掉缓存；例如 atlas 重载后。 */
  @JvmStatic
  fun reset(){
    resolved = false
    regionCache = null
  }

  /**
   * 在当前批次投影下画一个中心在 ([cx], [cy]) 的点击指示图。
   *
   * [size] 是绘制边长（已按项目自己的缩放算好的单位），[alpha] 是整体不透明度，
   * [color] 会乘到贴图颜色上（默认白色）。不改变调用者的绘制状态，事后 `Draw.color()`
   * 已由内部复位。
   */
  @JvmStatic
  @JvmOverloads
  fun draw(
    cx: Float,
    cy: Float,
    size: Float,
    alpha: Float = 1f,
    color: Color = Color.white,
  ){
    val region = region() ?: return
    if(size <= 0f || alpha <= 0f) return
    Draw.color(Tmp.c1.set(color).a(color.a * alpha))
    Draw.rect(region, cx, cy, size, size)
    Draw.color()
  }
}

/**
 * 一个 Element 上的点击指示动画（和 [ElementHighlight] 同样是提醒式的：瞬间亮起、保持后淡出）。
 *
 * 与 [ElementHighlight] 的区别是它画的是 [ClickIndicatorSprite] 那张"点击"贴图，而不是描框；
 * 标签/外框都不画。位置跟随 [element] 的当前舞台边界（元素移动时贴图跟着走），
 * [anchor] 决定贴图落在元素内的哪个方位，默认 `center`。
 */
class ElementClickIndicator(
  val element: Element,
  var hold: Float = 0.12f,
  var fade: Float = 0.9f,
  /** 贴图边长（未乘 UI 缩放，绘制时走 [Scl.scl]）。 */
  var size: Float = 48f,
  /** 贴图在元素内的方位：`center` / `top` / `bottom` / `left` / `right` / `topLeft` ... */
  var anchor: String = "center",
  var color: Color = Color(Pal.accent),
  /** 淡出曲线，默认 [Interp.smooth]。 */
  var interp: Interp = Interp.smooth,
){
  var elapsed = 0f

  /** Callbacks run once when the indicator finishes (or is cleared early). */
  private val finishCallbacks = mutableListOf<() -> Unit>()
  private var finishNotified = false

  val duration: Float
    get() = hold + fade

  val finished: Boolean
    get() = elapsed >= duration

  /** Registers [callback] to run when this indicator finishes. If already done, runs immediately. */
  fun onFinish(callback: () -> Unit){
    if(finishNotified) callback() else finishCallbacks += callback
  }

  /** Invokes every registered finish callback once. */
  fun notifyFinished(){
    if(finishNotified) return
    finishNotified = true
    if(finishCallbacks.isEmpty()) return
    val callbacks = finishCallbacks.toList()
    finishCallbacks.clear()
    for(callback in callbacks) callback()
  }

  /** 当前不透明度：保持段为 1，淡出段按 [interp] 降到 0；[fade] 为 0 时保持段结束即消失。 */
  val alpha: Float
    get() =
      when{
        elapsed < hold -> 1f
        fade <= 0f -> 0f
        else -> 1f - interp.apply(Mathf.clamp((elapsed - hold) / fade))
      }

  fun update(delta: Float){
    elapsed += delta
  }

  fun draw(){
    if(!isShown(element)) return
    val a = alpha
    if(a <= 0f) return
    val bounds = ElementBounds.stageBounds(element, Tmp.r2)
    val point = anchorPoint(bounds, anchor)
    ClickIndicatorSprite.draw(point.x, point.y, Scl.scl(size), a, color)
  }

  /** 元素边界内 [anchor] 指定的舞台坐标点（[Rect] 是左下角原点）。 */
  private fun anchorPoint(bounds: Rect, anchor: String): Vec2{
    val cx = bounds.x + bounds.width / 2f
    val cy = bounds.y + bounds.height / 2f
    return when(anchor.lowercase().replace("_", "").replace("-", "")){
      "topleft" -> Tmp.v1.set(bounds.x, bounds.y + bounds.height)
      "topright" -> Tmp.v1.set(bounds.x + bounds.width, bounds.y + bounds.height)
      "bottomleft" -> Tmp.v1.set(bounds.x, bounds.y)
      "bottomright" -> Tmp.v1.set(bounds.x + bounds.width, bounds.y)
      "top" -> Tmp.v1.set(cx, bounds.y + bounds.height)
      "bottom" -> Tmp.v1.set(cx, bounds.y)
      "left" -> Tmp.v1.set(bounds.x, cy)
      "right" -> Tmp.v1.set(bounds.x + bounds.width, cy)
      else -> Tmp.v1.set(cx, cy)
    }
  }

  /** 元素自己和所有祖先都可见才画。 */
  private fun isShown(element: Element): Boolean{
    var current: Element? = element
    while(current != null){
      if(!current.visible) return false
      current = current.parent
    }
    return true
  }
}
