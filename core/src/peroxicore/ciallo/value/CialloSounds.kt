package peroxicore.ciallo.value

import arc.audio.*
import mindustry.gen.*
import peroxicore.ciallo.*
import java.lang.reflect.*

/**
 * Ciallo view of [Sounds]: `@Sounds.uiButton`, `@Sounds.loopSmelter`, ...
 *
 * Every public static [Sound] field of [Sounds] is exposed by its field name.  The values are
 * [CialloSoundValue]s (host objects wrapping the real [Sound]), so they flow into host parameters
 * typed as `Sound` and can be passed to Ponder actions such as `playSound @Sounds.uiButton`.
 *
 * The field table is loaded lazily on the first `@Sounds` lookup, so environments that never touch
 * a sound do not initialise [Sounds].
 */
object CialloSounds : CialloValue, CialloPropertySource {
  override val kind: CialloKind get() = CialloKind.Obj

  override val members: CialloMembers get() = CialloSoundsMembers

  override fun display(): String = "Sounds"

  /** Public static [Sound] fields of [Sounds], keyed by their Java field name. */
  val sounds: Map<String, Sound> by lazy {
    Sounds::class.java.fields
      .filter { field ->
        Modifier.isStatic(field.modifiers) &&
          Modifier.isPublic(field.modifiers) &&
          Sound::class.java.isAssignableFrom(field.type)
      }
      .mapNotNull { field -> (field.get(null) as? Sound)?.let { field.name to it } }
      .toMap()
      .toSortedMap()
  }

  override fun propertyNames(): Collection<String> = sounds.keys

  fun byName(name: String): Sound? = sounds[name]

  fun valueOf(name: String): CialloSoundValue? = byName(name)?.let { CialloSoundValue(name, it) }
}

/** One `@Sounds.<name>` value: the underlying [Sound], exposed as a host object. */
class CialloSoundValue(
  val name: String,
  val sound: Sound,
) : CialloHostObject {
  override val host: Any get() = sound

  override val kind: CialloKind get() = CialloKind.Obj

  override val members: CialloMembers get() = CialloSoundValueMembers

  override fun display(): String = name

  override fun equals(other: Any?): Boolean = other is CialloSoundValue && other.sound === sound

  override fun hashCode(): Int = System.identityHashCode(sound)
}

private val soundsTable: CialloMemberTable = memberTable {
  memberFallback { _, value, name ->
    (value as? CialloSounds)?.valueOf(name)
  }

  property("all") { _, value ->
    CialloArr(
      (value as CialloSounds).sounds.entries.mapTo(mutableListOf()) { (name, sound) ->
        CialloSoundValue(name, sound)
      }
    )
  }

  property("size") { _, value -> CialloInt((value as CialloSounds).sounds.size) }

  method("has") { _, value, args ->
    requireArgs("has", args, 1)
    CialloBool((value as CialloSounds).byName(args[0].render()) != null)
  }

  method("get") { _, value, args ->
    requireArgs("get", args, 1)
    val name = args[0].render()
    (value as CialloSounds).valueOf(name) ?: CialloNil.INSTANCE
  }

  method("toString") { _, value, _ -> CialloStr(value.render()) }
}

private val soundValueTable: CialloMemberTable = memberTable {
  property("name") { _, value -> CialloStr((value as CialloSoundValue).name) }

  /** `@Sounds.uiButton.play(volume, pitch, pan)` — plays the sound. */
  method("play") { context, value, args ->
    val sound = (value as CialloSoundValue).sound
    val volume = if (args.isNotEmpty()) context.float(args[0], "play volume") else 1f
    val pitch = if (args.size > 1) context.float(args[1], "play pitch") else 1f
    val pan = if (args.size > 2) context.float(args[2], "play pan") else 0f
    CialloInt(sound.play(volume, pitch, pan))
  }

  method("loop") { context, value, args ->
    val sound = (value as CialloSoundValue).sound
    val volume = if (args.isNotEmpty()) context.float(args[0], "loop volume") else 1f
    val pitch = if (args.size > 1) context.float(args[1], "loop pitch") else 1f
    val pan = if (args.size > 2) context.float(args[2], "loop pan") else 0f
    CialloInt(sound.play(volume, pitch, pan, true))
  }

  method("stop") { _, value, _ ->
    (value as CialloSoundValue).sound.stop()
    CialloNil.INSTANCE
  }

  method("toString") { _, value, _ -> CialloStr(value.render()) }
}

/** Members of [CialloSounds]. */
object CialloSoundsMembers : CialloMembers by soundsTable

/** Members of [CialloSoundValue]. */
object CialloSoundValueMembers : CialloMembers by soundValueTable
