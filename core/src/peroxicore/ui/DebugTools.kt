package peroxicore.ui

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
import mindustry.graphics.*
import mindustry.ui.*

import peroxicore.scene.*
import peroxicore.util.*

class DebugTools : FloatingTable() {
  var visibleC = false
  val visButton: ImageButton
  val codeButton: ImageButton
  val codeSettingsButton: ImageButton
  val keyboardButton: ImageButton
//  val highlightButton: ImageButton
  val logButton: ImageButton
  val docsButton: ImageButton
  val contentTable: Table
  lateinit var buttonsBar: Table
  val defSize = 48f

  /** 调试用代码编辑器，按钮控制它显示的弹窗。 */
  val codeArea = PCodeArea("", language = CodeLanguage.JAVASCRIPT)

  /** 承载 [codeArea] 的弹窗；首次打开时才创建。 */
  private val codeDialog: PMobileDialog by lazy { buildCodeDialog() }

  /** [codeArea] 的编辑选项面板；首次打开时才创建。 */
  private val codeSettingsDialog: PMobileDialog by lazy { buildCodeSettingsDialog() }

  /** 游戏内日志查看器；首次打开时才创建。 */
  private val logDialog: PMobileDialog by lazy { buildLogDialog() }

  /** 游戏内文档阅读器；首次打开时才创建。 */
  private val docReaderDialog: DocReaderDialog by lazy { buildDocReaderDialog() }

  /** 给 [codeArea] 输入符号的小键盘；移动端没有物理键位时用。 */
  private val keyboardTable: KeyboardTable by lazy { KeyboardTable() }

  /** [codeArea] 的执行结果，显示在编辑器下方；每次执行替换为本次输出。 */
  private val outputText = StringBuilder()
  private var outputLabel: Label? = null
  private var outputPane: ScrollPane? = null
  private var outputCell: Cell<ScrollPane>? = null

  /** Output strip height (unscaled; `Cell.height` applies the screen scale itself). */
  private val outputHeight = 120f

  /** Retained output history, in lines; older runs are dropped from the top. */
  private val outputLines = 200

  init {
    key = "peroxicore-debug-tools"
    reset()
    visButton =
      ImageButton(
        ImageButton.ImageButtonStyle(Styles.cleari).apply {
          imageUp = Icon.eyeOffSmall
          imageChecked = Icon.eyeSmall
        }
      )
    visButton.changed {
      visibleC = !visibleC
      contentTable.visible = visibleC
    }

    // 与 visButton 一样用 Small 变体，字形大小才和相邻按钮一致。
    codeButton = ImageButton(Icon.terminalSmall, Styles.clearTogglei)
    codeButton.changed {
      if (codeButton.isChecked) codeDialog.show() else codeDialog.hide()
    }

    codeSettingsButton = ImageButton(Icon.settingsSmall, Styles.clearTogglei)
    codeSettingsButton.changed {
      if (codeSettingsButton.isChecked) codeSettingsDialog.show() else codeSettingsDialog.hide()
    }

    keyboardButton = ImageButton(Icon.treeSmall, Styles.clearTogglei)
    keyboardButton.changed {
      if (keyboardButton.isChecked) keyboardTable.show() else keyboardTable.hide()
    }

    logButton = ImageButton(Icon.listSmall, Styles.clearTogglei)
    logButton.changed {
      if (logButton.isChecked) logDialog.show() else logDialog.hide()
    }

    docsButton = ImageButton(Icon.bookSmall, Styles.clearTogglei)
    docsButton.changed {
      if (docsButton.isChecked) docReaderDialog.show() else docReaderDialog.hide()
    }

    // 高亮自测：点一下就把按钮行高亮一次，用来在游戏里看闪烁 + 淡出的效果。
    /*
    highlightButton = ImageButton(Icon.starSmall, Styles.cleari)
    highlightButton.clicked {
      val scene = Core.scene as? POCScene
      if (scene == null) {
        Log.warn("[DebugTools] Core.scene 不是 POCScene：@", Core.scene?.javaClass)
      } else {
        val target = buttonsBar
        scene.highlight(target)
        // 自查用：同时打自身尺寸、舞台矩形和屏幕矩形，三者能互相核对。
        val stage = ElementBounds.stageBounds(target, Tmp.r3)
        val screen = ElementBounds.screenBounds(target, Tmp.r1)
        Log.info(
          "[DebugTools] x=@ y=@ w=@ h=@ stage=@ screen=@",
          target.x, target.y, target.width, target.height, stage, screen
        )
      }
    }*/

    contentTable = Table(Styles.black6).apply {}
    contentTable.visible = visibleC

    table { table ->
        table
          .table { buttons ->
            buttonsBar = buttons
            buttons.add(dragButton).size(defSize)
            buttons.add(visButton).size(defSize)
            buttons.add(codeButton).size(defSize)
            buttons.add(codeSettingsButton).size(defSize)
            buttons.add(keyboardButton).size(defSize)
//            buttons.add(highlightButton).size(defSize)
            buttons.add(logButton).size(defSize)
            buttons.add(docsButton).size(defSize)
          }
          .height(defSize)
          .center()
      }
      .uniformX()
      .uniformY()
      .height(defSize)
      .fill()
    row()


    add(contentTable).width(400f).height(400f)
    Core.scene.add(this)
    (Core.scene as? POCScene)?.addKeepOnTop(this)
    // 直接挂在 root 下的表格没有父布局给它设尺寸，width/height 会一直是 0：
    // 必须先 pack()，否则 clampToParent、savePosition 和 ElementBounds 都量不到真实范围。
    pack()
    loadPosition()
  }

