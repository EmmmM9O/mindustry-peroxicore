package peroxicore.scene

import arc.scene.*
import arc.scene.ui.*
import peroxicore.ciallo.*
import peroxicore.ciallo.host.*
import peroxicore.ciallo.value.*
import peroxicore.struct.*

/**
 * 把 [ElementQuery] 暴露给 Ciallo。
 *
 * 全部挂在 `Element` 上，`Table`/`Group` 这些子类自动继承——Ciallo 的 `wrap` 按「最后一个
 * `isInstance` 的 alias」选成员表，单独给 `Group` 再注册一张表会让 `Table` 丢掉 `Element` 的
 * 那批方法（`click` / `highlight` / `drag`），所以这里统一在 `Element` 上按类型分流。
 *
 * 查找函数返回 `Element`，可以继续链式调用。
 */
object CialloElementQueries{
  /** 给 [environment] 注册 Element 系列的成员；重复调用是空操作。 */
  fun install(environment: CialloEnvironment){
    if(!installed.add(environment)) return
    environment.value(Element::class.java) { element -> CialloHostValue(element, "Element", elementMembers) }
    environment.completionHints.putAll(hints)
  }

  /**
   * Wraps [element] using [members] as its member surface, so an Element that also came from the
   * Ponder binder keeps click/highlight and the query members.
   */
  fun wrap(
    element: Element,
    members: CialloMembers = elementMembers,
  ): CialloHostValue = CialloHostValue(element, "Element", members)

  private val installed = linkedSetOf<CialloEnvironment>()

  private val hints: Map<String, String> =
    linkedMapOf(
      "children" to "children  // 直接子元素数量",
      "child" to "child(index: Int)  // 第 index 个直接子元素",
      "childOrNull" to "childOrNull(index: Int)",
      "find" to "find(\"name\")",
      "imageButton" to "imageButton(\"starSmall\")",
      "textButton" to "textButton(\"OK\")",
    )

  /** Shared member table of wrapped [Element] values (returned by `ui`/`screenHit` too). */
  val members: CialloMembers
    get() = elementMembers

  /** Builds the Element member table with a custom element wrapper (binder-aware). */
  fun buildMembers(wrap: (Element, CialloMembers) -> CialloValue): CialloMembers {
    lateinit var table: CialloMembers
    table =
      memberTable {
        // Chain children keep the receiver's own (often composite) table, so `ui("next") child 2
        // click()` still exposes click/highlight from the Ponder binder surface.
        val wrapElement: (Element?, CialloValue) -> CialloValue = { element, receiver ->
          if (element == null) CialloNil.INSTANCE
          else wrap(element, (receiver as? CialloHostValue)?.members ?: table)
        }
        property("children") { _, value ->
        CialloInt((value.hostElement as? Group)?.childCount() ?: 0)
      }

      method("child") { context, value, args ->
        requireArgs("child", args, 1)
        val group = value.requireGroup("child")
        wrapElement(ElementQuery.child(group, context.index(args[0], group.childCount())), value)
      }

      method("childOrNull") { context, value, args ->
        requireArgs("childOrNull", args, 1)
        val group = value.requireGroup("childOrNull")
        wrapElement(ElementQuery.childOrNull(group, context.int(args[0], "childOrNull")), value)
      }

      method("find") { context, value, args ->
        requireArgs("find", args, 1)
        val group = value.requireGroup("find")
        wrapElement(group.find<Element>(context.format(args[0])), value)
      }

      method("imageButton") { context, value, args ->
        requireArgs("imageButton", args, 1)
        val group = value.requireGroup("imageButton")
        wrapElement(group.imageButton(context.format(args[0])), value)
      }

      method("imageButtonOrNull") { context, value, args ->
        requireArgs("imageButtonOrNull", args, 1)
        val group = value.requireGroup("imageButtonOrNull")
        wrapElement(group.imageButtonOrNull(context.format(args[0])), value)
      }

      method("textButton") { context, value, args ->
        requireArgs("textButton", args, 1)
        val group = value.requireGroup("textButton")
        wrapElement(group.textButton(context.format(args[0])), value)
      }

      method("textButtonOrNull") { context, value, args ->
        requireArgs("textButtonOrNull", args, 1)
        val group = value.requireGroup("textButtonOrNull")
        wrapElement(group.textButtonOrNull(context.format(args[0])), value)
      }
      }
    return table
  }

  private val elementMembers: CialloMembers by lazy {
    buildMembers { element, members -> CialloHostValue(element, "Element", members) }
  }

  private val CialloValue.hostElement: Element
    get() = hostValue as? Element ?: throw CialloRuntimeException("'$this' is not an Element")

  private fun CialloValue.requireGroup(name: String): Group =
    hostElement as? Group
      ?: throw CialloRuntimeException(
        "'$name' needs a container (Group/Table), got ${hostElement.javaClass.simpleName}"
      )
}
