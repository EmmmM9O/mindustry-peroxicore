package peroxicore.ciallo

import peroxicore.ciallo.value.*

/**
 * A named Ciallo module: a set of host values and functions imported with `import "name"`.
 *
 * Modules live on [CialloEnvironment.modules]. Importing binds each entry into the importing
 * scope (local), so a script's imports do not leak into other scripts sharing the environment.
 */
class CialloModule(
  val name: String,
  val values: Map<String, CialloValue> = emptyMap(),
) {
  companion object {
    /** Builds a module from a builder block: `module("math") { function("twice") { ... } }`. */
    fun builder(name: String, build: CialloModuleBuilder.() -> Unit): CialloModule =
      CialloModuleBuilder(name).apply(build).build()
  }
}

class CialloModuleBuilder(private val name: String) {
  private val values = linkedMapOf<String, CialloValue>()

  fun value(name: String, value: CialloValue) {
    values[name] = value
  }

  fun function(
    name: String,
    body: (CialloCallContext, List<CialloValue>) -> CialloValue,
  ) {
    values[name] = CialloNativeValue(name, CialloNative(name, CialloNativeFunction(body)))
  }

  fun build(): CialloModule = CialloModule(name, values.toMap())
}
