package peroxicore.ui

import arc.scene.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.pooling.*
import mindustry.ui.*
import org.commonmark.node.*
import peroxicore.PConfig
import universe.ui.markdown.*

/**
 * [Markdown.MarkdownDraw] adapter that lays a [PCodeBlock] out inside a markdown document,
 * mirroring the markdown module's own `DrawCodeBlock`.
 */
class PCodeBlockDraw private constructor() : Markdown.MarkdownDraw(), Markdown.ActivityDrawer {
  companion object {
    fun get(
      textFactory: CodeTextFactory,
      code: String,
      tag: String,
      sliderStyle: ScrollPane.ScrollPaneStyle,
      fontScale: Float,
      highlighter: CodeHighlighter?,
    ): PCodeBlockDraw = Pools.obtain(PCodeBlockDraw::class.java) { PCodeBlockDraw() }.apply {
      this.textFactory = textFactory
      this.code = code
      this.tag = tag
      this.sliderStyle = sliderStyle
      this.fontScale = fontScale
      this.highlighter = highlighter
    }
  }

  /** Language tag of the fenced block (the info string). */
  var tag: String = ""

  private var textFactory: CodeTextFactory = LabelCodeTextFactory()
  private var code: String = ""
  private var sliderStyle: ScrollPane.ScrollPaneStyle = Styles.noBarPane
  private var fontScale: Float = 1f
  private var highlighter: CodeHighlighter? = null

  private var realWidth = 0f
  private var realHeight = 0f
  private var block: PCodeBlock? = null

  override val activeElement: Element
    get() = block ?: error("PCodeBlockDraw.setup was not called")

  override fun reset() {
    super.reset()
    tag = ""
    textFactory = LabelCodeTextFactory()
    code = ""
    sliderStyle = Styles.noBarPane
    fontScale = 1f
    highlighter = null
    realWidth = 0f
    realHeight = 0f
    block = null
  }

  override fun prefWidth(): Float = realWidth

  override fun prefHeight(): Float = realHeight

  override fun setup(scope: RendererContext.Scope) {
    // Use exactly the width the document can give us. Reporting the *content* width would make
    // RendererContext.draw scale width and height down proportionally when the line is too long,
    // which squashes the block — it has its own horizontal ScrollPane for that.
    realWidth = (scope.boundX - scope.marginRight - offsetX).coerceAtLeast(0f)

    val tokens = highlighter?.highlight(code) ?: emptyList()
    val b = PCodeBlock(code, textFactory, tokens, tag, fontScale, sliderStyle = sliderStyle)
    // The block's own preferred height: text lines, gutter and margins. Width does not affect it
    // because the code never wraps.
    b.validate()
    realHeight = b.prefHeight
    block = b
  }

  override fun draw(x: Float, y: Float) {}
}

/**
 * [MarkdownProvider] rendering fenced and indented code blocks with [PCodeBlock].
 *
 * When no [textFactory] is given, [configuredCodeTextFactory] is used, so the `lwjgl` font module
 * can install its ligature-aware `peroxicore.font.PLabelCodeTextFactory` through
 * [peroxicore.PConfig] and every markdown document gets it; without such an install the fallback is
 * an arc [Label] using the markdown style's `codeFont`.
 *
 * [highlighterResolver] picks a [CodeHighlighter] from the fenced block's language tag. When left
 * `null` the one configured in [peroxicore.PConfig.ui] is read at draw time — by default it
 * highlights untagged and ```` ```ciallo ```` blocks as Ciallo and ```` ```kotlin ````/`kt`/`kts`
 * as Kotlin. Install a `null` resolver in [peroxicore.PConfig] to turn highlighting off globally.
 */
open class PCodeBlockProvider @JvmOverloads constructor(
  var textFactory: CodeTextFactory? = null,
  var highlighterResolver: CodeHighlighterResolver? = null,
) : BaseProvider() {

  override fun RendererContext.add(node: FencedCodeBlock) = codeBlock(node.literal, node.info ?: "")

  override fun RendererContext.add(node: IndentedCodeBlock) = codeBlock(node.literal, "")

  private fun RendererContext.codeBlock(literal: String, tag: String) {
    withScope(box = mdStyle.codeBlockBox) {
      mdStyle.codeFont.applyFont()

      val language = tag.trim()
      draw(
        PCodeBlockDraw.get(
          textFactory ?: configuredCodeTextFactory(mdStyle.codeFont.fontModifier ?: Fonts.monospace),
          literal.removeSuffix("\n"),
          language,
          mdStyle.sliderStyle,
          fontScale,
          (highlighterResolver ?: PConfig.ui.highlighterResolver.get())?.resolve(language),
        )
      )
    }
    // 代码块画完后必须换行，否则紧随其后的段落会排到同一行并被压成 0 宽。
    row(Scl.scl(mdStyle.paragraphPadding))
  }
}
