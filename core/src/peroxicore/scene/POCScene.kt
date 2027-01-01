package peroxicore.scene

import arc.*
import arc.func.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.input.*
import arc.math.*
import arc.math.geom.*
import arc.scene.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*import arc.struct.*
import arc.util.*
import arc.util.pooling.*
import arc.util.pooling.Pool.*
import arc.util.viewport.*
import mindustry.graphics.*
import peroxicore.util.reflect.*

/** [SceneHook] 能收到的输入类型。 */
enum class SceneInputKind{
  touchDown,
  touchUp,
  touchDragged,
  mouseMoved,
  scrolled,
  keyDown,
  keyUp,
  keyTyped,
}

/**
 * 叠加在 [POCScene] 之上的扩展点。
 *
 * 与自行新建一个 [Scene] 或替换 [Core.scene] 不同，hook 与正常 UI 共用同一棵树：
 * touch focus、键盘/滚动焦点、样式、布局只有一份，不会出现两套场景状态互相打架。
 *
 * 回调成对出现，可以临时切换全局环境（例如 Ponder 把 `Vars.world` 换成演示世界）：
 * [beforeInput] 按注册顺序调用，[afterInput] 按相反顺序调用。
 * 注意环境切换作用于整棵场景树，所以 hook 只应在自己的 UI 独占输入时（如全屏模态对话框）激活。
 */
/**
 * 场景根上的触摸观察者：在 [POCScene.touchDown] 命中目标后、把事件交给目标前调用。
 *
 * 录制器用它记录玩家点击了哪个 UI 元素。
 */
fun interface SceneTouchObserver{
  fun touchDown(target: Element, stageX: Float, stageY: Float, pointer: Int, button: KeyCode)

  /** A pointer that went down on a notified target moved to ([stageX], [stageY]). */
  fun touchDragged(target: Element, stageX: Float, stageY: Float, pointer: Int) {}

  /** A pointer that went down on a notified target was released at ([stageX], [stageY]). */
  fun touchUp(target: Element, stageX: Float, stageY: Float, pointer: Int, button: KeyCode) {}
}

interface SceneHook{
  /** 当前是否生效。为 false 时该 hook 不参与任何回调。 */
  fun isActive(): Boolean = true

  /** 输入分发前调用。返回 false 表示该事件不再分发给后续 hook 与默认逻辑。 */
  fun beforeInput(kind: SceneInputKind): Boolean = true

  /** 输入分发后调用，与 [beforeInput] 成对（即使 [beforeInput] 提前中断也会调用）。 */
  fun afterInput(kind: SceneInputKind) {}
}

/**
 * [Scene] 的完整 Kotlin 移植，用来接管 [Core.scene]。
 *
 * 与 Java 版逐方法对应：公开 API 全部重写，原本 private 的字段与辅助函数也一并搬过来，
 * 只有 [root] 仍来自父类（Java 里是 final，无法自己新建）。因此行为不再受父类私有状态影响。
 *
 * 在不替换 [Core.scene] 的前提下扩展场景行为，用 [addHook] 注册 [SceneHook]。
 */
class POCScene : Scene{
  companion object{
    /**
     * 把 [Core.scene] 换成 [POCScene]。
     *
     * 必须在原生 Scene 已创建（客户端 UI 加载完成）之后调用；headless 或已替换时直接返回当前实例。
     * 迁移内容：viewport、四边 margin、actionsRequestRendering、root 子树、键盘/滚动焦点、已注册的默认样式，
     * 以及在输入处理器链中的**原位置**（场景必须继续排在 Mindustry 的 InputHandler 之前）。
     */
    @JvmStatic
    @Suppress("UNCHECKED_CAST")
    fun install(): POCScene{
      val old = Core.scene
      if(old is POCScene) return old

      val scene = POCScene()
      if(old != null){
        scene.setViewport(old.getViewport())
        scene.marginLeft = old.marginLeft
        scene.marginRight = old.marginRight
        scene.marginTop = old.marginTop
        scene.marginBottom = old.marginBottom
        scene.setActionsRequestRendering(old.getActionsRequestRendering())

        // 原生 Scene 把默认样式存在 private 字段里（Mindustry 由 Tex.loadStyles() 注册），要一并搬过来，
        // 否则替换后任何 Dialog()/BaseDialog() 的 getStyle() 都会抛异常。
        for(entry in accessFieldAny<Scene, ObjectMap<Class<*>, Any?>>("styleDefaults").get(old)){
          entry.value?.let { style -> scene.addStyle(entry.key as Class<Any>, style) }
        }

        // copy first: addChild reparents, which mutates the old root's child list
        old.getElements().toArray().forEach(scene::add)

        old.getKeyboardFocus()?.let(scene::setKeyboardFocus)
        old.getScrollFocus()?.let(scene::setScrollFocus)

        // 原位替换输入处理器：Scene 必须仍排在 InputHandler 之前，否则 HUD 点击会被世界输入抢走。
        val multiplexer = Core.input.inputMultiplexer
        val index = multiplexer.processors.indexOf(old, true)
        multiplexer.removeProcessor(old)
        if(index == -1) multiplexer.addProcessor(scene) else multiplexer.addProcessor(index, scene)
      }else{
        Core.input.addProcessor(scene)
      }

      Core.scene = scene
      scene.resize(Core.graphics.width, Core.graphics.height)
      return scene
    }
  }

