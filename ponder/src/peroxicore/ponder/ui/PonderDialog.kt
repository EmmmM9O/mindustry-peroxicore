package peroxicore.ponder.ui

import arc.*
import arc.func.*
import arc.graphics.*
import arc.graphics.g2d.*
import arc.math.*
import arc.math.geom.*
import arc.util.*
import arc.input.*
import arc.scene.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.utils.*
import arc.scene.ui.ImageButton.*
import arc.scene.ui.layout.*
import arc.struct.*
import arc.util.pooling.*
import kotlin.math.*
import mindustry.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import mindustry.ui.dialogs.*
import peroxicore.ponder.*
import peroxicore.ponder.scene.*

class TimelineBar : Element() {
  var barName = ""
  var value = 0f
  var lastValue = 0f
  var blink = 0f
  var outlineRadius = 0f
  val blinkColor = Color()
  val outlineColor = Color()
  var timeline: Timeline? = null
    set(value) {
      field = value
      snap()
    }

  val bw = Core.atlas.find("bar-top").width.toFloat()
  var fraction = Floatp {
    timeline?.run { PonderCore.currentTick / duration } ?: 0f
  }

  fun updateName(timeline: Timeline?) =
    timeline?.let {
      "${PonderCore.currentTick.toInt()} / ${timeline.duration.toInt()} x${it.speed}"
    } ?: "[NULL]"

  init {
    lastValue = fraction.get()
    value = fraction.get()

    this.blinkColor.set(Color.white)
    setColor(Color.white)
    addListener(
      object : ClickListener() {
        override fun clicked(
          event: InputEvent,
          x: Float,
          y: Float,
        ) {
          var target = -1
          timeline?.apply {
            marks.forEachIndexed { index, mark ->
              val dx = width * mark.tick / duration
              if (
                scissor
                  .set(dx - hitWidth / 2f, 0f, hitWidth, fullWidth + barHeight + tickOver)
                  .contains(x, y)
              ) {
                target = index + 1
                return@apply
              }
            }
          }
          if (target != -1) {
            PonderCore.jumpTo(target)
          }
        }
      }
    )
  }

  fun reset(value: Float) {
    this.value = value
    lastValue = value
    blink = value
  }

  fun snap() {
    lastValue = fraction.get()
    value = fraction.get()
  }

  fun outline(
    color: Color,
    stroke: Float,
  ): TimelineBar {
    outlineColor.set(color)
    outlineRadius = Scl.scl(stroke)
    return this
  }

  fun flash() {
    blink = 1f
  }

  fun blink(color: Color): TimelineBar {
    blinkColor.set(color)
    return this
  }

  val timelineBack = (Tex.whiteui as TextureRegionDrawable)
  var scl = Scl.scl()
  val tickWidth
    get() = 6f * scl

  val tickOver
    get() = 3f * scl

  val iconWidth
    get() = 20f * scl

  val fullWidth
    get() = 60f * scl

  val hitWidth
    get() = 80f * scl

  val barHeight
    get() = 40f * scl

