package peroxicore

import arc.*
import arc.freetype.*
import arc.scene.ui.*
import arc.scene.ui.layout.*
import arc.util.*
import mindustry.*
import mindustry.mod.*
import mindustry.ui.dialogs.*
import org.lwjgl.system.*
import peroxicore.annotations.*
import peroxicore.font.*

@ModConfig(
  name = "peroxicore-lwjgl-font",
  displayName = "PeroxiCore Lwjgl Font",
  dependencies = ["peroxicore", "peroxicore-lwjgl"],
)
@ImportPeroxiCore
class PeroxiCoreLwjglFont : Mod() {
  init {
    Configuration.HARFBUZZ_LIBRARY_NAME.set("freetype")

    // Install the shaped code-block renderer for every PCodeBlock / markdown code block in the
    // game. Lazy: PLabelCodeTextFactory sizes itself through Scl and reads bundled font bytes, both
    // of which need loaded assets, and mod init runs before the client is up.
    PConfig {
      codeTextFactory {
        PLabelCodeTextFactory(palette = PConfig.ui.codePalette.get()).also { factory ->
          // Keep a factory built early in sync with later palette changes.
          PConfig.ui.codePalette.onChanged { factory.palette = it }
        }
      }

      // Editable code areas (PCodeArea) need their own back end: the same shaped font, but with
      // caret geometry. One shared face so the glyph atlas is not duplicated per editor.
      codeTextRenderer {
        FreeTypeCodeTextRenderer(
          PFreeTypeFont.load(PLabelCodeTextFactory.bundledMonoBytes(), Scl.scl(19f).toInt())
        )
      }
    }
  }

  override fun init() {
    /*
    val file = Vars.modDirectory.child("test.ttf")
    Time.run(1f) {
      val fontG = FreeTypeFontGenerator(file)
      val font = fontG.generateFont(FreeTypeFontGenerator.FreeTypeFontParameter())

      val pfont = PFreeTypeFont.load(file.file().absolutePath, 16)

      BaseDialog("Label Test").apply{
        val testCont = "!= >= <= === -> <- ++ |---| ---      ~/projects/peroxicore   on    main !18 ?2 ▓▒░ 这是中文"
        cont.add("ArcLabel").row()
        cont.add(Label(testCont, Label.LabelStyle().apply{
          this.font = font
        })).row()
        cont.add("PeroxiCoreLabel").row()
        cont.add(PLabel(pfont, testCont))

        addCloseButton()
      }.show()
    }*/
  }
}
