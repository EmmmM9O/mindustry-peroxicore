package peroxicore.ui

import arc.files.*
import arc.graphics.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.*
import mindustry.ui.*
import peroxicore.*
import universe.ui.markdown.*

/**
 * 游戏内 Markdown 文档阅读器。
 *
 * 左侧是用 [FileTree] 浏览所有已启用 mod 内 `docs/` 目录的文件树（每个 mod 一个根节点，显示
 * mod 的显示名），右侧用 UniverseKit 的 [Markdown] 渲染选中的文档。`docs/` 由各 mod 的
 * `processResources` 打进 jar 根目录，运行时从 mod 根目录读。
 */
class DocReaderDialog : PMobileDialog("文档") {

  /** 代码块由 [PCodeBlockProvider] 渲染，字体/高亮走 [PConfig]（lwjgl 模块会注入 `PLabelCodeTextFactory`）。 */
  private val readerStyle: Markdown.MarkdownStyle = MarkdownStyles.makeDefault().apply {
    // 无 lwjgl 字体模块时的 arc 回退字体，带 `Fonts.def` 回退以显示中文。
    codeFont = Markdown.FontEntry(
      fontModifier = Fonts.monospace,
      colorModifier = Color.lightGray,
    )
    // 代码块/表格的横向 ScrollPane 在 [ReaderMarkdown] 里关掉了 flick 手势（避免抢外层竖向滑动），
    // 这里给它们配一个可拖的横向滚动条，长行仍能左右看。
    sliderStyle = Styles.horizontalPane
  }

  /**
   * 右侧的 Markdown 渲染元素；切换文档时通过 [Markdown.setDocument] 替换内容。
   *
   * 用子类在每次布局后关掉内嵌 [ScrollPane] 的拖拽手势：代码块和表格各自包了一层
   * ScrollPane，它们会抢走 touchDown 做横向拖拽，导致外层文档在代码块/表格上无法上下滑动。
   */
  val markdown: Markdown = ReaderMarkdown("", readerStyle, PCodeBlockProvider())

  /** 给 [markdown] 垫底的自绘背景容器；Markdown 自己只画内容，不画底。 */
  private val documentTable: Table = Table(Styles.black6).apply {
    top().left()
    add(markdown).growX().top().left().pad(12f)
  }

  /** 承载 [markdown] 的滚动面板。 */
  val documentPane: ScrollPane

  /** 左侧文件树；找不到 `docs/` 时为 `null`。 */
  var documentTree: FileTree? = null
    private set

  /** 当前打开的文档。 */
  var currentFile: Fi? = null
    private set

  init {
    setSize(Scl.scl(760f), Scl.scl(520f))
    cont.clearChildren()

    markdown.directlyOpenUrl()
    documentPane = ScrollPane(documentTable, Styles.defaultPane).apply {
      setScrollingDisabled(true, false)
      setFadeScrollBars(false)
      setOverscroll(false, false)
    }

    val roots = docRoots()
    if (roots.isEmpty()) {
      cont.add(Label("找不到 docs 目录", Styles.defaultLabel)).center().grow()
    } else {
      val tree = FileTree(
        roots = roots,
        fileFilter = { it.extEquals("md") || it.extEquals("markdown") },
        onSelect = { openDocument(it) },
        initiallyExpanded = true,
      )
      documentTree = tree

      cont.table { split ->
        split.add(tree).width(220f).growY()
        split.image(Styles.accentDrawable).width(1f).growY().padLeft(4f).padRight(4f)
        split.add(documentPane).grow()
      }.grow()

      // 只默认打开 Welcome 文档，不自动打开其它文档。
      welcomeDoc(roots)?.let { openDocument(it) }
    }
    closeOnBackKey = true
  }

  /** 打开 [file] 并把它渲染到右侧。 */
  fun openDocument(file: Fi) {
    currentFile = file
    title.setText("文档 · ${file.name()}")
    val text = runCatching { file.readString() }.getOrElse { e ->
      "# 读取失败\n\n`${e.message ?: e.javaClass.simpleName}`"
    }
    markdown.setDocument(prepareMarkdown(text))
    documentPane.setScrollPercentY(0f)
    documentPane.updateVisualScroll()
  }

