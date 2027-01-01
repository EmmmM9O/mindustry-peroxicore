package peroxicore.lwjgl

import arc.*
import arc.util.*
import java.io.*
import java.net.*
import java.nio.channels.*
import java.util.function.*
import mindustry.game.*
import org.lwjgl.system.*
import org.lwjgl.system.Library as LLibrary
import universe.util.reflect.*

object Library {
  val getBundledPath: (String, String) -> String = LLibrary::class.accessMethod2("getBundledPath")
  val sload: (String, String, URL, Consumer<String>) -> FileChannel =
    Class.forName("org.lwjgl.system.SharedLibraryLoader").kotlin.accessMethod4("load")
  val loadSystemFromLibraryPath: (Consumer<String>, Class<*>, String, String, Boolean) -> Boolean =
    LLibrary::class.accessMethod5("loadSystemFromLibraryPath")

  val mapLibraryName: Platform.(String) -> String = accessMethod1("mapLibraryName")

  private val windowsLibraries = mutableMapOf<String, PLibrary>()

  init {
    this.loadSystem("peroxicore", "peroxicore")
    if (Platform.get() == Platform.WINDOWS) {
      Events.on(EventType.DisposeEvent::class.java) { freeWindowsLibraries() }
    }
  }

  fun loadSystem(module: String, name: String) {
    val load = System::load
    val libName = Platform.get().mapLibraryName(name)
    val bundled = getBundledPath(module, libName)
    val url = this.javaClass.classLoader.getResource(bundled)
      ?: throw UnsatisfiedLinkError("Missing bundled native library: $bundled")
    sload(name, libName, url, load).use {
      if (!loadSystemFromLibraryPath(load, Library::class.java, module, libName, true)) {
        throw UnsatisfiedLinkError("Failed to load bundled native library: $bundled")
      }
    }
  }

  // Reopen a library already loaded by the host.
  @Synchronized
  fun loadFind(name: String) {
    val platform = Platform.get()
    val libName =
      if (platform == Platform.WINDOWS && SharedLibraryLoader.isLoaded(name)) {
        SharedLibraryLoader().mapLibraryName(name)
      } else platform.mapLibraryName(name)
    val pattern =
      if (platform == Platform.WINDOWS) windowsLibraryPattern(libName) else "($libName)"
    val path = LibraryUtil.findLibpath(pattern)
    if (path == null) {
      Log.err("Could not find loaded library: $libName")
      return
    }
    if (path in windowsLibraries) return
    Log.info("Try Load $libName")
    try {
      val library = createGlobalLibrary(path)
      if (platform == Platform.WINDOWS) windowsLibraries[path] = library
      Log.info("Loaded from $path")
    } catch (error: Throwable) {
      Log.err("Load Fail", error)
    }
  }

  @Synchronized
  private fun freeWindowsLibraries() {
    for ((path, library) in windowsLibraries) {
      try {
        library.free()
      } catch (error: RuntimeException) {
        Log.err("Failed to release $path", error)
      }
    }
    windowsLibraries.clear()
  }

  // Match the exact DLL filename using the native POSIX extended regex syntax.
  private fun windowsLibraryPattern(name: String) = buildString {
    append("""[\\/]""")
    for (ch in name) {
      if (ch in """\.^$|()[{*+?""") append('\\')
      append(ch)
    }
    append('$')
  }

  fun createGlobalLibrary(name: String): PLibrary =
    if (Platform.get() == Platform.WINDOWS) PWindowsLibrary(name) else PLinuxLibrary(name)

  @JvmStatic
  fun initialize() {
    loadFind("arc")
  }
}