  private val styleDefaults = ObjectMap<Class<*>, Any?>()
  private val tempCoords = Vec2()
  private val pointerOverActors = arrayOfNulls<Element>(20)
  private val pointerTouched = BooleanArray(20)
  private val pointerScreenX = IntArray(20)
  private val pointerScreenY = IntArray(20)
  private val touchFocuses = SnapshotSeq<TouchFocus>(true, 4, TouchFocus::class.java)
  /** 输入/更新扩展点，见 [SceneHook]。回调过程中允许增删（遍历用快照副本）。 */
  private val hooks = Seq<SceneHook>()
  private val touchObservers = Seq<SceneTouchObserver>()
  /** Hit element per pointer at touchDown, so drag/up are observed even without a touch focus. */
  private val observerTargets = arrayOfNulls<Element>(20)
  private val highlights = Seq<ElementHighlight>()
  private val clickIndicators = Seq<ElementClickIndicator>()
  private val keepOnTop = Seq<Element>()

  /**
   * 添加元素前的拦截器。返回 true 表示已处理（例如 Ponder 把全屏 Dialog 收进自己的 world）。
   */
  var addInterceptor: ((Element) -> Boolean)? = null

  private var viewportC: Viewport = object : ScreenViewport(){
    override fun calculateScissors(batchTransform: Mat, area: Rect, scissor: Rect){
      ScissorStack.calculateScissors(
        this.camera, this.screenX.toFloat(), this.screenY.toFloat(),
        this.screenWidth.toFloat(), this.screenHeight.toFloat(),
        batchTransform, area, scissor
      )
    }
  }
  private var mouseScreenX = 0
  private var mouseScreenY = 0
  private var mouseOverElement: Element? = null
  private var keyFocus: Element? = null
  private var scrollFocusElement: Element? = null
  private var actionsRender = true

  init{
    viewportC.update(Core.graphics.width, Core.graphics.height, true)
  }

  constructor() : super()

  constructor(viewport: Viewport) : this(){
    viewportC = viewport
  }

  @Suppress("UNCHECKED_CAST")
  override fun <T> getStyle(type: Class<T>): T{
    return (styleDefaults.get(type)
      ?: throw IllegalArgumentException("No default style for type: " + type.simpleName)) as T
  }

  /** 注册一个扩展点，同一实例重复注册是空操作。 */
  fun addHook(hook: SceneHook){
    if(hooks.any { it === hook }) return
    hooks.add(hook)
  }

  /** 移除扩展点。 */
  fun removeHook(hook: SceneHook): Boolean = hooks.remove(hook, true)

  /** 添加一个触摸观察者；重复添加同一实例是空操作。 */
  fun addTouchObserver(observer: SceneTouchObserver){
    if(touchObservers.any { it === observer }) return
    touchObservers.add(observer)
  }

  /** 移除触摸观察者。 */
  fun removeTouchObserver(observer: SceneTouchObserver): Boolean = touchObservers.remove(observer, true)

  /**
   * Keeps [element] as the topmost actor of the scene every frame.
   *
   * Dialogs and floating windows call `toFront()` when clicked or shown; without this a debug
   * panel could be covered by them.
   */
  fun addKeepOnTop(element: Element){
    if(keepOnTop.any { it === element }) return
    keepOnTop.add(element)
  }

  /** Stops keeping [element] on top. */
  fun removeKeepOnTop(element: Element){
    keepOnTop.remove(element, true)
  }

  /**
   * 给 [element] 加一次提醒式高亮：立即亮起，保持 [hold] 秒后在 [fade] 秒内淡出。
   *
   * 同一个元素重复调用只刷新计时，不会叠加出多份。高亮由本场景在 [act] 里推进、在 [draw]
   * 的最后统一渲染，所以即使元素被后来的 UI 盖住也能看见。
   *
   * [label] 非空时在元素旁显示说明框，并用引导线连到元素边缘；[labelSide] 指定方向
   * （[Align] 的 `top` / `bottom` / `left` / `right`，其余如默认的 [Align.center] 自动挑边），
   * [showBox] 为 false 时只显示标签与引导线。
   */
  @JvmOverloads
  fun highlight(
    element: Element,
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    thickness: Float = 2f,
    interp: Interp = Interp.smooth,
    onFinish: (() -> Unit)? = null,
    label: String? = null,
    labelSide: Int = Align.center,
    showBox: Boolean = true,
  ): ElementHighlight{
    val existing = findHighlight(element)
    if(existing != null){
      existing.elapsed = 0f
      existing.color.set(color)
      existing.hold = hold
      existing.fade = fade
      existing.thickness = thickness
      existing.interp = interp
      existing.label = label
      existing.labelSide = labelSide
      existing.showBox = showBox
      if(onFinish != null) existing.onFinish(onFinish)
      return existing
    }
    val highlight = ElementHighlight(element, Color(color), thickness, hold, fade, interp, label, labelSide, showBox)
    if(onFinish != null) highlight.onFinish(onFinish)
    highlights.add(highlight)
    return highlight
  }

