<p align="center">
  <picture>
    <img src="img/peroxicore-title-dark.png" alt="Mindistry Peroxicore" width="100%">
  </picture>
</p>

# PeroxiCore

[![GitHub stars](https://img.shields.io/github/stars/EmmmM9O/mindustry-peroxicore?style=flat&label=stars)](https://github.com/EmmmM9O/mindustry-peroxicore/stargazers)
[![GitHub release](https://img.shields.io/github/v/release/EmmmM9O/mindustry-peroxicore?sort=semver&label=release)](https://github.com/EmmmM9O/mindustry-peroxicore/releases)
[![GitHub issues](https://img.shields.io/github/issues/EmmmM9O/mindustry-peroxicore?label=issues)](https://github.com/EmmmM9O/mindustry-peroxicore/issues)
[![License](https://img.shields.io/github/license/EmmmM9O/mindustry-peroxicore?label=license)](https://github.com/EmmmM9O/mindustry-peroxicore/blob/main/LICENSE)
[![JitPack](https://jitpack.io/v/EmmmM9O/mindustry-peroxicore.svg)](https://jitpack.io/#EmmmM9O/mindustry-peroxicore)

**English** | [中文](README_zh_CN.md)

PeroxiCore — the Kotlin vanguard leading Mindustry modding into new frontiers.
---

## Modules

| Module            | Description                                                                                                                                                     |
|-------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `annotations`     | The useful annotation set.                                                                                                                                      |
| `ksp`             | KSP processor.                                                                                                                                                  |
| `compiler-plugin` | A K2 compiler plugin (FIR + IR).                                                                                                                                |
| `core`            | Core module.                                                                                                                                                    |
| `ponder`          | [Ponder](https://create.fandom.com/wiki/Ponder) style in-game scenes: a declarative DSL for building, animating and explaining a block inside the running game. |
| `lwjgl`           | LWJGL module. Supports Android and desktop.                                                                                                                     |
| `lwjgl-font`      | Full FreeType and HarfBuzz support with ligature rendering, integrated with core's CodeArea.                                                                     |

---

## Usage

### 1. Add JitPack

PeroxiCore is published through JitPack. Add the repository to your root build script:

```kotlin
repositories {
  mavenCentral()
  maven("https://jitpack.io")
}
```

Then depend on the modules you need:

```kotlin
dependencies {
    compileOnly("com.github.emmmM9O.mindustry-peroxicore:core:main-SNAPSHOT")
    compileOnly("com.github.emmmM9O.mindustry-peroxicore:ponder:main-SNAPSHOT")
    // compile time only
    ksp("com.github.emmmM9O.mindustry-peroxicore:ksp:main-SNAPSHOT")
    kotlinCompilerPluginClasspath("com.github.emmmM9O.mindustry-peroxicore:compiler-plugin:main-SNAPSHOT")
}
```

### 2. Declare the mod

`@ModConfig` removes the hand-written `mod.json` entirely — the KSP processor generates it
from
the annotation, filling in `main`, version and `minGameVersion` for you.

```kotlin
@ModConfig(
  name = "mycore",
  displayName = "My Core",
  author = "You",
  description = "A PeroxiCore-based mod",
)
class MyMod : Mod() {
  override fun init() {}

  override fun loadContent() {}
}
```

### 3. Opt in to the isolated loader

Adding `@ImportPeroxiCore` on a mod class emits a `peroxicore.json` marker. When the game
loads a
mod carrying that marker, `PXCPlatform` gives it an isolated class loader that prefers
classes
loaded inside peroxide instead of reusing the calling parent.

```kotlin
@ModConfig(name = "mycore")
@ImportPeroxiCore
class MyMod : Mod()
```

### 4. Describe a block with Ponder

`ponder` provides a declarative scene DSL. The timeline is keyed by tick, and every
keyframe is a
normal Kotlin lambda:

```kotlin
Blocks.electrolyzer.register {
  keyframes {
    speed(1f)
    world(13, 11) {
      fillFloor(Blocks.rhyolite)
      at(4, 3).around3().fill(Blocks.rhyoliteVent)
      at(8, 5).focus(5)
    }
    frame(50f) {
      at(8, 5).build(Blocks.electrolyzer)
      at(9, 5).label("Electrolyzer", 4f)
    }
    frame(200f) {
      at(4, 3).focus(5)
      at(4, 3).build(Blocks.ventCondenser).thenChain {
          at(4, 7).build(Blocks.turbineCondenser)
      }.thenChain {
          at(4, 5).build(Blocks.beamNode)
      }
    }
  }
}
```
Or
```java
PonderJava.register(
  Blocks.electrolyzer,
  scene -> {
    scene.keyframes(
        kf -> {
          kf.speed(1f);
          kf.world(
              13,
              11,
              w -> {
                w.fillFloor(Blocks.rhyolite);
                w.fillAround(4, 3, 3, Blocks.rhyoliteVent);
                w.fillAround(4, 7, 3, Blocks.rhyoliteVent);
                w.focus(8, 5, 5);
              });
          kf.frame(
              50f,
              f -> {
                Weathers.rain.create();
                f.build(8, 5, Blocks.electrolyzer);
                f.label(9, 5, "电解机", 4f);
                UnitTypes.flare.spawn(Team.get(2), 24f, 40f);
              });
        });
  });
```
Or Ciallo
Ciallo is an untyped scripting language embedded in `core`, one statement per line: each statement is a chain such as `build @Blocks.duo at(4, 3) config null`.
`@x` is a lazily resolved name literal, `@x local/mount/set` defines and assigns variables, and time literals follow `1s = 60t`.
A Ponder scene can be described in Ciallo like this:
```
target @Blocks.itemSource
tag "blocks"
duration 10s
world(11, 11) {
  fillFloor @Blocks.stone
}

frame(1s) {
  at(5, 5) build @Blocks.itemSource
  build @Blocks.duo config @Items.copper at(5, 8)
}

frame(2s) {
  at(5, 5).showConfig()
}
```

---

## Requirements

- JDK 25 (`jvmToolchain(25)`)
- Kotlin 2.4.0 (`kotlinVersion` in `gradle.properties`)
- Mindustry v160.4 as the `compileOnlyApi` target

---

## Documentation

- **TODO**: A written guide covering the module layout, the annotation pipeline and the
  Ponder DSL
  is still being worked on.

---

## License

See [LICENSE](LICENSE).

---

<div align="center">

Made for the Mindustry modding community.

</div>
