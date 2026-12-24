package peroxicore.ponder.ui

import arc.*
import arc.files.*
import arc.input.*
import arc.scene.event.*
import arc.scene.style.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.*
import mindustry.gen.*
import mindustry.ui.*
import peroxicore.ciallo.*
import peroxicore.ponder.PonderCore
import peroxicore.ponder.api.*
import peroxicore.ponder.api.ciallo.*
import peroxicore.ui.*

/**
 * 用于编写思索场景（Ponder scene）的 Ciallo 代码编辑器。
 *
 * 脚本是「扁平文档」形式，第一条语句 `target @Blocks.x` 指定思索对象：
 *
 * ```
 * target @Blocks.itemSource
 * tag "blocks"
 * duration 10s
 * world(11, 11) {
 *   fillFloor @Blocks.stone
 * }
 * frame(1s) {
 *   at(2, 5) build @Blocks.itemSource
 * }
 * ```
 *
 * 「运行」会解析并在 [CialloPonder.environment] 里录制场景、注册进
 * [PonderRegistry]，然后直接打开思索界面；语法与运行时错误显示为对话框，不会中断游戏。
 *
 * 补全走 [CialloCodeLanguage]，因此 `build`/`at`/`frame` 等由 KSP 生成的场景表面在第一次
 * 打开编辑器时就已可用（[CialloPonder.editorLanguage] 会预先发布一次 binder 快照）。
 */
class CialloSceneEditor : PMobileDialog("Ciallo 思索场景") {

  /** 编辑器本体，语言绑定到共享的 Ponder 环境。 */
  val codeArea: PCodeArea =
    PCodeArea(
      DEFAULT_SCRIPT,
      PCodeArea.defaultStyle(),
      CialloPonder.editorLanguage(),
    )

  /** 最近一次运行成功生成的场景；`null` 表示还没运行成功过。 */
  var lastScene: peroxicore.ponder.scene.UnlockableContentPonder? = null
    private set

  /** Source text of the last successful run, so execution lines are only shown for it. */
  private var lastRunSource: String? = null

  init {
    setSize(Scl.scl(760f), Scl.scl(560f))
    cont.clearChildren()
    cont.margin(6f)

    cont.table(Styles.black6) { bar ->
      bar.margin(4f)
      bar.left()
      bar.defaults().size(Scl.scl(34f)).padLeft(Scl.scl(2f)).padRight(Scl.scl(2f))

      fun tool(icon: Drawable, tip: String, action: () -> Unit) {
        bar.button(icon, Styles.flati, action).tooltip(tip)
      }

      tool(Icon.playSmall, "运行并查看") { runScript() }
      tool(Icon.undoSmall, "撤销 (Ctrl+Z)") { codeArea.undo() }
      tool(Icon.redoSmall, "重做 (Ctrl+Y)") { codeArea.redo() }
      tool(Icon.saveSmall, "导出 .ciallo") { exportScript() }
      tool(Icon.downloadSmall, "导入 .ciallo") { importScript() }
      tool(Icon.refreshSmall, "格式化") { formatScript() }
      tool(Icon.copySmall, "复制") { Core.app.clipboardText = codeArea.text }
      tool(Icon.pasteSmall, "粘贴") { Core.app.clipboardText?.let { codeArea.insertAtCursor(it) } }

      bar.add().growX()
      // Fixed-width so the tools stay packed on the left and the run action reads as a button.
      bar
        .button("运行 (Ctrl+Enter)", Styles.flatt) { runScript() }
        .size(Scl.scl(170f), Scl.scl(30f))
        .padRight(Scl.scl(4f))
    }
    .growX()
    .row()

    cont.add(codeArea).grow().row()

    // Ctrl+Enter runs the scene, matching the usual "run this file" shortcut. The dialog is an
    // ancestor of the editor, so the capture listener sees the key before the text area does.
    // Enter also produces a separate `keyTyped('\n')`, which must be swallowed too — otherwise a
    // newline lands in the buffer right after the run.
    addCaptureListener(
      object : InputListener() {
        override fun keyDown(event: InputEvent, keycode: KeyCode): Boolean {
          if (Core.input.ctrl() && keycode == KeyCode.enter) {
            runScript()
            suppressNewline = true
            event.stop()
            return true
          }
          return false
        }

        override fun keyTyped(event: InputEvent, character: Char): Boolean {
          if (suppressNewline && (character == '\n' || character == '\r')) {
            suppressNewline = false
            event.stop()
            return true
          }
          return false
        }
      }
    )

    closeOnBackKey = true

    // Live execution position: PonderCore reports the 0-based source line the scene is
    // replaying; the editor stays visible and highlights that line. The callback is a dispatcher
    // into a registry so several editors/instances never overwrite each other's listener.
    PonderCore.addExecutionLineListener { line ->
      if (!isShown || lastScene == null || codeArea.text != lastRunSource) {
        codeArea.executionLine = null
      } else {
        codeArea.executionLine = line
      }
    }
    hidden {
      if (codeArea.executionLine != null) codeArea.executionLine = null
    }
  }

