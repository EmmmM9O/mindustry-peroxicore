package peroxicore.ponder.record

import arc.math.geom.*
import arc.util.*
import mindustry.*
import mindustry.content.*
import mindustry.ctype.*
import mindustry.type.*
import mindustry.world.*
import mindustry.world.blocks.environment.*
import peroxicore.ciallopoet.*

/**
 * 把录制结果导出为 Ciallo 场景脚本。
 *
 * 输出遵循 Ponder 的 Ciallo 绑定形状：关键帧里的放置写成
 * `build @Blocks.x config @Items.y rotation 1 at(4, 5)`，拆除写成
 * `setBlock @Blocks.air at(4, 5)`，地面/配置分别写成 `setFloor` / `configure`。
 * 初始地图用 `world(w, h) { ... }` 还原，能合并的矩形用 `region(...) fillFloor/fillBlock/fillOverlay` 批量写入。
 */
object CialloSceneExporter : SceneExporter {
  override val name: String = "Ciallo"
  override val extension: String = "ciallo"
  override val language: String = "ciallo"

  override fun build(): String = buildScript()

  private fun buildScript(): String {
    val recorder = PonderRecorder
    val map = recorder.initial ?: return "// 还没有框选录制区域\n"
    val sceneContent = recorder.content
    val head =
      if (sceneContent is Block) "Blocks.${recorder.contentName(sceneContent.name)}"
      else "Blocks.itemSource"

    // Emit the flat document form (`target @Blocks.x` plus top-level `world`/`frame`), the shape
    // CialloPonder.define and the Ciallo scene editor accept directly.
    val file = CialloFileSpec.builder("RecordedScene")
    if (sceneContent !is Block) {
      file.addComment("原场景内容不是方块: ${sceneContent?.name ?: "unknown"}，请自行替换 target")
    }
    file.addStatement("target %A", head)
    file.addStatement("duration %L", tick(recorder.duration))

    val worldBody = CialloBlockSpec.builder()
    appendMap(worldBody, map, recorder)
    file.addStatement(
      CialloChainSpec.builder("world")
        .addArgument("%L", map.width)
        .addArgument("%L", map.height)
        .block(worldBody.build())
        .build()
    )

    recorder.orderedKeyframes()
      .forEach { keyframe ->
        val body = CialloBlockSpec.builder()
        keyframe.actions.forEach { appendAction(body, it, recorder) }
        file.addStatement(
          CialloChainSpec.builder("frame")
            .addArgument("%L", tick(keyframe.tick))
            .block(body.build())
            .build()
        )
      }

    return file.build().formatted()
  }

  private fun appendMap(
    out: CialloBlockSpec.Builder,
    map: RecordedMap,
    recorder: PonderRecorder,
  ) {
    // 整张地图只有一种地面时，用 fillFloor 一行代替逐矩形填充。
    val common = commonFloor(map)
    common?.let { id ->
      contentRef(Vars.content.block(id), recorder)?.let { out.addStatement("fillFloor %A", it) }
    }

    map.floors.forEach { rect ->
      if (rect.data.toInt() == common) return@forEach
      val ref = contentRef(Vars.content.block(rect.data.toInt()), recorder) ?: return@forEach
      out.addChain(regionChain(rect).addMember("fillFloor").addValue(CialloCodeBlock.of("%A", ref)).build())
    }

    map.overlays.forEach { rect ->
      val ref = contentRef(Vars.content.block(rect.data.toInt()), recorder) ?: return@forEach
      out.addChain(
        regionChain(rect).addMember("fillOverlay").addValue(CialloCodeBlock.of("%A", ref)).build()
      )
    }

    map.blocks.forEach { rect ->
      val block = Vars.content.block(rect.id) ?: return@forEach
      if (block === Blocks.air) return@forEach
      val ref = contentRef(block, recorder) ?: return@forEach
      val config = rect.config?.let { cialloConfig(it) }
      if (rect.config != null && config == null) {
        out.addComment("不支持的初始配置: ${rect.config!!.javaClass.simpleName} @ (${rect.x}, ${rect.y})")
      }
      val whole = rect.width * rect.height > 1
      when {
        // 单格方块成片且无配置：按矩形批量填充。
        whole && block.size <= 1 && config == null ->
          out.addChain(
            regionChain(rect.x, rect.y, rect.right, rect.bottom)
              .addCall(
                "fillBlock",
                CialloCodeBlock.of("%A", ref),
                CialloCodeBlock.of("%L", rect.rotation),
              )
              .build()
          )
        else -> {
          for (x in rect.x until rect.right) {
            for (y in rect.y until rect.bottom) {
              out.addChain(setBlockChain(ref, rect.rotation, x, y))
              config?.let { out.addChain(configureChain(it, x, y)) }
            }
          }
        }
      }
    }
  }

