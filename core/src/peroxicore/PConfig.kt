package peroxicore

import peroxicore.ui.*

/** Marks [PConfig]'s DSL scopes so nested blocks cannot leak each other's receivers. */
@DslMarker annotation class PConfigDsl

/**
 * One mutable configuration entry, modelled after LWJGL's `Configuration<T>`.
 *
 * A value has up to three layers, in increasing priority:
 *
 * 1. [fallback], evaluated on every read while nothing else is installed. This keeps defaults
 *    lazy, so a default may touch game assets (`Fonts.*`, `Styles.*`) without requiring them to be
 *    loaded when the config object is created;
 * 2. an optional [provide]d factory, evaluated once on first read and then memoised. Modules use
 *    this to install something that must be built after game settings/assets exist (fonts sized
 *    through [arc.scene.ui.layout.Scl], for example);
 * 3. a [set] value, which wins until [reset].
 *
 * Usage mirrors LWJGL:
 *
 * ```kotlin
 * PConfig.ui.codeTextFactory.set(PLabelCodeTextFactory())
 * PConfig.ui.codeTextFactory.get()
 * ```
 *
 * with [invoke] as shorthand for a get/set:
 *
 * ```kotlin
 * PConfig.ui.codeTextFactory(PLabelCodeTextFactory())
 * val factory = PConfig.ui.codeTextFactory()
 * ```
 */
@PConfigDsl
class PConfigValue<T> internal constructor(
  /** Dotted diagnostic key, e.g. `ui.codeTextFactory`. */
  val key: String,
  private val fallback: () -> T,
) {
  private var hasValue = false
  private var stored: T? = null

  private var provider: (() -> T)? = null
  private var providerDone = false
  private var provided: T? = null

  private val listeners = ArrayList<(T) -> Unit>()

  /** The effective value; assigning is the same as [set]. */
  var value: T
    get() = read()
    set(newValue) {
      write(newValue)
    }

  /** @return the installed value, or the fallback when nothing has been installed. */
  fun get(): T = read()

  /** @return the effective value, or [defaultValue] when nothing has been installed. */
  fun get(defaultValue: T): T = if (isSet()) read() else defaultValue

  /** Installs [newValue]; it wins over any [provide]d factory and the fallback. */
  fun set(newValue: T) {
    write(newValue)
  }

  /**
   * Installs a lazily built value, evaluated on first read and then memoised.
   *
   * This is the right call for values that depend on runtime state (UI scale, loaded atlases):
   * `PConfig { codeTextFactory { PLabelCodeTextFactory() } }` inside a mod `init` builds nothing
   * yet, it only registers the recipe.
   */
  fun provide(factory: () -> T) {
    synchronized(this) {
      provider = factory
      providerDone = false
      provided = null
    }
  }

  /** True once [set] or [provide] was called, i.e. [get] is not using the fallback. */
  fun isSet(): Boolean = synchronized(this) { hasValue || provider != null }

  /** Drops the installed value or provider so [get] falls back again. */
  fun reset() {
    val had =
      synchronized(this) {
        val had = hasValue || provider != null
        hasValue = false
        stored = null
        provider = null
        providerDone = false
        provided = null
        had
      }
    if (had) notify(read())
  }

  /**
   * Registers a listener fired with the new effective value after [set] and [reset].
   *
   * [provide] does not fire immediately, because the value does not exist yet; readers pull it
   * when they need it, so registration order does not matter anyway.
   */
  fun onChanged(listener: (T) -> Unit): PConfigValue<T> {
    synchronized(this) { listeners.add(listener) }
    return this
  }

  operator fun invoke(): T = read()

  operator fun invoke(newValue: T) {
    write(newValue)
  }

  @Suppress("UNCHECKED_CAST")
  private fun read(): T {
    // Snapshot under the lock, then run any user code (fallback / provider) outside it: either may
    // read this same entry, and calling it while holding the monitor would deadlock or recurse.
    val snapshot =
      synchronized(this) {
        when {
          hasValue -> return stored as T
          providerDone -> return provided as T
          else -> provider
        }
      }
    if (snapshot == null) return fallback()

    val built = snapshot()
    synchronized(this) {
      // Another thread may have won the race; the first value built wins.
      if (!providerDone) {
        provided = built
        providerDone = true
      }
      return provided as T
    }
  }

  private fun write(newValue: T) {
    synchronized(this) {
      hasValue = true
      stored = newValue
    }
    notify(newValue)
  }

  private fun notify(newValue: T) {
    val snapshot = synchronized(this) { listeners.toList() }
    snapshot.forEach { it(newValue) }
  }

  override fun toString(): String = "$key=${read()}"
}