  override fun draw() {
    scl = Scl.scl()
    var computed = Mathf.clamp(fraction.get())

    if (lastValue > computed) {
      blink = 1f
      lastValue = computed
    }

    if (lastValue.isNaN()) lastValue = 0f
    if (lastValue.isInfinite()) lastValue = 1f
    if (value.isNaN()) value = 0f
    if (value.isInfinite()) value = 1f
    if (computed.isNaN()) computed = 0f
    if (computed.isInfinite()) computed = 1f

    blink = Mathf.lerpDelta(blink, 0f, 0.2f)
    value = Mathf.lerpDelta(value, computed, 0.15f)
    val bar = Tex.bar

    if (outlineRadius > 0) {
      Draw.color(outlineColor)
      bar.draw(
        x - outlineRadius,
        y - outlineRadius,
        width + outlineRadius * 2,
        barHeight + outlineRadius * 2,
      )
    }

    Draw.colorl(0.1f)
    Draw.alpha(parentAlpha)
    bar.draw(x, y, width, barHeight)
    Draw.color(color, blinkColor, blink)
    Draw.alpha(parentAlpha)
    val top = Tex.barTop
    val topWidth = width * value

    if (topWidth > bw) {
      top.draw(x, y, topWidth, barHeight)
    } else {
      scissor.set(x, y, topWidth, barHeight)
      if (ScissorStack.push(scissor)) {
        top.draw(x, y, bw, barHeight)
        ScissorStack.pop()
      }
    }

    Draw.color(Pal.accent)

    timeline?.apply {
      marks.forEach {
        val dx = width * it.tick / duration
        timelineBack.draw(x + dx - tickWidth / 2f, y, tickWidth, barHeight)
        timelineBack.draw(x + dx - iconWidth / 2f, y + barHeight, iconWidth, tickOver)
        it.icon?.let { icon ->
          timelineBack.draw(
            x + dx - fullWidth / 2f,
            y + barHeight + tickOver,
            fullWidth,
            fullWidth,
          )
        }
      }
    }

    Draw.color(Pal.gray)

    timeline?.apply {
      marks.forEach {
        val dx = width * it.tick / duration
        it.icon?.draw(
          x + dx - fullWidth / 2f,
          y + barHeight + tickOver,
          fullWidth,
          fullWidth,
        )
      }
    }

    Draw.color()
    val font = Fonts.outline
    val lay = Pools.obtain(GlyphLayout::class.java, ::GlyphLayout)

    timeline?.let { barName = updateName(it) }

    lay.setText(font, barName)

    font.setColor(1f, 1f, 1f, 1f)
    font.cache.clear()
    font.cache.addText(
      barName,
      x + width / 2f - lay.width / 2f,
      y + height / 2f + lay.height / 2f + 9,
    )
    font.cache.draw(parentAlpha)

    Pools.free(lay)
  }

  companion object {
    private val scissor = Rect()
  }
}

