package peroxicore.mod

import mindustry.*
import mindustry.mod.*

open class POMod : Mod(){
  val modState: Mods.LoadedMod by lazy { Vars.mods.getMod(this.javaClass) }
}

open class POModCompanion {
  lateinit var mod: Mods.LoadedMod
  lateinit var MOD_NAME: String

  fun setup(pomod: POMod) {
    mod = pomod.modState
    mod.meta.apply {
      MOD_NAME = name
    }
  }
}
