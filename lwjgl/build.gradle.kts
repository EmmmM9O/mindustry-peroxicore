import peroxicore.*

platformConfig()

val lwjglModules = listOf("stb", "tinyexr", "lz4", "meshoptimizer", "xxhash")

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
  "shadowJvm"(project(":lwjgl:natives:natives-desktop")) 
  "shadowJvm"("${Library.lwjgl}:natives-windows")
  for (module in lwjglModules + "opengl") {
    "shadowJvm"("${Library.lwjglVersion(module)}:natives-windows")
  }
  "shadowAndroid"(project(":lwjgl:platform:android"))
  "shadowAndroid"(project(":lwjgl:natives:natives-android"))
}

tasks.named("compileKotlin") {
  dependsOn(":lwjgl:generator:generate")
}
