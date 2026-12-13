package peroxicore.ponder.api

import arc.*
import arc.struct.*
import arc.util.*
import mindustry.*
import mindustry.content.*
import mindustry.ctype.*
import mindustry.game.*
import mindustry.gen.*
import peroxicore.*
import peroxicore.ponder.*
import peroxicore.ponder.api.dsl.*
import peroxicore.ponder.api.ciallo.*
import peroxicore.ponder.scene.*

object PonderRegistry {
  val contentScenes = ObjectMap<UnlockableContent, PonderScene>()

  fun load() {
    /*
    Blocks.itemSource.register {
      keyframes {
        speed(1f)
        duration(400f)

        world(11, 11) {
          fillFloor(Blocks.stone)
        }

        frame(10f) {
          at(2, 5).build(Blocks.itemSource)
          at(2, 7).build(Blocks.itemSource)
          at(8, 8).build(Blocks.itemSource)
          at(5, 5).build(Blocks.itemSource)
          at(6, 5).build(Blocks.titaniumConveyor)
          at(7, 5).build(Blocks.titaniumConveyor)
          at(8, 5).build(Blocks.titaniumConveyor)
          at(9, 5).build(Blocks.itemVoid)
        }

        frame(50f) {
          at(5, 5).showConfig()
        }

        frame(90f) {
          at(5, 5).focus(5)
        }

        frame(100f) {
          full()
        }

        frame(130f) {
          at(2, 5).showConfig()
        }

        frame(160f) {
          at(2, 7).showConfig()
        }

        frame(190f) {
          at(8, 8).showConfig()
        }
      }
    }*/
    Blocks.electrolyzer.register {
      keyframes {
        speed(1f)
        world(13, 11) {
          fillFloor(Blocks.rhyolite)
          at(4, 3).around3().fill(Blocks.rhyoliteVent)
          at(4, 7).around3().fill(Blocks.rhyoliteVent)
          at(8, 5).focus(5)
        }
        frame(50f) {
          Weathers.rain.create()
          at(8, 5).build(Blocks.electrolyzer, config = Blocks.electrolyzer.nextConfig())
          label("电解机", 4f).at(9, 5)
          UnitTypes.flare.spawn(Team.get(2), 6 * 4f, 5 * 8f)
        }
        frame(200f) {
          at(4, 3).focus(5)
          at(5, 3).label("涡轮冷凝器 发电", 4f)
          build(Blocks.ventCondenser, config = Blocks.ventCondenser.nextConfig())
            .at(4, 3)
            .thenChain {
              at(4, 7).focus(5)
              label("排气冷凝器 产生水", 4f).at(5, 7)
              at(4, 7).build(Blocks.turbineCondenser)
            }.thenChain {
              full()
              at(4, 5).build(Blocks.beamNode)
            }
        }
        frame(400f, Icon.liquid) {
          at(9, 5).healEffect()
          at(6, 4).build(Blocks.reinforcedConduit)
          at(6, 5).label("输入水", 3f)
          at(8, 7).build(Blocks.reinforcedConduit, 1)
          at(10, 7).label("输出", 3f)
          at(8, 3).build(Blocks.reinforcedConduit, 3)
          at(10, 3).label("输出", 3f)
        }
        frame(500f) {
          at(6, 4).healEffect()
          at(8, 7).healEffect()
          at(8, 3).healEffect()
        }
      }
    }
    PonderRegistryJava.init()
    loadModScripts()
  }

  /**
   * Loads scene scripts shipped by mods: every enabled mod's `ponder` folder, plus this mod's own
   * `scripts` folder. Both `.ciallo` and `.ponder` files are run; a missing folder is ignored.
   * A broken script is logged and skipped instead of aborting startup.
   */
  fun loadModScripts() {
    var count = 0
    Vars.mods?.eachEnabled { mod -> count += CialloPonder.loadScripts(mod.root.child("ponder")) }
    /*Vars.mods?.getMod(PeroxiCorePonder::class.java)?.let {
      count += CialloPonder.loadScripts(it.root.child("scripts"))
    }*/
    if (count > 0) Log.info("Ciallo Ponder: loaded @ script(s)", count)
  }

  fun has(content: UnlockableContent) = contentScenes.containsKey(content)

  fun show(content: UnlockableContent) {
    contentScenes.get(content)?.let {
      PonderCore.scene = it
      Core.app.post {
        PonderCore.ponder.load()
        PonderCore.ponder.setup()
        PonderCore.ponder.show()
      }
    }
  }
}

fun UnlockableContent.register(block: UnlockableContentPonderScope.() -> Unit) {
  PonderRegistry.contentScenes.put(this, scene(block))
}

@PonderDslMarker
class PonderRegistryScope
