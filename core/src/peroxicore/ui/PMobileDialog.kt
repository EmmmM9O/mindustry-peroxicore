package peroxicore.ui

import arc.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.input.*
import arc.math.*
import arc.math.geom.*
import arc.scene.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.Button.*
import arc.scene.ui.ImageButton.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import kotlin.math.*

/**
 * 移动端风格的浮动弹窗。
 *
 * - 标题栏左右各有一个拖动按钮，都可以移动窗口；右上角还有全屏切换与隐藏按钮。
 * - 内容四周留出一圈握把带：左右上下各一条长握把，四个角各一个小方块，按住拖动即可缩放。
 * - 默认**非模态**：只在窗口自己占据的矩形里拦截输入，外面照常操作游戏，也不会抢键盘焦点
 *   （否则 Mindustry 会把整个场景当成「有对话框」而锁死世界输入）。
 * - 隐藏时自动退出全屏；屏幕旋转后重新夹回可视区域。
 *
 * 内容加到 [cont]，底部按钮加到 [buttons]，标题仍是构造参数。
 *
 * ```kotlin
 * PMobileDialog("设置").apply {
 *   cont.add("hello").grow()
 *   show()
 * }
 * ```
 *
 * 需要遮罩 + 独占输入的旧式行为时调用 `setModal(true)`。
 */
