# Ciallo 思索场景写法

用 Ciallo 描述 Ponder 场景时，一个 `.ciallo` 文件就是一份**扁平文档**：第一条 `target` 指定要讲解的方块或物品，后面的顶层语句配置时间轴并录制画面动作。

```ciallo
target @Blocks.itemSource
tag "blocks"
duration 10s
world(11, 11) {
  fillFloor @Blocks.stone
}

frame(1s) {
  at(5, 5) build @Blocks.itemSource
}

frame(2s) {
  at(5, 5).showConfig()
}
```

## 顶层设置

| 语句 | 作用 |
| --- | --- |
| `target @Blocks.x` | 场景对应的内容，必须写在最前面 |
| `tag "blocks"` | 给场景加分类标签，可多次调用 |
| `duration 10s` | 时间轴总时长，可写 `10s` / `600t` / `10` |
| `loop true` | 播完后是否循环，默认 `true` |
| `speed 2` | 初始播放速度倍率 |
| `world(宽, 高) { ... }` | 搭建初始地图；块内可用世界动作 |
| `frame(时间) { ... }` | 在指定时刻执行一段动作，可写 `frame(1s)` 或 `frame(60)` |

## 录制与回放

脚本被定义时只执行一遍：`target`、`tag`、`duration`、`world`、`frame` 立即生效，而 `build`、`fillFloor`、`click` 这类世界动作会被**录制下来**，等时间轴真正播放到对应位置时再按原顺序执行。所以脚本里可以放心用 `local` / `mount` 计算参数，也可以把每个关键帧看成一串动作步骤。

`frame { }` 和 `then { }` 里的代码按时间轴推进：在 Ciallo 里它们可以包含 `await 5s`、`delay(5s) then { ... }`、`runEach(1s) { ... }`，也可以直接用 `then { @it ... }` 接收 Promise 的解析值（例如 `build` 建成的建筑）。

## 坐标与区域

- `at(x, y)` 用 tile 坐标定位一个点：`at(4, 5)`。
- `at(x, y).around(size)` / `around3()` / `area(size)` 以点为中心取一块方形区域。
- `region(x1, y1, x2, y2)` 用两个角落的 tile 坐标框一个矩形区域。

点上的动作可以直接链式写：

```ciallo
at(4, 4) setFloor @Blocks.stone
at(5, 5) build @Blocks.duo
at(4, 4) setBlock @Blocks.titaniumConveyor
```

区域上可以批量填充：

```ciallo
region(2, 2, 5, 5) fillFloor @Blocks.stone
region(2, 2, 5, 5) fillBlock @Blocks.duo
```

## 常见动作

| 动作 | 说明 |
| --- | --- |
| `at(x, y) build @Blocks.x` | 播放建造动画，返回建成后 resolve 的 Promise |
| `at(x, y) plan @Blocks.x` | 只排一个待建造计划 |
| `at(x, y) set @Blocks.x` | 直接放置方块（地板会按地面处理） |
| `at(x, y) showConfig()` | 弹出建筑配置面板 |
| `at(x, y) label "文本"` | 在地图上显示世界标签 |
| `at(x, y).clickIndicator()` | 播放点击指示动画 |
| `at(x, y) playEffect @Fx.placeBlock` | 播放特效 |
| `playSound @Sounds.uiButton` / `at(x, y) playSound @Sounds.uiButton` | 播放声音（全局 / 定位） |
| `loopSound @Sounds.loopSmelter` / `stopSound @Sounds.loopSmelter` | 循环播放 / 停止声音 |
| `full()` / `at(x, y).focus(range)` | 相机显示整张地图 / 聚焦某点周围 |
| `ui("next")` | 查找 Ponder 对话框控件（`timeline` / `next` / `previous` / `restart` / `info` / `exit`） |
| `config()` / `dialog()` | 当前建筑配置面板 / 最上层对话框 |
| `ui("next").click()` / `highlight()` / `slideTo(0.5)` | 模拟点击、高亮与拖动 |

## Ciallo 语法要点

- 一句一行；一条语句就是一条链：`build @Blocks.duo at(4, 4) config null`。
- `@Blocks.duo`、`@Items.copper` 是运行时解析的名字字面量。
- 调用可以写括号，也可以用**空格**分隔裸值参数：`at(4, 4) build @Blocks.duo` 等价于 `at(4, 4).build(@Blocks.duo)`。
- 时间字面量：`1s = 60t`，也支持 `1m`、`1h`、`1.5s`。
- 变量：`@x local 1` 定义在块内，`@x mount 1` 定义到全局，`@x set 2` 修改已有变量。
- 块：`then { ... }`、`run { ... }`、`repeat(n) { ... }`、`ifTrue(cond) { ... }`、`arr.each { ... }`。
- 字符串插值：`"x = {1 + 2}"`；拼接只在左侧是字符串时成立。

完整语法见 `docs/ciallo/ciallo_basics.md`，各动作的签名与示例见同目录下由 KSP 生成的 `PositionScope.*.md`、`WorldPonderActionScopeApi.*.md`。
