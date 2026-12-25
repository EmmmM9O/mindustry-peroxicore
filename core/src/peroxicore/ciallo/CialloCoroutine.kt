package peroxicore.ciallo

import peroxicore.ciallo.value.*

/**
 * Thrown by a suspending builtin such as `await 5s` to hand control back to [CialloCoroutine].
 *
 * [ticks] is how long the current block waits before running its next statement.  The exception
 * carries no stack trace: it is ordinary control flow, not an error.
 */
class CialloAwaitSignal(val ticks: Float) : RuntimeException(null, null, false, false)

/**
 * A statement-level coroutine that runs a [CialloBlock] without blocking the calling thread.
 *
 * The host drives it with [step] whenever its clock advances.  A statement may suspend by throwing
 * a [CialloAwaitSignal] (`await`), or schedule a nested block with [push] (`runEach`).  While a
 * statement waits, control simply returns to the host; no thread is blocked.
 *
 * A coroutine created with `perTick = true` runs at most one statement per [step] call.  Ponder
 * uses this for `frame(...)` bodies so every line of a keyframe happens in its own update.
 */
class CialloCoroutine(
  val interpreter: CialloInterpreter,
  block: CialloBlock,
  scope: CialloScope,
  private val perTick: Boolean = false,
) {
  private class Frame(
    val block: CialloBlock,
    val scope: CialloScope,
    val interval: Float,
  ) {
    var index: Int = 0
    var nextTick: Float = Float.NEGATIVE_INFINITY
  }

  private val frames = ArrayDeque<Frame>()

  /** True once every frame finished or the coroutine was cancelled. */
  var finished: Boolean = false
    private set

  init {
    frames.addLast(Frame(block, scope, 0f))
  }

  /**
   * Appends [block] to this coroutine, waiting [interval] ticks between its statements.
   *
   * The block runs in a child scope of its closure, like `runEach(...) { ... }` does.
   */
  fun push(
    block: CialloBlockValue,
    interval: Float = 0f,
  ) {
    frames.addLast(Frame(block.block, interpreter.scopeFor(block.block), interval))
  }

  /** Stops the coroutine; pending statements are dropped. */
  fun cancel() {
    frames.clear()
    finished = true
  }

  /**
   * Runs statements until the coroutine finishes, has to wait for [clock], or (for a per-tick
   * coroutine) already ran one statement this step.
   *
   * @param clock the host's current time in ticks.
   * @param drain when true, waits are ignored and every pending statement runs immediately
   *   (Ponder uses it while jumping to a keyframe).
   * @return true when the coroutine has finished.
   */
  fun step(
    clock: Float,
    drain: Boolean = false,
  ): Boolean {
    if (finished) return true
    val previousCoroutine = interpreter.coroutine
    interpreter.coroutine = this
    var ranThisStep = false
    try {
      while (frames.isNotEmpty()) {
        if (perTick && ranThisStep && !drain) break
        val frame = frames.last()
        if (frame.index >= frame.block.statements.size) {
          frames.removeLast()
          continue
        }
        if (!drain && frame.nextTick > clock) break
        try {
          interpreter.executeStatement(frame.block.statements[frame.index], frame.scope)
        } catch (signal: CialloAwaitSignal) {
          frame.index++
          ranThisStep = true
          if (!drain) frame.nextTick = clock + signal.ticks
          continue
        }
        frame.index++
        ranThisStep = true
        if (!drain && frame.interval > 0f) frame.nextTick = clock + frame.interval
      }
      if (frames.isEmpty()) finished = true
    } catch (error: Throwable) {
      cancel()
      throw error
    } finally {
      interpreter.coroutine = previousCoroutine
    }
    return finished
  }
}