  /**
   * 给 [element] 显示一条带引导线的说明标签（不描元素框）。
   *
   * 等价于 `highlight(element, label = label, labelSide = side, showBox = false)`。
   */
  @JvmOverloads
  fun label(
    element: Element,
    label: String,
    color: Color = Pal.accent,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    side: Int = Align.center,
    interp: Interp = Interp.smooth,
    onFinish: (() -> Unit)? = null,
  ): ElementHighlight =
    highlight(element, color, hold, fade, interp = interp, onFinish = onFinish, label = label, labelSide = side, showBox = false)

  /** 正在高亮的 [element]，没有则返回 null。 */
  fun findHighlight(element: Element): ElementHighlight? = highlights.find { it.element === element }

  /** 提前结束某个元素的高亮（立刻消失，不播完淡出）。 */
  fun clearHighlight(element: Element): Boolean{
    val highlight = findHighlight(element) ?: return false
    highlight.notifyFinished()
    return highlights.remove(highlight, true)
  }

  /** 结束所有高亮。 */
  fun clearHighlights(){
    for(highlight in highlights) highlight.notifyFinished()
    highlights.clear()
  }

  /**
   * 给 [element] 播放一次"点击指示"动画：在元素上画 `ponder/click` 点击贴图，
   * 瞬间亮起、保持 [hold] 秒后在 [fade] 秒内淡出。
   *
   * 语义与 [highlight] 一致（同一元素重复调用只刷新计时，不叠加；元素移动时贴图跟随；
   * 由本场景在 [act] 里推进、在 [draw] 的最后统一渲染），返回的 [ElementClickIndicator]
   * 与高亮一样支持 `onFinish`。
   *
   * [anchor] 决定贴图在元素边界内的方位（[Align] 位标志）：`Align.center`（默认）/ `Align.top` /
   * `Align.bottom` / `Align.left` / `Align.right` / `Align.topLeft` / `Align.topRight` /
   * `Align.bottomLeft` / `Align.bottomRight`。
   */
  @JvmOverloads
  fun clickIndicator(
    element: Element,
    hold: Float = 0.12f,
    fade: Float = 0.9f,
    size: Float = 48f,
    anchor: Int = Align.center,
    color: Color = Pal.accent,
    interp: Interp = Interp.smooth,
    onFinish: (() -> Unit)? = null,
  ): ElementClickIndicator{
    val existing = findClickIndicator(element)
    if(existing != null){
      existing.elapsed = 0f
      existing.hold = hold
      existing.fade = fade
      existing.size = size
      existing.anchor = anchor
      existing.color.set(color)
      existing.interp = interp
      if(onFinish != null) existing.onFinish(onFinish)
      return existing
    }
    val indicator = ElementClickIndicator(element, hold, fade, size, anchor, Color(color), interp)
    if(onFinish != null) indicator.onFinish(onFinish)
    clickIndicators.add(indicator)
    return indicator
  }

  /** 正在播放点击指示的 [element]，没有则返回 null。 */
  fun findClickIndicator(element: Element): ElementClickIndicator? =
    clickIndicators.find { it.element === element }

  /** 提前结束某个元素的点击指示（立刻消失，不播完淡出）。 */
  fun clearClickIndicator(element: Element): Boolean{
    val indicator = findClickIndicator(element) ?: return false
    indicator.notifyFinished()
    return clickIndicators.remove(indicator, true)
  }

  /** 结束所有点击指示。 */
  fun clearClickIndicators(){
    for(indicator in clickIndicators) indicator.notifyFinished()
    clickIndicators.clear()
  }

  /**
   * 模拟点击 [element]，走真实输入链路（见 [ElementInteraction.click]）。
   *
   * @return 事件被处理（或在无法命中时退回了 `fireClick`）。
   */
  @JvmOverloads
  fun click(
    element: Element,
    button: KeyCode = KeyCode.mouseLeft,
    pointer: Int = ElementInteraction.DEFAULT_POINTER,
  ): Boolean = ElementInteraction.click(element, button, pointer)

  /**
   * 模拟把 [slider] 拖到 [percent]（0..1），见 [ElementInteraction.slide]。
   *
   * @return 值是否发生了变化。
   */
  @JvmOverloads
  fun slide(
    slider: Slider,
    percent: Float,
    steps: Int = 1,
    pointer: Int = ElementInteraction.DEFAULT_POINTER,
  ): Boolean = ElementInteraction.slide(slider, percent, steps, pointer)

  /**
   * 把一次输入分发包进 hook 环境。
   *
   * 某个 hook 的 [SceneHook.beforeInput] 返回 false 时不再分发（直接返回 false），
   * 但 [SceneHook.afterInput] 仍会对已进入的 hook 逆序调用。
   */
  private inline fun withInput(kind: SceneInputKind, dispatch: () -> Boolean): Boolean{
    val entered = ArrayList<SceneHook>(hooks.size)
    var proceed = true
    try{
      for(hook in hooks){
        if(!hook.isActive()) continue
        entered.add(hook)
        if(!hook.beforeInput(kind)){
          proceed = false
          break
        }
      }
      return if(proceed) dispatch() else false
    }finally{
      for(i in entered.size - 1 downTo 0) entered[i].afterInput(kind)
    }
  }

  override fun <T> hasStyle(type: Class<T>): Boolean{
    return styleDefaults.containsKey(type)
  }

  override fun <T> addStyle(type: Class<T>, style: T){
    styleDefaults.put(type, style)
  }

