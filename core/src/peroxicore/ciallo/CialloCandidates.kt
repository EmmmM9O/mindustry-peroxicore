package peroxicore.ciallo

import peroxicore.ciallo.ops.*
import peroxicore.ciallo.value.*

/**
 * The completion vocabulary of a [CialloEnvironment], independent of any editor.
 *
 * Both the console's jline completer and the editor's [CialloEditorCompleter] read from here, so
 * they offer exactly the same names. JLine is deliberately not involved: the editor has to work on
 * platforms where the console classes are absent.
 *
 * Member candidates come from the receiver's own member table
 * ([CialloMemberTable.exposedNames]) and from the member handlers registered for it, so a value
 * family added by the host completes without touching this class.
 */
class CialloCandidates(
  private val environment: CialloEnvironment,
  private val globalScope: CialloScope,
) {
  /**
   * Candidates for a partially typed [word], with the metadata the editor shows.
   *
   * `word` may be a bare name (`print`), an `@symbol` (`@Blocks.duo`) or a member access
   * (`obj.field`, `@obj.field`). The returned text is what should be inserted, matching [word]'s
   * leading `@` when it had one.
   */
  fun forWord(word: String): List<CialloCandidate> {
    val result = linkedMapOf<String, CialloCandidate>()

    if (word.startsWith(":")) {
      consoleCommands.filter { it.startsWith(word) }.forEach { result += it to CialloCandidate(it) }
      return result.values.toList()
    }

    val at = word.startsWith("@")
    val raw = if (at) word.substring(1) else word
    val lastDot = raw.lastIndexOf('.')

    if (lastDot >= 0) {
      val prefix = raw.substring(0, lastDot + 1)
      val member = raw.substring(lastDot + 1)
      val receiverPath = raw.substring(0, lastDot)
      val target = resolvePath(receiverPath)
      if (target != null) {
        for (name in target.properties()) {
          if (name.startsWith(member)) {
            val text = form(at, prefix + name)
            result.putIfAbsent(text, memberCandidate(at, prefix, name, target))
          }
        }
      }
      // `local` / `mount` / `set` are members of every name literal, but they are answered by
      // `CialloSymbolMembers`, not by the value the name refers to. Offer them for any symbol
      // receiver, even one that is not defined yet (typing `@x.local` before `@x mount`).
      if (at && receiverPath.isNotEmpty() && !receiverPath.contains('.')) {
        for (name in CialloScope.reserved) {
          if (!name.startsWith(member)) continue
          val text = form(true, prefix + name)
          result.putIfAbsent(text, CialloCandidate(text, kind = CialloCandidateKind.KEYWORD))
        }
      }
      for (name in commonMembers) {
        if (name.startsWith(member)) {
          val text = form(at, prefix + name)
          result.putIfAbsent(text, CialloCandidate(text, kind = CialloCandidateKind.FIELD))
        }
      }
      if (at) {
        environment.symbols.keys.filter { it.startsWith(raw) }.forEach {
          val text = "@" + it
          result.putIfAbsent(text, CialloCandidate(text, kind = CialloCandidateKind.SYMBOL))
        }
      }
      return result.values.toList()
    }

    if (at) {
      for ((name, value) in globalScope.localValues()) {
        if (name.startsWith(raw)) result.putIfAbsent("@$name", valueCandidate("@$name", value))
      }
      for (path in environment.symbols.keys) {
        if (!path.contains('.') && path.startsWith(raw)) {
          result.putIfAbsent("@$path", CialloCandidate("@$path", kind = CialloCandidateKind.SYMBOL))
        }
      }
      // Namespaces a name resolver owns (`@Blocks`, `@Items`, ...) are not in `symbols`, because
      // the resolver answers them dynamically; it advertises their names instead.
      for (name in environment.operations.resolverNames()) {
        if (name.startsWith(raw)) {
          result.putIfAbsent("@$name", CialloCandidate("@$name", kind = CialloCandidateKind.SYMBOL))
        }
      }
    } else {
      for (name in environment.natives.keys) {
        if (name.startsWith(raw)) result.putIfAbsent(name, nativeCandidate(name))
      }
      for (name in environment.operations.freeFunctionNames()) {
        if (name.startsWith(raw)) {
          result.putIfAbsent(name, CialloCandidate(name, kind = CialloCandidateKind.FUNCTION))
        }
      }
      for ((name, value) in globalScope.localValues()) {
        if (name.startsWith(raw)) result.putIfAbsent(name, valueCandidate(name, value))
      }
      for (path in environment.symbols.keys) {
        if (!path.contains('.') && path.startsWith(raw)) {
          result.putIfAbsent(path, CialloCandidate(path, kind = CialloCandidateKind.SYMBOL))
        }
      }
      for (name in environment.completionWords) {
        if (name.startsWith(raw)) {
          result.putIfAbsent(name, CialloCandidate(name, kind = CialloCandidateKind.KEYWORD))
        }
      }
    }

    if (at) {
      environment.symbols.keys.filter { it.startsWith(raw) }.forEach {
        val text = "@" + it
        result.putIfAbsent(text, CialloCandidate(text, kind = CialloCandidateKind.SYMBOL))
      }
    }
    return result.values.toList()
  }

  private fun nativeCandidate(name: String): CialloCandidate {
    val signatures = environment.natives[name]?.parameterLists().orEmpty()
    val detail = if (signatures.isEmpty()) "" else renderSignatures(name, signatures)
    return CialloCandidate(name, detail = detail, kind = CialloCandidateKind.FUNCTION)
  }

  private fun memberCandidate(
    at: Boolean,
    prefix: String,
    name: String,
    target: CialloValue,
  ): CialloCandidate {
    val signatures = target.memberTableView()?.parameterLists(name).orEmpty()
    val detail = if (signatures.isEmpty()) "" else renderSignatures(name, signatures)
    val text = form(at, prefix + name)
    // The same name may be both a property and a method; a table with overloads is a method.
    val kind =
      if (signatures.isEmpty()) CialloCandidateKind.FIELD else CialloCandidateKind.FUNCTION
    return CialloCandidate(text, detail = detail, kind = kind)
  }

  private fun valueCandidate(text: String, value: CialloValue): CialloCandidate =
    CialloCandidate(text, detail = value.kind.displayName, kind = kindOfValue(value))

  private fun kindOfValue(value: CialloValue): CialloCandidateKind =
    when (value) {
      is CialloNativeValue -> CialloCandidateKind.FUNCTION
      is CialloSymbol -> CialloCandidateKind.SYMBOL
      is CialloBlockValue -> CialloCandidateKind.BLOCK
      is CialloStr -> CialloCandidateKind.TEXT
      else -> CialloCandidateKind.VARIABLE
    }

  private fun form(at: Boolean, value: String): String = if (at) "@" + value else value

  private fun resolvePath(path: String): CialloValue? {
    if (path.isEmpty()) return null
    val parts = path.split('.')
    var value: CialloValue = globalScope.lookup(parts[0])
      ?: environment.symbols[parts[0]]
      ?: return null
    for (index in 1 until parts.size) {
      val obj = value as? CialloObj ?: return null
      value = obj.fields[parts[index]] ?: return null
    }
    return value
  }

  companion object {
    private val consoleCommands = listOf(":help", ":quit", ":reset", ":env")
    private val commonMembers =
      listOf(
        "add",
        "sub",
        "mul",
        "div",
        "mod",
        "less",
        "lessEq",
        "greater",
        "greaterEq",
        "eq",
        "ne",
        "toInt",
        "toFloat",
        "toMillis",
        "toSeconds",
        "toString",
        "size",
        "length",
        "get",
        "set",
        "join",
        "apply",
        "also",
        "let",
        "run",
        "then",
        "map",
        "filter",
        "each",
        "local",
        "mount",
      )
  }
}

/** A completion offer with the metadata the editor's popup shows. */
data class CialloCandidate(
  val text: String,
  val detail: String = "",
  val kind: CialloCandidateKind = CialloCandidateKind.VARIABLE,
)

/** What a [CialloCandidate] names, used by the editor to pick a badge and a color. */
enum class CialloCandidateKind {
  FUNCTION,
  VARIABLE,
  FIELD,
  SYMBOL,
  KEYWORD,
  TEXT,
  BLOCK,
}

/** Renders `name(Int, Int)` — the shape the interpreter's no-overload diagnostic uses. */
internal fun renderSignatures(name: String, signatures: List<List<CialloType>>): String =
  signatures.joinToString(" | ") { parameters ->
    parameters.joinToString(", ", "$name(", ")") { it.displayName }
  }
