package peroxicore.ciallo

import peroxicore.ciallo.ops.*
import peroxicore.ciallo.value.*
import peroxicore.scene.*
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
 *
 * Variables declared in the buffer (`@x local 1`, `@y mount v`, `foo local v`) are completed too:
 * the editor never runs the script, so the environment's scopes cannot know about them. They are
 * scanned from the source text on demand — see [bufferDeclarations].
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

    // Inside `import "<partial>` offer every registered module name.
    if (isInsideImportString(text, caret)) return completeModuleImports(text, caret)

    // A member position is decided by what precedes the caret, not by an identifier run: after
    // `at(1, 3).` the run is empty, yet the caret is still in a member context.
    val memberContext = memberReceiver(text, caret)
    if (memberContext != null) return completeMembers(memberContext, text, caret)

    val start = CialloCompletionPrefix.start(text, caret)
    val word = text.substring(start, caret)
    val at = word.startsWith("@")
    val raw = if (at) word.substring(1) else word
    // At caret 0 there is no preceding character; `lastIndexOf('\n', 0)` of a leading newline would
    // otherwise put the line start *after* the caret and make `substring` throw.
    val lineStart =
      if (caret == 0) 0
      else text.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
    val linePrefix = text.substring(lineStart, caret)

    val offers = LinkedHashMap<String, CodeCompletion>()

    // Free names: everything the interpreter can resolve.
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

    // Host free functions and the scope's own bindings.
    addHostFunctions(offers, start, caret, at, raw)
    addScopeNames(offers, start, caret, at, raw)
    addBufferDeclarations(offers, start, caret, at, raw, text)
    addBlockBindings(offers, start, caret, at, raw, text)
    addCompletionHints(offers, start, caret, at, raw)
    addHostActionModifiers(offers, linePrefix, start, caret, at, raw)
    // Snippets, only while typing a bare name.
    if (!at) addTemplates(offers, start, caret, raw)

    if (offers.isEmpty()) return emptyList()
    return rank(offers.values.toList(), word)
  }

  /**
   * Offers variables the buffer itself declares.
   *
   * The editor never executes the script, so `@x local 1` never reaches [scope]; without this the
   * next line's `@x` would have nothing to complete to. The assigned expression's static type is
   * shown as the detail, and [addDeclaredMembers] uses it to expand `@x.`.
   */
  private fun addBufferDeclarations(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
    text: String,
  ) {
    for ((name, type) in declaredVariables(text)) {
      if (!name.startsWith(raw)) continue
      val label = (if (at) "@" else "") + name
      offers.putIfAbsent(
        label,
        CodeCompletion(
          text = label,
          replaceStart = start,
          replaceEnd = caret,
          detail = type.name.lowercase(),
          kind = CodeCompletionKind.VARIABLE,
        ),
      )
    }
  }

  /**
   * Members of a buffer-declared variable, chosen by the type its declaration implies.
   *
   * `@n local 3` followed by `@n.` lists the numeric members (`add`, `toFloat`, ...); `@s local "x"`
   * lists the string members. When the type is unknown only the generic names are offered, which is
   * still better than nothing.
   */
  private fun addDeclaredMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    text: String,
  ) {
    val type = declaredVariables(text)[prefix.trimEnd('.', ' ')] ?: return
    for (name in type.members().orEmpty()) {
      if (!name.startsWith(member)) continue
      val label = (if (at) "@" else "") + prefix + name
      offers.putIfAbsent(
        label,
        CodeCompletion(
          text = label,
          replaceStart = start,
          replaceEnd = caret,
          detail = type.name.lowercase(),
          kind = CodeCompletionKind.FIELD,
        ),
      )
    }
  }

  /**
   * Offers the members of `@it` when it is a block binding from an enclosing scope function.
   *
   * `build @Blocks.duo then { @it. }` resolves `@it` to `Building` through the host surface's
   * `functionResolvedReturns` metadata, so the resolved value's members complete. A chain starting
   * at `@it` (`@it.showConfig().`) resolves the first step against the block type and follows the
   * member returns of the following steps, exactly like `addCallResultMembers`.
   */
  private fun addBlockBindingMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    text: String,
  ) {
    val receiverExpr = prefix.trimEnd('.', ' ')
    if (receiverExpr.isEmpty()) return
    val steps = chainSteps(receiverExpr)
    if (steps.isEmpty() || steps.first().name != "it") return
    val block = enclosingBlockReceiver(text, caret) ?: return
    // Initial aliases are the block's own type; then each subsequent member call narrows them.
    var aliases = block.aliases.toSet()
    for (step in steps.drop(1)) {
      aliases =
        aliases.flatMapTo(linkedSetOf()) { alias ->
          environment.hostSurface.memberReturnAliases(alias, step.name).ifEmpty {
            environment.hostSurface.memberResolvedAliases(alias, step.name)
          }
        }
      if (aliases.isEmpty()) return
    }
    for (alias in aliases) {
      for (name in membersOf(alias)) {
        if (!name.startsWith(member)) continue
        val label = (if (at) "@" else "") + prefix + name
        offers.putIfAbsent(
          label,
          CodeCompletion(
            text = label,
            replaceStart = start,
            replaceEnd = caret,
            detail = "member of $alias",
            kind = CodeCompletionKind.FIELD,
          ),
        )
      }
    }
  }

  /**
   * Offers `@it` / `it` and receiver members inside the block of a scope function (`apply`,
   * `also`, `let`, `then`, `run`).
   *
   * The block bodies are plain text to the editor — nothing executed them — so the receiver is
   * recovered from the text before the block (`value.apply { ... }`) and the value's members are
   * offered unqualified, mirroring [peroxicore.ciallo.ops.CialloValueScopeBacking] at runtime.
   * `let`/`then` only bind `it` (not the receiver's members as scope variables), so only `it` and
   * `@it` are offered there.
   */
  private fun addBlockBindings(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    raw: String,
    text: String,
  ) {
    val receiver = enclosingBlockReceiver(text, caret) ?: return
    // `@it` is always bound in scope-function blocks, and `it` is the same value.
    if ("it".startsWith(raw)) {
      val label = (if (at) "@" else "") + "it"
      offers.putIfAbsent(
        label,
        CodeCompletion(
          text = label,
          replaceStart = start,
          replaceEnd = caret,
          detail = "it: ${receiver.detail}",
          kind = CodeCompletionKind.VARIABLE,
        ),
      )
    }
    // `apply`/`also` expose the receiver's members as scope variables; `let`/`then`/`run` do not.
    if (receiver.fn !in MEMBER_BINDING_FUNCTIONS) return
    for (member in receiver.members) {
      if (!member.startsWith(raw)) continue
      offers.putIfAbsent(
        member,
        CodeCompletion(
          text = member,
          replaceStart = start,
          replaceEnd = caret,
          detail = "member of ${receiver.label}",
          kind = CodeCompletionKind.FIELD,
        ),
      )
    }
  }

  /**
   * Names declared with `local` / `mount` / `set` anywhere in [source], with whatever static type
   * the assigned expression reveals.
   *
   * The whole file is scanned, not just the text before the caret: while editing, a declaration
   * often sits below the line being typed, and offering it is more useful than hiding it. This is
   * completion, not validation — the interpreter still runs top to bottom.
   */
  /**
   * True when [caret] sits inside the quoted string of an `import "..."` statement.
   *
   * The editor never runs the script, so the module list comes straight from
   * [CialloEnvironment.modules]; inserting a completion replaces the partial name between the
   * quotes.
   */
  private fun isInsideImportString(text: String, caret: Int): Boolean {
    if (caret == 0) return false
    val lineStart = text.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
    val prefix = text.substring(lineStart, caret)
    if (!prefix.trimStart().startsWith("import")) return false
    val open = prefix.indexOf('"')
    if (open < 0) return false
    val close = prefix.indexOf('"', open + 1)
    return close < 0 || close > caret
  }

  private fun completeModuleImports(text: String, caret: Int): List<CodeCompletion> {
    val lineStart =
      if (caret == 0) 0
      else text.lastIndexOf('\n', caret - 1).let { if (it < 0) 0 else it + 1 }
    val start = text.indexOf('"', lineStart).let { if (it < 0) caret else it + 1 }
    val partial = text.substring(start.coerceAtMost(caret), caret)
    val endsAtQuote = caret < text.length && text[caret] == '"'
    val replaceEnd = if (endsAtQuote) caret + 1 else caret
    return environment.modules.keys
      .filter { it.startsWith(partial) }
      .sorted()
      .map {
        CodeCompletion(
          text = it,
          replaceStart = start,
          replaceEnd = replaceEnd,
          detail = "module",
          label = it,
          kind = CodeCompletionKind.MODULE,
          preselect = it == partial || environment.modules.keys.size == 1,
        )
      }
  }

  private fun declaredVariables(source: String): Map<String, CialloStaticType> {
    val names = LinkedHashMap<String, CialloStaticType>()
    var index = 0
    while (index < source.length) {
      val ch = source[index]
      when {
        // Skip line comments and block comments as wholes.
        ch == '/' && index + 1 < source.length && source[index + 1] == '/' -> {
          index = source.indexOf('\n', index).let { if (it < 0) source.length else it + 1 }
          continue
        }
        ch == '/' && index + 1 < source.length && source[index + 1] == '*' -> {
          val end = source.indexOf("*/", index + 2)
          index = if (end < 0) source.length else end + 2
          continue
        }
        // Skip string literals; a declaration inside one is not a declaration.
        ch == '"' -> {
          index = skipString(source, index)
          continue
        }
        ch == '@' || isIdentifierStart(ch) -> {
          val nameStart = if (ch == '@') index + 1 else index
          var nameEnd = nameStart
          while (nameEnd < source.length && isIdentifierChar(source[nameEnd])) nameEnd++
          if (nameEnd == nameStart || nameEnd >= source.length) {
            index = nameEnd.coerceAtLeast(index + 1)
            continue
          }
          val name = source.substring(nameStart, nameEnd)
          // Receiver-first declarations (`value localTo @x` / `value.mountTo(@x)`) name their
          // target after the operator, so the type comes from the receiver before it.
          if (name in RECEIVER_ASSIGNMENTS) {
            readReceiverDeclaration(source, nameStart, nameEnd)?.let { (target, receiver) ->
              names[target] = inferExpressionType(receiver)
            }
            index = nameEnd
            continue
          }
          // A dotted path is a member access, not a declaration head.
          var after = nameEnd
          while (after < source.length && (source[after] == ' ' || source[after] == '\t')) after++
          if (after < source.length && source[after] == '.') {
            index = after + 1
            continue
          }
          val op = if (after < source.length) readIdentifier(source, after) else ""
          if (op in CialloScope.reserved) {
            // Skip past the operator and the whitespace, then read the assigned expression's type.
            var valueStart = after + op.length
            while (valueStart < source.length && (source[valueStart] == ' ' || source[valueStart] == '\t')) valueStart++
            val type = inferAssignmentType(source, valueStart)
            // `set` may change an existing variable; the last assignment wins, which matches the
            // interpreter's top-to-bottom execution.
            names[name] = type
            index = nameEnd
            continue
          }
          index = nameEnd
          continue
        }
        else -> index++
      }
    }
    return names
  }

  /**
   * The declared target and the receiver expression of a `value localTo @x` / `mountTo` / `setTo`
   * (dotted spelling `value.mountTo(@x)` included), or `null` when the operator is not followed by
   * a simple name literal.
   *
   * [operatorStart] is the offset of `localTo`/`mountTo`/`setTo`; [operatorEnd] just past it. The
   * target might be `@x`, `x`, or a call argument such as `(@x)` or `(@x, true)`; only a simple
   * name is understood, since that is all the interpreter accepts.
   */
  private fun readReceiverDeclaration(
    source: String,
    operatorStart: Int,
    operatorEnd: Int,
  ): Pair<String, String>? {
    val dotted = operatorStart > 0 && source[operatorStart - 1] == '.'
    var index = operatorEnd
    while (index < source.length && (source[index] == ' ' || source[index] == '\t')) index++
    // Dotted spelling is a member call `value.mountTo(@x)`: the target is a parenthesised argument.
    // The space-separated spelling takes the rest of the expression as the target (`@x`).
    val targetText =
      if (index < source.length && source[index] == '(') {
        val close = skipParentheses(source, index).let { if (it < 0) -1 else it - 1 }
        if (close < 0) return null
        source.substring(index + 1, close).trim()
      } else if (!dotted) {
        readExpression(source, index).trim()
      } else {
        return null
      }
    val target = targetText.removePrefix("@")
    if (target.isEmpty() || !target.all { isIdentifierChar(it) }) return null
    val lineStart = source.lastIndexOf('\n', operatorStart - 1).let { if (it < 0) 0 else it + 1 }
    // A receiver on the same line only; a statement may also be preceded by `{` or `;`.
    val before = source.substring(lineStart, operatorStart).substringAfterLast('{').substringAfterLast(';').trimEnd()
    val receiver = before.removeSuffix(".").trim().removePrefix("@").trim()
    if (receiver.isEmpty()) return null
    return target to receiver
  }

  /**
   * The static type of the expression starting at [start], as far as the scan can tell.
   *
   * Only the shapes whose type is unambiguous are resolved:
   *
   * - a literal (`3`, `1.5`, `"s"`, `true`, `null`, `[..]`, `5s`);
   * - `@Name.path` — a content symbol, typed `BLOCK` when it names a block-ish value;
   * - a call to a known host function, whose declared `returns` alias maps to a type.
   *
   * Everything else is [CialloStaticType.UNKNOWN].
   */
  private fun inferAssignmentType(source: String, start: Int): CialloStaticType {
    if (start >= source.length) return CialloStaticType.UNKNOWN
    return inferExpressionType(readExpression(source, start))
  }

  /** [inferAssignmentType] for an already-extracted expression text. */
  private fun inferExpressionType(expr: String): CialloStaticType {
    CialloStaticType.ofLiteral(expr)?.let { return it }

    val text = expr.trim()
    if (text.startsWith("@")) {
      // A symbol path: `@Blocks.duo` is a block, `@Items.copper` an item; both are opaque values
      // with no interesting members, so only the block case is worth typing.
      return CialloStaticType.BLOCK
    }

    // A call: the head identifier selects a known function, and the surface declares its result.
    val head = text.takeWhile { isIdentifierChar(it) }
    if (head.isNotEmpty() && text.getOrNull(head.length)?.let { it == '(' || it.isWhitespace() } == true) {
      val aliases = environment.hostSurface.functionReturnAliases(head)
      for (alias in aliases) {
        when (alias.lowercase()) {
          "point", "vec", "region", "rect" -> return CialloStaticType.UNKNOWN
          "block" -> return CialloStaticType.BLOCK
          "string", "str" -> return CialloStaticType.STR
        }
      }
    }
    return CialloStaticType.UNKNOWN
  }

  /** The expression text starting at [start], up to the end of the chain (newline, or `;`). */
  private fun readExpression(source: String, start: Int): String {
    var index = start
    var depth = 0
    var inString = false
    while (index < source.length) {
      val ch = source[index]
      when {
        inString -> {
          if (ch == '\\') index++ else if (ch == '"') inString = false
        }
        ch == '"' -> inString = true
        ch == '(' || ch == '[' -> depth++
        ch == ')' || ch == ']' -> {
          depth--
          if (depth < 0) break
        }
        depth == 0 && (ch == '\n' || ch == ';') -> break
        // A `{` at depth 0 starts a block argument (`run { ... }`), not part of the value.
        depth == 0 && ch == '{' -> break
      }
      index++
    }
    return source.substring(start, index)
  }

  private fun isIdentifierStart(ch: Char): Boolean = ch.isLetter() || ch == '_'

  private fun readIdentifier(source: String, from: Int): String {
    var end = from
    while (end < source.length && isIdentifierChar(source[end])) end++
    return source.substring(from, end)
  }

  /** Index just past the string literal that starts at [start] (a `"`), honouring escapes. */
  private fun skipString(source: String, start: Int): Int {
    var index = start + 1
    while (index < source.length) {
      when (source[index]) {
        '\\' -> index += 2
        '"' -> return index + 1
        '\n' -> return index // unterminated; stop at the line end
        else -> index++
      }
    }
    return source.length
  }

  /** A member completion request: the receiver text before the dot and the partial member name. */
  private class MemberContext(
    /** Receiver expression without the leading `@`, e.g. `at(1, 3)`, `obj`, `Blocks`, `foo.bar`. */
    val receiver: String,
    /** Text typed after the last dot (possibly empty). */
    val member: String,
    /** Absolute offset where the receiver starts. */
    val receiverStart: Int,
    /** Whether the whole expression is an `@` symbol reference. */
    val at: Boolean,
    /** Whether the receiver and the member are separated by whitespace instead of a dot. */
    val spaceSeparated: Boolean = false,
    /** Only receiver-first assignments (`localTo`/`mountTo`/`setTo`) apply at this position. */
    val assignmentOnly: Boolean = false,
  )

  /** The receiver-assignment name [member] is a prefix of, or `null`. */
  private fun receiverAssignmentPrefix(member: String): String? {
    if (member.isEmpty()) return null
    return RECEIVER_ASSIGNMENTS.firstOrNull { it.startsWith(member) }
  }

  /**
   * Start of an expression receiver ending at [end]: a call (`at(5, 5)`), a literal, or a name.
   *
   * Unlike [symbolReceiverStart] this walks back over balanced parentheses, so a space-separated
   * assignment can take a whole call as its receiver.
   */
  private fun expressionReceiverStart(text: String, end: Int): Int? {
    var index = end
    while (index > 0 && text[index - 1].isWhitespace() && text[index - 1] != '\n') index--
    if (index == 0) return null
    return receiverStartBefore(text, index)
  }

  /**
   * Detects a member position at [caret]: a `.` whose right-hand side is still empty or a partial
   * identifier, with a receiver expression on the left.
   *
   * The receiver is scanned backwards over a balanced prefix — `at(1, 3)`, `@Blocks.duo`,
   * `obj.field` — because the regular [CialloCompletionPrefix] stops at `)`, which would make
   * `at(1, 3).` look like a free-name position.
   */
  private fun memberReceiver(text: String, caret: Int): MemberContext? {
    // The member name after the separator must be an identifier prefix.
    var memberStart = caret
    while (memberStart > 0 && isIdentifierChar(text[memberStart - 1])) memberStart--
    if (memberStart == 0) return null

    val separator = text[memberStart - 1]
    val dotted = separator == '.'
    if (!dotted) {
      // Ciallo writes `@x local 1` with a space instead of a dot; that is one space-separated
      // member form, and it only applies to a bare `@name` receiver. `at(1, 3) build x` is a
      // different construct (a free function whose value comes from a call) and must not be read as
      // a member request, or `build`'s modifiers would be hidden.
      if (!separator.isWhitespace() || separator == '\n') return null

      val member = text.substring(memberStart, caret)
      val partial = receiverAssignmentPrefix(member)
      if (partial != null) {
        // `at(5, 5) mou` may be the receiver-first form `at(5, 5) mountTo @x`, or the symbol form
        // `@x mou` = `@x mount`. Offer both: the assignment names for the call receiver and the
        // variable operations for a bare symbol.
        val receiverStart = expressionReceiverStart(text, memberStart) ?: return null
        val receiver = text.substring(receiverStart, memberStart).trimEnd()
        return MemberContext(
          receiver = receiver.removePrefix("@"),
          member = member,
          receiverStart = receiverStart,
          at = receiver.startsWith("@"),
          spaceSeparated = true,
          assignmentOnly = !receiver.startsWith("@"),
        )
      }

      val receiverStart = symbolReceiverStart(text, memberStart) ?: return null
      val receiver = text.substring(receiverStart, memberStart).trimEnd()
      if (!receiver.startsWith("@") || receiver.contains('.')) return null
      return MemberContext(
        receiver = receiver.removePrefix("@"),
        member = member,
        receiverStart = receiverStart,
        at = true,
        spaceSeparated = true,
      )
    }

    val receiverEnd = memberStart - 1
    val receiverStart = receiverStartBefore(text, receiverEnd) ?: return null
    if (receiverStart >= receiverEnd) return null
    val receiver = text.substring(receiverStart, receiverEnd)

    // `@` only applies when it directly starts the whole chain.
    val at = receiver.startsWith("@")
    return MemberContext(
      receiver = if (at) receiver.substring(1) else receiver,
      member = text.substring(memberStart, caret),
      receiverStart = receiverStart,
      at = at,
    )
  }

  /**
   * Start of a bare `@name` / `name` receiver followed by whitespace, or `null`.
   *
   * Only a plain identifier receiver qualifies: `at(1, 3) build` must not become a member request
   * for `at`, because `build` there is a chained call whose receiver is the whole call (and is
   * already handled by the dotted form).
   */
  private fun symbolReceiverStart(text: String, memberStart: Int): Int? {
    var end = memberStart
    while (end > 0 && text[end - 1].isWhitespace() && text[end - 1] != '\n') end--
    if (end == 0) return null
    var start = end
    while (start > 0 && isIdentifierChar(text[start - 1])) start--
    if (start == end) return null
    if (start > 0 && text[start - 1] == '@') start--
    return start
  }

  private fun isIdentifierChar(ch: Char): Boolean = ch.isLetterOrDigit() || ch == '_'

  /**
   * Scans backwards from [end] to the start of the receiver expression.
   *
   * Handles a trailing `)` (skip to its matching `(`), then continues over `name.` segments so
   * `obj.field` is one receiver while `at(1, 3)` keeps its arguments.
   */
  private fun receiverStartBefore(text: String, end: Int): Int? {
    var index = end
    while (true) {
      // Skip trailing spaces.
      while (index > 0 && text[index - 1].isWhitespace() && text[index - 1] != '\n') index--
      if (index == 0) return null

      var progressed = false
      // A closing parenthesis ends a call: walk back to its opener.
      if (text[index - 1] == ')') {
        val open = matchingOpenParen(text, index - 1) ?: return null
        index = open
        progressed = true
      }
      // The callee / variable name before it.
      val nameEnd = index
      while (index > 0 && isIdentifierChar(text[index - 1])) index--
      if (index < nameEnd) progressed = true

      // A leading `@` belongs to the expression.
      if (index > 0 && text[index - 1] == '@') {
        index--
        return index
      }

      if (!progressed) return null
      // Continue across `foo.` so a dotted receiver is scanned as a whole; stop at anything else.
      if (index > 0 && text[index - 1] == '.') {
        index--
        continue
      }
      return index
    }
  }

  /** Index of the `(` matching the `)` at [close], skipping string literals. */
  private fun matchingOpenParen(text: String, close: Int): Int? {
    var depth = 0
    var index = close
    while (index >= 0) {
      when (text[index]) {
        ')' -> depth++
        '(' -> {
          depth--
          if (depth == 0) return index
        }
        '"' -> {
          // Walk back to the opening quote of this literal.
          index--
          while (index >= 0 && text[index] != '"') {
            if (text[index] == '\\') index--
            index--
          }
        }
      }
      index--
    }
    return null
  }

  /** Completion for [request], offering the members of whatever its receiver resolves to. */
  private fun completeMembers(request: MemberContext, text: String, caret: Int): List<CodeCompletion> {
    val offers = LinkedHashMap<String, CodeCompletion>()
    val start = request.receiverStart
    // Keep the separator the user wrote: `at(1, 3).build` stays dotted, but `@x local` must not
    // turn into `@x.local` — both are valid, yet the space form is what the user is typing.
    val separator = if (request.spaceSeparated) " " else "."
    val prefix = request.receiver + separator
    val at = request.at
    val member = request.member

    // `local` / `mount` / `set` are members of every name literal (`CialloSymbolMembers`), not of
    // the value the name resolves to; they are the only members a bare `@x` has.
    if (at && !request.assignmentOnly) addSymbolVariableOps(offers, start, caret, prefix, member)
    // `value localTo @x` (and `mountTo` / `setTo`) answer for any receiver.
    addReceiverAssignments(offers, start, caret, at, prefix, member)
    // `apply` / `also` / `let` / `then` / `run` answer for every receiver.
    addScopeFunctionMembers(offers, start, caret, at, prefix, member)

    if (request.assignmentOnly) {
      // This position was claimed purely for the space-separated assignment form; listing the
      // receiver's own members here would put `rotation` etc. in a place the user is not asking
      // about.
      if (offers.isEmpty()) return emptyList()
      return rank(offers.values.toList(), (if (at) "@" else "") + prefix + member)
    }

    val value = resolveReceiver(request.receiver)
    when {
      value is CialloHostValue ->
        addHostMembers(offers, start, caret, at, prefix, member, value.typeName)
      value != null ->
        addValueMembers(offers, start, caret, at, prefix, member, value)
      else -> {
        addCallResultMembers(offers, start, caret, at, prefix, member, request.receiver)
        addNamespaceMembers(offers, start, caret, at, prefix, member, request.receiver)
        // A `local`/`mount`ed name is not in the environment; its type comes from the buffer.
        addDeclaredMembers(offers, start, caret, at, prefix, member, text)
        // `@it.` and `@it.showConfig().` inside a scope-function block see the block value's type.
        addBlockBindingMembers(offers, start, caret, at, prefix, member, text)
      }
    }

    if (offers.isEmpty()) return emptyList()
    // Replaces the whole receiver chain, so `at(1, 3).bu` becomes `at(1, 3).build`. The ranking
    // word keeps the leading `@`, because `@obj.f` must match a candidate labelled `@obj.field`.
    val rankWord = (if (at) "@" else "") + prefix + member
    return rank(offers.values.toList(), rankWord)
  }

  /**
   * The universal scope functions from [peroxicore.ciallo.ops.CialloScopeFunctions] and the block
   * methods on [CialloBlockValue]: `apply` / `also` / `let` / `then` / `run`.
   *
   * They answer on any receiver (not only one value table) and take a block, so they are offered
   * at every member position. `then` on a promise is added by the host surface; offering it here
   * keeps hand-written scripts and `run { ... }` discoverable too.
   */
  private fun addScopeFunctionMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
  ) {
    for (name in SCOPE_FUNCTIONS) {
      if (!name.startsWith(member)) continue
      val text = (if (at) "@" else "") + prefix + name
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = SCOPE_FUNCTION_DETAILS[name].orEmpty(),
          kind = CodeCompletionKind.FUNCTION,
        ),
      )
    }
  }

  /**
   * The receiver-first variable operations every value answers: `value localTo @x`.
   *
   * They belong to no single value type — [peroxicore.ciallo.ops.CialloReceiverAssignment] handles
   * them for any receiver — so they are offered at every member position, not from a value table.
   */
  private fun addReceiverAssignments(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
  ) {
    for (name in RECEIVER_ASSIGNMENTS) {
      if (!name.startsWith(member)) continue
      val text = (if (at) "@" else "") + prefix + name
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = "value $name @target",
          kind = CodeCompletionKind.KEYWORD,
        ),
      )
    }
  }

  /** `@x local` / `@x.local`: the three variable operations native to name literals. */
  private fun addSymbolVariableOps(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    prefix: String,
    member: String,
  ) {
    for (name in CialloScope.reserved) {
      if (!name.startsWith(member)) continue
      val text = "@$prefix$name"
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = when (name) {
            "local" -> "local(value)"
            "mount" -> "mount(value)"
            else -> "set(value)"
          },
          kind = CodeCompletionKind.KEYWORD,
        ),
      )
    }
  }

  private fun addHostMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    typeName: String,
  ) {
    val surface = environment.hostSurface
    for (name in surface.memberNames(typeName)) {
      if (!name.startsWith(member)) continue
      val text = (if (at) "@" else "") + prefix + name
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = surface.memberSignatures(typeName, name).joinToString(" | "),
          kind = CodeCompletionKind.FIELD,
          documentation = surface.memberDoc(typeName, name),
        ),
      )
    }
  }

  /**
   * Members of a value the interpreter can already resolve (`obj.field`, primitives, arrays).
   *
   * These come from the value's own member table, so they include everything the runtime
   * supports even when no host surface describes it.
   */
  private fun addValueMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    receiver: CialloValue,
  ) {
    val target = receiver.memberTarget()
    for (name in target.properties()) {
      if (!name.startsWith(member)) continue
      val text = (if (at) "@" else "") + prefix + name
      val signatures = target.memberTableView()?.parameterLists(name).orEmpty()
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          detail = if (signatures.isEmpty()) name else renderSignatures(name, signatures),
          kind = if (signatures.isEmpty()) CodeCompletionKind.FIELD else CodeCompletionKind.FUNCTION,
        ),
      )
    }
  }

  /**
   * Members of a call's result: `at(1, 3).build`, `region(...).fillFloor`, ...
   *
   * The call is not evaluated (completion must never run host code), so the result type is read
   * from the host surface's `returns` metadata: the leading identifier is looked up as a free
   * function, and its declared return class is mapped back to the alias whose members are offered.
   * A chain is followed one call at a time, so `at(1, 3).around3().` also works.
   */
  private fun addCallResultMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    receiverText: String,
  ) {
    if (at) return
    val aliases = callResultAliases(receiverText)
    if (aliases.isEmpty()) return
    for (alias in aliases) addHostMembers(offers, start, caret, false, prefix, member, alias)

    // A pending action's modifiers are parameters of the action itself, offered after the dot of
    // a *position* rather than of a call result; nothing extra to add here.
  }

  /**
   * Resolves every alias a call chain may produce, without running any host code.
   *
   * `at(1, 3)` -> `Point` and `Vec` (both overloads are real), `at(1, 3).around3()` -> `Region`.
   * Overloads are kept as a set along the way because a name can have several signatures with
   * different result types; dropping either would hide members the user can actually call.
   */
  private fun callResultAliases(receiverText: String): Set<String> {
    val steps = chainSteps(receiverText)
    if (steps.isEmpty()) return emptySet()

    val surface = environment.hostSurface
    val head = steps.first()
    var aliases = surface.functionReturnAliases(head.name).toSet()
    if (aliases.isEmpty()) return emptySet()
    for (step in steps.drop(1)) {
      // Every step after the first is a member call on the previous result.
      aliases = aliases.flatMapTo(linkedSetOf()) { alias ->
        surface.memberReturnAliases(alias, step.name)
      }
      if (aliases.isEmpty()) return emptySet()
    }
    return aliases
  }

  /**
   * Splits a chain like `at(1, 3).around3().camera` into its call/member steps, ignoring arguments.
   *
   * Only structure is needed, so parentheses are skipped wholesale rather than parsed; a string
   * literal inside them is skipped too, so a `)` in an argument does not end the wrong segment.
   */
  private fun chainSteps(receiverText: String): List<ChainStep> {
    val steps = ArrayList<ChainStep>()
    var index = 0
    val text = receiverText.trim()
    if (text.isEmpty()) return steps

    while (index < text.length) {
      // Separators before a step: `.` or whitespace.
      while (index < text.length && (text[index] == '.' || text[index].isWhitespace())) index++
      val nameStart = index
      while (index < text.length && (text[index].isLetterOrDigit() || text[index] == '_')) index++
      if (index == nameStart) return steps.ifEmpty { emptyList() } // not a plain name chain
      val name = text.substring(nameStart, index)

      var call = false
      while (index < text.length && text[index].isWhitespace()) index++
      if (index < text.length && text[index] == '(') {
        call = true
        index = skipParentheses(text, index)
        if (index < 0) return emptyList()
      }
      steps += ChainStep(name, call)

      while (index < text.length && text[index].isWhitespace()) index++
      // A bare identifier following a paren-less step is that step's single value argument
      // (`build blockName` is `build(blockName)`), not another member of the chain: stop so
      // `at(x, y) build xx then` still resolves `build`'s type.
      if (!call && index < text.length && (text[index].isLetter() || text[index] == '_')) {
        var argEnd = index
        while (argEnd < text.length && (text[argEnd].isLetterOrDigit() || text[argEnd] == '_')) argEnd++
        // Skip the argument and stop: the type of the chain is the preceding step's result.
        index = argEnd
        return steps
      }
      if (index < text.length && text[index] != '.' && !text[index].isLetterOrDigit()) break
    }
    return steps
  }

  /** Skips a balanced `( ... )` starting at [start]; returns the index after the closer or -1. */
  private fun skipParentheses(text: String, start: Int): Int {
    var depth = 0
    var index = start
    var inString = false
    while (index < text.length) {
      val ch = text[index]
      when {
        inString -> {
          if (ch == '\\') index++ else if (ch == '"') inString = false
        }
        ch == '"' -> inString = true
        ch == '(' -> depth++
        ch == ')' -> {
          depth--
          if (depth == 0) return index + 1
        }
      }
      index++
    }
    return -1
  }

  /** One segment of a completion chain: a name, and whether it was called. */
  private data class ChainStep(val name: String, val call: Boolean)

  /**
   * Members of a namespace a [peroxicore.ciallo.ops.CialloNameResolver] provides.
   *
   * `@Blocks` is not in [CialloEnvironment.symbols]: Ponder's resolver answers it, so completion
   * cannot enumerate it from the environment alone. The resolver advertises its namespaces and
   * their member lists through [CialloNameResolver.names] / [CialloNameResolver.namespaceMembers],
   * so `@Blocks.cop` lists `copperWall` and friends.
   */
  private fun addNamespaceMembers(
    offers: MutableMap<String, CodeCompletion>,
    start: Int,
    caret: Int,
    at: Boolean,
    prefix: String,
    member: String,
    receiverText: String,
  ) {
    if (!at) return
    val path = receiverText.split('.')
    for (name in environment.operations.resolverMembers(path)) {
      if (!name.startsWith(member)) continue
      val text = "@$prefix$name"
      offers.putIfAbsent(
        text,
        CodeCompletion(
          text = text,
          replaceStart = start,
          replaceEnd = caret,
          kind = CodeCompletionKind.MODULE,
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
          documentation = environment.hostSurface.functionDoc(name),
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
          documentation = template.documentation,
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

  /** The type description of a `value.apply { ... }`-style block receiver. */
  private data class BlockReceiver(
    /** Host alias or builtin type name used in completion details. */
    val label: String,
    /** Function name of the block (`apply`, `also`, `let`, `then`, `run`). */
    val fn: String,
    /** Human-readable type list, e.g. `Point | Vec`. */
    val detail: String,
    /** All aliases of the block value, for resolving chains that start at `@it`. */
    val aliases: List<String>,
    /** Receiver member names. */
    val members: List<String>,
  )

  /**
   * Finds the scope-function block the caret sits in and returns its receiver's member surface.
   *
   * Walks back over every enclosing `{`, reads the receiver expression before each
   * (`value apply {`, `value.apply {`, `build @Blocks.duo then {`), and resolves it through the same
   * paths member completion uses: host surface alias, runtime value, or the `resolvedReturns` alias
   * for a thenable (`build` -> `Building`). Nested plain blocks (`ifTrue(...) { ... }`) are skipped
   * so an `@it` from an outer scope block still completes.
   */
  private fun enclosingBlockReceiver(text: String, caret: Int): BlockReceiver? {
    // Find every unmatched `{` before the caret, innermost first.
    var depth = 0
    var opens = ArrayList<Int>()
    var index = caret - 1
    while (index >= 0) {
      val ch = text[index]
      when {
        ch == '"' -> {
          // Walk back to the opening quote, skipping escapes.
          var quote = index - 1
          while (quote >= 0 && text[quote] != '"' && text[quote] != '\n') {
            if (text[quote] == '\\') quote--
            quote--
          }
          if (quote >= 0 && text[quote] == '"') index = quote
        }
        ch == '}' -> depth++
        ch == '{' -> {
          if (depth == 0) opens.add(index) else depth--
        }
      }
      index--
    }
    // The call before `{` is `receiver.fn` or `receiver fn`, optionally with `(...)` arguments.
    val scopeFunctions = setOf("apply", "also", "let", "then", "run")
    for (open in opens) {
      // A chain may wrap onto following lines, so rejoin the whole statement before matching.
      val header = statementHeader(text, open).replace('\n', ' ')
      // Match `... .name` or `... name` for the scope function at the end of the header.
      val match =
        Regex("""^\s*(.+?)\s*\.?\s*([A-Za-z_][A-Za-z0-9_]*)\s*(\([^)]*\))?\s*$""").matchEntire(header)
          ?: continue
      val receiverText = match.groupValues[1].trim()
      val fn = match.groupValues[2]
      if (fn !in scopeFunctions || receiverText.isEmpty()) continue

      val aliases = aliasesForReceiverText(receiverText)
      // An inner scope-function block **shadows** any outer one: even if its receiver's type is
      // unknown (e.g. `config let { @it. }` where `config` has no alias), `@it` inside is that
      // block's value, never an outer `then`'s Building. Skip it instead of falling through.
      val primary = aliases?.firstOrNull() ?: return null
      val members = membersOf(primary)
      if (members.isEmpty()) return null
      return BlockReceiver(primary, fn, aliases.joinToString(" | "), aliases, members)
    }
    return null
  }

  /**
   * The statement text before [end] (the `{` of a block), joined across continuation lines.
   *
   * A chain may wrap (`at(1, 3)` on one line, `.build(...)` on the next), so lines starting with
   * `.` or following a line that ends with `.`/`(`/`,` are glued back onto the header.
   */
  private fun statementHeader(text: String, end: Int): String {
    var start = text.lastIndexOf('\n', (end - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
    while (start > 0) {
      val prevEnd = start - 1
      val prevStart = text.lastIndexOf('\n', prevEnd - 1).let { if (it < 0) 0 else it + 1 }
      val prevLine = text.substring(prevStart, prevEnd).trim()
      val current = text.substring(start, end).trimStart()
      if (prevLine.isEmpty()) {
        start = prevStart
        continue
      }
      if (current.startsWith(".") || prevLine.endsWith(".") || prevLine.endsWith("(") || prevLine.endsWith(",")) {
        start = prevStart
      } else {
        break
      }
    }
    return text.substring(start, end).trimEnd()
  }

  /** The host/value type aliases [receiverText] denotes, without running any host code. */
  private fun aliasesForReceiverText(receiverText: String): List<String>? {
    val value = resolveReceiver(receiverText.removePrefix("@"))
    if (value is CialloHostValue) return listOf(value.typeName)
    if (value != null) return listOf(value.kind.displayName.lowercase())

    // A scene variable registered only through `completionTypes` (`config`, `dialog`) has no binder
    // metadata; its alias list comes from the environment.
    environment.completionTypes[receiverText.trim().removePrefix("@")]?.let { return it }

    // A call chain: use the host surface return metadata, and fall back to `resolvedReturns` for
    // thenable results (`build` returns `Promise<Self, Building?>`, whose own type may not be
    // aliased) so `build @Blocks.duo then { @it. }` completes `Building` members.
    val steps = chainSteps(receiverText)
    if (steps.isEmpty()) return null
    val surface = environment.hostSurface
    val head = steps.first()
    // A chain rooted at `@it` is resolved by the caller via the enclosing block's type.
    if (head.name == "it") return null
    var aliases =
      (surface.functionReturnAliases(head.name) + surface.functionResolvedAliases(head.name))
        .ifEmpty { environment.completionTypes[head.name].orEmpty() }
        .toSet()
    if (aliases.isEmpty()) return null
    for (step in steps.drop(1)) {
      aliases = aliases.flatMapTo(linkedSetOf()) { alias ->
        surface.memberReturnAliases(alias, step.name).ifEmpty { surface.memberResolvedAliases(alias, step.name) }
      }
      if (aliases.isEmpty()) return null
    }
    return aliases.toList()
  }

  /** Every member name a host alias or built-in type alias exposes. */
  private fun membersOf(alias: String): List<String> {
    val surfaceMembers = environment.hostSurface.memberNames(alias).toList()
    if (surfaceMembers.isNotEmpty()) return surfaceMembers
    if (alias == "ElementQuery") return CialloElementQuery.QUERY_MEMBERS
    val builtin =
      CialloStaticType.entries.firstOrNull { it.name.equals(alias, true) }?.members().orEmpty()
    return builtin.toList()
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

    /**
     * Receiver-first variable operations handled by
     * [peroxicore.ciallo.ops.CialloReceiverAssignment]; kept here so completion offers them at
     * every member position.
     */
    @JvmField
    val RECEIVER_ASSIGNMENTS: List<String> = listOf("localTo", "mountTo", "setTo")

    /** Universal scope functions and block methods that answer on every receiver. */
    @JvmField
    val SCOPE_FUNCTIONS: List<String> = listOf("apply", "also", "let", "run", "then")

    /** Scope functions whose block exposes the receiver's members as unqualified names. */
    @JvmField
    val MEMBER_BINDING_FUNCTIONS: Set<String> = setOf("apply", "also")

    /** Completion details for [SCOPE_FUNCTIONS]. */
    @JvmField
    val SCOPE_FUNCTION_DETAILS: Map<String, String> =
      mapOf(
        "apply" to "value apply { ... } -> value",
        "also" to "value also { it -> ... } -> value",
        "let" to "value let { it -> ... } -> result",
        "run" to "block run() / value run { ... }",
        "then" to "value then { it -> ... } -> thenable",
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