  /** Set when Ctrl+Enter ran the scene, so the matching `keyTyped('\n')` is dropped. */
  private var suppressNewline = false

  /**
   * The Ponder dialog is modal and calls `toFront()` whenever it is clicked; a non-modal editor
   * parked beside it would be pushed behind its dimming backdrop. Re-front every frame while both
   * are shown so the code stays visible and clickable.
   */
  override fun act(delta: Float) {
    super.act(delta)
    if (isShown && visible) {
      val parent = parent ?: return
      if (getZIndex() != parent.children.size - 1) toFront()
    }
  }

  /** Loads [source] into the editor buffer and shows the window (used by recorder exports). */
  fun openScript(source: String) {
    codeArea.replaceText(source)
    lastScene = null
    lastRunSource = null
    codeArea.executionLine = null
    show()
    toFront()
  }

  /** Parses the buffer, records the scene, then shows it. Failures are logged, never thrown. */
  fun runScript() {
    val source = codeArea.text
    if (source.isBlank()) {
      Vars.ui.showInfoFade("脚本为空")
      return
    }
    try {
      val scene = CialloPonder.define(source, "<editor>")
      lastScene = scene
      lastRunSource = source
      codeArea.executionLine = null
      Vars.ui.showInfoFade("已生成思索场景：${scene.name}")
      Core.app.post {
        PonderRegistry.show(scene.content)
        // Keep the editor visible next to the Ponder dialog and above it. Its size is left alone
        // so running a scene never shrinks the window; clampToParent only keeps it on screen.
        Core.app.post {
          visible = true
          toFront()
          val parentWidth = parent?.width ?: Core.graphics.width.toFloat()
          val parentHeight = parent?.height ?: Core.graphics.height.toFloat()
          x = x.coerceIn(0f, (parentWidth - width).coerceAtLeast(0f))
          y = y.coerceIn(0f, (parentHeight - height).coerceAtLeast(0f))
        }
      }
    } catch (e: Throwable) {
      reportFailure(e)
    }
  }

  /**
   * Reports a failed run without taking the game down.
   *
   * Ciallo syntax/runtime errors carry their source location, so their message is the useful
   * part; anything else keeps its stack trace. Both go to the log, and a short toast tells the
   * user which line failed — no modal exception dialog, which used to freeze the game on a typo.
   */
  private fun reportFailure(error: Throwable) {
    val label =
      when (error) {
        is CialloSyntaxException -> "语法错误"
        is CialloRuntimeException -> "运行错误"
        else -> "场景生成失败"
      }
    val detail = error.message ?: error.toString()
    if (error is CialloException) {
      Log.err("[Ciallo] @: @", label, detail)
    } else {
      Log.err("[Ciallo] @", label, error)
    }
    Vars.ui.showErrorMessage("$label：$detail")
  }

  /** Writes the buffer to a `.ciallo` file, named after the scene target when possible. */
  private fun exportScript() {
    FileChooser.export("scene", "ciallo") { file -> file.writeString(codeArea.text) }
  }

  /** Loads a `.ciallo` file into the buffer. */
  private fun importScript() {
    FileChooser.open("ciallo").submit { file: Fi ->
      Core.app.post {
        try {
          codeArea.replaceText(file.readString())
        } catch (e: Throwable) {
          Vars.ui.showException("读取失败", e)
        }
      }
    }
  }

  private fun formatScript() {
    if (!codeArea.format()) {
      Vars.ui.showErrorMessage("格式化失败：源码有语法错误")
    }
  }

  companion object {
    /** Starting buffer, mirroring the documented flat scene shape. */
    @JvmField
    val DEFAULT_SCRIPT: String =
      """
      target @Blocks.itemSource
      tag "blocks"
      duration 10s
      world(11, 11) {
        fillFloor @Blocks.stone
      }

      frame(1s) {
        at(2, 5) build @Blocks.itemSource
        at(5, 5).showConfig()
      }
      """.trimIndent() + "\n"
  }
}
