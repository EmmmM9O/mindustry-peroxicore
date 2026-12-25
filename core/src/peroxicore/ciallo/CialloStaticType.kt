package peroxicore.ciallo

import peroxicore.ciallo.value.*

/**
 * Static types the editor can attribute to a name while the script is only being *edited*.
 *
 * The interpreter knows a variable's type only at runtime; completion runs on source text that was
 * never executed, so `@x.` cannot ask the environment. Instead a light scan (`local` / `mount` /
 * `set` declarations) guesses the type of the assigned expression and offers that type's members.
 *
 * The guess is deliberately shallow — a literal, a `@Symbol` whose content type is known, or a
 * known call's declared return type. Anything else narrows to [UNKNOWN], and completion falls back
 * to a generic list instead of guessing wrong.
 */
enum class CialloStaticType {
  UNKNOWN,
  NIL,
  BOOL,
  INT,
  FLOAT,
  STR,
  ARR,
  TIME,
  BLOCK,
  ;

  /** The member table whose names this type exposes, or `null` for [UNKNOWN]. */
  fun members(): Collection<String>? =
    when (this) {
      UNKNOWN, BLOCK -> null
      NIL -> CialloNilMembers.memberTableView().exposedNames()
      BOOL -> CialloBoolMembers.memberTableView().exposedNames()
      INT, FLOAT -> CialloNumericMembers.memberTableView().exposedNames()
      STR -> CialloStrMembers.memberTableView().exposedNames()
      ARR -> CialloArrMembers.memberTableView().exposedNames()
      TIME -> CialloTimeMembers.memberTableView().exposedNames()
    }

  companion object {
    /**
     * The type of a literal token written at [expr].
     *
     * Covers the documented literal spellings only: `true`/`false`, `null`, an integer, a float, a
     * number with a time suffix (`5s`, `60t`), a string, and an array literal `[...]`. A `@name`
     * and a call are answered by the caller, which knows the environment.
     */
    fun ofLiteral(expr: String): CialloStaticType? {
      val text = expr.trim()
      if (text.isEmpty()) return null
      when {
        text == "true" || text == "false" -> return BOOL
        text == "null" -> return NIL
        text.startsWith("\"") -> return STR
        text.startsWith("[") -> return ARR
      }
      // `5s`, `1.5m`, `60t`, `1min`, `2second`, `1m5s20t`: one or more number+unit groups.
      if (isTimeLiteral(text)) return TIME
      if (text.all { it.isDigit() || it == '-' || it == '+' }) return INT
      if (text.count { it == '.' } == 1 && text.all { it.isDigit() || it == '.' || it == '-' || it == '+' }) {
        return FLOAT
      }
      return null
    }

    private val timeGroup = Regex("(\\d+(?:\\.\\d+)?)([a-zA-Z]+)")
    private val timeUnits = setOf(
      "t", "tick", "ticks",
      "s", "sec", "secs", "second", "seconds",
      "m", "min", "mins", "minute", "minutes",
      "h", "hr", "hrs", "hour", "hours",
    )

    private fun isTimeLiteral(text: String): Boolean {
      var index = 0
      while (index < text.length) {
        val match = timeGroup.matchAt(text, index) ?: return false
        if (match.groupValues[2].lowercase() !in timeUnits) return false
        index = match.range.last + 1
      }
      return index > 0
    }
  }
}