open class PMobileDialog @JvmOverloads constructor(
  dialogTitle: String = "",
  dialogStyle: DialogStyle? = null,
) : Dialog(dialogTitle, dialogStyle ?: Core.scene.getStyle(DialogStyle::class.java)) {

  /**
   * 握把带（= 内容四周的内缩量）的粗细，未缩放单位。
   *
   * 内容与握把各自占据这条带的一半之外的空间，所以标题行、四边握把不会互相压住。
   */
  var handleThickness = 27f
    set(value) {
      field = value
      applyInsets()
      updateHandles()
      invalidate()
    }

  /** 四角握把的边长，未缩放单位；比边握把粗，方便用拇指抓住角。 */
  var cornerSize = 39f
    set(value) {
      field = value
      applyInsets()
      updateHandles()
      invalidate()
    }

  /** 握把未激活时的颜色。 */
  var gripColor: Color = Pal.accent

  /** 握把悬停 / 按下时的颜色。 */
  var activeGripColor: Color = Color.white

  /** 缩放时允许的最小宽度。 */
  var minDialogWidth = Scl.scl(160f)

  /** 缩放时允许的最小高度。 */
  var minDialogHeight = Scl.scl(120f)

  /**
   * A dialog laid out from its content would otherwise report its children's minimum size and the
   * parent Table can stretch it back after a shrink, making the frame disagree with the handled
   * bounds. Floating windows are sized by [width]/[height] alone.
   */
  override fun getMinWidth(): Float = 0f

  override fun getMinHeight(): Float = 0f

  /** 标题栏按钮边长，未缩放单位。 */
  var headerButtonSize = 51f

  /** 显示时是否按内容重新计算尺寸；默认保留构造时设定的尺寸。 */
  var packOnShow = false

  /** 当前是否处于全屏。 */
  var fullscreen = false
    private set

  private val savedBounds = Rect()

  /** 标题栏最左侧的拖动按钮（与右上角那组分开，左右都能拖）。 */
  val leftDragButton = headerIconButton(Icon.move)

  /** 标题栏上的拖动按钮（右起第一个）。 */
  val dragButton = headerIconButton(Icon.move)

  /** 右上角的全屏切换按钮。 */
  val fullscreenButton = toggleHeaderIconButton(Icon.resize, Icon.exit)

  /** 最右侧的隐藏按钮，点击即关闭窗口。 */
  val hideButton = headerIconButton(Icon.cancel)

  private val leftHandle = ResizeHandle(Align.left)
  private val rightHandle = ResizeHandle(Align.right)
  private val bottomHandle = ResizeHandle(Align.bottom)
  private val topHandle = ResizeHandle(Align.top)

  private val topLeftHandle = ResizeHandle(Align.topLeft)
  private val topRightHandle = ResizeHandle(Align.topRight)
  private val bottomLeftHandle = ResizeHandle(Align.bottomLeft)
  private val bottomRightHandle = ResizeHandle(Align.bottomRight)

  /** 非模态时挂在场景根上的返回键监听（见 [installBackKey]）。 */
  private var backKeyListener: InputListener? = null

  init {
    // 浮动窗口的第一原则：只占自己那块地。模态会把整屏 input 吃掉（点不到外面的按钮，
    // 也点不到 DebugTools），并且 scene.hasDialog() 一旦为真，世界的建造/选择/缩放全被禁用。
    // Dialog 构造器已经把 touchable 设成 enabled，所以窗口矩形内的点击会落在自己身上，
    // 配合 scene.hasMouse() 就能挡住穿透到世界的操作。
    setModal(false)

    setCentered(false)
    setSize(Scl.scl(440f), Scl.scl(320f))

    buildHeader()
    applyInsets()

    bindDrag(leftDragButton)
    bindDrag(dragButton)

    fullscreenButton.clicked { setFullscreen(!fullscreen) }
    hideButton.clicked { hide() }

    addChild(leftHandle)
    addChild(rightHandle)
    addChild(bottomHandle)
    addChild(topHandle)
    addChild(topLeftHandle)
    addChild(topRightHandle)
    addChild(bottomLeftHandle)
    addChild(bottomRightHandle)
    syncHandles()

    addListener(
      object : ResizeListener() {
        override fun resized() {
          if (fullscreen) fillParentBounds() else clampToParent()
        }
      }
    )

    hidden {
      setFullscreen(false)
      syncHandles()
      removeBackKey()
    }
  }

  /** 是否响应返回键 / Escape 关闭；与 [Dialog.closeOnBack] 等价，非模态下也能用。 */
  var closeOnBackKey = false
    set(value) {
      field = value
      if (value) installBackKey() else removeBackKey()
    }

  /**
   * 非模态窗口拿不到键盘焦点，[Dialog.closeOnBack] 的 `keyDown` 监听收不到事件。
   *
   * 这里改为在场景根节点上挂一个监听：只有「没有模态对话框、没有文本输入焦点」时才把
   * Escape / Back 当成关闭当前窗口的请求，否则原样放行，不影响其它窗口。
   */
  private fun installBackKey() {
    if (backKeyListener != null || !closeOnBackKey) return
    val stage = scene ?: return
    val listener =
      object : InputListener() {
        override fun keyDown(event: InputEvent, keycode: KeyCode): Boolean {
          if (keycode != KeyCode.escape && keycode != KeyCode.back) return false
          if (!visible || !isShown) return false
          // 让模态窗口 / 文本框先处理；它们存在时我们只做「最上层的非模态窗口」。
          if (stage.keyboardFocus != null && !stage.keyboardFocus.isDescendantOf(this@PMobileDialog)) {
            return false
          }
          if (stage.root.children.size > 0 && stage.root.children.peek() === this@PMobileDialog) {
            Core.app.post { hide() }
            return true
          }
          return false
        }
      }
    stage.root.addListener(listener)
    backKeyListener = listener
  }

  private fun removeBackKey() {
    val listener = backKeyListener ?: return
    scene?.root?.removeListener(listener)
    backKeyListener = null
  }

  // -----------------------------------------------------------------------------------
  // 标题栏
  // -----------------------------------------------------------------------------------

  /**
   * 标题行：`[拖动][标题][拖动][全屏][隐藏]`，下方压一条强调色细线。
   *
   * 左侧和右上角各有一个拖动按钮，左右手都够得到；右上角那组自左向右是拖动、全屏、隐藏
   * （隐藏最靠外）。
   */
  private fun buildHeader() {
    val gap = Scl.scl(6f)
    val buttonSize = headerButtonSize

    title.setAlignment(Align.left)
    titleTable.clearChildren()
    titleTable.setBackground(Styles.black3)

    titleTable.add(leftDragButton).size(buttonSize)
    titleTable.add(title).growX().minWidth(0f).padLeft(gap).padRight(gap)
    titleTable.add(dragButton).size(buttonSize)
    titleTable.add(fullscreenButton).size(buttonSize)
    titleTable.add(hideButton).size(buttonSize)
    titleTable.row()
    titleTable
      .image(Styles.accentDrawable)
      .colspan(5)
      .growX()
      .height(2f)
      .get()
      .apply { color.a = 0.5f }
  }

  /** 把 [headerButtonSize] 应用到四个标题栏按钮上（改完尺寸后调用）。 */
  fun refreshHeader() {
    listOf(leftDragButton, dragButton, fullscreenButton, hideButton).forEach {
      titleTable.getCell(it)?.size(headerButtonSize)
    }
    invalidateHierarchy()
  }

  /** 把一个拖动按钮绑到窗口移动上。 */
  private fun bindDrag(button: ImageButton) {
    button.addListener(
      object : InputListener() {
        var lastX = 0f
        var lastY = 0f

        override fun touchDown(
          event: InputEvent,
          x: Float,
          y: Float,
          pointer: Int,
          button: KeyCode,
        ): Boolean {
          lastX = event.stageX
          lastY = event.stageY
          return true
        }

        override fun touchDragged(event: InputEvent, x: Float, y: Float, pointer: Int) {
          if (!fullscreen) moveBy(event.stageX - lastX, event.stageY - lastY)
          lastX = event.stageX
          lastY = event.stageY
        }
      }
    )
  }

  /**
   * 标题栏图标按钮。
   *
   * 图标用非 `Small` 变体（`Fonts.icon`，字形约 30px）。`Fonts.getGlyph` 返回的绘制对象按字形
   * 自然像素画、忽略 cell 尺寸，所以不要给图片 cell 设 `size`，保持在 51px 按钮里约 0.6 的图标
   * 占比——和 `DebugTools` 按钮行看起来一致。
   */
  private fun headerIconButton(icon: Drawable): ImageButton =
    ImageButton(
      ImageButtonStyle().apply {
        up = Styles.none
        over = Styles.flatOver
        down = Styles.flatDown
        imageUp = icon
        imageUpColor = Pal.lightishGray
        imageOverColor = Color.white
        imageDownColor = Pal.accent
      }
    )

  /** 带选中态变图标的标题栏按钮。 */
  private fun toggleHeaderIconButton(up: Drawable, checked: Drawable): ImageButton =
    ImageButton(
      ImageButtonStyle().apply {
        this.up = Styles.none
        this.checked = Styles.flatOver
        over = Styles.flatOver
        down = Styles.flatDown
        imageUp = up
        imageChecked = checked
        imageUpColor = Pal.lightishGray
        imageOverColor = Color.white
        imageDownColor = Pal.accent
        imageCheckedColor = Pal.accent
      }
    )

  /**
   * 把内容从四条握把带里让开。
   *
   * `Dialog` 用 `titleTable` / `cont` / `buttons` 三个 cell 排三行，握把是额外的子元素，两者
   * 若都用 margin 内侧的同一块矩形就必然重叠。这里给三个 cell 补上 [handleThickness] 的内缩，
   * 于是 margin 与内容之间就留出一条只属于握把的带子。
   */
  private fun applyInsets() {
    // Cell.pad 内部已经 Scl.scl 过，这里必须传未缩放值。
    // 全屏时不显示握把，也就不必为握把留出那条带子。
    // 取两者较大值：角握把比边带粗时，内容要让到角握把之外，否则会被角压住。
    val band = if (fullscreen) 0f else max(handleThickness, cornerSize)
    getCell(titleTable)?.pad(band, band, 0f, band)
    getCell(cont)?.pad(0f, band, 0f, band)
    getCell(buttons)?.pad(0f, band, band, band)
    invalidateHierarchy()
  }

  // -----------------------------------------------------------------------------------
  // 生命周期 / 布局
  // -----------------------------------------------------------------------------------

  override fun layout() {
    super.layout()
    updateHandles()
  }

  override fun act(delta: Float) {
    super.act(delta)
    // Dialog.show() 之后还会调用 centerWindow()，这里每帧把全屏状态钉回父节点范围。
    if (fullscreen) fillParentBounds()
  }

  override fun show(stage: Scene, action: Action?): Dialog {
    val w = width
    val h = height
    // Dialog.show() 会把键盘与滚动焦点都设成自己；非模态必须还回去，否则 hasDialog() 为真，
    // 世界输入会被禁用（而且 hasScroll() 还会挡掉地图缩放）。
    val prevKeyboard = stage.keyboardFocus
    val prevScroll = stage.scrollFocus

    super.show(stage, action)
    if (!packOnShow) setSize(w, h)
    if (!isModal) {
      if (stage.keyboardFocus === this) stage.setKeyboardFocus(prevKeyboard)
      if (stage.scrollFocus === this) stage.setScrollFocus(prevScroll)
      // Dialog.shown 在 stage.add 之前触发，那时还没有 scene，返回键监听只能在这里装。
      installBackKey()
    }
    if (fullscreen) fillParentBounds() else clampToParent()
    return this
  }

  /**
   * 非模态时不要抢滚动焦点。
   *
   * `Dialog` 在 `shown` 里挂了这个方法，它 `app.post` 之后把所有 [ScrollPane] 后代设成滚动焦点；
   * 对模态窗口是对的，对浮动窗口却会让 `scene.hasScroll()` 恒为真，地图缩放随之失效。
   */
  override fun updateScrollFocus() {
    if (isModal) super.updateScrollFocus()
  }

  /**
   * 非模态时不走 [Dialog.draw]。
   *
   * `Dialog.draw()` 在场景没有键盘焦点时会**把焦点抢给最上层的 Dialog**，等于每帧把非模态窗口
   * 变回「有对话框」的状态；这里只做 `Table.draw()` 的等价骨架（背景 + 裁剪 + 子元素），
   * 并且不画 `stageBackground`——浮动窗口不该把整个游戏压暗。
   */
  override fun draw() {
    if (isModal) {
      super.draw()
      return
    }

    validate()
    if (isTransform) {
      applyTransform(computeTransform())
      drawBackground(0f, 0f)
      if (clip) {
        Draw.flush()
        val w = width - marginLeft - marginRight
        val h = height - marginBottom - marginTop
        if (clipBegin(marginLeft, marginBottom, w, h)) {
          drawChildren()
          Draw.flush()
          clipEnd()
        }
      } else {
        drawChildren()
      }
      resetTransform()
    } else {
      drawBackground(x, y)
      drawChildren()
    }
  }

  /** 切换全屏；进入时记录当前窗口位置与尺寸，退出时恢复。 */
  open fun setFullscreen(on: Boolean) {
    if (fullscreen == on) return
    fullscreen = on
    if (on) {
      savedBounds.set(x, y, width, height)
      fillParentBounds()
    } else if (savedBounds.width > 0f && savedBounds.height > 0f) {
      setBounds(savedBounds.x, savedBounds.y, savedBounds.width, savedBounds.height)
      clampToParent()
    }
    fullscreenButton.setChecked(on)
    syncHandles()
    applyInsets()
  }

  private fun syncHandles() {
    val visible = !fullscreen
    leftHandle.visible = visible
    rightHandle.visible = visible
    bottomHandle.visible = visible
    topHandle.visible = visible
    topLeftHandle.visible = visible
    topRightHandle.visible = visible
    bottomLeftHandle.visible = visible
    bottomRightHandle.visible = visible
  }

  /**
   * 四条边 + 四个角共 8 条握把，全部贴在 margin 内侧的带子上。
   *
   * 角握把是 [cornerSize] 见方，边握把从角握把之外开始，两者严格不重叠。
   */
  private fun updateHandles() {
    val t = Scl.scl(handleThickness)
    val c = Scl.scl(cornerSize)
    val x0 = marginLeft
    val y0 = marginBottom
    val x1 = width - marginRight
    val y1 = height - marginTop
    val midW = max(x1 - x0 - c * 2f, 0f)
    val midH = max(y1 - y0 - c * 2f, 0f)

    leftHandle.setBounds(x0, y0 + c, t, midH)
    rightHandle.setBounds(x1 - t, y0 + c, t, midH)
    bottomHandle.setBounds(x0 + c, y0, midW, t)
    topHandle.setBounds(x0 + c, y1 - t, midW, t)

    topLeftHandle.setBounds(x0, y1 - c, c, c)
    topRightHandle.setBounds(x1 - c, y1 - c, c, c)
    bottomLeftHandle.setBounds(x0, y0, c, c)
    bottomRightHandle.setBounds(x1 - c, y0, c, c)
  }

  private fun fillParentBounds() {
    val p = parent ?: return
    setBounds(0f, 0f, p.width, p.height)
  }

  private fun clampToParent() {
    val p = parent ?: return
    val pw = max(p.width, 1f)
    val ph = max(p.height, 1f)
    val w = Mathf.clamp(width, min(minDialogWidth, pw), pw)
    val h = Mathf.clamp(height, min(minDialogHeight, ph), ph)
    setBounds(Mathf.clamp(x, 0f, pw - w), Mathf.clamp(y, 0f, ph - h), w, h)
  }

  // -----------------------------------------------------------------------------------
  // 缩放手柄
  // -----------------------------------------------------------------------------------

  /**
   * 一条自绘握把。
   *
   * 不用九宫格背景：`Styles.black5` 那种实心长方形太抢眼，而且视觉厚度远大于可抓范围。这里把
   * 整条带子都做成可抓区域，画出「半透明长条 + 中间实心圆头短线」：常态就可见，悬停/按下换成
   * 强调色。
   */
  private inner class ResizeHandle(private val edge: Int) : Button(ButtonStyle()) {
    /** 被缩放的窗口。注意不能省：匿名监听器里的 `setBounds` / `parent` 会解析到手柄自己。 */
    private val host: PMobileDialog get() = this@PMobileDialog

    /**
     * 自己维护的按下状态。
     *
     * 不能用 `isPressed`：`Button` 的 `ClickListener` 在拖动移出元素后会把 `pressed` 置回 false，
     * 缩放时手指一定会移出这条窄带子，握把就会一边拖一边闪回非激活色。
     */
    private var dragging = false

    /** 命中时沿哪几条边动：左右或上下，角上是两者的组合。 */
    private val resizesX: Boolean get() = edge and (Align.left or Align.right) != 0
    private val resizesY: Boolean get() = edge and (Align.top or Align.bottom) != 0

    init {
      touchable = Touchable.enabled
      addListener(
        object : InputListener() {
          var startStageX = 0f
          var startStageY = 0f
          var startX = 0f
          var startY = 0f
          var startW = 0f
          var startH = 0f

          override fun touchDown(
            event: InputEvent,
            x: Float,
            y: Float,
            pointer: Int,
            button: KeyCode,
          ): Boolean {
            if (host.fullscreen || host.parent == null) return false
            startStageX = event.stageX
            startStageY = event.stageY
            startX = host.x
            startY = host.y
            startW = host.width
            startH = host.height
            dragging = true
            return true
          }

          override fun touchUp(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode) {
            dragging = false
          }

          override fun touchDragged(event: InputEvent, x: Float, y: Float, pointer: Int) {
            val p = host.parent ?: return
            val dx = event.stageX - startStageX
            val dy = event.stageY - startStageY
            val minW = host.minDialogWidth
            val minH = host.minDialogHeight

            // 先算出新的矩形，再统一取整一次，避免在四个分支里各写一遍。
            var x = startX
            var y = startY
            var w = startW
            var h = startH

            if (resizesX) {
              if (edge and Align.left != 0) {
                w = Mathf.clamp(startW - dx, minW, max(p.width, minW))
                x = Mathf.clamp(startX + startW - w, 0f, p.width - w)
              } else {
                w = Mathf.clamp(startW + dx, minW, max(p.width - startX, minW))
              }
            }
            if (resizesY) {
              if (edge and Align.bottom != 0) {
                h = Mathf.clamp(startH - dy, minH, max(p.height, minH))
                y = Mathf.clamp(startY + startH - h, 0f, p.height - h)
              } else {
                h = Mathf.clamp(startH + dy, minH, max(p.height - startY, minH))
              }
            }

            host.setBounds(x, y, w, h)
          }
        }
      )
    }

    override fun draw() {
      super.draw()

      val active = dragging || isOver
      val color = if (active) activeGripColor else gripColor
      val alpha = parentAlpha * this.color.a
      // 和 Image.draw() 一样用 this.x/this.y：Group 在无 transform 时会把这些字段改写成
      // 绝对坐标，直接用 0..width 只在 transform 分支下才对。
      val inset = if (active) 0f else Scl.scl(3f)

      // 就是一条朴素的长方形带子，填满整条可抓区域。
      Draw.color(color, (if (active) 0.85f else 0.35f) * alpha)
      Fill.rect(
        x + width / 2f,
        y + height / 2f,
        max(width - inset * 2f, 1f),
        max(height - inset * 2f, 1f),
      )
      Draw.color()
    }
  }
}
