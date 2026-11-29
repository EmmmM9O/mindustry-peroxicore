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
import mindustry.ui.*
import peroxicore.ciallo.*

class DebugTools : FloatingTable() {
  var visibleC = false
  val visButton: ImageButton
  val codeButton: ImageButton
  val codeSettingsButton: ImageButton
  val keyboardButton: ImageButton
  val contentTable: Table
  lateinit var buttonsBar: Table
  val defSize = 48f

  /** 调试用代码编辑器，按钮控制它显示的弹窗。 */
  val codeArea = PCodeArea("", language = CodeLanguage.CIALLO)

  /** 承载 [codeArea] 的弹窗；首次打开时才创建。 */
  private val codeDialog: PMobileDialog by lazy { buildCodeDialog() }

  /** [codeArea] 的编辑选项面板；首次打开时才创建。 */
  private val codeSettingsDialog: PMobileDialog by lazy { buildCodeSettingsDialog() }

  /** 给 [codeArea] 输入符号的小键盘；移动端没有物理键位时用。 */
  private val keyboardTable: KeyboardTable by lazy { KeyboardTable() }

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

    contentTable = Table(Styles.black6).apply {}
    contentTable.visible = visibleC

    table { table ->
        table.table().row()
        table
          .table { buttons ->
            buttonsBar = buttons
            buttons.add(dragButton).size(defSize)
            buttons.add(visButton).size(defSize)
            buttons.add(codeButton).size(defSize)
            buttons.add(codeSettingsButton).size(defSize)
            buttons.add(keyboardButton).size(defSize)
          }
          .height(defSize)
          .center()
        table.table().row()
      }
      .uniformX()
      .uniformY()
      .height(defSize)
      .fill()
    row()


    add(contentTable).width(400f).height(400f)
    Core.scene.add(this)
    loadPosition()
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

        // Toolbar above the editor; a compact strip so it eats little of the code area.
        cont.table(Styles.black6) { bar ->
          bar.margin(4f)
          bar.defaults().height(Scl.scl(34f)).padLeft(2f).padRight(2f)

          fun tool(icon: Drawable, tip: String, action: () -> Unit) {
            bar.button(icon, Styles.cleari, action).size(Scl.scl(38f)).tooltip(tip)
          }

          tool(Icon.copy, "复制") { Core.app.clipboardText = codeArea.text }
          tool(Icon.paste, "粘贴") {
            Core.app.clipboardText?.let { codeArea.insertAtCursor(it) }
          }
          tool(Icon.save, "导出") { exportCode() }
          tool(Icon.download, "导入") { importCode() }
          tool(Icon.refreshSmall, "格式化") { formatCode() }
        }
        .growX()
        .row()

        cont.add(codeArea).grow().row()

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

  /** Runs the Ciallo formatter over the buffer. */
  private fun formatCode() {
    try {
      codeArea.replaceText(CialloFormatter.format(codeArea.text, codeArea.language.indentUnit))
    } catch (e: Throwable) {
      Vars.ui.showException("格式化失败", e)
    }
  }

  /** Options for [codeArea]: toggle each editing assist without restarting the game. */
  private fun buildCodeSettingsDialog(): PMobileDialog =
    PMobileDialog("Code Area 设置")
      .apply {
        setSize(Scl.scl(400f), Scl.scl(340f))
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

        toggle("自动配对括号", codeArea.autoPair) { codeArea.autoPair = it }
        toggle("自动缩进（回车）", codeArea.autoIndent) { codeArea.autoIndent = it }
        toggle("输入闭合括号时退缩进", codeArea.autoDedent) { codeArea.autoDedent = it }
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

          fun key(code: KeyCode, label: String) =
            pad.button(label, Styles.flatt) { codeArea.pressKey(code) }
          fun blank() = pad.add()

          // Row 1: [blank] ↑ ⌫
          blank()
          key(KeyCode.up, "↑")
          key(KeyCode.backspace, "⌫")
          pad.row()

          // Row 2: ← ↓ →  (the WASD cross)
          key(KeyCode.left, "←")
          key(KeyCode.down, "↓")
          key(KeyCode.right, "→")
          pad.row()

          // Row 3: [blank] [blank] Del
          blank()
          blank()
          key(KeyCode.forwardDel, "Del")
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