  private fun appendAction(
    out: CialloBlockSpec.Builder,
    action: RecordedAction,
    recorder: PonderRecorder,
  ) {
    when (action) {
      is RecordedAction.Place -> {
        val ref = contentRef(Vars.content.block(action.block), recorder) ?: return
        val config = action.config?.let { cialloConfig(it) }
        if (action.config != null && config == null) {
          out.addComment(
            "不支持的配置: ${action.config!!.javaClass.simpleName} @ (${action.x}, ${action.y})"
          )
        }
        // 关键帧用 build 以保留建造动画：build @Blocks.x config ... rotation ... at(x, y)
        val chain =
          CialloChainSpec.builder("build")
            .addValueArgument("%A", ref)
            .apply {
              if (config != null) {
                addMember("config")
                addValue(config)
              }
            }
            .apply {
              if (action.rotation != 0) {
                addMember("rotation")
                addValue(CialloCodeBlock.of("%L", action.rotation))
              }
            }
            .addCall("at", action.x, action.y)
            .build()
        out.addChain(chain)
      }
      is RecordedAction.Remove ->
        out.addChain(
          CialloChainSpec.builder("setBlock")
            .addValueArgument("%A", "Blocks.air")
            .addCall("at", action.x, action.y)
            .build()
        )
      is RecordedAction.Configure -> {
        val config = cialloConfig(action.value) ?: run {
          out.addComment(
            "不支持的配置: ${action.value?.javaClass?.simpleName ?: "null"} @ (${action.x}, ${action.y})"
          )
          return
        }
        out.addChain(configureChain(config, action.x, action.y))
      }
      is RecordedAction.PlanAdd -> {
        val ref = contentRef(Vars.content.block(action.block), recorder) ?: return
        val config = action.config?.let { cialloConfig(it) }
        if (action.config != null && config == null) {
          out.addComment(
            "不支持的配置: ${action.config!!.javaClass.simpleName} @ (${action.x}, ${action.y})"
          )
        }
        val chain =
          CialloChainSpec.builder("plan")
            .addValueArgument("%A", ref)
            .apply {
              if (config != null) {
                addMember("config")
                addValue(config)
              }
            }
            .apply {
              if (action.rotation != 0) {
                addMember("rotation")
                addValue(CialloCodeBlock.of("%L", action.rotation))
              }
            }
            .addCall("at", action.x, action.y)
            .build()
        out.addChain(chain)
      }
      is RecordedAction.PlanConfigure -> {
        val config = cialloConfig(action.value) ?: run {
          out.addComment(
            "不支持的配置: ${action.value?.javaClass?.simpleName ?: "null"} @ (${action.x}, ${action.y})"
          )
          return
        }
        out.addChain(
          CialloChainSpec.builder("configurePlan")
            .addValueArgumentCode(config)
            .addCall("at", action.x, action.y)
            .build()
        )
      }
      is RecordedAction.ShowConfig ->
        out.addChain(
          CialloChainSpec.builder("at")
            .addArgument("%L", action.x)
            .addArgument("%L", action.y)
            .addCall("showConfig", emptyList())
            .build()
        )
      RecordedAction.HideConfig -> out.addChain(CialloChainSpec.builder("hideConfig").emptyCall().build())
      is RecordedAction.Click -> {
        val name = action.name
        when {
          action.root != null && action.path.isNotEmpty() -> {
            // Structured click: `config child(5) child(5) click()` / `dialog ... click()`.
            val chain = CialloChainSpec.builder(action.root)
            for (step in action.path) {
              when (step.kind) {
                "imageButton" -> {
                  chain.addMember("imageButton")
                  chain.addValue(CialloCodeBlock.of("%S", step.text ?: ""))
                }
                "textButton" -> {
                  chain.addMember("textButton")
                  chain.addValue(CialloCodeBlock.of("%S", step.text ?: ""))
                }
                else -> {
                  chain.addMember("child")
                  chain.addValue(CialloCodeBlock.of("%L", step.index))
                }
              }
            }
            chain.addCall("click", emptyList())
            out.addChain(chain.build())
          }
          action.root != null && action.configLocal -> {
            // Fallback for tables that could not be walked structurally: local coordinates inside
            // the live config/dialog root.
            val chain =
              CialloChainSpec.builder(action.root)
                .addCall("element", emptyList())
                .addCall("clickAt", CialloCodeBlock.of("%L", floatLiteral(action.localX)), CialloCodeBlock.of("%L", floatLiteral(action.localY)))
            out.addChain(chain.build())
          }
          name != null -> {
            if (action.root == "ui") {
              out.addChain(
                CialloChainSpec.builder("ui")
                  .addArgument("%S", name)
                  .addCall("click", emptyList())
                  .build()
              )
            } else {
              out.addChain(
                CialloChainSpec.builder("clickUi")
                  .addArgument("%S", name)
                  .build()
              )
            }
          }
          else -> {
            out.addChain(
              CialloChainSpec.builder("clickScreen")
                .addArgument("%L", floatLiteral(action.stageX))
                .addArgument("%L", floatLiteral(action.stageY))
                .build()
            )
          }
        }
      }
      is RecordedAction.Drag -> {
        // `dialog child 0 ... drag(fromX, fromY, toX, toY, steps)` via the query chain.
        val chain =
          CialloChainSpec.builder(action.root ?: "dialog")
        for (step in action.path) {
          when (step.kind) {
            "imageButton" -> {
              chain.addMember("imageButton")
              chain.addValue(CialloCodeBlock.of("%S", step.text ?: ""))
            }
            "textButton" -> {
              chain.addMember("textButton")
              chain.addValue(CialloCodeBlock.of("%S", step.text ?: ""))
            }
            else -> {
              chain.addMember("child")
              chain.addValue(CialloCodeBlock.of("%L", step.index))
            }
          }
        }
        chain.addCall("element", emptyList())
        chain.addCall(
          "drag",
          CialloCodeBlock.of("%L", floatLiteral(action.fromX)),
          CialloCodeBlock.of("%L", floatLiteral(action.fromY)),
          CialloCodeBlock.of("%L", floatLiteral(action.toX)),
          CialloCodeBlock.of("%L", floatLiteral(action.toY)),
          CialloCodeBlock.of("%L", action.steps),
        )
        out.addChain(chain.build())
      }
    }
  }

