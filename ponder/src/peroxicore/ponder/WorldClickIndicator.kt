package peroxicore.ponder

import arc.graphics.*
import arc.math.*
import mindustry.graphics.*
import peroxicore.scene.*

/**
 * 世界坐标上的点击指示动画：在地图某个点画 `ponder/click` 贴图。
 *
 * 语义与 [peroxicore.scene.ElementClickIndicator] 一致：瞬间亮起、保持 [hold] 秒后在 [fade]
 * 秒内淡出；时间由 [PonderCore.update] 以秒推进（`Time.delta / 60`），所以 `pause()` 或
 * 场景速度变化时动画跟着停/加速。
 */
class WorldClickIndicator(
  val x: Float,
  val y: Float,
  val color: Color = Color(Pal.accent),
  var hold: Float = 0.12f,
  var fade: Float = 0.9f,
  /** 贴图边长，世界单位（tile = [mindustry.Vars.tilesize]）。 */
  var size: Float = 8f,
  /** 淡出曲线，默认 [Interp.smooth]。 */
  var interp: Interp = Interp.smooth,
) {
  var elapsed = 0f

  /** Callbacks run once when the indicator finishes (or is cleared early). */
  private val finishCallbacks = mutableListOf<() -> Unit>()
  private var finishNotified = false

  val duration: Float
    get() = hold + fade

  val finished: Boolean
    get() = elapsed >= duration

  /** Registers [callback] to run when this indicator finishes. If already done, runs immediately. */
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
      when {
        elapsed < hold -> 1f
        fade <= 0f -> 0f
        else -> 1f - interp.apply(Mathf.clamp((elapsed - hold) / fade))
      }

  fun update(delta: Float) {
    elapsed += delta
  }

  fun draw() {
    val a = alpha
    if (a <= 0f) return
    ClickIndicatorSprite.draw(x, y, size, a, color)
  }
}
