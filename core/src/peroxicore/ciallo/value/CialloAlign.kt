package peroxicore.ciallo.value

import arc.util.*
import peroxicore.ciallo.*

/**
 * Ciallo view of [Align]: `@Align.center`, `@Align.topLeft`, ...
 *
 * Exposed as an object of [CialloInt] flags, so a script can pass them straight to an `Int` host
 * parameter such as `highlight(labelSide = @Align.top)`.
 */
object CialloAlign {
  /** Names accepted after `@Align.`, mapped to [Align]'s bit flags. */
  val constants: Map<String, Int> =
    linkedMapOf(
      "center" to Align.center,
      "top" to Align.top,
      "bottom" to Align.bottom,
      "left" to Align.left,
      "right" to Align.right,
      "topLeft" to Align.topLeft,
      "topRight" to Align.topRight,
      "bottomLeft" to Align.bottomLeft,
      "bottomRight" to Align.bottomRight,
    )

  /** The value registered under `@Align`: one field per constant. */
  val value: CialloObj =
    CialloObj(constants.mapValuesTo(linkedMapOf()) { CialloInt(it.value) })
}
