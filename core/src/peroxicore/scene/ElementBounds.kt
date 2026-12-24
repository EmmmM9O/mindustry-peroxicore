package peroxicore.scene

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.scene.*
import arc.util.*
import mindustry.graphics.*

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
 */
class ElementHighlight(
  val element: Element,
  val color: Color = Color(Pal.accent),
  var thickness: Float = 2f,
  var hold: Float = 0.12f,
  var fade: Float = 0.9f,
  /** 淡出曲线，默认 [Interp.smooth]（smoothstep）。 */
  var interp: Interp = Interp.smooth,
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
    ElementBounds.draw(
      ElementBounds.stageBounds(element, Tmp.r2),
      Tmp.c2.set(color).a(color.a * a),
      thickness,
      fillAlpha = 0.18f * a,
    )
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