  override fun registerStyles(type: Class<*>){
    for(field in type.fields){
      if(!field.name.startsWith("default")) continue
      @Suppress("UNCHECKED_CAST")
      addStyle(field.type as Class<Any>, Reflect.get<Any>(field))
    }
  }

  override fun registerStyles(obj: Any){
    for(field in obj.javaClass.fields){
      if(!field.name.startsWith("default")) continue
      @Suppress("UNCHECKED_CAST")
      addStyle(field.type as Class<Any>, Reflect.get<Any>(obj, field))
    }
  }

  override fun getHoverElement(): Element?{
    return mouseOverElement
  }

  override fun hasField(): Boolean{
    return getKeyboardFocus() is TextField
  }

  override fun hasMouse(): Boolean{
    return getHoverElement() != null
  }

  override fun hasMouse(mousex: Float, mousey: Float): Boolean{
    return hit(mousex, mousey, true) != null
  }

  /**
   * 是否存在「会吃输入」的对话框。
   *
   * 只有**模态** Dialog 才算：Mindustry 用这个值来停掉世界的建造、选择、缩放、指挥等操作，
   * 而非模态的浮动窗口（例如 [[peroxicore.ui.PMobileDialog]]）本来就该让玩家继续玩，
   * 哪怕焦点正落在窗口里的输入框上也一样。
   */
  override fun hasDialog(): Boolean{
    return dialogOf(getScrollFocus())?.isModal == true ||
      dialogOf(getKeyboardFocus())?.isModal == true
  }

  /** 焦点元素自己或其祖先里最近的 [Dialog]。 */
  private fun dialogOf(element: Element?): Dialog?{
    var current = element
    while(current != null){
      if(current is Dialog) return current
      current = current.parent
    }
    return null
  }

  override fun hasKeyboard(): Boolean{
    return getKeyboardFocus() != null
  }

  override fun hasScroll(): Boolean{
    return getScrollFocus() != null
  }

  override fun getDialog(): Dialog?{
    val keyboard = dialogOf(getKeyboardFocus())
    if(keyboard != null) return keyboard
    return dialogOf(getScrollFocus())
  }

  override fun draw(){
    val camera = getCamera()
    camera.update()

    if(root.visible){
      Draw.proj(camera)
      root.draw()
      Draw.flush()
    }

    // 统一在最后画：高亮是舞台空间的框，理应压在所有界面元素之上。
    // 注意这里不重置投影——`root.draw()` 之后批次仍是场景的舞台投影，正好直接拿来用。
    drawHighlights()
    drawClickIndicators()
    Draw.flush()
  }

  /** 推进所有高亮并丢掉已播完的；每帧一次。 */
  private fun updateHighlights(delta: Float){
    if(highlights.isEmpty) return
    for(i in highlights.size - 1 downTo 0){
      val highlight = highlights[i]
      highlight.update(delta)
      if(highlight.finished){
        highlight.notifyFinished()
        highlights.remove(i)
      }
    }
  }

  /** 推进所有点击指示并丢掉已播完的；每帧一次。 */
  private fun updateClickIndicators(delta: Float){
    if(clickIndicators.isEmpty) return
    for(i in clickIndicators.size - 1 downTo 0){
      val indicator = clickIndicators[i]
      indicator.update(delta)
      if(indicator.finished){
        indicator.notifyFinished()
        clickIndicators.remove(i)
      }
    }
  }

  /**
   * 在 UI 之上统一渲染高亮。
   *
   * `UI.update` 里先 `act` 再 `draw`，所以这里是全场景的最后一步：批次投影仍是舞台坐标、
   * 变换已由 `root.draw()` 归位，可以直接按舞台坐标描框，框总能盖在其他界面元素之上。
   * 元素若已被移出场景就跳过，不影响自己的计时。
   */
  private fun drawHighlights(){
    if(highlights.isEmpty) return
    for(i in 0 until highlights.size){
      highlights[i].draw()
    }
  }

  /** 在 UI 之上统一渲染点击指示贴图（画在普通高亮之后，压在最上面）。 */
  private fun drawClickIndicators(){
    if(clickIndicators.isEmpty) return
    for(i in 0 until clickIndicators.size){
      clickIndicators[i].draw()
    }
  }

  override fun act(){
    act(Core.graphics.deltaTime)
  }

