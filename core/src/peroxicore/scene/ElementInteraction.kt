package peroxicore.scene

import arc.*
import arc.input.*
import arc.math.*
import arc.math.geom.*
import arc.scene.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.util.*

/**
 * 用真实输入事件模拟对 UI 元素的操作。
 *
 * 优先走玩家操作的同一条链路（场景命中 → touch focus → listener），所以 `touchable`、`disabled`、
 * 祖先捕获、`ChangeListener` / `moved` 等行为都与真实点击、拖动一致。
 *
 * 前提：元素已经挂在场景里。内部固定用 [DEFAULT_POINTER]，真实手指正按着屏幕时不要调用。
 */
object ElementInteraction{
  /** 模拟输入使用的指针下标。 */
  const val DEFAULT_POINTER = 0

  /**
   * 舞台坐标 → [POCScene.touchDown] / [POCScene.touchDragged] / [POCScene.touchUp] 接受的屏幕坐标。
   *
   * 输入的屏幕坐标与 `Core.input.mouse()` 一致（原点左下、y 向上），和 `viewport.project` 互逆；
   * `Scene.stageToScreenCoordinates` 会把 y 翻成左上原点，不能直接拿来喂给 `touchDown`
   * （那会让模拟点击落到上下镜像的位置，被模态对话框吞掉）。
   */
  private fun screenOf(scene: Scene, stage: Vec2, out: Vec2): Vec2 =
    scene.getViewport().project(out.set(stage))

  /**
   * 在 [element] 的中心模拟一次点击。
   *
   * 先让场景按屏幕坐标命中目标，走完整的 touchDown / touchUp；如果这一点上命中的不是
   * [element] 的子树（例如 `touchable = childrenOnly` 的表格，或元素被别的控件盖住），
   * 退回 [Element.fireClick]，直接触发它自己的点击监听。
   *
   * @return 场景报告事件被处理，或退回了 fireClick。
   */
  @JvmStatic
  @JvmOverloads
  fun click(
    element: Element,
    button: KeyCode = KeyCode.mouseLeft,
    pointer: Int = DEFAULT_POINTER,
  ): Boolean{
    val bounds = ElementBounds.stageBounds(element, Tmp.r1)
    return clickAt(element, bounds.width / 2f, bounds.height / 2f, button, pointer)
  }

  /**
   * 在 [element] 的**局部坐标** ([x], [y]) 处模拟一次点击。
   *
   * 用于必须点特定位置的控件（时间轴上的某个刻度、带左右按钮的长条等）。
   * 命中失败时同样退回 `fireClick`。
   */
  @JvmStatic
  @JvmOverloads
  fun clickAt(
    element: Element,
    x: Float,
    y: Float,
    button: KeyCode = KeyCode.mouseLeft,
    pointer: Int = DEFAULT_POINTER,
  ): Boolean{
    val scene = element.scene ?: return false
    val stage = element.localToStageCoordinates(Tmp.v1.set(x, y))
    val screen = screenOf(scene, stage, Tmp.v2)
    val screenX = Math.round(screen.x)
    val screenY = Math.round(screen.y)

    val hit = scene.hit(stage.x, stage.y, true)
    if(hit != null && hit.isDescendantOf(element)){
      val down = scene.touchDown(screenX, screenY, pointer, button)
      val up = scene.touchUp(screenX, screenY, pointer, button)
      if(down || up) return true
    }

    element.fireClick()
    return true
  }

  /**
   * 在 [element] 上模拟一次拖动：从局部坐标 ([fromX], [fromY]) 按下，分 [steps] 步移到
   * ([toX], [toY]) 后松开。
   *
   * 场景完全按玩家拖动的路径分发（touch focus 决定谁是接收者），所以滚动条、时间轴、
   * 自定义拖动控件都能用。
   *
   * @return 场景是否处理了按下事件。
   */
  @JvmStatic
  @JvmOverloads
  fun drag(
    element: Element,
    fromX: Float,
    fromY: Float,
    toX: Float,
    toY: Float,
    steps: Int = 1,
    pointer: Int = DEFAULT_POINTER,
  ): Boolean{
    val scene = element.scene ?: return false

    /** 元素局部坐标 → 输入事件用的屏幕坐标。 */
    fun screen(localX: Float, localY: Float): Vec2 =
      screenOf(scene, element.localToStageCoordinates(Tmp.v1.set(localX, localY)), Tmp.v2)

    val start = screen(fromX, fromY)
    val down = scene.touchDown(Math.round(start.x), Math.round(start.y), pointer, KeyCode.mouseLeft)
    if(!down) return false

    val count = Math.max(steps, 1)
    for(i in 1..count){
      val t = i.toFloat() / count
      val point = screen(Mathf.lerp(fromX, toX, t), Mathf.lerp(fromY, toY, t))
      scene.touchDragged(Math.round(point.x), Math.round(point.y), pointer)
    }

    val end = screen(toX, toY)
    scene.touchUp(Math.round(end.x), Math.round(end.y), pointer, KeyCode.mouseLeft)
    return true
  }

  /**
   * 把 [slider] 拖到 [percent]（0..1，按数值区间折算，视觉插值默认是线性的）。
   *
   * 从当前值所在位置按下，分 [steps] 步拖到目标位置后松开，等价于玩家拖动滑块；
   * 元素不在场景里时退化为直接 [ProgressBar.setValue]，仍然会触发 `moved` 监听。
   *
   * @return 值是否发生了变化。
   */
  @JvmStatic
  @JvmOverloads
  fun slide(
    slider: Slider,
    percent: Float,
    steps: Int = 1,
    pointer: Int = DEFAULT_POINTER,
  ): Boolean{
    val target = Mathf.clamp(percent)

    val scene = slider.scene
    if(scene == null){
      return slider.setValue(Mathf.lerp(slider.minValue, slider.maxValue, target))
    }

    val from = knobPoint(slider, Mathf.clamp(slider.percent), Tmp.v3)
    val to = knobPoint(slider, target, Tmp.v4)
    val before = slider.value

    drag(slider, from.x, from.y, to.x, to.y, steps, pointer)
    return slider.value != before
  }

  /** 目标百分比对应的滑块局部坐标（与 `Slider.calculatePositionAndValue` 同一套几何）。 */
  private fun knobPoint(slider: Slider, percent: Float, out: Vec2): Vec2{
    val style = slider.style
    val disabled = slider.isDisabled
    val knob: Drawable? = if(disabled && style.disabledKnob != null) style.disabledKnob else style.knob
    val background: Drawable? =
      if(disabled && style.disabledBackground != null) style.disabledBackground else style.background

    if(slider.isVertical){
      val height = slider.height - (background?.topHeight ?: 0f) - (background?.bottomHeight ?: 0f)
      val knobHeight = knob?.minHeight ?: 0f
      return out.set(
        slider.width / 2f,
        (background?.bottomHeight ?: 0f) + knobHeight / 2f + percent * (height - knobHeight),
      )
    }

    val width = slider.width - (background?.leftWidth ?: 0f) - (background?.rightWidth ?: 0f)
    val knobWidth = knob?.minWidth ?: 0f
    return out.set(
      (background?.leftWidth ?: 0f) + knobWidth / 2f + percent * (width - knobWidth),
      slider.height / 2f,
    )
  }
}
