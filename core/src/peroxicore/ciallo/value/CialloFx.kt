package peroxicore.ciallo.value

import java.lang.reflect.*
import mindustry.content.*
import mindustry.entities.*
import peroxicore.ciallo.*

/**
 * Ciallo view of [Fx]: `@Fx.placeBlock`, `@Fx.healBlockFull`, ...
 *
 * Every public static [Effect] field of [Fx] is exposed by its field name.  The values are
 * [CialloFxValue]s (host objects wrapping the real [Effect]), so they flow into host parameters
 * typed as `Effect` and can be passed to scene actions such as `at(4, 5) playEffect @Fx.spawn`.
 *
 * The field table is loaded lazily on the first `@Fx` lookup, so environments that never touch an
 * effect do not initialise [Fx] (which constructs every built-in effect).
 */
object CialloFx : CialloValue, CialloPropertySource {
  override val kind: CialloKind get() = CialloKind.Obj

  override val members: CialloMembers get() = CialloFxMembers

  override fun display(): String = "Fx"

  /** Public static [Effect] fields of [Fx], keyed by their Java field name. */
  val effects: Map<String, Effect> by lazy {
    Fx::class.java.fields
      .filter { field ->
        Modifier.isStatic(field.modifiers) &&
          Modifier.isPublic(field.modifiers) &&
          Effect::class.java.isAssignableFrom(field.type)
      }
      .mapNotNull { field -> (field.get(null) as? Effect)?.let { field.name to it } }
      .toMap()
      .toSortedMap()
  }

  override fun propertyNames(): Collection<String> = effects.keys

  fun byName(name: String): Effect? = effects[name]

  fun valueOf(name: String): CialloFxValue? = byName(name)?.let { CialloFxValue(name, it) }
}

/** One `@Fx.<name>` value: the underlying [Effect], exposed as a host object. */
class CialloFxValue(
  val name: String,
  val effect: Effect,
) : CialloHostObject {
  override val host: Any get() = effect

  override val kind: CialloKind get() = CialloKind.Obj

  override val members: CialloMembers get() = CialloFxValueMembers

  override fun display(): String = name

  override fun equals(other: Any?): Boolean = other is CialloFxValue && other.effect === effect

  override fun hashCode(): Int = System.identityHashCode(effect)
}

private val fxTable: CialloMemberTable = memberTable {
  memberFallback { _, value, name ->
    (value as? CialloFx)?.valueOf(name)
  }

  property("all") { _, value ->
    CialloArr(
      (value as CialloFx).effects.entries.mapTo(mutableListOf()) { (name, effect) ->
        CialloFxValue(name, effect)
      }
    )
  }

  property("size") { _, value -> CialloInt((value as CialloFx).effects.size) }

  method("has") { _, value, args ->
    requireArgs("has", args, 1)
    CialloBool((value as CialloFx).byName(args[0].render()) != null)
  }

  method("toString") { _, value, _ -> CialloStr(value.render()) }
}

private val fxValueTable: CialloMemberTable = memberTable {
  property("name") { _, value -> CialloStr((value as CialloFxValue).name) }

  property("id") { _, value -> CialloInt((value as CialloFxValue).effect.id) }

  /** `@Fx.placeBlock.at(x, y)` — plays the effect at world coordinates. */
  method("at") { context, value, args ->
    if (args.size !in 2..3) {
      throw CialloRuntimeException("'at' expects 2 or 3 arguments: x, y[, rotation]")
    }
    val effect = (value as CialloFxValue).effect
    val x = context.float(args[0], "at x")
    val y = context.float(args[1], "at y")
    if (args.size == 3) {
      effect.at(x, y, context.float(args[2], "at rotation"))
    } else {
      effect.at(x, y)
    }
    CialloNil.INSTANCE
  }

  method("toString") { _, value, _ -> CialloStr(value.render()) }
}

/** Members of [CialloFx]. */
object CialloFxMembers : CialloMembers by fxTable

/** Members of [CialloFxValue]. */
object CialloFxValueMembers : CialloMembers by fxValueTable