  /**
   * Keeps the toolbar above dialogs and floating windows: dialogs call `toFront()` when clicked
   * or shown, so without this the debug panel would be covered by them.
   */
  override fun act(delta: Float) {
    super.act(delta)
    if (!visible) return
    val parent = parent ?: return
    if (getZIndex() != parent.children.size - 1) toFront()
  }

  /**
   * 弹窗默认就是非模态（[PMobileDialog] 自己处理焦点与输入），所以这里不需要额外设置。
   * `hidden` 里同步按钮状态，从返回键关掉弹窗后按钮不会仍显示为按下。
   */
  private fun buildCodeDialog(): PMobileDialog =
    PMobileDialog("Code Area")
      .apply {
        setSize(Scl.scl(620f), Scl.scl(460f))
        cont.clearChildren()

        // Toolbar above the editor: flat, square icon buttons (Styles.flati), left aligned so the
        // strip reads as one row of actions instead of stretched-out cells.
        cont.table(Styles.black6) { bar ->
          bar.margin(Scl.scl(4f))
          bar.left()
          bar.defaults().size(Scl.scl(34f)).padLeft(Scl.scl(2f)).padRight(Scl.scl(2f))

          fun tool(icon: Drawable, tip: String, action: () -> Unit) {
            bar.button(icon, Styles.flati, action).tooltip(tip)
          }

          tool(Icon.playSmall, "执行（JavaScript）") { runCode() }
          bar.image(Tex.whiteui, Pal.accent).width(Scl.scl(1f)).growY().padLeft(Scl.scl(4f)).padRight(Scl.scl(4f))
          tool(Icon.undoSmall, "撤销 (Ctrl+Z)") { codeArea.undo() }
          tool(Icon.redoSmall, "重做 (Ctrl+Y)") { codeArea.redo() }
          tool(Icon.copySmall, "复制") { Core.app.clipboardText = codeArea.text }
          tool(Icon.pasteSmall, "粘贴") {
            Core.app.clipboardText?.let { codeArea.insertAtCursor(it) }
          }
          tool(Icon.saveSmall, "导出") { exportCode() }
          tool(Icon.downloadSmall, "导入") { importCode() }
          tool(Icon.refreshSmall, "格式化") { formatCode() }
          tool(Icon.trashSmall, "清空输出") { clearOutput() }

          // Keeps the buttons packed on the left instead of spreading across the bar.
          bar.add().growX()
        }
        .growX()
        .row()

        cont.add(codeArea).grow().row()

        // Output strip under the editor. Its cell starts collapsed and grows when there is output,
        // so the editor keeps the whole area until the first run.
        val label = Label("", Styles.monoLabel).apply {
          setAlignment(Align.topLeft)
          setWrap(true)
        }
        outputLabel = label
        val pane = ScrollPane(label, Styles.noBarPane).apply {
          setScrollingDisabled(true, false)
          setFadeScrollBars(true)
          setOverscroll(false, false)
        }
        outputPane = pane
        outputCell = cont.add(pane).growX().height(0f)
        cont.row()

        shown { codeButton.setChecked(true) }
        hidden { codeButton.setChecked(false) }
        closeOnBackKey = true
      }

