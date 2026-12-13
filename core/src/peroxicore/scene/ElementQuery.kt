package peroxicore.scene

import arc.graphics.g2d.*
import arc.scene.*
import arc.scene.style.*
import arc.scene.ui.*
import mindustry.gen.*
import peroxicore.struct.*

/**
 * [Group] 的常用查询。
 *
 * 两个坐标系无关，这里只沿 `children` 深度优先遍历：先在直接子元素里找，再下探到子是 [Group]
 * 的子树，命中顺序与 [arc.scene.Group.find] 一致（先宽后深）。
 *
 * 查找结果的 `xxx` 版本在找不到时抛异常（脚本里写错会立刻报出来），`xxxOrNull` 版本返回 null。
 */
object ElementQuery{
  /** 直接子元素数量。 */
  @JvmStatic
  fun childCount(group: Group): Int = group.children.size

  /** 第 [index] 个直接子元素；越界抛 [IndexOutOfBoundsException]。 */
  @JvmStatic
  fun child(group: Group, index: Int): Element =
    childOrNull(group, index)
      ?: throw IndexOutOfBoundsException("$group has ${childCount(group)} children, no index $index")

  /** 第 [index] 个直接子元素；越界返回 null。 */
  @JvmStatic
  fun childOrNull(group: Group, index: Int): Element? = group.children.getOrNull(index)

  /** 深度优先找第一个满足 [predicate] 的后代（不含 [group] 自己）。 */
  @JvmStatic
  fun findChild(group: Group, predicate: (Element) -> Boolean): Element?{
    val children = group.children
    for(i in 0 until children.size){
      if(predicate(children[i])) return children[i]
    }
    for(i in 0 until children.size){
      val child = children[i]
      if(child is Group) findChild(child, predicate)?.let { return it }
    }
    return null
  }

  /** 按 `name` 找后代，等价于 [arc.scene.Group.find]。 */
  @JvmStatic
  fun childNamed(group: Group, name: String): Element? = group.find<Element>(name)

  /** 按图标找 [ImageButton]；[icon] 是 `Icon.icons` 的键（如 `starSmall`）。 */
  @JvmStatic
  fun imageButtonOrNull(group: Group, icon: String): ImageButton? =
    Icon.icons.getOrNull(icon)?.let { imageButtonOrNull(group, it) }

  /** 按图标找 [ImageButton]；比较样式里的各个 `image*` 与当前显示的 drawable。 */
  @JvmStatic
  fun imageButtonOrNull(group: Group, icon: Drawable): ImageButton? =
    findChild(group) { it is ImageButton && it.matchesIcon(icon) } as? ImageButton

  /** 按文本找 [TextButton]；默认忽略大小写并去掉首尾空白。 */
  @JvmStatic
  @JvmOverloads
  fun textButtonOrNull(
    group: Group,
    text: String,
    ignoreCase: Boolean = true,
  ): TextButton? =
    findChild(group) { it is TextButton && it.matchesText(text, ignoreCase) } as? TextButton

  /** 按钮的图标是否与 [icon] 相同（含当前显示的 drawable 与样式里的 `image*`）。 */
  @JvmStatic
  fun ImageButton.matchesIcon(icon: Drawable): Boolean{
    getImage()?.getDrawable()?.let { if(sameDrawable(it, icon)) return true }
    val style = getStyle() ?: return false
    return listOf(
      style.imageUp, style.imageDown, style.imageOver,
      style.imageChecked, style.imageCheckedOver, style.imageDisabled,
    ).any { it != null && sameDrawable(it, icon) }
  }

  /** 文字按钮的文本是否匹配 [text]。 */
  @JvmStatic
  @JvmOverloads
  fun TextButton.matchesText(text: String, ignoreCase: Boolean = true): Boolean{
    val current = getText()?.toString()?.trim() ?: return false
    return if(ignoreCase) current.equals(text.trim(), true) else current == text.trim()
  }

  /**
   * 两个 drawable 是否指向同一张图。
   *
   * 先比引用；`Fonts.getGlyph` 每次都会新建 [TextureRegionDrawable]，所以再比 region 的
   * 纹理与 uv 范围，这样 `Icon.x` 和用同一字形新建的 drawable 也能匹配上。
   */
  private fun sameDrawable(a: Drawable, b: Drawable): Boolean{
    if(a === b) return true
    if(a !is TextureRegionDrawable || b !is TextureRegionDrawable) return false
    return sameRegion(a.region, b.region)
  }

  private fun sameRegion(a: TextureRegion?, b: TextureRegion?): Boolean{
    if(a === b) return true
    if(a == null || b == null) return false
    return a.texture === b.texture &&
      a.u == b.u && a.v == b.v && a.u2 == b.u2 && a.v2 == b.v2
  }
}

/** 第 [index] 个直接子元素；越界抛 [IndexOutOfBoundsException]。 */
fun Group.child(index: Int): Element = ElementQuery.child(this, index)

/** 第 [index] 个直接子元素；越界返回 null。 */
fun Group.childOrNull(index: Int): Element? = ElementQuery.childOrNull(this, index)

/** 直接子元素数量。 */
fun Group.childCount(): Int = ElementQuery.childCount(this)

/** 按图标找 [ImageButton]；[icon] 是 `Icon.icons` 的键（如 `starSmall`）。 */
fun Group.imageButton(icon: String): ImageButton =
  imageButtonOrNull(icon) ?: throw IllegalArgumentException("$this has no ImageButton with icon '$icon'")

fun Group.imageButtonOrNull(icon: String): ImageButton? = ElementQuery.imageButtonOrNull(this, icon)

/** 按图标找 [ImageButton]。 */
fun Group.imageButton(icon: Drawable): ImageButton =
  imageButtonOrNull(icon) ?: throw IllegalArgumentException("$this has no ImageButton with icon $icon")

fun Group.imageButtonOrNull(icon: Drawable): ImageButton? = ElementQuery.imageButtonOrNull(this, icon)

/** 按文本找 [TextButton]。 */
fun Group.textButton(text: String): TextButton =
  textButtonOrNull(text) ?: throw IllegalArgumentException("$this has no TextButton with text '$text'")

fun Group.textButtonOrNull(
  text: String,
  ignoreCase: Boolean = true,
): TextButton? = ElementQuery.textButtonOrNull(this, text, ignoreCase)

/** 按 `name` 找后代，等价于 [arc.scene.Group.find]。 */
fun Group.childNamed(name: String): Element? = ElementQuery.childNamed(this, name)
