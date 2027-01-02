package peroxicore.ponder.ui

import arc.*
import arc.scene.*
import arc.scene.ui.layout.*
import arc.struct.*
import mindustry.*
import mindustry.game.EventType.*
import mindustry.gen.*
import mindustry.ui.*
import mindustry.ui.fragments.*
import mindustry.world.*
import peroxicore.ponder.*
import peroxicore.ponder.api.*
import peroxicore.scene.*
import universe.util.reflect.*

/**
 * [PonderUI] 的默认实现。
 *
 * 不再自建 [Scene]、不再替换 [Core.scene]：Ponder 的 UI 就挂在全局 [POCScene] 上，
 * 输入期间需要的演示环境（`Vars.world`、`Vars.state`、单位等）由 [SceneHook] 在分发前后包住，
 * 因此 touch focus、焦点、样式、布局都只有一份，不会和正常 UI 互相打架。
 */
class DefaultPonderUI : PonderUI{
  private val labels = Seq<WorldLabel?>()
  private val freeLabels = IntQueue()

  /**
   * Ponder 的输入环境钩子。
   *
   * 只在演示界面显示时生效；[beforeInput] / [afterInput] 成对切换演示环境并覆盖整个输入分发过程，
   * 于是对话框、时间轴等界面元素在处理事件时看到的就是演示世界。
   */
  override val hook: SceneHook =
    object : SceneHook {
      private var applied = false

      override fun isActive(): Boolean = PonderCore.displaying

      override fun beforeInput(kind: SceneInputKind): Boolean {
        applied = !PonderCore.ponderEnv
        if (applied) PonderCore.begin()
        return true
      }

      override fun afterInput(kind: SceneInputKind) {
        // `end()` 没有重入保护：期间若已被 endScene 等逻辑退出，就不要再还原一次旧状态。
        if (applied && PonderCore.ponderEnv) PonderCore.end()
        applied = false
      }
    }

  //  lateinit var ponderingIcon: TextureRegion
  init {
    Events.run(Trigger.draw) {
      /*
      if (PonderCore.rendering) return@run
      Groups.player.each { player ->
        val unit = player.unit()
        if (unit == null) return@each

        if (player.pondering) {
          Draw.z(Layer.playerName)
          Draw.rect(ponderingIcon, unit.x + 4f, unit.y + 4f, 12f, 12f)
          Draw.reset()
        }
      }*/
    }
  }

  override fun showLabel(
    info: String,
    duration: Float,
    worldx: Float,
    worldy: Float,
    flags: Byte,
  ): WorldLabel =
    WorldLabel.create().apply {
      val id =
        if (freeLabels.isEmpty) {
          labels.add(this).size - 1
        } else {
          freeLabels.removeFirst().also {
            labels.set(it, this)
          }
        }

      this.id = Int.MIN_VALUE
      this.x = worldx
      this.y = worldy
      text = info
      this.flags = flags
      this.duration = if (duration == Float.MAX_VALUE) -1f else duration
      if (this.duration >= 0 && expired == null) {
        expired = {
          removeLabel(id)
        }
      }
      add()
    }

  override fun removeLabel(id: Int) {
    labels.set(id, null)
    freeLabels.addLast(id)
  }

  override fun clearLabel() {
    labels.clear()
    freeLabels.clear()
  }

  override fun reload() {
    clearLabel()
  }

  private var PlacementFragment.topTable: Table by accessField("topTable")
  private var PlacementFragment.toggler: Table by accessField("toggler")
  private var PlacementFragment.menuHoverBlock: Block? by accessField("menuHoverBlock")
  private var Element.update_: Runnable? by accessField("update")
  private var Table.sizeInvalid by accessBoolean("sizeInvalid")
  private var Element.needsLayout by accessBoolean("needsLayout")
  private var lastTogger: Table? = null

  override fun load() {
    // 全局场景已由 POCScene 接管（幂等），Ponder 只是往上面挂一个输入环境钩子。
    POCScene.install().addHook(hook)
    //    ponderingIcon = IFiles.getModAtlas("pondering")
    val frag = Vars.ui.hudfrag.blockfrag
    val tab = frag.toggler.parent
    val ori = tab.update_
    tab.update {
      ori?.run()
      if (lastTogger == frag.toggler) return@update
      lastTogger = frag.toggler
      rebuild()
    }
  }

  override fun rebuild() {
    val frag = Vars.ui.hudfrag.blockfrag
    val tab = frag.topTable.cells.first().get() as Table
    val ori = tab.update_
    tab.update {
      val last = tab.cells.firstOpt()?.get()
      ori?.run()
      if (tab.cells.firstOpt()?.get() === last) return@update
      val content = frag.menuHoverBlock ?: Vars.control.input.block ?: return@update
      if (!PonderRegistry.has(content)) return@update
      val info = tab.find<Element>("blockinfo") ?: return@update
      val header = info.parent as Table
      if (header.find<Element>("ponderW") != null) return@update
      // 完全保留 "?" 自身的 cell，只在它之后追加一个零宽 cell 放 W：
      // size(40) + padLeft(-80) 对列宽的贡献为负，会被 max(0, ...) clamp 成 0，
      // 所以 header / topTable / PlacementFragment 的尺寸与没有 W 时完全一致；
      // 负 padLeft 又让 W 绘制到 "?" 左侧 5px 处，视觉位置同原来“先删再插”的写法。
      header
        .button("W", Styles.flatBordert) {
          PonderRegistry.show(content)
        }
        .size(8 * 5f)
        .padTop(-5f)
        .padLeft(-(8 * 5f) * 2f)
        .left()
        .name("ponderW")
    }
  }
}
