package peroxicore.ui

import arc.files.*
import arc.scene.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import mindustry.gen.*
import mindustry.ui.*

/**
 * 浏览若干根条目的文件树。
 *
 * 用 Arc 的 [TreeElement] 渲染：每个根条目是一个顶层节点（目录可展开、文件可点击），目录可展开，
 * 点击文件触发 [onSelect]。目录节点不参与选中，点击目录名或左侧展开箭头都只切换展开状态。
 *
 * @param roots 顶层条目列表
 * @param fileFilter 只保留匹配的文件；目录始终显示
 * @param onSelect 点击文件时回调
 * @param initiallyExpanded 首次构建时展开所有目录
 */
class FileTree @JvmOverloads constructor(
  val roots: List<Root>,
  val fileFilter: (Fi) -> Boolean = { true },
  var onSelect: (Fi) -> Unit = {},
  initiallyExpanded: Boolean = false,
) : Table() {

  /** 一个顶层条目：显示在树最上层，目录可展开、文件可点击。 */
  class Root(val name: String, val fi: Fi)

  val tree: TreeElement = TreeElement(
    TreeElement.TreeStyle(Styles.defaultTree.plus, Styles.defaultTree.minus, Styles.flatOver).apply {
      background = Styles.defaultTree.background
      over = Styles.defaultTree.over
    }
  )

  val pane: ScrollPane = ScrollPane(tree, Styles.smallPane).apply {
    setScrollingDisabled(true, false)
    setFadeScrollBars(true)
    setOverscroll(false, false)
  }

  init {
    add(pane).grow()
    refresh(initiallyExpanded)
  }

  /** 重新读取 [roots] 的内容；[expand] 为真时展开所有目录。 */
  @JvmOverloads
  fun refresh(expand: Boolean = false) {
    tree.clearChildren()
    for (root in roots) {
      if (!root.fi.exists()) continue
      val node = if (root.fi.isDirectory) dirNode(root.name, root.fi) else fileNode(root.name, root.fi)
      tree.add(node)
      if (expand) node.expandAll()
    }
  }

  /** 选中 [fi] 对应的节点并展开其祖先；节点尚未生成时忽略。 */
  fun select(fi: Fi) {
    val node = tree.findNode(fi) ?: return
    node.expandTo()
    tree.selection.set(node)
  }

  private fun childrenOf(dir: Fi): List<Fi> =
    dir.list()
      .filter { it.isDirectory || fileFilter(it) }
      .sortedWith(compareBy<Fi>({ if (it.isDirectory) 0 else 1 }, { it.name().lowercase() }))

  private fun dirNode(label: String, fi: Fi): TreeElement.TreeElementNode {
    val text = Label(label, Styles.defaultLabel)
    val node = TreeElement.TreeElementNode(text)
    node.setObject(fi)
    node.setIcon(Icon.folderSmall)
    // 目录不参与选中：选中态只留给文件；点击目录名也能展开/折叠。
    node.setSelectable(false)
    node.children { add ->
      for (child in childrenOf(fi)) add.get(nodeOf(child))
    }
    text.clicked { node.isExpanded = !node.isExpanded }
    return node
  }

  private fun nodeOf(fi: Fi): TreeElement.TreeElementNode {
    if (fi.isDirectory) return dirNode(fi.name(), fi)
    return fileNode(fi.name(), fi)
  }

  private fun fileNode(label: String, fi: Fi): TreeElement.TreeElementNode {
    val text = Label(label, Styles.defaultLabel)
    val node = TreeElement.TreeElementNode(text)
    node.setObject(fi)
    node.setIcon(Icon.fileSmall)
    text.clicked {
      tree.selection.set(node)
      onSelect(fi)
    }
    return node
  }
}