/**
 * Global, mutable configuration shared by every PeroxiCore module.
 *
 * This is core's counterpart of LWJGL's `Configuration`: modules that cannot see each other at
 * compile time (notably `:core` and `:lwjgl:font`) meet here instead of depending on each other. A
 * module installs its implementation in its `init`, and core's UI reads it when it builds an
 * element.
 *
 * ```kotlin
 * // :lwjgl:font, in init()
 * PConfig {
 *   codeTextFactory { PLabelCodeTextFactory() }
 * }
 * ```
 *
 * Entries are [PConfigValue]s, so any newly added knob keeps the same `set` / `provide` / `get` /
 * `onChanged` shape.
 */
@PConfigDsl
object PConfig {

  /** UI and rendering knobs. */
  @JvmField val ui = UiConfig()

  /** Applies [block]; `PConfig { ... }` is shorthand for [configure]. */
  operator fun invoke(block: PConfigScope.() -> Unit): PConfig = configure(block)

  /** Applies [block] and returns this object, for Java callers and chaining. */
  fun configure(block: PConfigScope.() -> Unit): PConfig {
    PConfigScope().apply(block)
    return this
  }

  /** Entries used by code blocks and markdown rendering. */
  @PConfigDsl
  class UiConfig internal constructor() {

    /**
     * Renderer for code blocks and markdown fenced blocks.
     *
     * `null` means "use arc's bitmap-font [LabelCodeTextFactory]". The `:lwjgl:font` module
     * installs `peroxicore.font.PLabelCodeTextFactory` here, which gives every consumer of
     * [peroxicore.ui.PCodeBlock] / [peroxicore.ui.PCodeBlockProvider] ligature-aware shaped text
     * without core depending on LWJGL.
     */
    val codeTextFactory = PConfigValue<CodeTextFactory?>("ui.codeTextFactory") { null }

    /** Palette used by code blocks that do not bring their own. */
    val codePalette = PConfigValue("ui.codePalette") { CodePalette() }

    /**
     * Renderer factory for editable code areas ([peroxicore.ui.PCodeArea]).
     *
     * `null` means "use arc's bitmap fonts" ([peroxicore.ui.ArcCodeTextRenderer] over the field's
     * font), the only option core can build alone. The `:lwjgl:font` module installs a factory
     * returning `peroxicore.font.FreeTypeCodeTextRenderer`, so editors get shaped text without core
     * depending on LWJGL.
     *
     * Kept separate from [codeTextFactory]: a block only draws, while an editor also needs caret
     * geometry, which only the renderer can answer.
     */
    val codeTextRenderer =
      PConfigValue<((arc.scene.ui.TextField.TextFieldStyle) -> CodeTextRenderer)?>(
        "ui.codeTextRenderer"
      ) { null }

    /**
     * Highlighter selection for fenced code blocks; `null` leaves blocks unhighlighted.
     *
     * [CodeHighlighterResolver.DEFAULT] recognises Ciallo and Kotlin.
     */
    val highlighterResolver = PConfigValue<CodeHighlighterResolver?>("ui.highlighterResolver") {
      CodeHighlighterResolver.DEFAULT
    }
  }
}

/**
 * Receiver of `PConfig { ... }`.
 *
 * Each method installs one value, so callers never have to reach into [PConfig.ui] themselves.
 * The code-block factory is always installed lazily: a one-line lambda returning an existing object
 * costs nothing, and lazy is the only correct option for factories that size themselves from game
 * state. Use `PConfig.ui.codeTextFactory.set(...)` (or `PConfig.ui.codeTextFactory(...)`) when an
 * eager install is really wanted.
 */
@PConfigDsl
class PConfigScope internal constructor() {

  /** Installs the code-block text factory lazily; see [PConfigValue.provide]. */
  fun codeTextFactory(factory: () -> CodeTextFactory?) {
    PConfig.ui.codeTextFactory.provide(factory)
  }

  /** Installs the palette used by code blocks without their own. */
  fun codePalette(palette: CodePalette) {
    PConfig.ui.codePalette.set(palette)
  }

  /**
   * Installs the renderer factory used by [peroxicore.ui.PCodeArea], lazily.
   *
   * The `:lwjgl:font` module calls this with `{ FreeTypeCodeTextRenderer(...) }`, so editors pick
   * up shaped text as soon as that module loads.
   */
  fun codeTextRenderer(factory: (arc.scene.ui.TextField.TextFieldStyle) -> CodeTextRenderer) {
    PConfig.ui.codeTextRenderer.provide { factory }
  }

  /** Installs the fenced-code highlighter resolver; `null` disables highlighting. */
  fun highlighterResolver(resolver: CodeHighlighterResolver?) {
    PConfig.ui.highlighterResolver.set(resolver)
  }
}
