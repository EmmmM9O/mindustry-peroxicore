package peroxicore.ponder.api.template

import arc.math.geom.*
import mindustry.*
import peroxicore.annotations.*
import peroxicore.ponder.api.dsl.*
import kotlin.math.*

@ApiTemplate(
  targetPackage = "peroxicore.ponder.api.dsl",
  name = "PositionScope",
  annotations = ["peroxicore.ponder.api.dsl.PonderDslMarker"],
)
@TemplateDoc(
  dir = "docs/ponder",
  title = "Ponder 位置与几何",
)
@PonderDslMarker
interface PositionScopeTemplate {
  @Actionable(
    javaName = "Tile",
  )
  typealias Point = Point2

  @Actionable(
    javaName = "Vec",
  )
  typealias Vec = Vec2

  @Actionable(
    javaName = "Region",
  )
  typealias Region = peroxicore.ponder.api.geom.Region

  typealias Rect = arc.math.geom.Rect

  /**
   * 用整数 tile 坐标构造一个点。
   *
   * 例：`at(4, 5)`（Kotlin）/ `at(4, 5)`（Ciallo）。
   */
  @ApiDoc(
    summary = "用整数 tile 坐标构造一个点。",
    params = ["x: tile 横坐标", "y: tile 纵坐标"],
    returns = "对应的 Point2（Point）",
    exampleKt = "at(4, 5)",
    exampleCiallo = "at(4, 5)",
  )
  @ActionEnd
  fun at(
    x: Int,
    y: Int,
  ): Point = Point(x, y)

  /**
   * 用浮点坐标构造一个点。
   *
   * 例：`at(4.5f, 5f)`（Kotlin）/ `at(4.5, 5)`（Ciallo）。
   */
  @ApiDoc(
    summary = "用浮点坐标构造一个点。",
    params = ["x: 浮点横坐标", "y: 浮点纵坐标"],
    returns = "对应的 Vec2（Vec）",
    exampleKt = "at(4.5f, 5f)",
    exampleCiallo = "at(4.5, 5)",
  )
  @ActionEnd
  fun at(
    x: Float,
    y: Float,
  ): Vec = Vec(x, y)

  /**
   * 用两个角落的整数 tile 坐标构造一个矩形区域（含边界）。
   *
   * 例：`region(2, 2, 5, 5)`。
   */
  @ApiDoc(
    summary = "用两个角落的整数 tile 坐标构造一个矩形区域（含边界）。",
    params = ["x1: 左下角横坐标", "y1: 左下角纵坐标", "x2: 右上角横坐标", "y2: 右上角纵坐标"],
    returns = "该区域对应的 Region",
    exampleKt = "region(2, 2, 5, 5)",
    exampleCiallo = "region(2, 2, 5, 5)",
  )
  fun region(
    x1: Int,
    y1: Int,
    x2: Int,
    y2: Int,
  ): Region = Region(x1, y1, x2, y2)

  /**
   * 用横向与纵向的 tile 范围构造一个矩形区域。
   *
   * 例：`region(2..5, 2..5)`。
   */
  @ApiDoc(
    summary = "用横向与纵向的 tile 范围构造一个矩形区域。",
    params = ["xRange: 横向 tile 范围", "yRange: 纵向 tile 范围"],
    returns = "该范围对应的 Region",
    exampleKt = "region(2..5, 2..5)",
    exampleCiallo = "region(2..5, 2..5)",
  )
  fun region(
    xRange: IntRange,
    yRange: IntRange,
  ): Region = Region(xRange, yRange)

  /**
   * 以这个点为中心、边长 [size] 格构造一个方形区域。
   *
   * 偶数边长会向左下取整，结果始终包含中心点。
   */
  @ApiDoc(
    summary = "以这个点为中心、边长 size 格构造一个方形区域。",
    params = ["size: 方形边长（格）"],
    returns = "以该点为中心的 Region",
    exampleKt = "at(4, 4).around(5)",
    exampleCiallo = "at(4, 4).around(5)",
  )
  fun Point.around(size: Int): Region {
    val half = (size - 1) / 2
    return Region((x - half), (y - half), (x + half), (y + half))
  }