  /** Writes the editor contents to a `.ciallo` file. */
  private fun exportCode() {
    FileChooser.export("script", "ciallo") { file ->
      file.writeString(codeArea.text)
    }
  }

  /** Loads a `.ciallo` file into the editor. */
  private fun importCode() {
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

  /** Runs the current language's formatter over the buffer. */
  private fun formatCode() {
    if (!codeArea.format()) {
      Vars.ui.showErrorMessage("格式化失败：当前语言不支持格式化或源码有语法错误")
    }
  }

  /**
   * Executes the buffer through Mindustry's own Rhino engine ([Mods.getScripts]).
   *
   * Only JavaScript is supported there, so other languages are refused. [Scripts.runConsole]
   * already catches exceptions and returns their text, which is why the result is shown verbatim:
   * it is either the value of the last expression or the error message.
   */
  private fun runCode() {
    if (!codeArea.language.name.equals("javascript", true)) {
      setOutput("执行失败：当前语言不是 JavaScript")
      return
    }
    val result =
      try {
        Vars.mods.getScripts().runConsole(codeArea.text)
      } catch (e: Throwable) {
        // Engine startup or a native crash outside `runConsole`'s own try.
        Log.err(e)
        "执行失败：" + (e.message ?: e.javaClass.simpleName)
      }
    setOutput(result)
  }

  /**
   * Appends [text] to the output strip as one more run result and reveals it.
   *
   * The strip keeps a short history (capped at [outputLines]) so repeated runs can be compared; it
   * is cleared through the toolbar's trash button.
   */
  private fun setOutput(text: String) {
    if (outputText.isNotEmpty()) outputText.append('\n')
    outputText.append(text)
    val lines = outputText.lineSequence().toList()
    if (lines.size > outputLines) {
      outputText.setLength(0)
      outputText.append(lines.takeLast(outputLines).joinToString("\n"))
    }
    outputLabel?.setText(outputText)
    outputCell?.height(if (outputText.isEmpty()) 0f else outputHeight)
    // The cell changed size, so the dialog must lay out again (this walks up to the dialog).
    outputPane?.invalidateHierarchy()
    // The pane only knows its new max after the next layout pass.
    Core.app.post { outputPane?.setScrollPercentY(1f) }
  }

  private fun clearOutput() {
    outputText.setLength(0)
    outputLabel?.setText("")
    outputCell?.height(0f)
    outputPane?.invalidateHierarchy()
  }

  /** Debug-only Ciallo environment, so the Ciallo completer can be tried in game. */
  private val cialloEnvironment = peroxicore.ciallo.CialloEnvironment(output = { Log.info("[Ciallo] $it") })

  /** Languages the settings dialog can cycle through, with their display labels. */
  private val languages: List<Pair<String, () -> CodeLanguage>> =
    listOf(
      "JavaScript" to { CodeLanguage.JAVASCRIPT },
      "Ciallo" to { peroxicore.ciallo.CialloCodeLanguage.of(cialloEnvironment) },
      "Plain" to { CodeLanguage.PLAIN },
    )

  /**
   * In-game log viewer over [peroxicore.util.DebugLog].
   *
   * The buffer is polled in `update` and the label is only re-rendered when its version changes,
   * so scrolling stays put between frames and a chatty log costs nothing while nothing is logged.
   */
  private fun buildLogDialog(): PMobileDialog {
    var shownVersion = -1
    lateinit var pane: ScrollPane
    lateinit var label: Label

    return PMobileDialog("Log")
      .apply {
        setSize(Scl.scl(600f), Scl.scl(460f))
        cont.clearChildren()

        cont.table(Styles.black6) { bar ->
          bar.margin(Scl.scl(4f))
          bar.left()
          bar.defaults().size(Scl.scl(34f)).padLeft(Scl.scl(2f)).padRight(Scl.scl(2f))

          bar.button(Icon.trashSmall, Styles.flati) { DebugLog.clear() }.tooltip("清空")
          bar.button(Icon.copySmall, Styles.flati) {
            Core.app.clipboardText = DebugLog.snapshot().joinToString("\n") { "${it.timeText} ${it.text}" }
          }.tooltip("复制全部")
          bar.add().growX()
        }
        .growX()
        .row()

        label = Label("", Styles.monoLabel).apply {
          setAlignment(Align.topLeft)
          setWrap(true)
        }
        pane = ScrollPane(label, Styles.smallPane).apply {
          setScrollingDisabled(true, false)
          setFadeScrollBars(true)
          setOverscroll(false, false)
        }
        cont.add(pane).grow().row()

        update {
          val version = DebugLog.version
          if (version == shownVersion) return@update
          shownVersion = version
          // Keep the view pinned to the newest line only when it already was at the bottom.
          val atBottom = pane.scrollPercentY >= 0.99f
          label.setText(DebugLog.snapshot().joinToString("\n") { "${it.timeText} ${it.text}" })
          if (atBottom) pane.setScrollPercentY(1f)
        }

        shown { logButton.setChecked(true) }
        hidden { logButton.setChecked(false) }
        closeOnBackKey = true
      }
  }

  /** Opens the in-game markdown documentation reader over the mod's `docs/` folder. */
  private fun buildDocReaderDialog(): DocReaderDialog =
    DocReaderDialog().apply {
      shown { docsButton.setChecked(true) }
      hidden { docsButton.setChecked(false) }
    }

  /** Options for [codeArea]: toggle each editing assist without restarting the game. */
  private fun buildCodeSettingsDialog(): PMobileDialog =    PMobileDialog("Code Area 设置")
      .apply {
        setSize(Scl.scl(400f), Scl.scl(380f))
        cont.clearChildren()
        cont.margin(8f)
        cont.defaults().left().growX().padBottom(2f)

        fun toggle(label: String, initial: Boolean, apply: (Boolean) -> Unit) {
          cont.check(label, initial) { checked -> apply(checked) }
            .left()
            .padLeft(6f)
            .get()
            .imageCell
            .size(Scl.scl(26f))
          cont.row()
        }

        // Language switcher: cycles JavaScript -> Ciallo -> Plain, keeping the buffer.
        val languageButton =
          cont.button(codeArea.language.name.ifEmpty { "plain" }, Styles.flatt) {}
            .left()
            .padLeft(6f)
            .growX()
            .get()
        languageButton.clicked {
          val index = languages.indexOfFirst { it.first.equals(codeArea.language.name, true) }
          val next = languages[(index + 1).mod(languages.size)]
          codeArea.language = next.second()
          languageButton.setText(next.first)
          codeArea.invalidateHighlight()
        }
        cont.row()

        toggle("自动配对括号", codeArea.autoPair) { codeArea.autoPair = it }
        toggle("自动缩进（回车）", codeArea.autoIndent) { codeArea.autoIndent = it }
        toggle("输入闭合括号时退缩进", codeArea.autoDedent) { codeArea.autoDedent = it }
        toggle("输入时自动补全", codeArea.autoComplete) { codeArea.autoComplete = it }
        toggle("彩虹括号", codeArea.rainbowBrackets) { codeArea.rainbowBrackets = it }
        toggle("行号", codeArea.lineNumbers) { codeArea.lineNumbers = it }
        toggle("缩进参考线", codeArea.indentGuides) { codeArea.indentGuides = it }
        toggle("状态栏", codeArea.statusBar) { codeArea.statusBar = it }
        toggle("滚动条", codeArea.scrollBar) { codeArea.scrollBar = it }
        toggle("语法高亮", codeArea.highlight) {
          codeArea.highlight = it
          codeArea.invalidateHighlight()
        }

        shown { codeSettingsButton.setChecked(true) }
        hidden { codeSettingsButton.setChecked(false) }
        closeOnBackKey = true
      }

  /**
   * Compact on-screen keypad, as a floating panel rather than a dialog.
   *
   * Mobile keyboards usually lack Tab and the bracket keys, so each key goes straight to
   * [PCodeArea.typeCharacter] / [PCodeArea.pressKey] — the same path as hardware input, so
   * auto-pair, auto-indent and auto-dedent all apply.
   */
  private inner class KeyboardTable : FloatingTable() {
    private val keySize = Scl.scl(40f)

    init {
      key = "peroxicore-keyboard"
      reset()
      background = Tex.pane
      margin(2f)

      // Rebuild the layout: the base class left `dragButton` as the only child.
      clearChildren()
      add(dragButton).growX().height(Scl.scl(16f)).row()

      // Two blocks side by side: brackets/punctuation, then a WASD-style arrow cross. A wrapper row
      // keeps them on one line, and each block has its own grid so blank corner cells stay blank.
      table { row ->
        row.table { grid ->
          // No padding between keys: the grid reads as one solid block, which also keeps it small.
          grid.defaults().size(keySize)

          fun charKey(label: String, char: Char = label[0]) =
            grid.button(label, Styles.flatt) { codeArea.typeCharacter(char) }

          // Left block: brackets and punctuation, three rows of five.
          charKey("Tab", '\t')
          charKey("(")
          charKey(")")
          charKey("[")
          charKey("]")
          grid.row()

          charKey("{")
          charKey("}")
          charKey("\"")
          charKey("'")
          charKey("\\")
          grid.row()

          charKey("=")
          charKey(":")
          charKey(".")
          charKey("+")
          charKey("-")
        }

        row.table { pad ->
          pad.defaults().size(keySize)

          // Arrows are icon buttons: the UI font has no ↑↓←→ glyphs, so drawing them as text
          // produced blank cells.
          fun arrow(icon: Drawable, code: KeyCode) =
            pad.button(icon, Styles.cleari) { codeArea.pressKey(code) }
          fun textKey(code: KeyCode, label: String) =
            pad.button(label, Styles.flatt) { codeArea.pressKey(code) }
          fun blank() = pad.add()

          // Row 1: [blank] ↑ ⌫
          blank()
          arrow(Icon.up, KeyCode.up)
          textKey(KeyCode.backspace, "⌫")
          pad.row()

          // Row 2: ← ↓ →  (the WASD cross)
          arrow(Icon.left, KeyCode.left)
          arrow(Icon.down, KeyCode.down)
          arrow(Icon.right, KeyCode.right)
          pad.row()

          // Row 3: [blank] [blank] Del
          blank()
          blank()
          textKey(KeyCode.forwardDel, "Del")
        }
      }

      Core.scene.add(this)
      visible = false
      pack()
      loadPosition()
    }

    fun show() {
      visible = true
      toFront()
    }

    fun hide() {
      visible = false
      keyboardButton.setChecked(false)
    }
  }
}
