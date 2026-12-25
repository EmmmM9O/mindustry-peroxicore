package peroxicore.ciallo.ops

import peroxicore.ciallo.*
import peroxicore.ciallo.value.*

/**
 * Parses time literals such as `5s`, `1.5m`, `2h`, `60t`, long unit names (`1min`, `2second`,
 * `1hour`, `30ticks`) and compound forms such as `1m5s20t`.
 */
object CialloTimeLiterals : CialloNumberSuffixParser {
  override val label: String get() = "time literals"

  private val group = Regex("(\\d+(?:\\.\\d+)?)([a-zA-Z]+)")

  override fun parse(token: String): CialloValue? {
    if (token.isEmpty()) return null
    val groups = ArrayList<Pair<Double, CialloTimeUnit>>()
    var index = 0
    while (index < token.length) {
      val match = group.matchAt(token, index) ?: return null
      val amount = match.groupValues[1].toDoubleOrNull() ?: return null
      val unit = unitOf(match.groupValues[2]) ?: return null
      groups += amount to unit
      index = match.range.last + 1
    }
    if (groups.isEmpty()) return null
    // A single unit keeps its original representation (`1.5m` stays 1.5 minutes) so printing it
    // round-trips; compound literals are summed into ticks.
    if (groups.size == 1) {
      val (amount, unit) = groups[0]
      return CialloTime(amount, unit)
    }
    var ticks = 0.0
    for ((amount, unit) in groups) ticks += amount * unit.ticks
    return CialloTime(ticks, CialloTimeUnit.Tick)
  }

  private fun unitOf(word: String): CialloTimeUnit? =
    when (word.lowercase()) {
      "t", "tick", "ticks" -> CialloTimeUnit.Tick
      "s", "sec", "secs", "second", "seconds" -> CialloTimeUnit.Second
      "m", "min", "mins", "minute", "minutes" -> CialloTimeUnit.Minute
      "h", "hr", "hrs", "hour", "hours" -> CialloTimeUnit.Hour
      else -> null
    }
}