  /**
   * 以这个点为中心、边长 3 格构造一个方形区域。
   *
   * 等价于 `around(3)`；常用来强调一块 3x3 的区域。
   */
  @ApiDoc(
    summary = "以这个点为中心、边长 3 格构造一个方形区域。",
    returns = "3x3 的 Region",
    exampleKt = "at(4, 4).around3()",
    exampleCiallo = "at(4, 4).around3()",
  )
  fun Point.around3(): Region = around(3)

  /**
   * 以这个点为中心、边长为 [range] 格构造相机聚焦框（世界单位）。
   */
  @ApiDoc(
    summary = "以这个点为中心、边长 range 格构造相机聚焦框（世界单位）。",
    params = ["range: 聚焦范围（格）"],
    returns = "相机矩形 Rect",
    exampleKt = "at(4, 4).focusRect(5)",
    exampleCiallo = "at(4, 4).focusRect(5)",
  )
  fun Point.focusRect(range: Int): Rect = unit().center(range.unit(), range.unit())

  /**
   * `around(size)` 的别名。
   */
  @ApiDoc(
    summary = "around(size) 的别名：以点为中心、边长 size 格的方形区域。",
    params = ["size: 方形边长（格）"],
    returns = "以该点为中心的 Region",
    exampleKt = "at(4, 4).area(5)",
    exampleCiallo = "at(4, 4).area(5)",
  )
  fun Point.area(size: Int): Region = around(size)

  /**
   * 把 tile 数换算成世界单位像素。
   */
  @ApiDoc(
    summary = "把 tile 数换算成世界单位像素。",
    params = ["this: tile 数"],
    returns = "对应的世界单位 Float",
    exampleKt = "5.unit()",
    exampleCiallo = "5.unit()",
  )
  fun Int.unit(): Float = Vars.tilesize * this.toFloat()

  /**
   * 把世界单位像素换算成最近的 tile 坐标。
   */
  @ApiDoc(
    summary = "把世界单位像素换算成最近的 tile 坐标。",
    params = ["this: 世界单位 Float"],
    returns = "最近的 tile 下标",
    exampleKt = "40f.world()",
    exampleCiallo = "40.world()",
  )
  fun Float.world(): Int = (this / Vars.tilesize).roundToInt()

  /**
   * 把这个 tile 区域换算成世界单位的矩形。
   */
  @ApiDoc(
    summary = "把这个 tile 区域换算成世界单位的矩形。",
    returns = "世界单位的 Rect",
    exampleKt = "region(2, 2, 5, 5).unit()",
    exampleCiallo = "region(2, 2, 5, 5).unit()",
  )
  fun Region.unit(): Rect =
    Vec(x1.unit(), y1.unit()).to(Vec(x2.unit(), y2.unit()))

  /**
   * 把这个 tile 区域换算成相机矩形。
   */
  @ApiDoc(
    summary = "把这个 tile 区域换算成相机矩形。",
    returns = "适配该区域的相机 Rect",
    exampleKt = "region(2, 2, 5, 5).camera()",
    exampleCiallo = "region(2, 2, 5, 5).camera()",
  )
  fun Region.camera(): Rect = unit().camera()

  /**
   * 把世界矩形缩减 4 像素边距后转成相机矩形。
   */
  @ApiDoc(
    summary = "把世界矩形缩减 4 像素边距后转成相机矩形。",
    returns = "收缩后的相机 Rect",
    exampleKt = "Rect(0f, 0f, 80f, 80f).camera()",
    exampleCiallo = "fullTiles().camera()",
  )
  fun Rect.camera(): Rect = move(-4f, -4f)!!

  /**
   * 把这个 tile 点换算成世界单位的 Vec。
   */
  @ApiDoc(
    summary = "把这个 tile 点换算成世界单位的 Vec。",
    returns = "世界单位的 Vec2",
    exampleKt = "at(4, 4).unit()",
    exampleCiallo = "at(4, 4).unit()",
  )
  fun Point.unit(): Vec = Vec(x.unit(), y.unit())

  /**
   * 把这个世界单位的 Vec 换算成最近的 tile 点。
   */
  @ApiDoc(
    summary = "把这个世界单位的 Vec 换算成最近的 tile 点。",
    returns = "最近的 tile 点 Point2",
    exampleKt = "Vec(40f, 40f).world()",
    exampleCiallo = "at(4, 4).unit().world()",
  )
  fun Vec.world(): Point = at(x.world(), y.world())