  override fun act(delta: Float){
    root.setBounds(marginLeft, marginBottom, getWidth() - marginLeft - marginRight, getHeight() - marginBottom - marginTop)

    // Update over actors. Done in act() because actors may change position, which can fire enter/exit without an input event.
    for(pointer in pointerOverActors.indices){
      val overLast = pointerOverActors[pointer]
      // Check if pointer is gone.
      if(!pointerTouched[pointer]){
        if(overLast != null){
          pointerOverActors[pointer] = null
          screenToStageCoordinates(tempCoords.set(pointerScreenX[pointer].toFloat(), pointerScreenY[pointer].toFloat()))
          // Exit over last.
          val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
          event.type = InputEvent.InputEventType.exit
          event.stageX = tempCoords.x
          event.stageY = tempCoords.y
          event.relatedActor = overLast
          event.pointer = pointer
          overLast.fire(event)
          Pools.free(event)
        }
        continue
      }
      // Update over actor for the pointer.
      pointerOverActors[pointer] = fireEnterAndExit(overLast, pointerScreenX[pointer], pointerScreenY[pointer], pointer)
    }
    // Update over element for the mouse on the desktop.
    if(Core.app.isDesktop || Core.app.isWeb){
      mouseOverElement = fireEnterAndExit(mouseOverElement, mouseScreenX, mouseScreenY, -1)
    }else{
      mouseOverElement = hit(mouseScreenX.toFloat(), mouseScreenY.toFloat(), true)
    }

    val scroll = getScrollFocus()
    if(scroll != null && (!scroll.visible || scroll.scene == null)) scrollFocusElement = null
    val keyboard = getKeyboardFocus()
    if(keyboard != null && (!keyboard.visible || keyboard.scene == null)) keyFocus = null

    var curr = getScrollFocus()
    while(curr != null && curr.parent != null){
      if(!curr.visible){
        scrollFocusElement = null
        break
      }
      curr = curr.parent
    }

    root.act(delta)
    updateHighlights(delta)
    updateClickIndicators(delta)
    for(i in 0 until keepOnTop.size){
      val element = keepOnTop[i]
      val parent = element.parent ?: continue
      if(element.visible && parent.children.size > 0 && parent.children.peek() !== element) element.toFront()
    }
  }

  override fun find(name: String): Element?{
    return root.find<Element>(name)
  }

  override fun findVisible(name: String): Element?{
    return root.findVisible<Element>(name)
  }

  override fun find(pred: Boolf<Element>): Element?{
    return root.find<Element>(pred)
  }

  override fun table(): Table{
    val table = Table()
    table.setFillParent(true)
    add(table)
    return table
  }

  override fun table(cons: Cons<Table>): Table{
    val table = Table()
    table.setFillParent(true)
    add(table)
    cons.get(table)
    return table
  }

  override fun table(style: Drawable?, cons: Cons<Table>): Table{
    val table = Table(style)
    table.setFillParent(true)
    add(table)
    cons.get(table)
    return table
  }

  private fun fireEnterAndExit(overLast: Element?, screenX: Int, screenY: Int, pointer: Int): Element?{
    // Find the actor under the point.
    screenToStageCoordinates(tempCoords.set(screenX.toFloat(), screenY.toFloat()))
    val over = hit(tempCoords.x, tempCoords.y, true)
    if(over === overLast) return overLast

    // Exit overLast.
    if(overLast != null){
      val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
      event.stageX = tempCoords.x
      event.stageY = tempCoords.y
      event.pointer = pointer
      event.type = InputEvent.InputEventType.exit
      event.relatedActor = over
      overLast.fire(event)
      Pools.free(event)
    }
    // Enter over.
    if(over != null){
      val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
      event.stageX = tempCoords.x
      event.stageY = tempCoords.y
      event.pointer = pointer
      event.type = InputEvent.InputEventType.enter
      event.relatedActor = overLast
      over.fire(event)
      Pools.free(event)
    }
    return over
  }

  override fun touchDown(screenX: Int, screenY: Int, pointer: Int, button: KeyCode): Boolean =
    withInput(SceneInputKind.touchDown) { touchDownInternal(screenX, screenY, pointer, button) }

