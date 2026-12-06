package peroxicore.ciallo

import peroxicore.ciallo.value.*
import peroxicore.ui.*

/**
 * Host-aware completion for the Ciallo editor.
 *
 * It merges every source the interpreter itself consults, plus what a host advertises:
 *
 * 1. [CialloCandidates] — natives, free functions, globals, `@symbols`, and the members of values
 *    the environment can resolve;
 * 2. [CialloScope.visibleNames] of the scope handed in, which covers locals and any
 *    [peroxicore.ciallo.host.CialloNatives] backing (the Ponder scene surface, for example);
 * 3. [CialloEnvironment.hostSurface] — free functions, receiver members and signatures published
 *    by a `CialloHostBinder`, even when the binder wrote into a scope this completer cannot see;
 * 4. [CialloEnvironment.completionHints] / [CialloEnvironment.completionWords], for host names no
 *    value describes;
 * 5. a small set of block builtins as snippets (`ifTrue`, `repeat`, `loop`, ...).
 *
 * Completion is member-aware: `obj.` and `@obj.` list that value's members, `@` lists symbols and
 * globals, and everything else lists free names. Candidates are ranked by
 * [CodeCompletionMatcher], so the popup opens with the best match highlighted.
 */
class CialloEditorCompleter @JvmOverloads constructor(
  private val environment: CialloEnvironment,
  private val scope: CialloScope = environment.globalScope,
  private val templates: List<CodeTemplate> = DEFAULT_TEMPLATES,
  /**
   * Maximum candidates returned for one request.
   *
   * A blank prefix (Ctrl+Space) lists every native and host function, which is exactly what an IDE
   * does, but the editor popup builds one row per candidate, so the list is capped.
   */
  private val limit: Int = 100,
) : CodeCompleter {

  private val candidates = CialloCandidates(environment, scope)

  override fun complete(context: CodeCompletionContext): List<CodeCompletion> =
    complete(context.text, context.cursor)

  override fun complete(text: String, cursor: Int): List<CodeCompletion> {
    val caret = cursor.coerceIn(0, text.length)
    val start = CialloCompletionPrefix.start(text, caret)
    val word = text.substring(start, caret)
    val at = word.startsWith("@")
    val raw = if (at) word.substring(1) else word
    val lastDot = raw.lastIndexOf('.')
    // At caret 0 there is no preceding character; `lastIndexOf('\n', 0)` of a leading newline would
    // otherwise put the line start *after* the caret and make `substring` throw.
    val lineStart =
      if (caret == 0) 0
      else text.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
    val linePrefix = text.substring(lineStart, caret)

    val offers = LinkedHashMap<String, CodeCompletion>()

    // 1. Everything the interpreter can resolve.
    for (candidate in candidates.forWord(word)) {
      offers.putIfAbsent(
        candidate.text,
        CodeCompletion(
          text = candidate.text,
          replaceStart = start,
          replaceEnd = caret,
          detail = candidate.detail,
          label = candidate.text,
          kind = candidate.kind.toUiKind(),
        ),
      )
    }

    if (lastDot >= 0) {
      // 2. Host members of the receiver, by its wrapper type name, when it is a host value.
      val receiver = resolveReceiver(raw.substring(0, lastDot))
      if (receiver is CialloHostValue) {
        addHostMembers(offers, start, caret, at, raw.substring(0, lastDot + 1), raw.substring(lastDot + 1), receiver)
      }
    } else {
      // 3. Host free functions and the receiver members of the scope's own bindings.
      addHostFunctions(offers, start, caret, at, raw)
      addScopeNames(offers, start, caret, at, raw)
      addCompletionHints(offers, start, caret, at, raw)
      addHostActionModifiers(offers, linePrefix, start, caret, at, raw)
      // 4. Snippets, only while typing a bare name.
      if (!at) addTemplates(offers, start, caret, raw)
    }

    if (offers.isEmpty()) return emptyList()
    return rank(offers.values.toList(), word)
  }

  private fun addHostMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    receiver: CialloHostValue,
  ) {
    val surface = environment.hostSurface
    for (name in surface.memberNames(receiver.typeName)) {
      if (!name.startsWith(member)) continue
      val text = (if (at) "@" else "") + prefix + name
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = surface.memberSignatures(receiver.typeName, name).joinToString(" | "),
          kind = CodeCompletionKind.FIELD,
        ),
      )
    }
  }

  private fun addHostFunctions(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
  ) {
    if (at) return
    environment.hostSurface.functions.forEach { (name, overloads) ->
      if (!name.startsWith(raw)) return@forEach
      offers.putIfAbsent(
        name,
        CodeCompletion(
          text = name,
          replaceStart = start,
          replaceEnd = caret,
          detail = overloads.joinToString(" | ") { render(it) },
          kind = CodeCompletionKind.FUNCTION,
        ),
      )
    }
  }

  private fun addScopeNames(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
  ) {
    for (name in scope.visibleNames()) {
      if (!name.startsWith(raw)) continue
      val text = (if (at) "@" else "") + name
      val value = scope.lookup(name)
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = value?.kind?.displayName.orEmpty(),
          kind = value?.let { kindOf(it) } ?: CodeCompletionKind.VARIABLE,
        ),
      )
    }
  }

  private fun addCompletionHints(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
  ) {
    if (at) return
    environment.completionHints.forEach { (name, signature) ->
      if (!name.startsWith(raw)) return@forEach
      offers.putIfAbsent(
        name,
        CodeCompletion(
          text = name,
          replaceStart = start,
          replaceEnd = caret,
          detail = signature,
          kind = CodeCompletionKind.FUNCTION,
        ),
      )
    }
  }

  /**
   * Offers the modifiers of a deferred action while the caret sits after it.
   *
   * A pending action accepts its parameter names as modifiers (`build @Blocks.duo config null`),
   * so once a statement starts with a known action the popup lists the remaining ones. The action
   * is recognised from the line's first identifier; anything else is left alone rather than
   * suggesting modifiers at random positions.
   */
  private fun addHostActionModifiers(
    offers: MutableMap<String, CodeCompletion>,
    linePrefix: String,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
  ) {
    if (at) return
    val head = linePrefix.trimStart().substringBefore(' ').substringBefore('(')
    if (head.isEmpty()) return
    val modifiers = environment.hostSurface.actions[head] ?: return
    for (modifier in modifiers) {
      if (!modifier.startsWith(raw)) continue
      offers.putIfAbsent(
        modifier,
        CodeCompletion(
          text = modifier,
          replaceStart = start,
          replaceEnd = caret,
          detail = "modifier of $head",
          kind = CodeCompletionKind.FIELD,
        ),
      )
    }
  }

  private fun addTemplates(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    raw: String,
  ) {
    for (template in templates) {
      if (!template.label.startsWith(raw)) continue
      // A template deliberately replaces the plain name: `repeat` should insert the block-shaped
      // snippet (caret inside the braces) rather than a bare identifier.
      offers[template.label] =
        CodeCompletion(
          text = template.insert,
          replaceStart = start,
          replaceEnd = caret,
          detail = template.detail,
          label = template.label,
          kind = CodeCompletionKind.SNIPPET,
          caretOffset = template.caretOffset.coerceIn(0, template.insert.length),
        )
    }
  }

  private fun rank(items: List<CodeCompletion>, word: String): List<CodeCompletion> {
    // Every candidate text keeps the structure of the word being typed (`@Blocks.duo`, `obj.field`,
    // `print`), so the raw word is the prefix; stripping `.`/`@` would break the `@` case.
    val ranked =
      items
        .map { it to CodeCompletionMatcher.score(it.label, word) }
        .filter { it.second != CodeCompletionMatcher.NO_MATCH }
        .sortedWith(
          compareByDescending<Pair<CodeCompletion, Int>> { it.second }
            .thenByDescending { it.first.sortPriority }
            .thenBy { it.first.label }
        )
        .toList()

    return ranked.mapIndexed { index, entry ->
      if (index == 0) entry.first.copy(preselect = true) else entry.first
    }.take(limit)
  }

  private fun resolveReceiver(path: String): CialloValue? {
    if (path.isEmpty()) return null
    val parts = path.split('.')
    var value: CialloValue = scope.lookup(parts[0])
      ?: environment.symbols[parts[0]]
      ?: return null
    for (index in 1 until parts.size) {
      val obj = value as? CialloObj ?: return null
      value = obj.fields[parts[index]] ?: return null
    }
    return value
  }

  private fun kindOf(value: CialloValue): CodeCompletionKind =
    when (value) {
      is CialloNativeValue -> CodeCompletionKind.FUNCTION
      is CialloSymbol -> CodeCompletionKind.MODULE
      is CialloBlockValue -> CodeCompletionKind.SNIPPET
      is CialloStr -> CodeCompletionKind.TEXT
      else -> CodeCompletionKind.VARIABLE
    }

  private fun render(params: List<peroxicore.ciallo.host.CialloHostParam>): String =
    params.joinToString(", ", "(", ")") { it.name + ": " + it.describe() }

  companion object {
    /** Chain snippets for the block-taking builtins. */
    @JvmField
    val DEFAULT_TEMPLATES: List<CodeTemplate> =
      listOf(
        CodeTemplate.at("ifTrue", "ifTrue (", ") {\n  \n}", "if block"),
        CodeTemplate.at("repeat", "repeat (", ") {\n  \n}", "repeat block"),
        CodeTemplate.at("run", "run {", "\n  \n}", "run block"),
        CodeTemplate.at("loop", "loop {", "\n  \n}", "loop block"),
      )
  }
}

/** Maps the interpreter's candidate kinds onto the editor's badges. */
internal fun CialloCandidateKind.toUiKind(): CodeCompletionKind =
  when (this) {
    CialloCandidateKind.FUNCTION -> CodeCompletionKind.FUNCTION
    CialloCandidateKind.VARIABLE -> CodeCompletionKind.VARIABLE
    CialloCandidateKind.FIELD -> CodeCompletionKind.FIELD
    CialloCandidateKind.SYMBOL -> CodeCompletionKind.MODULE
    CialloCandidateKind.KEYWORD -> CodeCompletionKind.KEYWORD
    CialloCandidateKind.TEXT -> CodeCompletionKind.TEXT
    CialloCandidateKind.BLOCK -> CodeCompletionKind.SNIPPET
  }
