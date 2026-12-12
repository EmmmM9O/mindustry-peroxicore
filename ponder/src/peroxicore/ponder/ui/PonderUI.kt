package peroxicore.ponder.ui

import arc.scene.*
import mindustry.gen.*
import peroxicore.scene.*

/**
 * Ponder 的界面层抽象。
 *
 * 实现负责把 Ponder 的 UI 挂到全局 [POCScene] 上（而不是自建 [Scene] 或替换 [arc.Core.scene]），
 * 并提供演示世界里的文字标注与方块面板里的 Ponder 入口。
 */
interface PonderUI{
  /**
   * Ponder 的输入环境钩子。
   *
   * 实现可以在里面按需包住输入分发（例如切换 `Vars.world` / `Vars.state` 到演示环境），
   * 由 [load] 注册到全局场景上。
   */
  val hook: SceneHook

  /** 在世界坐标 [worldx] / [worldy] 处创建一个标注，返回可继续修改的实例。 */
  fun showLabel(
    info: String,
    duration: Float,
    worldx: Float,
    worldy: Float,
    flags: Byte,
  ): WorldLabel

  /** 释放一个标注；[id] 是 [WorldLabel.id] 被分配到的内部槽位。 */
  fun removeLabel(id: Int)

  /** 清空所有标注并释放槽位。 */
  fun clearLabel()

  /** 演示场景切换时调用，清掉上一场留下的标注。 */
  fun reload()

  /** 挂接全局 UI：安装场景钩子，并给方块面板加上 Ponder 入口。 */
  fun load()

  /** 重建方块面板里的 Ponder 入口。 */
  fun rebuild()
}
