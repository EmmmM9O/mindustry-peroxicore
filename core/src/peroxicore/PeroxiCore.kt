package peroxicore

import arc.*
import arc.util.*
import arc.graphics.*
import arc.graphics.g2d.*

import mindustry.*
import mindustry.mod.*
import mindustry.graphics.*
import mindustry.game.*
import peroxicore.annotations.*
import peroxicore.ui.*
import peroxicore.mod.*
import peroxicore.gen.*
import peroxicore.input.*
import peroxicore.scene.*
import peroxicore.util.*
import peroxicore.util.handler.*

@ModConfig(
  name = "peroxicore",
  displayName = "PeroxiCore",
)
@PeroxiCoreConfig
@TexConfig(className = "PTex")
@ImportPeroxiCore
class PeroxiCore : POMod() {
  companion object : POModCompanion() {
    var debug = Log.level == Log.LogLevel.debug || Core.settings.getBool("peroxicore-debug", false)

    /**
     * Appender that forwards to arc's handler as it was before [init] swaps `Log.logger`.
     *
     * Captured here (companion initialisation runs before the instance's `init`) so the tee below
     * cannot recurse through the hijacked handler.
     */
    private val arcOrigin: Appender = ArcLogHandlerAppender().build()

    val log: Logger =
      logConfig {}
      .logger {
        minimumLevel(if(debug) LogLevel.DEBUG else LogLevel.INFO)
//        formatter { "$level|$message|$location" }
        name("PeroxiCore")
        // Feed the in-game log viewer as well as arc's own handler, so everything logged through
        // `Log.*` (the game included) can be inspected inside the game.
        appender { text ->
          DebugLog.record(this, text)
          arcOrigin(this, text)
        }
      }

    lateinit var debugTools: DebugTools

    lateinit var input: PeroxiCoreInput 
  }

  init {
    EventsHandler.setup()
    if(Vars.platform.javaClass.kotlin.qualifiedName == "peroxicore.mod.POEmbedPlatform"){
      Log.info("PeroxiCore Skip platform replace")
    }
    else Vars.platform = POCPlatform(Vars.platform, this.javaClass.classLoader)

    Log.level = Log.LogLevel.debug
    Log.logger = Log.LogHandler { level, text ->
      log.at {
        level(level.toLogLevel())
        mark(Marks.log)
        message(text)
        skip(PeroxiCore::class)
      }
    }

    log.info { "Peroxicore Load" }

    Events.on(EventType.FileTreeInitEvent::class.java) {
      setup(this)
    }

    Events.on(EventType.ClientLoadEvent::class.java) {
      addSettings()
      if (Vars.headless) return@on
      PTex.load()
      // 全局接管 Core.scene；之后所有 mod 的 UI 都挂在同一个 POCScene 上（幂等）。
      POCScene.install()
      debugTools = DebugTools()
      (Core.scene as? POCScene)?.addKeepOnTop(debugTools)
      debugTools.visible = debug
    }
  }

  fun addSettings(){
    Vars.ui.settings.apply {
      dev.checkPref("peroxicore-debug", false) {
        debug = it
        debugTools.visible = it
      }
    }
  }

  override fun init() {
    if (Vars.headless) return
    input = if (Vars.mobile) PeroxiCoreMobileInput() else PeroxiCoreDesktopInput()
    input.add()

    Events.run(EventType.Trigger.drawOver, this::drawOver)
    Events.run(EventType.Trigger.update, this::update)
  }

  fun update() {
    input.update()
  }

  fun drawOver() {
    Draw.draw(Layer.overlayUI) {
      input.drawTop()
    }
  }

  override fun loadContent() {}
}
