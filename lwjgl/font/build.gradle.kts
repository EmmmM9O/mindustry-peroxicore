import peroxicore.*

platformConfig()

excludeLwjgl()

val lwjglFont = androidLwjgl("lwjgl-natives-font")

dependencies {
  compileOnlyApi(project(":lwjgl"))

  compileOnly(Library.lwjgl)
  implementation(Library.lwjglVersion("freetype"))
  implementation(Library.lwjglVersion("harfbuzz"))

  // The pure-logic tests (cluster/caret bookkeeping) reference PFreeTypeFont, whose supertypes
  // come from arc; they need arc and the game classes on the test classpath.
  testImplementation(project(":core"))
  testImplementation(Library.mindustry)

  ksp(project(":ksp"))
  kotlinCompilerPluginClasspath(project(":compiler-plugin"))

  "shadowAndroid"(lwjglFont)
  "shadowJvm"("${Library.lwjglVersion("freetype")}:natives-windows")
}