  private fun commonFloor(map: RecordedMap): Int? {
    val area = HashMap<Int, Int>()
    map.floors.forEach { rect ->
      val id = rect.data.toInt()
      area[id] = (area[id] ?: 0) + rect.width * rect.height
    }
    return area.entries.maxByOrNull { it.value }?.takeIf { it.value == map.width * map.height }?.key
  }

  private fun regionChain(rect: TileRect): CialloChainSpec.Builder =
    regionChain(rect.x, rect.y, rect.right, rect.bottom)

  private fun regionChain(
    x: Int,
    y: Int,
    right: Int,
    bottom: Int,
  ): CialloChainSpec.Builder =
    CialloChainSpec.builder("region")
      .addArgument("%L", x)
      .addArgument("%L", y)
      .addArgument("%L", right - 1)
      .addArgument("%L", bottom - 1)

  /** 时间轴上的时刻：整数写整数，否则写小数。 */
  private fun tick(value: Float): Any =
    if (value == value.toInt().toFloat()) value.toInt() else value

  /** A float literal source Ciallo accepts: `12.0` (Ciallo has no `f` suffix, `12` would be Int). */
  private fun floatLiteral(value: Float): String {
    if (value == value.toInt().toFloat()) return "${value.toInt()}.0"
    return value.toString()
  }

  private fun setBlockChain(
    ref: String,
    rotation: Int,
    x: Int,
    y: Int,
  ): CialloChainSpec =
    CialloChainSpec.builder("setBlock")
      .addValueArgument("%A", ref)
      .apply {
        if (rotation != 0) {
          addMember("rotation")
          addValue(CialloCodeBlock.of("%L", rotation))
        }
      }
      .addCall("at", x, y)
      .build()

  private fun configureChain(
    config: CialloCodeBlock,
    x: Int,
    y: Int,
  ): CialloChainSpec =
    CialloChainSpec.builder("configure")
      .addValueArgumentCode(config)
      .addCall("at", x, y)
      .build()

  /** 内容引用，例如 `Blocks.titaniumConveyor`；不支持的返回 null。 */
  private fun contentRef(
    content: UnlockableContent?,
    recorder: PonderRecorder,
  ): String? =
    when (content) {
      null -> null
      is Block -> "Blocks.${recorder.contentName(content.name)}"
      is Item -> "Items.${recorder.contentName(content.name)}"
      is Liquid -> "Liquids.${recorder.contentName(content.name)}"
      is UnitType -> "Units.${recorder.contentName(content.name)}"
      is StatusEffect -> "StatusEffects.${recorder.contentName(content.name)}"
      else -> null
    }

  /** 把任意 config 值转成 Ciallo 源码；不能表达时返回 null。 */
  private fun cialloConfig(value: Any?): CialloCodeBlock? =
    when (value) {
      null -> null
      is String -> CialloCodeBlock.of("%S", value)
      is Boolean,
      is Int -> CialloCodeBlock.of("%L", value)
      is Float,
      is Double -> CialloCodeBlock.of("%L", (value as Number).toFloat())
      is UnlockableContent -> {
        val ref = contentRef(value, PonderRecorder) ?: return null
        CialloCodeBlock.of("%A", ref)
      }
      is ByteArray -> {
        // `byteArrayOf(...)` is a Ciallo builtin producing a real host `byte[]`, matching the
        // `byte[].class` config handlers (canvas pixels, schematics, ...).
        val items = value.joinToString(", ") { (it.toInt() and 0xFF).toString() }
        CialloCodeBlock.of("byteArrayOf(%L)", CialloCodeBlock.of(items))
      }
      is IntArray -> {
        if (value.isEmpty()) CialloCodeBlock.of("[%L]", CialloCodeBlock.of(""))
        else CialloCodeBlock.of("[%L]", CialloCodeBlock.of(value.joinToString(", ") { it.toString() }))
      }
      is Point2 -> CialloCodeBlock.of("[%L, %L]", value.x, value.y)
      else -> null
    }
}