  /**
   * 把 Float 数对转换成 Vec。
   */
  @ApiDoc(
    summary = "把 Float 数对转换成 Vec。",
    returns = "由这两个值组成的 Vec2",
    exampleKt = "(4f to 4f).vec()",
    exampleCiallo = "[4, 4].vec()",
  )
  fun Pair<Float, Float>.vec(): Vec = Vec(first, second)

  /**
   * 把 Vec 转换回 Float 数对。
   */
  @ApiDoc(
    summary = "把 Vec 转换回 Float 数对。",
    returns = "包含 x 与 y 的 Pair",
    exampleKt = "Vec(4f, 4f).pair()",
    exampleCiallo = "at(4, 4).unit().pair()",
  )
  fun Vec.pair(): Pair<Float, Float> = x to y

  /**
   * 以这个 Vec 为左上角构造指定宽高的世界矩形。
   */
  @ApiDoc(
    summary = "以这个 Vec 为左上角构造指定宽高的世界矩形。",
    params = ["width: 矩形宽（世界单位）", "height: 矩形高（世界单位）"],
    returns = "该位置的 Rect",
    exampleKt = "Vec(4f, 4f).size(80f, 40f)",
    exampleCiallo = "at(4, 4).unit().size(80, 40)",
  )
  fun Vec.size(
    width: Float,
    height: Float,
  ): Rect = Rect(x, y, width, height)

  /**
   * 以这个 Vec 为中心构造指定宽高的世界矩形。
   */
  @ApiDoc(
    summary = "以这个 Vec 为中心构造指定宽高的世界矩形。",
    params = ["width: 矩形宽（世界单位）", "height: 矩形高（世界单位）"],
    returns = "居中的 Rect",
    exampleKt = "Vec(4f, 4f).center(80f, 40f)",
    exampleCiallo = "at(4, 4).unit().center(80, 40)",
  )
  fun Vec.center(
    width: Float,
    height: Float,
  ): Rect = Rect().setCentered(x, y, width, height)!!

  /**
   * 以这个 Vec 与 [other] 为对角构造包围矩形。
   */
  @ApiDoc(
    summary = "以这个 Vec 与 other 为对角构造包围矩形。",
    params = ["other: 另一个对角 Vec"],
    returns = "两点的包围矩形",
    exampleKt = "Vec(4f, 4f).to(Vec(80f, 80f))",
    exampleCiallo = "at(4, 4).to(at(5, 5))",
  )
  fun Vec.to(other: Vec): Rect =
    Rect(
      min(x, other.x),
      min(y, other.y),
      abs(other.x - x),
      abs(other.y - y),
    )

  /**
   * 在不超过 [max] 的前提下按比例放大宽高。
   */
  @ApiDoc(
    summary = "在不超过 max 的前提下按比例放大宽高。",
    params = ["width: 原始宽", "height: 原始高", "max: 允许的最大边长"],
    returns = "等比缩放后的宽高数对",
    exampleKt = "toMax(80f, 40f, 120f)",
    exampleCiallo = "toMax(80, 40, 120)",
  )
  fun toMax(
    width: Float,
    height: Float,
    max: Float,
  ): Pair<Float, Float> {
    val scale = if (width > height) max / width else max / height
    return width * scale to height * scale
  }

  /**
   * 在不小于 [min] 的前提下按比例缩小宽高。
   */
  @ApiDoc(
    summary = "在不小于 min 的前提下按比例缩小宽高。",
    params = ["width: 原始宽", "height: 原始高", "min: 允许的最小边长"],
    returns = "等比缩放后的宽高数对",
    exampleKt = "toMin(80f, 40f, 40f)",
    exampleCiallo = "toMin(80, 40, 40)",
  )
  fun toMin(
    width: Float,
    height: Float,
    min: Float,
  ): Pair<Float, Float> {
    val scale = if (width > height) min / height else min / width
    return width * scale to height * scale
  }

  /*
  fun String.schem() = Vars.schematics.readBase64(this)
  */
}
