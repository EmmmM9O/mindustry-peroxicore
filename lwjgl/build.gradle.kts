import peroxicore.*

platformConfig()

val lwjglModules = listOf("stb", "tinyexr", "lz4", "meshoptimizer", "xxhash")
val windowsNatives = providers.gradleProperty("windowsNatives").orNull?.let { file(it) }

dependencies {
  compileOnlyApi(project(":core"))
  compileOnlyApi(Library.lwjgl)
  for (module in lwjglModules) {
    implementation(Library.lwjglVersion(module))
  }

  api("org.jspecify:jspecify:1.0.0")

  compileOnlyApi(project(":lwjgl:platform:expects"))

  ksp(project(":ksp"))
  kotlinCompilerPluginClasspath(project(":compiler-plugin"))

  "shadowJvm"(project(":lwjgl:platform:desktop"))
  if (windowsNatives == null) {
    "shadowJvm"("${Library.lwjgl}:natives-windows")
    for (module in lwjglModules + "opengl") {
      "shadowJvm"("${Library.lwjglVersion(module)}:natives-windows")
    }
  }
  "shadowAndroid"(project(":lwjgl:platform:android"))
  "shadowAndroid"(project(":lwjgl:natives:natives-android"))
}

tasks.named("compileKotlin") {
  dependsOn(":lwjgl:generator:generate")
}

val desktopLibs = file("natives/natives-desktop/libs")
val windowsX64 = "windows/x64/peroxicore"
val compileSoloudWindowsX64 = tasks.register<Exec>("compileSoloudWindowsX64") {
  dependsOn(":lwjgl:generator:generate")
  inputs.dir(layout.buildDirectory.dir("generated/java/peroxicore/audio"))
  inputs.dir("csrc/soloud")
  inputs.file("csrc/build-windows.cmd")
  outputs.file(layout.buildDirectory.file("windows-x64/audio/soloud.dll"))
  commandLine("cmd.exe", "/d", "/c", "csrc\\build-windows.cmd", "soloud")
}

val compileWindowsX64 = tasks.register<Exec>("compileWindowsX64") {
  dependsOn(":lwjgl:generator:generate")
  inputs.file(layout.buildDirectory.file("generated/c/core/peroxicore_lwjgl_JNI.c"))
  inputs.dir("csrc/core")
  inputs.file("csrc/build-windows.cmd")
  outputs.file(layout.buildDirectory.file("windows-x64/peroxicore.dll"))
  environment("JAVA_HOME", System.getProperty("java.home"))
  commandLine("cmd.exe", "/d", "/c", "csrc\\build-windows.cmd")
}

tasks.named<Jar>("shadowJarDesktop") {
  // Mindustry searches the game's resources first, including its own LWJGL natives.
  val natives = windowsNatives
  if (natives != null) {
    mustRunAfter(compileWindowsX64, compileSoloudWindowsX64)
    // The DLLs built from source have different hashes from the Maven binaries.
    exclude("META-INF/windows/x64/org/lwjgl/**")
    inputs.file(natives.resolve("peroxicore.dll"))
    inputs.file(natives.resolve("audio/soloud.dll"))
    val lwjgl = natives.resolve(Versions.lwjgl)
    for (name in listOf("lwjgl.dll") + (lwjglModules + "opengl").map { "$it/lwjgl_$it.dll" }) {
      inputs.file(lwjgl.resolve("org/lwjgl/$name"))
      inputs.file(lwjgl.resolve("org/lwjgl/$name.sha1"))
    }
    from(natives.resolve("peroxicore.dll")) { into(windowsX64) }
    from(natives.resolve("audio/soloud.dll")) { into("$windowsX64/audio") }
    from(lwjgl) {
      include("org/lwjgl/**/*.dll")
      into(windowsX64)
    }
    from(lwjgl) {
      include("org/lwjgl/**/*.dll.sha1")
      into("META-INF/$windowsX64")
    }
  } else {
    filesMatching(listOf("windows/x64/org/lwjgl/**", "META-INF/windows/x64/org/lwjgl/**")) {
      path = path.replace("windows/x64/", "$windowsX64/")
    }
    from(desktopLibs) {
      include("windows/*/peroxicore/peroxicore.dll")
    }
    if (System.getProperty("os.name").startsWith("Windows")) {
      if (!desktopLibs.resolve("$windowsX64/peroxicore.dll").isFile) {
        from(compileWindowsX64) { into(windowsX64) }
      }
      // Xmake's SoLoud target depends on a separate arc.dll.
      from(compileSoloudWindowsX64) { into("$windowsX64/audio") }
    }
  }
}
