package peroxicore.scene

import arc.*
import arc.scene.*
import arc.scene.ui.*
import arc.util.*
import peroxicore.ciallo.*
import peroxicore.ciallo.host.*
import peroxicore.ciallo.value.*

/**
 * One step of a structural element path such as `config() child(5) child(5) click()`.
 *
 * Steps stay symbolic until a terminal action (`click`, `clickAt`, `highlight`) runs, so a scene
 * script can be defined once and replayed against whatever UI exists at that frame.
 */
sealed interface CialloQueryStep {
  data class Child(val index: Int) : CialloQueryStep

  data class Find(val name: String) : CialloQueryStep

  data class ImageButtonStep(val icon: String) : CialloQueryStep

  data class TextButtonStep(val text: String) : CialloQueryStep
}

/**
 * A lazy structural query into the live Ponder UI.
 *
 * `config child 5 child 5 click()` walks the currently shown building config table; `dialog
 * child 2 click()` walks the topmost dialog. Because the result is a query and not a concrete
 * [Element], it keeps working after the table has been rebuilt between recording and replay.
 *
 * The query is also a [CialloCallableValue], so `config()` and `dialog()` are usable as calls
 * while `config child 5 ...` reads members directly.
 */
class CialloElementQuery(
  private val root: () -> Element?,
  private val wrapElement: (Element) -> CialloValue,
  val steps: List<CialloQueryStep> = emptyList(),
  /** Intercepts `click`: when non-null the host records/defers instead of clicking immediately. */
  private val intercept: ((CialloElementQuery, Float?, Float?) -> Boolean)? = null,
) : CialloCallableValue {
  override val kind: CialloKind get() = CialloKind.Host

  /** Its own member surface, used when [call] returns a child query. */
  override val members: CialloMembers get() = queryMembers

  override fun display(): String = "ui-query"

  /** Resolves the current element this query points at, or null when the path misses. */
  fun resolve(): Element? {
    var current = root() ?: return null
    for (step in steps) {
      val group = current as? Group
      current =
        when (step) {
          is CialloQueryStep.Child -> group?.let { ElementQuery.childOrNull(it, step.index) }
          is CialloQueryStep.Find -> group?.find<Element>(step.name)
          is CialloQueryStep.ImageButtonStep -> group?.let { ElementQuery.imageButtonOrNull(it, step.icon) }
          is CialloQueryStep.TextButtonStep -> group?.let { ElementQuery.textButtonOrNull(it, step.text) }
        } ?: return null
    }
    return current
  }

  /** Appends one step to the path. */
  fun step(step: CialloQueryStep): CialloElementQuery =
    CialloElementQuery(root, wrapElement, steps + step, intercept)

  /** Highlights and clicks the resolved element. */
  fun click(
    x: Float? = null,
    y: Float? = null,
  ) {
    if (intercept?.invoke(this, x, y) == true) return
    val element = resolve() ?: return
    (Core.scene as? POCScene)?.highlight(element)
    if (x != null && y != null) {
      ElementInteraction.clickAt(element, x, y)
    } else {
      ElementInteraction.click(element)
    }
  }

  override fun call(context: CialloCallContext, args: List<CialloValue>): CialloValue {
    if (args.isNotEmpty()) throw CialloRuntimeException("ui-query takes no arguments")
    return this
  }

  companion object {
    /** Names [query] answers through the table fallbacks. */
    val QUERY_MEMBERS: List<String> =
      listOf("child", "childOrNull", "find", "imageButton", "textButton", "highlight", "clickIndicator", "clickAt", "label", "click", "element")

    private fun numberValue(value: CialloValue): Float? =
      when (value) {
        is CialloInt -> value.value.toFloat()
        is CialloFloat -> value.value
        is CialloTime -> value.ticks
        else -> null
      }

    private fun intArg(name: String, args: List<CialloValue>): Int {
      if (args.size != 1) throw CialloRuntimeException("'$name' expects 1 argument")
      return when (val value = args[0]) {
        is CialloInt -> value.value
        is CialloFloat -> value.value.toInt()
        else -> throw CialloRuntimeException("'$name' expects an Int")
      }
    }

    private fun textArg(name: String, args: List<CialloValue>): String {
      if (args.size != 1) throw CialloRuntimeException("'$name' expects 1 argument")
      return when (val value = args[0]) {
        is CialloStr -> value.value
        else -> value.render()
      }
    }

    private fun numberArg(args: List<CialloValue>, what: String): Float {
      if (args.size != 2) throw CialloRuntimeException("'$what' expects 2 arguments")
      return when (val value = args[0]) {
        is CialloInt -> value.value.toFloat()
        is CialloFloat -> value.value
        else -> throw CialloRuntimeException("'$what' expects a number")
      }
    }

    private fun query(
      context: CialloCallContext,
      element: CialloElementQuery,
      name: String,
      args: List<CialloValue>,
    ): CialloValue? =
      when (name) {
        "child", "childOrNull" -> element.step(CialloQueryStep.Child(intArg(name, args)))
        "find" -> element.step(CialloQueryStep.Find(textArg(name, args)))
        "imageButton" -> element.step(CialloQueryStep.ImageButtonStep(textArg(name, args)))
        "textButton" -> element.step(CialloQueryStep.TextButtonStep(textArg(name, args)))
        "highlight" -> {
          val label = args.getOrNull(0)?.let { (context.resolve(it) as? CialloStr)?.value }
          val side = args.getOrNull(1)?.let { context.int(it, "highlight side") } ?: Align.center
          element.resolve()?.let { (Core.scene as? POCScene)?.highlight(it, label = label, labelSide = side) }
          CialloNil.INSTANCE
        }
        "clickIndicator" -> {
          // `config child 5 clickIndicator()` — plays the click-indicator sprite on the element,
          // matching Element.clickIndicator from the Ponder scene surface.
          val hold = args.getOrNull(0)?.let { numberValue(it) } ?: 0.12f
          val fade = args.getOrNull(1)?.let { numberValue(it) } ?: 0.9f
          val size = args.getOrNull(2)?.let { numberValue(it) } ?: 48f
          val anchor = args.getOrNull(3)?.let { context.int(it, "clickIndicator anchor") } ?: Align.center
          element.resolve()?.let {
            (Core.scene as? POCScene)?.clickIndicator(it, hold = hold, fade = fade, size = size, anchor = anchor)
          }
          CialloNil.INSTANCE
        }
        "label" -> {
          // `dialog child 2 label "说明"` — shows the text beside the resolved element with a leader
          // line, matching Element.label from the Ponder scene surface.
          val text = args.firstOrNull()?.let { (context.resolve(it) as? CialloStr)?.value } ?: ""
          val side = args.getOrNull(1)?.let { context.int(it, "label side") } ?: Align.center
          element.resolve()?.let { (Core.scene as? POCScene)?.label(it, text, side = side) }
          CialloNil.INSTANCE
        }
        "click" -> {
          element.click()
          CialloNil.INSTANCE
        }
        "clickAt" -> {
          val x = numberArg(args, "clickAt")
          val y =
            when (val value = args[1]) {
              is CialloInt -> value.value.toFloat()
              is CialloFloat -> value.value
              else -> throw CialloRuntimeException("'clickAt' expects a number")
            }
          element.click(x, y)
          CialloNil.INSTANCE
        }
        "element" -> element.resolve()?.let { element.wrapElement(it) } ?: CialloNil.INSTANCE
        else -> null
      }

    /** Shared members of every query: child/find/... plus the terminal click/highlight. */
    val queryMembers: CialloMembers by lazy {
      memberTable {
        memberFallback { context, value, name ->
          (value as? CialloElementQuery)?.let { query(context, it, name, emptyList()) }
        }
        callFallback { context, value, name, args ->
          (value as? CialloElementQuery)?.let { query(context, it, name, args) }
        }
        // The query table answers these through its fallbacks; listing them lets completion and
        // `apply { highlight() }`-style blocks resolve them.
        for (name in QUERY_MEMBERS) dynamicName(name)
      }
    }
  }
}

/**
 * Builds a query value over a live root provider, wrapped through [binder] so query children
 * become the same host values as any other UI element (`child 5 click()`).
 */
fun elementQuery(
  root: () -> Element?,
  binder: CialloHostBinder,
  intercept: ((CialloElementQuery, Float?, Float?) -> Boolean)? = null,
): CialloElementQuery = CialloElementQuery(root, { binder.wrap(it) }, intercept = intercept)