  /** 所有 `docs/` 下的子文件夹作为顶层根节点（如 `ciallo`、`ponder`）直接列在树根，并附带 docs 直系文件。 */
  private fun docRoots(): List<FileTree.Root> {
    val mods = Vars.mods ?: return emptyList()
    val out = ArrayList<FileTree.Root>()
    mods.orderedMods().each { mod ->
      val docs = mod.root.child("docs")
      if (!docs.exists() || !docs.isDirectory) return@each
      for (child in docs.list()) {
        if (child.isDirectory) {
          out.add(FileTree.Root(child.name(), child))
        } else if (child.extEquals("md") || child.extEquals("markdown")) {
          out.add(FileTree.Root(child.name(), child))
        }
      }
    }
    return out
  }

  /** 找到唯一的 Welcome 文档（`Welcome.md`），没有则返回 null。 */
  private fun welcomeDoc(roots: List<FileTree.Root>): Fi? {
    for (root in roots) {
      val files = ArrayList<Fi>()
      if (root.fi.isDirectory) root.fi.walk { files.add(it) } else files.add(root.fi)
      files.firstOrNull { it.nameWithoutExtension().equals("Welcome", ignoreCase = true) }?.let { return it }
    }
    return null
  }

  /**
   * 送入解析器前的预处理：
   *
   * - 把正文字体缺失的字符换成近似文本（例如 `→` U+2192 不在 Mindustry 的 `font.woff` 里，
   *   UniverseKit 的 `drawTextWrap` 会因 `data.getGlyph(c)` 为 `null` 抛 NPE，布局从该段起中断）；
   * - 补全 GFM 表格缺省对齐。
   */
  private fun prepareMarkdown(source: String): String {
    val font = readerStyle.textFont.fontModifier
    val fixed =
      if (font == null) source
      else buildString(source.length) {
        for (ch in source) {
          if (ch.code < 0x80 || font.data.getGlyph(ch) != null) append(ch)
          else append(REPLACEMENTS[ch] ?: '?')
        }
      }
    return normalizeTableAlignments(fixed)
  }

  /**
   * GFM 表格的单元格没有写对齐（`|---|---|`）时，commonmark 给出的 `alignment` 是 `null`，
   * UniverseKit 的 `BaseProvider` 会在无 `else` 的 `when` 里抛异常并让后续内容全部不渲染；
   * 这里在送入解析器前给缺对齐的单元格补上左对齐 `:`。
   */
  private fun normalizeTableAlignments(source: String): String {
    val lines = source.split("\n").toMutableList()
    // 表格分隔行：每个单元格仅由 `-`、`:` 和空白组成，且至少含一个 `-`。
    fun isSeparator(line: String): Boolean {
      if ('|' !in line || '-' !in line) return false
      val cells = line.trim().trim('|').split('|')
      return cells.isNotEmpty() && cells.all { cell ->
        val t = cell.trim()
        t.isNotEmpty() && t.all { it == '-' || it == ':' || it == ' ' } && t.any { it == '-' }
      }
    }
    for (i in lines.indices) {
      if (!isSeparator(lines[i])) continue
      lines[i] = lines[i].split('|').joinToString("|") { cell ->
        val t = cell.trim()
        if (t.isEmpty() || ':' in t) cell
        else cell.replace(t, ":$t")
      }
    }
    return lines.joinToString("\n")
  }

  /** `Markdown` 子类：布局后禁用后代 ScrollPane 的 flick 手势，让竖向拖拽冒泡到外层文档面板。 */
  private class ReaderMarkdown(
    content: String,
    style: Markdown.MarkdownStyle,
    provider: universe.ui.markdown.MarkdownProvider,
  ) : Markdown(content, style, provider) {
    override fun layout() {
      super.layout()
      disableNestedFlickScroll()
    }

    private fun disableNestedFlickScroll() {
      // ScrollPane 的 flickScroll 字段是包私有的，没有 getter；setFlickScroll(false) 是幂等的。
      forEach { if (it is ScrollPane) it.setFlickScroll(false) }
    }
  }

  companion object {
    /** 正文字体缺失字符的替代文本（font.woff 没有 U+2192 箭头，用 ASCII `->` 代替）。 */
    private val REPLACEMENTS = mapOf('\u2192' to "->")


  }
}
