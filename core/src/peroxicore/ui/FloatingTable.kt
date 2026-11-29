package peroxicore.ui

import arc.*
import arc.graphics.*
import arc.input.*
import arc.math.*
import arc.math.geom.*
import arc.scene.event.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.gen.*
import mindustry.graphics.*
import mindustry.ui.*
import kotlin.math.*

/**
 * 一个可以拖动、位置会被记住的浮动表格。
 *
 * 拖动只能通过 [dragButton]，避免和内容里的按钮/滚动抢触摸；拖动时整块半透明，松手后每
 * 60 帧把位置写进 `Core.settings`（键为 `$key-x` / `$key-y`）。
 */
open class FloatingTable() : Table() {
  val dragButton: ImageButton
  var dragging = false
    private set
  var key = "floating-table"
  var setC = 0

  /** 拖动时的不透明度。 */
  var dragAlpha = 0.72f

  init {
    // 和 DebugTools 的按钮一致：Styles.cleari 背景 + 非 Small 字形（`Fonts.icon`，约 30px），
    // 在 48px 的按钮里图标占比约 0.6。`*Small` 来自 `Fonts.def`（18px），放进同样大小的按钮
    // 会明显偏小。
    dragButton = ImageButton(Icon.move, Styles.cleari)
    add(dragButton).uniformX().uniformY().fill()
    dragButton.addListener(
      object : InputListener() {
        /** 上一帧的舞台坐标；不能用局部坐标，窗口跟着动会把位移再叠加一次。 */
        var lastX = 0f
        var lastY = 0f

        override fun touchDown(
          event: InputEvent,
          x: Float,
          y: Float,
          pointer: Int,
          button: KeyCode,
        ): Boolean {
          dragging = true
          lastX = event.stageX
          lastY = event.stageY
          return true
        }

        override fun touchUp(event: InputEvent, x: Float, y: Float, pointer: Int, button: KeyCode) {
          dragging = false
          savePosition()
        }

        override fun touchDragged(event: InputEvent, x: Float, y: Float, pointer: Int) {
          moveBy(event.stageX - lastX, event.stageY - lastY)
          clampToParent()
          lastX = event.stageX
          lastY = event.stageY
        }
      }
    )

    update {
      // 拖动时整块浮窗半透明，一眼能看出正在搬它。
      color.a = if (dragging) dragAlpha else 1f

      clampToParent()
      setC++
      if(setC >= 60) {
        savePosition()
        setC = 0
      }
    }
  }

  fun loadPosition(key: String = this.key) {
    setPosition(
      Core.settings.getInt("$key-x", Core.graphics.width / 2).toFloat(),
      Core.settings.getInt("$key-y", Core.graphics.height / 2).toFloat()
    )
    clampToParent()
  }

  /** 把位置写进设置。 */
  fun savePosition(key: String = this.key) {
    Core.settings.put("$key-x", x.toInt())
    Core.settings.put("$key-y", y.toInt())
  }

  /**
   * 夹回父节点可见区域。
   *
   * 两个坑：
   * - 夹的是**左下角**坐标。旧实现把角点当中心、夹到 `[w/2, parent - w/2]`，结果窗口永远进不了
   *   屏幕的左边和下边一半；
   * - 直接 add 到 `scene.root` 的 Table 没人给它设尺寸，`width/height` 一直是 0，必须退回到
   *   pref 尺寸，否则夹取区间算成 `[0, parent]`，等于没夹。
   */
  fun clampToParent() {
    val p = parent ?: return
    val w = max(width, getPrefWidth())
    val h = max(height, getPrefHeight())
    setPosition(
      Mathf.clamp(x, 0f, max(p.width - w, 0f)),
      Mathf.clamp(y, 0f, max(p.height - h, 0f)),
    )
  }
}