open class PonderDialog :
  BaseDialog(
    "",
    DialogStyle().apply {
      stageBackground = Styles.black9
      background = Tex.windowEmpty
      titleFont = Fonts.def
      titleFontColor = Pal.accent
    },
  ) {
  var marginSize = 80f
  val view = Table()
  val world =
    object : WidgetGroup() {
      val tmp = Vec2()

      override fun act(delta: Float) {
        PonderCore.begin()
        if (touchablility != null) this.touchable = touchablility.get()
        val actors = children.begin()
        var i = 0
        val n = children.size
        while (i < n) {
          actors[i].updateVisibility()
          if (actors[i].visible) {
            actors[i].act(delta)
          }
          i++
        }
        children.end()
        PonderCore.end()
      }
   }
  val timelineBar = TimelineBar()
  val style1: ImageButtonStyle =
    object : ImageButtonStyle() {
      init {
        down = Styles.flatDown
        up = Styles.black6
        over = Styles.flatOver
        disabled = Styles.black6
      }
    }
  val rightBar = Table { bar ->
    bar.right().bottom()

    bar
      .button(Icon.left, style1) {
        PonderCore.previous()
      }
      .size(marginSize)
      .get()
      .apply {
        name = "previous"
        resizeImage(marginSize)
      }
    bar
      .button(Icon.right, style1) {
        PonderCore.next()
      }
      .size(marginSize)
      .get()
      .apply {
        name = "next"
        resizeImage(marginSize)
      }
    bar
      .button(Icon.refresh, style1) {
        PonderCore.restart()
      }
      .size(marginSize)
      .get()
      .apply {
        name = "restart"
        resizeImage(marginSize)
      }
    bar
      .button(Icon.info, style1) {
        PonderCore.scene?.info()
      }
      .size(marginSize)
      .get()
      .apply {
        name = "info"
        resizeImage(marginSize)
      }
  }
  val drawable = TextureRegionDrawable(TextureRegion())
  val image = Image(drawable).apply {
    touchable = Touchable.disabled
  }
  var display = false

  /** Dialogs that were opened while this Ponder window is showing and are embedded in [world]. */
  private val embedded = Seq<Dialog>()
  private val dialogStates = java.util.IdentityHashMap<Dialog, EmbeddedState>()

  private data class EmbeddedState(
    val style: DialogStyle,
    val centered: Boolean,
    val keepWithinStage: Boolean,
    val fillParent: Boolean,
  )

  /**
   * Hosts [dialog] inside [world] instead of the scene root.
   *
   * Full-screen dialogs opened by buildings (logic editor, message editor, canvas editor, color
   * picker, ...) are clamped to the Ponder world and do not dim or cover the rest of the Ponder
   * dialog. Returns false when the dialog cannot be embedded.
   */
  fun embedDialog(dialog: Dialog): Boolean {
    if (dialog === this) return false
    if (dialog.parent === world) return true
    // A dialog may be shown again after having been embedded before (reused singletons such as
    // `ui.logic`); keep its original style only once, then re-apply the embed.
    val state =
      dialogStates[dialog]
        ?: EmbeddedState(
          dialog.style,
          dialog.isCentered,
          true,
          dialog.fillParent,
        )
    dialogStates[dialog] = state

    // Do not paint the full-stage dimming backdrop over the Ponder UI; the world bounds are the
    // whole dialog now.
    val original = dialog.style
    val style =
      DialogStyle().apply {
        background = original.background
        titleFont = original.titleFont
        titleFontColor = original.titleFontColor
        stageBackground = null
      }
    dialog.setStyle(style)
    dialog.setCentered(false)
    dialog.setKeepWithinStage(false)
    dialog.setFillParent(false)
    dialog.setBounds(0f, 0f, max(world.width, 1f), max(world.height, 1f))
    world.addChild(dialog)
    if(!embedded.contains(dialog, true)) embedded.add(dialog)
    dialog.toFront()
    return true
  }

  private fun pinEmbedded() {
    if (embedded.size == 0) return
    val width = max(world.getWidth(), 1f)
    val height = max(world.getHeight(), 1f)
    for (i in embedded.size - 1 downTo 0) {
      val dialog = embedded[i]
      if (dialog.parent !== world) {
        unembed(dialog)
        embedded.remove(dialog, true)
        continue
      }
      if (dialog.width != width || dialog.height != height || dialog.x != 0f || dialog.y != 0f) {
        dialog.setBounds(0f, 0f, width, height)
      }
      dialog.toFront()
    }
  }

  private fun unembed(dialog: Dialog) {
    val state = dialogStates.remove(dialog) ?: return
    dialog.setStyle(state.style)
    dialog.setCentered(state.centered)
    dialog.setFillParent(state.fillParent)
    dialog.setKeepWithinStage(state.keepWithinStage)
  }

  /** Restores every embedded dialog and forgets them; called when this window closes. */
  private fun unembedAll() {
    for (dialog in embedded) {
      // `hide()` fires the hidden listeners (e.g. LogicDialog applies its edited code) and then
      // removes the dialog; restore the original style first so a later show behaves normally.
      unembed(dialog)
      dialog.hide()
      dialog.clearActions()
      if (dialog.parent === world) world.removeChild(dialog)
    }
    embedded.clear()
    dialogStates.clear()
  }

  override fun act(delta: Float) {
    super.act(delta)
    pinEmbedded()
  }

  fun load() {
    rebuildBar()
    rebuildImage()
    rebuildView()
  }

  init {
    load()
    onResize(this::rebuildBar)
    onResize(this::rebuildView)
    onResize(this::setup)
    shown(this::setup)
    hidden(this::onHidden)
  }

  fun onHidden() {
    unembedAll()
    PonderCore.endDialog()
    display = false
  }

  var lastDisplay: Displayable? = null

  fun setup() {
    PonderCore.ensureDialogInterceptor()
    PonderCore.input.onWorldRebuild()
    val current = PonderCore.scene
    if (current == null) {
      hide()
      return
    }
    timelineBar.timeline = current.timeline
    PonderCore.beginDialog()
    display = true
    Vars.ui.minimapfrag.hide()

    clearChildren()
    margin(0f)

    stack(
        view,
        Table { main ->
          main.top().left()
          main.table { info ->
            info.image(current.icon).size(marginSize)
            info
              .table { text ->
                text
                  .table { top ->
                    top.add("思索......", 2f).left().style(Styles.outlineLabel)
                    top.add().growX()
                  }
                  .uniformX()
                  .growX()
                  .row()
                text
                  .table { bottom ->
                    bottom.add(current.name, 1.5f).style(Styles.outlineLabel)
                  }
                  .uniformX()
                  .growX()
              }
              .height(marginSize)
          }
        },
        Table { infoBar ->
          infoBar.bottom().right().marginBottom(marginSize)
          infoBar.add(Table(Styles.black6)).update { info ->
            val hovered = PonderCore.hovered()
            if (lastDisplay == hovered) return@update
            lastDisplay = hovered
            info.clearChildren()
            hovered?.display(info)
          }
        },
        buttons,
      )
      .grow()
    current.buildDialog(this)
  }

  fun rebuildImage() {
    val texture = PonderCore.renderer.texture
    drawable.region.set(texture)
    drawable.region.set(0f, 1f, 1f, 0f)
  }

  fun rebuildView() {
    view.clearChildren()
    view.center()
    val gw = Core.graphics.width
    val gh = Core.graphics.height
    val size = if (gw > gh) gh * PonderCore.renderScl else gw * PonderCore.renderScl
    val (w, h) =
      scaleToMax(
        PonderCore.tiles.width.toFloat(),
        PonderCore.tiles.height.toFloat(),
        size,
      )
    val scl = Scl.scl()
    val keepDialogs = embedded.toList()
    world.clearChildren()
    world.addChild(image)
    world.touchable = Touchable.disabled
    image.setSize(w, h)
    world.setSize(w, h)
    keepDialogs.forEach { dialog ->
      if (dialog.parent !== world && dialogStates.containsKey(dialog)) world.addChild(dialog)
    }
    pinEmbedded()
    /*
    val tb = Elem.newButton("test") {
      Log.info("Current World ${PonderCore.ponderEnv} ${Vars.indexer}")
    }
    tb.addListener(object: InputListener() {
      override fun touchDown(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode): Boolean {
        Log.info("listener touchDown $x $y ${isOver(event.listenerActor, x, y)}")
        Thread.currentThread().stackTrace.forEach { Log.info(it) }
        return true
      }
      override fun touchDragged(event: InputEvent, x: Float, y: Float, pointer: Int) {}
      override fun touchUp(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode) {
        Log.info("listener touchup $x $y ${isOver(event.listenerActor, x, y)}")
        Thread.currentThread().stackTrace.forEach { Log.info(it) }
      }
      override fun enter(event: InputEvent, x: Float, y: Float, pointer: Int, fromActor: Element) {}
      override fun exit(event: InputEvent, x: Float, y: Float, pointer: Int, toActor: Element) {}
      fun isOver(element: Element, x: Float, y: Float): Boolean {
        element.localToStageCoordinates(Tmp.v1.set(x, y))
        Log.info("scene ${Core.scene}")
        val hit = Core.scene.hit(Tmp.v1.x, Tmp.v1.y, true)
        Log.info("hit $hit")
        return hit != null && hit.isDescendantOf(element)
      }
    })
    tb.x = 100f
    tb.y = 100f
    world.addChild(tb)*/
    view.add(world).size(w / scl, h / scl).center()
  }

  fun rebuildBar() {
    buttons.clearChildren()
    buttons.bottom()
    buttons
      .button(Icon.exit, style1, this::hide)
      .left()
      .size(marginSize)
      .get()
      .apply {
        name = "exit"
        resizeImage(marginSize)
      }
    timelineBar.name = "timeline"
    buttons.add(timelineBar).height(marginSize).growX().marginLeft(30f).marginRight(30f)
    buttons.add(rightBar).right()
  }

  var worldTouchable = true

  fun begin() {
    world.touchable = if(worldTouchable) Touchable.childrenOnly else Touchable.disabled
  }

  fun end() {
    world.touchable = Touchable.disabled
  }
}