  private fun touchDownInternal(screenX: Int, screenY: Int, pointer: Int, button: KeyCode): Boolean{
    if(!isInsideViewport(screenX, screenY)) return false

    pointerTouched[pointer] = true
    pointerScreenX[pointer] = screenX
    pointerScreenY[pointer] = screenY

    screenToStageCoordinates(tempCoords.set(screenX.toFloat(), screenY.toFloat()))

    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.touchDown
    event.stageX = tempCoords.x
    event.stageY = tempCoords.y
    event.pointer = pointer
    event.keyCode = button

    val target = hit(tempCoords.x, tempCoords.y, true)
    if(target != null){
      if(touchObservers.size > 0){
        observerTargets[pointer] = target
        for(i in 0 until touchObservers.size) touchObservers[i].touchDown(target, tempCoords.x, tempCoords.y, pointer, button)
      }
      target.fire(event)
    }else{
      if(root.touchable == Touchable.enabled) root.fire(event)
    }

    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun touchDragged(screenX: Int, screenY: Int, pointer: Int): Boolean =
    withInput(SceneInputKind.touchDragged) { touchDraggedInternal(screenX, screenY, pointer) }

  private fun touchDraggedInternal(screenX: Int, screenY: Int, pointer: Int): Boolean{
    pointerScreenX[pointer] = screenX
    pointerScreenY[pointer] = screenY
    mouseScreenX = screenX
    mouseScreenY = screenY

    screenToStageCoordinates(tempCoords.set(screenX.toFloat(), screenY.toFloat()))

    if(touchFocuses.size == 0){
      // The bottom element declined touchDown (a canvas fill pass, a passive label, ...), so no
      // touch focus exists; still forward the movement to observers watching the hit element.
      val target = observerTargets[pointer]
      if(target != null){
        for(i in 0 until touchObservers.size) touchObservers[i].touchDragged(target, tempCoords.x, tempCoords.y, pointer)
      }
      return false
    }

    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.touchDragged
    event.stageX = tempCoords.x
    event.stageY = tempCoords.y
    event.pointer = pointer

    val focuses = touchFocuses.begin()
    val notified = HashSet<Int>()
    for(i in 0 until touchFocuses.size){
      val focus = focuses[i]
      if(focus.pointer != pointer) continue
      if(!touchFocuses.contains(focus, true)) continue // Touch focus already gone.
      event.targetActor = focus.target
      event.listenerActor = focus.listenerActor
      val target = focus.target
      if(target != null && touchObservers.size > 0 && notified.add(pointer)){
        for(j in 0 until touchObservers.size) touchObservers[j].touchDragged(target, tempCoords.x, tempCoords.y, pointer)
      }
      if(focus.listener?.handle(event) == true) event.handle()
    }
    touchFocuses.end()

    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun touchUp(screenX: Int, screenY: Int, pointer: Int, button: KeyCode): Boolean =
    withInput(SceneInputKind.touchUp) { touchUpInternal(screenX, screenY, pointer, button) }

  private fun touchUpInternal(screenX: Int, screenY: Int, pointer: Int, button: KeyCode): Boolean{
    pointerTouched[pointer] = false
    pointerScreenX[pointer] = screenX
    pointerScreenY[pointer] = screenY

    val hitTarget = observerTargets[pointer].also { observerTargets[pointer] = null }

    if(touchFocuses.size == 0){
      if(hitTarget != null){
        for(i in 0 until touchObservers.size) touchObservers[i].touchUp(hitTarget, tempCoords.x, tempCoords.y, pointer, button)
      }
      return false
    }

    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.touchUp
    event.stageX = tempCoords.x
    event.stageY = tempCoords.y
    event.pointer = pointer
    event.keyCode = button

    val focuses = touchFocuses.begin()
    val notified = HashSet<Int>()
    for(i in 0 until touchFocuses.size){
      val focus = focuses[i]
      if(focus.pointer != pointer || focus.button != button) continue
      if(!touchFocuses.remove(focus, true)) continue // Touch focus already gone.
      event.targetActor = focus.target
      event.listenerActor = focus.listenerActor
      val target = focus.target
      if(target != null && touchObservers.size > 0 && notified.add(pointer)){
        for(j in 0 until touchObservers.size) touchObservers[j].touchUp(target, tempCoords.x, tempCoords.y, pointer, button)
      }
      if(focus.listener?.handle(event) == true) event.handle()
      Pools.free(focus)
    }
    touchFocuses.end()

    if(notified.isEmpty() && hitTarget != null){
      for(i in 0 until touchObservers.size) touchObservers[i].touchUp(hitTarget, tempCoords.x, tempCoords.y, pointer, button)
    }

    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun mouseMoved(screenX: Int, screenY: Int): Boolean =
    withInput(SceneInputKind.mouseMoved) { mouseMovedInternal(screenX, screenY) }

  private fun mouseMovedInternal(screenX: Int, screenY: Int): Boolean{
    if(!isInsideViewport(screenX, screenY)) return false

    mouseScreenX = screenX
    mouseScreenY = screenY

    screenToStageCoordinates(tempCoords.set(screenX.toFloat(), screenY.toFloat()))

    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.mouseMoved
    event.stageX = tempCoords.x
    event.stageY = tempCoords.y

    val target = hit(tempCoords.x, tempCoords.y, true) ?: root

    target.fire(event)
    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun scrolled(amountX: Float, amountY: Float): Boolean =
    withInput(SceneInputKind.scrolled) { scrolledInternal(amountX, amountY) }

  private fun scrolledInternal(amountX: Float, amountY: Float): Boolean{
    val target = getScrollFocus() ?: root

    screenToStageCoordinates(tempCoords.set(mouseScreenX.toFloat(), mouseScreenY.toFloat()))

    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.scrolled
    event.scrollAmountX = amountX
    event.scrollAmountY = amountY
    event.stageX = tempCoords.x
    event.stageY = tempCoords.y
    target.fire(event)
    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun keyDown(keyCode: KeyCode): Boolean = withInput(SceneInputKind.keyDown) { keyDownInternal(keyCode) }

  private fun keyDownInternal(keyCode: KeyCode): Boolean{
    val target = getKeyboardFocus() ?: root
    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.keyDown
    event.keyCode = keyCode
    target.fire(event)
    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun keyUp(keyCode: KeyCode): Boolean = withInput(SceneInputKind.keyUp) { keyUpInternal(keyCode) }

  private fun keyUpInternal(keyCode: KeyCode): Boolean{
    val target = getKeyboardFocus() ?: root
    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.keyUp
    event.keyCode = keyCode
    target.fire(event)
    val handled = event.handled
    Pools.free(event)
    return handled
  }

  override fun keyTyped(character: Char): Boolean = withInput(SceneInputKind.keyTyped) { keyTypedInternal(character) }

  private fun keyTypedInternal(character: Char): Boolean{
    val target = getKeyboardFocus() ?: root
    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.keyTyped
    event.character = character
    target.fire(event)
    val handled = event.handled
    Pools.free(event)
    return handled
  }

  /** Adds the listener to be notified for all touchDragged and touchUp events for the specified pointer and button. */
  override fun addTouchFocus(listener: EventListener, listenerActor: Element, target: Element, pointer: Int, button: KeyCode){
    val focus = Pools.obtain(TouchFocus::class.java) { TouchFocus() }
    focus.listenerActor = listenerActor
    focus.target = target
    focus.listener = listener
    focus.pointer = pointer
    focus.button = button
    touchFocuses.add(focus)
  }

  /**
   * Removes the listener from being notified for all touchDragged and touchUp events for the specified pointer and button. Note
   * the listener may never receive a touchUp event if this method is used.
   */
  override fun removeTouchFocus(listener: EventListener, listenerActor: Element, target: Element, pointer: Int, button: KeyCode){
    for(i in touchFocuses.size - 1 downTo 0){
      val focus = touchFocuses.get(i)
      if(focus.listener === listener && focus.listenerActor === listenerActor && focus.target === target
        && focus.pointer == pointer && focus.button == button){
        touchFocuses.remove(i)
        Pools.free(focus)
      }
    }
  }

  /** Cancels touch focus for the specified actor. */
  override fun cancelTouchFocus(actor: Element){
    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.touchUp
    event.stageX = Integer.MIN_VALUE.toFloat()
    event.stageY = Integer.MIN_VALUE.toFloat()

    // Cancel all current touch focuses for the specified listener, allowing for concurrent modification, and never cancel the
    // same focus twice.
    val items = touchFocuses.begin()
    for(i in 0 until touchFocuses.size){
      val focus = items[i]
      if(focus.listenerActor !== actor) continue
      if(!touchFocuses.remove(focus, true)) continue // Touch focus already gone.
      event.targetActor = focus.target
      event.listenerActor = focus.listenerActor
      event.pointer = focus.pointer
      event.keyCode = focus.button
      focus.listener?.handle(event)
      // Cannot return TouchFocus to pool, as it may still be in use (eg if cancelTouchFocus is called from touchDragged).
    }
    touchFocuses.end()

    Pools.free(event)
  }

  /**
   * Sends a touchUp event to all listeners that are registered to receive touchDragged and touchUp events and removes their
   * touch focus. This method removes all touch focus listeners, but sends a touchUp event so that the state of the listeners
   * remains consistent (listeners typically expect to receive touchUp eventually). The location of the touchUp is
   * Integer#MIN_VALUE. Listeners can use [InputEvent.isTouchFocusCancel] to ignore this event if needed.
   */
  override fun cancelTouchFocus(){
    cancelTouchFocusExcept(null, null)
  }

  /** Cancels touch focus for all listeners except the specified listener. */
  override fun cancelTouchFocusExcept(exceptListener: EventListener?, exceptActor: Element?){
    val event = Pools.obtain(InputEvent::class.java) { InputEvent() }
    event.type = InputEvent.InputEventType.touchUp
    event.stageX = Integer.MIN_VALUE.toFloat()
    event.stageY = Integer.MIN_VALUE.toFloat()

    // Cancel all current touch focuses except for the specified listener, allowing for concurrent modification, and never
    // cancel the same focus twice.
    val items = touchFocuses.begin()
    for(i in 0 until touchFocuses.size){
      val focus = items[i]
      if(focus.listener === exceptListener && focus.listenerActor === exceptActor) continue
      if(!touchFocuses.remove(focus, true)) continue // Touch focus already gone.
      event.targetActor = focus.target
      event.listenerActor = focus.listenerActor
      event.pointer = focus.pointer
      event.keyCode = focus.button
      focus.listener?.handle(event)
      // Cannot return TouchFocus to pool, as it may still be in use (eg if cancelTouchFocus is called from touchDragged).
    }
    touchFocuses.end()

    Pools.free(event)
  }

  /** Adds an actor to the root of the scene. */
  override fun add(actor: Element){
    if(addInterceptor?.invoke(actor) == true) return
    root.addChild(actor)
  }

  /** Adds an action to the root of the scene. */
  override fun addAction(action: Action){
    root.addAction(action)
  }

  /** Returns the root's child elements. */
  override fun getElements(): Seq<Element>{
    return root.getChildren()
  }

  /** Adds a listener to the root. */
  override fun addListener(listener: EventListener): Boolean{
    return root.addListener(listener)
  }

  /** Removes a listener from the root. */
  override fun removeListener(listener: EventListener): Boolean{
    return root.removeListener(listener)
  }

  /** Adds a capture listener to the root. */
  override fun addCaptureListener(listener: EventListener): Boolean{
    return root.addCaptureListener(listener)
  }

  /** Removes a capture listener from the root. */
  override fun removeCaptureListener(listener: EventListener): Boolean{
    return root.removeCaptureListener(listener)
  }

  /** Removes the root's children, actions, and listeners. */
  override fun clear(){
    unfocusAll()
    clearHighlights()
    clearClickIndicators()
    root.clear()
  }

  /** Removes the touch, keyboard, and scroll focused actors. */
  override fun unfocusAll(){
    setScrollFocus(null)
    setKeyboardFocus(null)
    cancelTouchFocus()
  }

  /** Removes the touch, keyboard, and scroll focus for the specified actor and any descendants. */
  override fun unfocus(actor: Element){
    cancelTouchFocus(actor)
    val scroll = getScrollFocus()
    if(scroll != null && scroll.isDescendantOf(actor)) setScrollFocus(null)
    val keyboard = getKeyboardFocus()
    if(keyboard != null && keyboard.isDescendantOf(actor)) setKeyboardFocus(null)
  }

  override fun setKeyboardFocus(actor: Element?): Boolean{
    if(getKeyboardFocus() === actor) return true

    val event = Pools.obtain(FocusListener.FocusEvent::class.java) { FocusListener.FocusEvent() }
    event.type = FocusListener.FocusEvent.Type.keyboard
    val oldKeyboardFocus = getKeyboardFocus()
    if(oldKeyboardFocus != null){
      event.focused = false
      event.relatedActor = actor
      oldKeyboardFocus.fire(event)
    }
    var success = !event.cancelled
    if(success){
      keyFocus = actor
      if(actor != null){
        event.focused = true
        event.relatedActor = oldKeyboardFocus
        actor.fire(event)
        success = !event.cancelled
        if(!success) setKeyboardFocus(oldKeyboardFocus)
      }
    }
    Pools.free(event)
    return success
  }

  override fun getKeyboardFocus(): Element?{
    return keyFocus
  }

  override fun setScrollFocus(actor: Element?): Boolean{
    if(getScrollFocus() === actor) return true

    val event = Pools.obtain(FocusListener.FocusEvent::class.java) { FocusListener.FocusEvent() }
    event.type = FocusListener.FocusEvent.Type.scroll
    val oldScrollFocus = getScrollFocus()
    if(oldScrollFocus != null){
      event.focused = false
      event.relatedActor = actor
      oldScrollFocus.fire(event)
    }
    var success = !event.cancelled
    if(success){
      scrollFocusElement = actor
      if(actor != null){
        event.focused = true
        event.relatedActor = oldScrollFocus
        actor.fire(event)
        success = !event.cancelled
        if(!success) setScrollFocus(oldScrollFocus)
      }
    }
    Pools.free(event)
    return success
  }

  override fun getScrollFocus(): Element?{
    return scrollFocusElement
  }

  override fun getViewport(): Viewport{
    return viewportC
  }

  override fun setViewport(viewport: Viewport){
    viewportC = viewport
  }

  /** The viewport's world width. */
  override fun getWidth(): Float{
    return getViewport().worldWidth
  }

  /** The viewport's world height. */
  override fun getHeight(): Float{
    return getViewport().worldHeight
  }

  /** The viewport's camera. */
  override fun getCamera(): Camera{
    return getViewport().camera
  }

  /**
   * Returns the [Element] at the specified location in stage coordinates. Hit testing is performed in the order the actors
   * were inserted into the scene, last inserted actors being tested first. To get stage coordinates from screen coordinates,
   * use [screenToStageCoordinates].
   * @param touchable If true, the hit detection will respect the touchability.
   * @return May be null if no actor was hit.
   */
  override fun hit(stageX: Float, stageY: Float, touchable: Boolean): Element?{
    root.parentToLocalCoordinates(tempCoords.set(stageX, stageY))
    return root.hit(tempCoords.x, tempCoords.y, touchable)
  }

  /** Transforms the screen coordinates to stage coordinates. */
  override fun screenToStageCoordinates(screenCoords: Vec2): Vec2{
    getViewport().unproject(screenCoords)
    return screenCoords
  }

  /** Transforms the stage coordinates to screen coordinates. */
  override fun stageToScreenCoordinates(stageCoords: Vec2): Vec2{
    getViewport().project(stageCoords)
    stageCoords.y = getViewport().screenHeight - stageCoords.y
    return stageCoords
  }

  /**
   * Transforms the coordinates to screen coordinates. The coordinates can be anywhere in the scene since the transform matrix
   * describes how to convert them.
   */
  override fun toScreenCoordinates(coords: Vec2, transformMatrix: Mat): Vec2{
    return getViewport().toScreenCoordinates(coords, transformMatrix)
  }

  /** Calculates window scissor coordinates from local coordinates using the batch's current transformation matrix. */
  override fun calculateScissors(localRect: Rect, scissorRect: Rect){
    val transformMatrix = Draw.trans()
    getViewport().calculateScissors(transformMatrix, localRect, scissorRect)
  }

  override fun getActionsRequestRendering(): Boolean{
    return actionsRender
  }

  /**
   * If true, any actions executed during a call to [act] will result in a call to [Graphics.requestRendering].
   * Widgets that animate or otherwise require additional rendering may check this setting before calling
   * [Graphics.requestRendering]. Default is true.
   */
  override fun setActionsRequestRendering(actionsRequestRendering: Boolean){
    actionsRender = actionsRequestRendering
  }

  /** Check if screen coordinates are inside the viewport's screen area. */
  protected override fun isInsideViewport(screenX: Int, screenY: Int): Boolean{
    val x0 = getViewport().screenX
    val x1 = x0 + getViewport().screenWidth
    val y0 = getViewport().screenY
    val y1 = y0 + getViewport().screenHeight
    val sy = Core.graphics.height - screenY
    return screenX >= x0 && screenX < x1 && sy >= y0 && sy < y1
  }

  /** Updates the viewport. */
  override fun resize(width: Int, height: Int){
    getViewport().update(width, height, true)
  }

  /** Internal class for managing touch focus. */
  private class TouchFocus : Poolable{
    var listener: EventListener? = null
    var listenerActor: Element? = null
    var target: Element? = null
    var pointer = 0
    var button: KeyCode? = null

    override fun reset(){
      listenerActor = null
      listener = null
      target = null
    }
  }
}
