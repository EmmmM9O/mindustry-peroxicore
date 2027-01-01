import peroxicore.*

val native = if(!Config.buildNative) fetchNative("natives-desktop") else null

tasks.jar {
  if(native != null) from(native.map {zipTree(it)} )
}
