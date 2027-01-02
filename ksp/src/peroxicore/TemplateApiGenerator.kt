package peroxicore

import com.google.auto.service.*
import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*
import com.palantir.javapoet.*
import javax.lang.model.element.Modifier

/**
 * Generic template API generator.
 *
 * A template is a normal Kotlin interface annotated with [peroxicore.annotations.ApiTemplate]. KSP
 * reads only its symbols (never its source text) and generates:
 *
 * - a public Kotlin interface in the requested package which extends the template and adds action
 *   type aliases plus action-lambda overloads;
 * - optionally, a Java facade with fluent "at(x, y).build(...)" style handles.
 *
 * Keeping the templates as compiled interfaces means default implementations, overloads and
 * parameter types stay the single source of truth.
 */
class TemplateApiProcessor(
  private val codeGenerator: CodeGenerator,
  private val logger: KSPLogger,
) : SymbolProcessor {

  override fun process(resolver: Resolver): List<KSAnnotated> {
    val templates =
      resolver
        .getSymbolsWithAnnotation(Annotations.ApiTemplate)
        .filterIsInstance<KSClassDeclaration>()
        .filter { it.classKind == ClassKind.INTERFACE }
        .toList()
    if (templates.isEmpty()) return emptyList()

    val names =
      templates
        .associate {
          val fqn = it.qualifiedName?.asString() ?: return@associate "" to ""
          fqn to generatedFqn(it)
        }
        .filterKeys { it.isNotEmpty() }

    templates.forEach { template ->
      try {
        generateKotlin(template)
      } catch (e: Exception) {
        logger.error(
          "Failed to generate Kotlin API for ${template.simpleName.asString()}: ${e.message}",
          template,
        )
      }
    }
    templates.forEach { template ->
      if (stringArg(template, "javaName").isEmpty()) return@forEach
      try {
        generateJava(template, names)
      } catch (e: Exception) {
        logger.error(
          "Failed to generate Java API for ${template.simpleName.asString()}: ${e.message}",
          template,
        )
      }
    }
    templates.forEach { template ->
      if (!boolArg(template, "ciallo")) return@forEach
      try {
        generateCiallo(template)
      } catch (e: Exception) {
        logger.error(
          "Failed to generate Ciallo binding for ${template.simpleName.asString()}: ${e.message}",
          template,
        )
      }
    }
    templates.forEach { template ->
      if (annotationStringArg(template, Annotations.TemplateDoc, "dir").isEmpty()) return@forEach
      try {
        generateMarkdown(template)
      } catch (e: Exception) {
        logger.error(
          "Failed to generate documentation for ${template.simpleName.asString()}: ${e.message}",
          template,
        )
      }
    }
    return emptyList()
  }

  // ---------------------------------------------------------------------------------------------
  // Ciallo binding
  // ---------------------------------------------------------------------------------------------

  /**
   * Generates a `bind(scope, binder)` function that registers the template's surface with
   * [peroxicore.ciallo.host.CialloHostBinder].
   *
   * The mapping mirrors the Kotlin API:
   * - `@ActionEnd` free functions become host free functions (`at(Int, Int)` -> a position);
   * - `@ToAction` receiver functions become deferred actions, callable both as
   *   `build(block) at(x, y)` and as `at(x, y).build(block)`;
   * - other extension functions become host members, other free functions host free functions.
   *
   * Overloads whose parameters cannot be expressed (lambdas, generics) are skipped instead of
   * producing calls that would not type-check.
   */
  private fun generateCiallo(template: KSClassDeclaration) {
    val targetPackage = stringArg(template, "cialloPackage")
    if (targetPackage.isEmpty()) error("@ApiTemplate.cialloPackage is required when ciallo = true")
    val apiFqn = generatedFqn(template)
    val apiSimple = apiFqn.substringAfterLast('.')
    val targetName = stringArg(template, "cialloName").ifEmpty { apiSimple + "Ciallo" }
    val aliases = allAliases(template).filter { it.actionable }
    val functions = allFunctions(template)

    val body = StringBuilder()
    aliases.forEach { alias ->
      body.appendLine("    binder.alias(${alias.fqn}::class.java, \"${alias.name}\")")
    }
    var positionFunction: String? = null

    for (function in functions) {
      if (function.typeParameters.isNotEmpty()) continue
      val name = function.simpleName.asString()
      val defaults = cialloDefaults(function)
      var supported = true
      val params =
        function.parameters.mapIndexed { index, parameter ->
          cialloParam(parameter, index, defaults).also { if (it == null) supported = false }
        }
      if (!supported) continue
      val list = params.joinToString(", ") { it!! }
      val args =
        function.parameters.indices.joinToString(", ") { index ->
          cialloCast(function.parameters[index], index)
        }
      val receiverType = function.extensionReceiver?.resolve()?.let { unwrapAlias(it) }
      val receiverFqn = receiverType?.declaration?.qualifiedName?.asString()

      if (receiverType == null) {
        if (function.hasAnnotation(Annotations.ActionEnd) && positionFunction == null) {
          positionFunction = name
        }
        // A Unit-returning free function is a verb (it changes the world or the timeline), so a
        // scene body must record it; a @ToAction that returns a Promise (highlight/click/build)
        // is also a verb despite its value, so it must be recorded too.
        val record =
          if (function.returnsUnit() || function.hasAnnotation(Annotations.ToAction)) ", record = true"
          else ""
        // The declared result type lets the editor complete `at(1, 3).` with the members of what
        // `at` returns. Scalars and generics have no alias, so they are simply omitted.
        val returns = cialloReturns(function)
        val resolvedReturns = cialloResolvedReturns(function)
        val doc = cialloDocArg(function)
        body.appendLine("    binder.free(\"$name\", listOf($list)$record$returns$resolvedReturns$doc) { _, args ->")
        body.appendLine("      scope.$name($args)")
        body.appendLine("    }")
        continue
      }
      if (receiverFqn == null || isScalar(receiverFqn)) continue
      if (receiverType.declaration is KSTypeParameter) continue
      // A generic receiver (Pair<Float, Float>) has no usable class literal and its contents cannot
      // be typed in Ciallo, so the overload is skipped rather than emitted broken.
      if ((receiverType.declaration as? KSClassDeclaration)?.typeParameters?.isNotEmpty() == true) continue
      val receiver = "receiver as $receiverFqn${nullableMark(receiverType)}"
      val returns = cialloReturns(function)
      val resolvedReturns = cialloResolvedReturns(function)
      val doc = cialloDocArg(function)
      // `binder.action` additionally registers a position-waiting free function, which only makes
      // sense when the receiver is one of the template's position aliases (Point/Vec/...). On any
      // other host type that free function would be meaningless and could shadow a real name, so
      // @ToAction there is just a recorded member.
      if (function.hasAnnotation(Annotations.ToAction) && receiverType.actionableAlias(aliases) != null) {
        body.appendLine(
          "    binder.action($receiverFqn::class.java, \"$name\", listOf($list)$returns$resolvedReturns$doc) { _, receiver, args ->"
        )
      } else {
        val record =
          if (function.returnsUnit() || function.hasAnnotation(Annotations.ToAction)) ", record = true"
          else ""
        body.appendLine(
          "    binder.member($receiverFqn::class.java, \"$name\", listOf($list)$record$returns$resolvedReturns$doc) { _, receiver, args ->"
        )
      }
      // Extension members must be called with the receiver on the left, unlike the Java facade
      // where Kotlin compiles them to plain JVM methods.
      body.appendLine("      with(scope) { ($receiver).$name($args) }")
      body.appendLine("    }")
    }

    val positionLine = positionFunction?.let { "    binder.positionFunction = \"$it\"\n" } ?: ""
    val text =
      buildString {
        appendLine("// Generated by PeroxiCore KSP from ${template.simpleName.asString()}. Do not edit.")
        appendLine("package $targetPackage")
        appendLine()
        appendLine("import peroxicore.ciallo.host.*")
        appendLine()
        appendLine("/** Registers the Ciallo surface of [$apiFqn] into a [CialloHostBinder]. */")
        appendLine("object $targetName {")
        appendLine("  fun bind(scope: $apiFqn, binder: CialloHostBinder) {")
        append(positionLine)
        append(body)
        appendLine("    binder.install()")
        appendLine("  }")
        appendLine("}")
      }
    writeKotlin(targetPackage, targetName, text, hierarchyFiles(template))
    logger.info("Generated $targetPackage.$targetName from ${template.simpleName.asString()}")
  }

  /**
   * Documentation for a template function: [peroxicore.annotations.ApiDoc] fields when present,
   * otherwise the legacy annotation `doc` argument, otherwise the function's KDoc.
   */
  private fun functionDoc(function: KSFunctionDeclaration): String {
    val structured = structuredFor(function)
    if (structured != null) return kdocText(structured, function)
    val own = ownFunctionDoc(function)
    if (own.isNotEmpty()) return own
    val sibling = siblingDocumentedFunction(function) ?: return ""
    return ownFunctionDoc(sibling)
  }

  /** `@ApiDoc` on [function] itself, or on a documented overload with the same name. */
  private fun structuredFor(function: KSFunctionDeclaration): StructuredDoc? {
    val own = structuredDoc(function)
    if (own != null && !own.isEmpty) return own
    val sibling = siblingDocumentedFunction(function) ?: return null
    val siblingDoc = structuredDoc(sibling)
    return if (siblingDoc != null && !siblingDoc.isEmpty) siblingDoc else null
  }

  /** Documentation written directly on [function]: `@ApiDoc`, the action `doc` argument or KDoc. */
  private fun ownFunctionDoc(function: KSFunctionDeclaration): String {
    val structured = structuredDoc(function)
    if (structured != null && !structured.isEmpty) {
      return kdocText(structured, function)
    }
    val annotated =
      when {
        function.hasAnnotation(Annotations.ActionEnd) ->
          annotationStringArg(function, Annotations.ActionEnd, "doc")
        function.hasAnnotation(Annotations.ToAction) ->
          annotationStringArg(function, Annotations.ToAction, "doc")
        else -> ""
      }
    return annotated.ifBlank { function.docString?.trim().orEmpty() }.trim()
  }

  /** Keeps only the documented parameters [function] actually accepts. */
  private fun filterParams(
    params: List<String>,
    function: KSFunctionDeclaration,
  ): List<String> {
    val names = function.parameters.mapNotNull { it.name?.asString() }.toSet()
    return params.filter { it.substringBefore(':', "").trim() in names }
  }

  /**
   * Another overload of [function]'s name with its own documentation.
   *
   * Templates declare many overloads of the same action (`build(block, rotation, ...)`); writing
   * the `@ApiDoc` on one of them documents the whole group.
   */
  private fun siblingDocumentedFunction(function: KSFunctionDeclaration): KSFunctionDeclaration? {
    val name = function.simpleName.asString()
    val parent = function.parentDeclaration as? KSClassDeclaration ?: return null
    return parent.declarations
      .filterIsInstance<KSFunctionDeclaration>()
      .firstOrNull { it !== function && it.simpleName.asString() == name && hasOwnDoc(it) }
  }

  /** The parsed [peroxicore.annotations.ApiDoc] fields of [function], or `null` without one. */
  private class StructuredDoc(
    val summary: String,
    val params: List<String>,
    val returns: String,
    val exampleKt: String,
    val exampleCiallo: String,
  ) {
    val isEmpty: Boolean
      get() = summary.isEmpty() && params.isEmpty() && returns.isEmpty()
  }

  private fun structuredDoc(function: KSFunctionDeclaration): StructuredDoc? {
    val annotation = annotation(function, Annotations.ApiDoc) ?: return null
    fun value(name: String): String =
      annotation.arguments.firstOrNull { it.name?.asString() == name }?.value as? String ?: ""
    val params =
      when (val raw = annotation.arguments.firstOrNull { it.name?.asString() == "params" }?.value) {
        is List<*> -> raw.mapNotNull { it as? String }.filter { it.isNotBlank() }
        is Array<*> -> raw.mapNotNull { it as? String }.filter { it.isNotBlank() }
        is String -> if (raw.isBlank()) emptyList() else listOf(raw)
        else -> emptyList()
      }
    return StructuredDoc(
      summary = value("summary").trim(),
      params = params,
      returns = value("returns").trim(),
      exampleKt = value("exampleKt").trim(),
      exampleCiallo = value("exampleCiallo").trim(),
    )
  }

  /** Render structured doc fields as KDoc text (with `@param` / `@return` tags). */
  private fun kdocText(
    doc: StructuredDoc,
    function: KSFunctionDeclaration,
  ): String = buildString {
    if (doc.summary.isNotEmpty()) append(doc.summary)
    filterParams(doc.params, function).forEach { param ->
      val name = param.substringBefore(':', "").trim()
      val description = param.substringAfter(':', "").trim()
      if (name.isNotEmpty()) {
        if (isNotEmpty()) append("\n")
        append("@param $name")
        if (description.isNotEmpty()) append(" $description")
      }
    }
    if (doc.returns.isNotEmpty()) {
      if (isNotEmpty()) append("\n")
      append("@return ${doc.returns}")
    }
    if (doc.exampleKt.isNotEmpty()) {
      if (isNotEmpty()) append("\n\n")
      append("```kotlin\n${doc.exampleKt}\n```")
    }
  }.trim()

  /** Documentation passed to the Ciallo binder: summary, params, returns and the Ciallo example. */
  private fun cialloFunctionDoc(function: KSFunctionDeclaration): String {
    val structured = structuredFor(function)
    if (structured != null) {
      return buildString {
        append(structured.summary)
        filterParams(structured.params, function).forEach { param ->
          val name = param.substringBefore(':', "").trim()
          val description = param.substringAfter(':', "").trim()
          if (name.isNotEmpty()) {
            if (isNotEmpty()) append("\n")
            append("- $name")
            if (description.isNotEmpty()) append(": $description")
          }
        }
        if (structured.returns.isNotEmpty()) {
          if (isNotEmpty()) append("\n")
          append("returns: ${structured.returns}")
        }
        val example = structured.exampleCiallo.ifEmpty { structured.exampleKt }
        if (example.isNotEmpty()) {
          if (isNotEmpty()) append("\n\n")
          append(example)
        }
      }.trim()
    }
    return functionDoc(function)
  }

  /** `, doc = "..."` for a binder call, or `""` when the function has no documentation. */
  private fun cialloDocArg(function: KSFunctionDeclaration): String {
    val doc = cialloFunctionDoc(function)
    if (doc.isEmpty()) return ""
    return ", doc = " + kotlinStringLiteral(doc)
  }

  /** A Kotlin double-quoted string literal with escapes for quotes, backslashes and newlines. */
  private fun kotlinStringLiteral(value: String): String {
    val escaped =
      buildString {
        for (ch in value) {
          when (ch) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '$' -> append("\\$")
            else -> append(ch)
          }
        }
      }
    return "\"$escaped\""
  }

  /** KDoc lines for generated Kotlin declarations, or `""` when there is no documentation. */
  private fun kdocBlock(doc: String, indent: String = "  "): String {
    if (doc.isEmpty()) return ""
    val lines = doc.lines().map { it.trimEnd() }
    if (lines.size == 1) return "$indent/** ${lines[0]} */\n"
    return buildString {
      appendLine("$indent/**")
      lines.forEach { line ->
        appendLine(if (line.isEmpty()) "$indent *" else "$indent * $line")
      }
      appendLine("$indent */")
    }
  }

  private fun annotationStringArg(
    symbol: KSAnnotated,
    annotationFqName: String,
    name: String,
  ): String {
    val value =
      annotation(symbol, annotationFqName)
        ?.arguments
        ?.firstOrNull { it.name?.asString() == name }
        ?.value
    return value as? String ?: ""
  }

  private fun cialloDefaults(function: KSFunctionDeclaration): List<String> =
    when {
      function.hasAnnotation(Annotations.ActionEnd) ->
        annotationStringArgs(function, Annotations.ActionEnd, "defaults")
      function.hasAnnotation(Annotations.ToAction) ->
        annotationStringArgs(function, Annotations.ToAction, "defaults")
      else -> emptyList()
    }

  private fun nullableMark(type: KSType): String = if (type.isMarkedNullable) "?" else ""

  /**
   * The `, returns = X::class.java` argument for a function whose result is an actionable host
   * type, or `""` when the result is `Unit`, a scalar, a generic or an unknown type.
   *
   * Only a class the binder aliases is useful: the editor maps a returned class to an alias and
   * completes that alias's members. Aliases are declared per template, so the check is "is this a
   * non-generic class whose simple name is not scalar".
   *
   * A nullable result (`Element?`) keeps its class: `X?::class.java` is not expressible, but the
   * class literal describes the value when it is present, and completion wants that type.
   */
  private fun cialloReturns(function: KSFunctionDeclaration): String {
    val type = function.returnType?.resolve()?.let(::unwrapAlias) ?: return ""
    val declaration = type.declaration as? KSClassDeclaration ?: return ""
    if (declaration.typeParameters.isNotEmpty()) return ""
    val fqn = declaration.qualifiedName?.asString() ?: return ""
    if (isScalar(fqn) || fqn.startsWith("kotlin.") || fqn == "kotlin.Unit") return ""
    return ", returns = $fqn::class.java"
  }

  /**
   * The `, resolvedReturns = X::class.java` argument for a function whose result is a thenable
   * carrying a resolved host type, such as Ponder's `Promise<Self, Building?>`.
   *
   * Completion offers the resolved value's members inside `then { @it. }`. The second type
   * argument is the value `Promise.cialloThen` receives; nullable marks are stripped because
   * `X?::class.java` is not expressible. Anything else returns `""`.
   */
  private fun cialloResolvedReturns(function: KSFunctionDeclaration): String {
    val type = function.returnType?.resolve()?.let(::unwrapAlias) ?: return ""
    val declaration = type.declaration as? KSClassDeclaration ?: return ""
    if (declaration.simpleName.asString() != "Promise") return ""
    val resolved = type.arguments.getOrNull(1)?.type?.resolve()?.let(::unwrapAlias) ?: return ""
    val resolvedDeclaration = resolved.declaration as? KSClassDeclaration ?: return ""
    if (resolvedDeclaration.typeParameters.isNotEmpty()) return ""
    val fqn = resolvedDeclaration.qualifiedName?.asString() ?: return ""
    if (isScalar(fqn) || fqn.startsWith("kotlin.") || fqn == "kotlin.Unit") return ""
    return ", resolvedReturns = $fqn::class.java"
  }

  private fun unwrapAlias(type: KSType): KSType {
    var current = type
    var guard = 0
    while (guard++ < 16) {
      val alias = current.declaration as? KSTypeAlias ?: return current
      current = alias.type.resolve()
    }
    return current
  }

  private fun isScalar(fqn: String): Boolean =
    fqn in
      setOf(
        "kotlin.Int",
        "kotlin.Float",
        "kotlin.Double",
        "kotlin.Long",
        "kotlin.Short",
        "kotlin.Byte",
        "kotlin.Char",
        "kotlin.Boolean",
        "kotlin.String",
        "kotlin.Any",
        "kotlin.Unit",
      )

  /** The `CialloParams.*` descriptor of one parameter, or `null` when unsupported. */
  private fun cialloParam(
    parameter: KSValueParameter,
    index: Int,
    defaults: List<String>,
  ): String? {
    val name = parameter.name?.asString() ?: "arg"
    val type = unwrapAlias(parameter.type.resolve())
    val declaration = type.declaration
    if (declaration is KSTypeParameter) return null
    val fqn = declaration.qualifiedName?.asString() ?: return null
    if (fqn.startsWith("kotlin.Function")) return null
    if (type.arguments.isNotEmpty() && fqn !in setOf("kotlin.collections.List", "kotlin.collections.MutableList")) {
      return null
    }
    val default = defaults.getOrNull(index)?.takeIf { it.isNotEmpty() }
    if (parameter.hasDefault && default == null) return null
    val defaultArg = if (default != null) ", default = { $default }" else ""
    return when (fqn) {
      "kotlin.Int" -> "CialloParams.int(\"$name\"$defaultArg)"
      "kotlin.Float" -> "CialloParams.float(\"$name\"$defaultArg)"
      "kotlin.String" ->
        if (type.isMarkedNullable) "CialloParams.str(\"$name\", nullable = true$defaultArg)"
        else "CialloParams.str(\"$name\"$defaultArg)"
      "kotlin.Boolean" -> "CialloParams.bool(\"$name\"$defaultArg)"
      "kotlin.Byte" -> "CialloParams.byte(\"$name\"$defaultArg)"
      "kotlin.Any" -> "CialloParams.any(\"$name\"$defaultArg)"
      else ->
        if (declaration is KSClassDeclaration && declaration.typeParameters.isEmpty()) {
          val nullable = if (type.isMarkedNullable) ", nullable = true" else ""
          "CialloParams.host(\"$name\", $fqn::class.java$nullable$defaultArg)"
        } else {
          // Generic host types (Pair, List, ...) have no plain class literal and their contents
          // cannot be typed in Ciallo, so the overload is skipped instead of emitted broken.
          null
        }
    }
  }

  /** The Kotlin expression that converts `args[index]` back to the parameter type. */
  private fun cialloCast(
    parameter: KSValueParameter,
    index: Int,
  ): String {
    val type = unwrapAlias(parameter.type.resolve())
    val fqn = type.declaration.qualifiedName?.asString()
    val reference = "args[$index]"
    val nullable = nullableMark(type)
    return when (fqn) {
      "kotlin.Int" -> "$reference as Int"
      "kotlin.Float" -> "$reference as Float"
      "kotlin.String" -> "$reference as String$nullable"
      "kotlin.Boolean" -> "$reference as Boolean"
      "kotlin.Byte" -> "$reference as Byte"
      "kotlin.Any" -> reference
      else -> "$reference as ${fqn ?: "Any"}$nullable"
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Kotlin API
  // ---------------------------------------------------------------------------------------------

  private fun generateKotlin(template: KSClassDeclaration) {
    val templateFqn = template.qualifiedName?.asString() ?: error("Template has no qualified name")
    val targetPackage =
      stringArg(template, "targetPackage").ifEmpty {
        error("@ApiTemplate.targetPackage is required")
      }
    val targetName = generatedName(template)
    val aliases = allAliases(template)
    val functions = allFunctions(template)
    val markers = stringArgs(template, "annotations")
    val typeParams = selfTypeParameters(template, targetName)
    if (template.typeParameters.isNotEmpty() && typeParams.isEmpty()) {
      error(
        "Template type parameters are only supported as a single 'Self' parameter " +
          "(used to refer to the generated API)."
      )
    }
    val superType =
      templateFqn + if (typeParams.isEmpty()) "" else typeParams.values.joinToString(", ", "<", ">")

    val body = StringBuilder()
    aliases.forEach { alias ->
      body.appendLine("  typealias ${alias.name} = ${alias.kotlinType}")
    }
    aliases
      .filter { it.actionable }
      .forEach { alias ->
        body.appendLine("  typealias ${alias.name}Action<Res> = ${alias.name}.() -> Res")
      }
    body.appendLine()

    val seen = mutableSetOf<String>()
    functions
      .filter { it.hasAnnotation(Annotations.ActionEnd) || it.hasAnnotation(Annotations.ToAction) }
      .forEach { function ->
        if (function.typeParameters.isNotEmpty()) {
          logger.warn(
            "Action annotations on generic function ${function.simpleName.asString()} are not supported",
            function,
          )
          return@forEach
        }
        val defaults =
          when {
            function.hasAnnotation(Annotations.ToAction) ->
              annotationStringArgs(function, Annotations.ToAction, "defaults")
            function.hasAnnotation(Annotations.ActionEnd) ->
              annotationStringArgs(function, Annotations.ActionEnd, "defaults")
            else -> emptyList()
          }
        function.parameters.forEachIndexed { index, parameter ->
          if (parameter.hasDefault && defaults.getOrNull(index).isNullOrEmpty()) {
            logger.warn(
              "Default parameter '${parameter.name?.asString()}' on action function " +
                "${function.simpleName.asString()} has no annotation default at index $index. " +
                "Add it to @ActionEnd/@ToAction defaults.",
              function,
            )
          }
        }
        val name = function.simpleName.asString()
        val params = function.paramsKotlin(typeParams, defaults)
        val args = function.argNames()
        val receiverAlias = function.extensionReceiver?.resolve()?.actionableAlias(aliases)
        val returnAlias = function.returnType?.resolve()?.actionableAlias(aliases)

        val doc = functionDoc(function)
        // @ToAction: make a receiver action callable before its position is known.
        if (function.hasAnnotation(Annotations.ToAction) && receiverAlias != null) {
          val resultType = returnAlias?.name ?: renderKotlinType(function.returnType, typeParams)
          val key = "creator:$name(${function.parameters.joinToString { paramKey(it) }})"
          if (seen.add(key)) {
            body.append(kdocBlock(doc))
            body.appendLine("  fun $name($params): ${receiverAlias.name}Action<$resultType> =")
            body.appendLine("    { this.$name($args) }")
            body.appendLine()
          }
        }

        // @ActionEnd: run an action at the position produced by this function.
        if (
          function.hasAnnotation(Annotations.ActionEnd) &&
            receiverAlias == null &&
            returnAlias != null
        ) {
          val key =
            "apply:${returnAlias.name}:$name(${function.parameters.joinToString { paramKey(it) }})"
          if (seen.add(key)) {
            body.append(kdocBlock(doc))
            body.appendLine("  fun <Res> ${returnAlias.name}Action<Res>.$name($params) =")
            body.appendLine("    this@$targetName.$name($args).run(this)")
            body.appendLine()
          }
        }
      }

    val templateDoc = template.docString?.trim().orEmpty()
    val text = buildString {
      appendLine(
        "// Generated by PeroxiCore KSP from ${template.simpleName.asString()}. Do not edit."
      )
      appendLine("package $targetPackage")
      appendLine()
      if (templateDoc.isNotEmpty()) append(kdocBlock(templateDoc, indent = ""))
      markers.forEach { appendLine("@$it") }
      appendLine("interface $targetName : $superType {")
      if (aliases.isEmpty() && body.isBlank()) {
        appendLine()
      } else {
        append(body)
      }
      appendLine("}")
    }
    writeKotlin(targetPackage, targetName, text, hierarchyFiles(template))
    logger.info("Generated $targetPackage.$targetName from ${template.simpleName.asString()}")
  }

  // ---------------------------------------------------------------------------------------------
  // Markdown reference
  // ---------------------------------------------------------------------------------------------

  /**
   * Writes `<GeneratedApiName>.kt.md` and `<GeneratedApiName>.ciallo.md` into the `@TemplateDoc`
   * directory under the KSP generated resources root (`build/generated/ksp/<sourceSet>/resources`),
   * so the files are packaged with the module's resources.
   *
   * Only functions declared directly by the template are documented (inherited template members
   * belong to their own template's document). The Ciallo file lists only overloads the Ciallo
   * binding can express: no type parameters, scalar/host parameters, non-generic receivers.
   */
  private fun generateMarkdown(template: KSClassDeclaration) {
    val dir = annotationStringArg(template, Annotations.TemplateDoc, "dir").trim()
    if (dir.isEmpty()) return
    val targetName = generatedName(template)
    val title =
      annotationStringArg(template, Annotations.TemplateDoc, "title").ifEmpty { targetName }
    val templateDoc = template.docString?.trim().orEmpty()
    val declared =
      template.declarations
        .filterIsInstance<KSFunctionDeclaration>()
        .filter { function ->
          val name = function.simpleName.asString()
          name != "<init>" && name != "equals" && name != "hashCode" && name != "toString"
        }
        .toList()
    val aliases =
      allAliases(template).filter { alias ->
        val owner = alias.aliasFqn.substringBeforeLast('.', "")
        owner == template.qualifiedName?.asString()
      }


    val kt = buildString {
      appendLine("# $title")
      appendLine()
      if (templateDoc.isNotEmpty()) {
        appendLine(templateDoc)
        appendLine()
      }
      appendLine("> 由 PeroxiCore KSP 从 `${template.simpleName.asString()}` 生成，请勿手工编辑。")
      appendLine()
      if (aliases.isNotEmpty()) {
        appendLine("## 类型别名")
        appendLine()
        appendLine("| 别名 | 类型 |")
        appendLine("| --- | --- |")
        aliases.forEach { alias ->
          appendLine("| `${alias.name}` | `${alias.kotlinType}` |")
        }
        appendLine()
      }
      appendLine("## Kotlin API")
      appendLine()
      declared.forEach { function ->
        appendKotlinFunctionDoc(this, template, function)
      }
    }
    val ciallo = buildString {
      appendLine("# $title · Ciallo")
      appendLine()
      if (templateDoc.isNotEmpty()) {
        appendLine(templateDoc)
        appendLine()
      }
      appendLine("> 由 PeroxiCore KSP 从 `${template.simpleName.asString()}` 生成，请勿手工编辑。")
      appendLine()
      appendLine("## Ciallo API")
      appendLine()
      declared.forEach { function ->
        appendCialloFunctionDoc(this, function)
      }
    }

    val files = hierarchyFiles(template)
    val dependencies =
      if (files.isEmpty()) Dependencies(false) else Dependencies(false, *files.toTypedArray())
    writeResource("$dir/$targetName.kt.md", kt, dependencies)
    writeResource("$dir/$targetName.ciallo.md", ciallo, dependencies)
    logger.info("Generated resources/$dir/$targetName.{kt,ciallo}.md from ${template.simpleName.asString()}")
  }

  private fun appendKotlinFunctionDoc(
    out: StringBuilder,
    template: KSClassDeclaration,
    function: KSFunctionDeclaration,
  ) {
    if (function.typeParameters.isNotEmpty()) return
    val doc = docInfo(function)
    val receiver = functionReceiver(function).let { if (it.isEmpty()) "" else "$it." }
    val defaults = functionDefaults(function)
    val params = function.paramsKotlin(emptyMap(), defaults)
    val returns = renderKotlinType(function.returnType)
    val name = function.simpleName.asString()
    out.appendLine("### `${receiver}$name($params)`")
    out.appendLine()
    if (doc.summary.isNotEmpty()) {
      out.appendLine(doc.summary)
      out.appendLine()
    }
    if (doc.params.isNotEmpty()) {
      doc.params.forEach { param ->
        val paramName = param.substringBefore(':', "").trim()
        val description = param.substringAfter(':', "").trim()
        if (paramName.isNotEmpty()) {
          out.appendLine("- `${paramName}`: $description")
        }
      }
      out.appendLine()
    }
    if (doc.returns.isNotEmpty()) {
      out.appendLine("**返回值**：${doc.returns}")
      out.appendLine()
    }
    if (returns != "Unit") {
      out.appendLine("返回类型：`$returns`")
      out.appendLine()
    }
    val example = doc.exampleKt
    if (example.isNotEmpty()) {
      out.appendLine("```kotlin")
      out.appendLine(example)
      out.appendLine("```")
      out.appendLine()
    }
  }

  /**
   * Receiver type of a template function using the template's own type aliases (`Point` instead
   * of `arc.math.geom.Point2`) and mapping the template's `Self` type parameter to the generated
   * API name.
   */
  private fun functionReceiver(function: KSFunctionDeclaration): String {
    val raw = renderKotlinType(function.extensionReceiver)
    if (raw == "Unit") return ""
    val template = function.parentDeclaration as? KSClassDeclaration ?: return raw
    val aliases = allAliases(template)
    val resolved = function.extensionReceiver?.resolve()
    val alias = resolved?.actionableAlias(aliases)
    if (alias != null) return alias.name
    // The alias also covers non-actionable ones such as Rect.
    return aliases.firstOrNull { aliasesMatch(it, raw) }?.name ?: raw
  }

  private fun aliasesMatch(alias: AliasInfo, rendered: String): Boolean =
    rendered.removeSuffix("?") == alias.name || rendered.removeSuffix("?") == alias.kotlinType

  private fun appendCialloFunctionDoc(
    out: StringBuilder,
    function: KSFunctionDeclaration,
  ) {
    if (function.typeParameters.isNotEmpty()) return
    val defaults = cialloDefaults(function)
    var supported = true
    val params =
      function.parameters.mapIndexed { index, parameter ->
        cialloParam(parameter, index, defaults).also { if (it == null) supported = false }
      }
    if (!supported) return
    val receiverType = function.extensionReceiver?.resolve()?.let { unwrapAlias(it) }
    val receiverFqn = receiverType?.declaration?.qualifiedName?.asString()
    val receivers = allAliases(function.parentDeclaration as KSClassDeclaration)
    val receiverAlias =
      if (receiverType == null) ""
      else {
        if (receiverFqn == null || isScalar(receiverFqn)) return
        if (receiverType.declaration is KSTypeParameter) return
        if ((receiverType.declaration as? KSClassDeclaration)?.typeParameters?.isNotEmpty() == true) return
        (receiverType.actionableAlias(receivers)?.name
          ?: receiverType.declaration.simpleName.asString()) + "."
      }
    val name = function.simpleName.asString()
    val paramList =
      function.parameters.joinToString(", ") { parameter ->
        parameter.name?.asString() ?: "arg"
      }
    val signature =
      function.parameters.joinToString(", ", "$receiverAlias$name(", ")") { parameter ->
        val paramName = parameter.name?.asString() ?: "arg"
        val type = renderKotlinType(parameter.type)
        val optional = if (parameter.hasDefault) "?" else ""
        "$paramName$optional: $type"
      }
    val doc = docInfo(function)
    out.appendLine("### `${receiverAlias}$name($paramList)`")
    out.appendLine()
    out.appendLine("签名：`$signature`")
    out.appendLine()
    if (doc.summary.isNotEmpty()) {
      out.appendLine(doc.summary)
      out.appendLine()
    }
    if (doc.params.isNotEmpty()) {
      doc.params.forEach { param ->
        val paramName = param.substringBefore(':', "").trim()
        val description = param.substringAfter(':', "").trim()
        if (paramName.isNotEmpty()) {
          out.appendLine("- `${paramName}`: $description")
        }
      }
      out.appendLine()
    }
    if (doc.returns.isNotEmpty()) {
      out.appendLine("**返回值**：${doc.returns}")
      out.appendLine()
    }
    val example = doc.exampleCiallo.ifEmpty { doc.exampleKt }
    if (example.isNotEmpty()) {
      out.appendLine("```ciallo")
      out.appendLine(example)
      out.appendLine("```")
      out.appendLine()
    }
  }

  private data class DocInfo(
    val summary: String,
    val params: List<String>,
    val returns: String,
    val exampleKt: String,
    val exampleCiallo: String,
  )

  /**
   * Unified documentation view over `@ApiDoc`, legacy action `doc` and the function's KDoc.
   *
   * An undocumented overload inherits the structured fields of a documented sibling with the same
   * name, so a group of overloads only needs one `@ApiDoc`.
   */
  private fun docInfo(function: KSFunctionDeclaration): DocInfo {
    val structured = structuredFor(function)
    if (structured != null) {
      return DocInfo(
        summary = structured.summary,
        params = filterParams(structured.params, function),
        returns = structured.returns,
        exampleKt = structured.exampleKt,
        exampleCiallo = structured.exampleCiallo,
      )
    }
    val source =
      function.takeIf { hasOwnDoc(it) } ?: siblingDocumentedFunction(function) ?: function
    return DocInfo(
      summary = ownFunctionDoc(source),
      params = emptyList(),
      returns = "",
      exampleKt = "",
      exampleCiallo = "",
    )
  }

  private fun hasOwnDoc(function: KSFunctionDeclaration): Boolean =
    structuredDoc(function)?.isEmpty == false || ownFunctionDoc(function).isNotEmpty()

  private fun functionDefaults(function: KSFunctionDeclaration): List<String> =
    when {
      function.hasAnnotation(Annotations.ActionEnd) ->
        annotationStringArgs(function, Annotations.ActionEnd, "defaults")
      function.hasAnnotation(Annotations.ToAction) ->
        annotationStringArgs(function, Annotations.ToAction, "defaults")
      else -> emptyList()
    }

  // ---------------------------------------------------------------------------------------------
  // Java facade
  // ---------------------------------------------------------------------------------------------

  private fun generateJava(
    template: KSClassDeclaration,
    names: Map<String, String>,
  ) {
    val javaPackage = stringArg(template, "javaPackage")
    val javaName = stringArg(template, "javaName")
    if (javaPackage.isEmpty()) error("@ApiTemplate.javaPackage is required for generateJava")
    val owner = names[template.qualifiedName?.asString()] ?: error("Missing generated API name")
    val ownerType = ClassName.bestGuess(owner)
    val outerType = ClassName.get(javaPackage, javaName)
    val typeParams = selfTypeParameters(template, owner)
    val aliases = allAliases(template)
    val aliasByName = aliases.associateBy { it.name }
    val handles = aliases.filter { it.actionable && it.javaName.isNotEmpty() }
    if (handles.isEmpty()) {
      logger.warn("No @Actionable type with javaName for Java facade", template)
      return
    }
    fun handleType(alias: AliasInfo): ClassName = outerType.nestedClass(alias.javaName)

    val worldMethods = mutableListOf<MethodSpec>()
    val handleMethods = handles.associate { it.name to mutableListOf<MethodSpec>() }
    val seen = mutableSetOf<String>()

    allFunctions(template).forEach { function ->
      if (function.typeParameters.isNotEmpty()) return@forEach
      val name = function.simpleName.asString()
      val receiverAlias = function.extensionReceiver?.resolve()?.actionableAlias(aliases)
      val returnAlias = function.returnType?.resolve()?.actionableAlias(aliases)
      val receiverHandle =
        receiverAlias?.let { aliasByName[it.name] }?.takeIf { it.javaName.isNotEmpty() }
      val returnHandle =
        returnAlias?.let { aliasByName[it.name] }?.takeIf { it.javaName.isNotEmpty() }
      val key =
        "${receiverHandle?.javaName}:$name(${function.parameters.joinToString { paramKey(it) }})"
      if (!seen.add(key)) return@forEach

      val paramNames = function.parameters.map { it.name?.asString() ?: "arg" }
      val method =
        MethodSpec.methodBuilder(name).addModifiers(Modifier.PUBLIC).apply {
          function.parameters.forEach { parameter ->
            addParameter(
              javaTypeName(parameter.type.resolve(), typeParams),
              parameter.name?.asString() ?: "arg",
            )
          }
        }
      val call = callCode(name, paramNames, withReceiver = receiverHandle != null)

      if (receiverHandle != null) {
        when {
          returnHandle != null -> {
            method.returns(handleType(returnHandle))
            method.addStatement(
              "return new \$T(this.\$N, \$L)",
              handleType(returnHandle),
              "scope",
              call,
            )
          }

          function.returnsUnit() -> {
            method.returns(handleType(receiverHandle))
            method.addStatement("\$L", call)
            method.addStatement("return this")
          }

          else -> {
            method.returns(javaTypeName(function.returnType?.resolve(), typeParams))
            method.addStatement("return \$L", call)
          }
        }
        handleMethods.getValue(receiverHandle.name) += method.build()
      } else if (function.extensionReceiver == null) {
        when {
          returnHandle != null -> {
            method.returns(handleType(returnHandle))
            method.addStatement(
              "return new \$T(this.\$N, \$L)",
              handleType(returnHandle),
              "scope",
              call,
            )
          }

          function.returnsUnit() -> {
            method.returns(outerType)
            method.addStatement("\$L", call)
            method.addStatement("return this")
          }

          else -> {
            method.returns(javaTypeName(function.returnType?.resolve(), typeParams))
            method.addStatement("return \$L", call)
          }
        }
        worldMethods += method.build()
      }
    }

    val world =
      TypeSpec.classBuilder(javaName)
        .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
        .addField(FieldSpec.builder(ownerType, "scope", Modifier.PRIVATE, Modifier.FINAL).build())
        .addMethod(
          MethodSpec.constructorBuilder()
            .addModifiers(Modifier.PUBLIC)
            .addParameter(ownerType, "scope")
            .addStatement("this.\$N = \$N", "scope", "scope")
            .build()
        )
        .addMethods(worldMethods)
        .addTypes(
          handles.map { alias ->
            TypeSpec.classBuilder(alias.javaName)
              .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
              .addField(
                FieldSpec.builder(ownerType, "scope", Modifier.PRIVATE, Modifier.FINAL).build()
              )
              .addField(
                FieldSpec.builder(
                    javaTypeName(alias.targetType, typeParams),
                    "receiver",
                    Modifier.PRIVATE,
                    Modifier.FINAL,
                  )
                  .build()
              )
              .addMethod(
                MethodSpec.constructorBuilder()
                  .addModifiers(Modifier.PUBLIC)
                  .addParameter(ownerType, "scope")
                  .addParameter(javaTypeName(alias.targetType, typeParams), "receiver")
                  .addStatement("this.\$N = \$N", "scope", "scope")
                  .addStatement("this.\$N = \$N", "receiver", "receiver")
                  .build()
              )
              .addMethods(handleMethods.getValue(alias.name))
              .build()
          }
        )
        .build()

    val javaFile =
      JavaFile.builder(javaPackage, world)
        .addFileComment("Generated by PeroxiCore KSP. Do not edit.")
        .skipJavaLangImports(true)
        .build()
    writeJava(javaPackage, javaName, javaFile, hierarchyFiles(template))
    logger.info("Generated Java facade $javaPackage.$javaName")
  }

  private fun callCode(
    name: String,
    params: List<String>,
    withReceiver: Boolean,
  ): CodeBlock {
    val builder = CodeBlock.builder()
    builder.add("this.\$N.\$N(", "scope", name)
    var first = true
    if (withReceiver) {
      builder.add("this.receiver")
      first = false
    }
    params.forEach { param ->
      if (!first) builder.add(", ")
      builder.add("\$N", param)
      first = false
    }
    builder.add(")")
    return builder.build()
  }

  // ---------------------------------------------------------------------------------------------
  // Symbols
  // ---------------------------------------------------------------------------------------------

  private fun generatedName(template: KSClassDeclaration): String =
    stringArg(template, "name").ifEmpty {
      template.simpleName.asString().removeSuffix("Template")
    }

  private fun generatedFqn(template: KSClassDeclaration): String {
    val pkg = stringArg(template, "targetPackage")
    if (pkg.isEmpty()) error("@ApiTemplate.targetPackage is required")
    return "$pkg.${generatedName(template)}"
  }

  /**
   * Templates may declare a single "Self" type parameter to refer to the generated API (for example
   * Promise<Self, ...>). The generated interface extends the template with itself.
   */
  private fun selfTypeParameters(
    template: KSClassDeclaration,
    targetName: String,
  ): Map<String, String> =
    template.typeParameters
      .filter { it.name.asString() == "Self" }
      .associate { it.name.asString() to targetName }

  private fun annotation(
    symbol: KSAnnotated,
    fqName: String,
  ): KSAnnotation? =
    symbol.annotations.firstOrNull {
      it.annotationType.resolve().declaration.qualifiedName?.asString() == fqName
    }

  private fun KSAnnotated.hasAnnotation(fqName: String) = annotation(this, fqName) != null

  private fun stringArg(
    symbol: KSAnnotated,
    name: String,
  ): String {
    val value =
      annotation(symbol, Annotations.ApiTemplate)
        ?.arguments
        ?.firstOrNull { it.name?.asString() == name }
        ?.value
    return value as? String ?: ""
  }

  private fun boolArg(
    symbol: KSAnnotated,
    name: String,
  ): Boolean {
    val value =
      annotation(symbol, Annotations.ApiTemplate)
        ?.arguments
        ?.firstOrNull { it.name?.asString() == name }
        ?.value
    return value as? Boolean ?: false
  }

  private fun stringArgs(
    symbol: KSAnnotated,
    name: String,
  ): List<String> = annotationStringArgs(symbol, Annotations.ApiTemplate, name)

  private fun annotationStringArgs(
    symbol: KSAnnotated,
    annotationFqName: String,
    name: String,
  ): List<String> {
    val value =
      annotation(symbol, annotationFqName)
        ?.arguments
        ?.firstOrNull { it.name?.asString() == name }
        ?.value
    return when (value) {
      is List<*> -> value.mapNotNull { it as? String }
      is Array<*> -> value.mapNotNull { it as? String }
      is String -> listOf(value)
      else -> emptyList()
    }
  }

  private data class AliasInfo(
    val name: String,
    val fqn: String,
    val aliasFqn: String,
    val kotlinType: String,
    val targetType: KSType,
    val actionable: Boolean,
    val javaName: String,
  )

  private fun allAliases(template: KSClassDeclaration): List<AliasInfo> {
    val result = LinkedHashMap<String, AliasInfo>()
    visitHierarchy(template) { declaration ->
      declaration.declarations.filterIsInstance<KSTypeAlias>().forEach { alias ->
        val name = alias.simpleName.asString()
        if (result.containsKey(name)) return@forEach
        val resolved = alias.type.resolve()
        val javaName =
          annotation(alias, Annotations.Actionable)
            ?.arguments
            ?.firstOrNull { it.name?.asString() == "javaName" }
            ?.value as? String ?: ""
        result[name] =
          AliasInfo(
            name = name,
            fqn = resolved.declaration.qualifiedName?.asString() ?: renderType(resolved),
            aliasFqn = alias.qualifiedName?.asString() ?: name,
            kotlinType = renderType(resolved),
            targetType = resolved,
            actionable = alias.hasAnnotation(Annotations.Actionable),
            javaName = javaName,
          )
      }
    }
    return result.values.toList()
  }

  private fun allFunctions(template: KSClassDeclaration): List<KSFunctionDeclaration> {
    val result = LinkedHashMap<String, KSFunctionDeclaration>()
    visitHierarchy(template) { declaration ->
      declaration.declarations.filterIsInstance<KSFunctionDeclaration>().forEach { function ->
        val name = function.simpleName.asString()
        if (name == "<init>" || name == "equals" || name == "hashCode" || name == "toString") {
          return@forEach
        }
        val key = functionKey(function)
        result.putIfAbsent(key, function)
      }
    }
    return result.values.toList()
  }

  private fun functionKey(function: KSFunctionDeclaration): String {
    val receiver = function.extensionReceiver?.resolve()?.let { typeKey(it) } ?: ""
    val params = function.parameters.joinToString(",") { paramKey(it) }
    return "${receiver}:${function.simpleName.asString()}:$params"
  }

  private fun paramKey(param: KSValueParameter): String {
    val type = param.type.resolve()
    return "${typeKey(type)}${if (param.hasDefault) "=default" else ""}"
  }

  private fun typeKey(type: KSType): String {
    val declaration = type.declaration
    val base = declaration.qualifiedName?.asString() ?: declaration.simpleName.asString()
    val args =
      if (type.arguments.isEmpty()) ""
      else
        type.arguments.joinToString(",", "<", ">") { arg ->
          arg.type?.resolve()?.let { typeKey(it) } ?: "*"
        }
    return base + args + if (type.isMarkedNullable) "?" else ""
  }

  private fun hierarchyFiles(template: KSClassDeclaration): List<KSFile> {
    val files = mutableListOf<KSFile>()
    visitHierarchy(template) { declaration ->
      declaration.containingFile?.let {
        if (it !in files) files += it
      }
    }
    return files
  }

  private fun visitHierarchy(
    root: KSClassDeclaration,
    action: (KSClassDeclaration) -> Unit,
  ) {
    val visited = mutableSetOf<String>()
    fun visit(declaration: KSClassDeclaration) {
      val fqn = declaration.qualifiedName?.asString() ?: return
      if (!visited.add(fqn)) return
      action(declaration)
      declaration.superTypes.forEach { ref ->
        val parent = runCatching { ref.resolve().declaration as? KSClassDeclaration }.getOrNull()
        if (parent != null) visit(parent)
      }
    }
    visit(root)
  }

  private fun KSType.actionableAlias(aliases: List<AliasInfo>): AliasInfo? {
    val declaration = declaration
    val simple = declaration.simpleName.asString()
    val qn = declaration.qualifiedName?.asString()
    return aliases.firstOrNull {
      it.actionable && (it.name == simple || it.fqn == qn || it.aliasFqn == qn)
    }
  }

  // ---------------------------------------------------------------------------------------------
  // Type rendering
  // ---------------------------------------------------------------------------------------------

  private fun renderKotlinType(
    type: KSTypeReference?,
    typeParams: Map<String, String> = emptyMap(),
  ): String {
    if (type == null) return "Unit"
    val resolved = runCatching { type.resolve() }.getOrNull() ?: return "Any"
    return renderType(resolved).substituteTypeParams(typeParams).let {
      if (it == "kotlin.Unit") "Unit" else it
    }
  }

  private fun simpleKotlinName(qn: String): String =
    when (qn) {
      "kotlin.Int" -> "Int"
      "kotlin.Float" -> "Float"
      "kotlin.Double" -> "Double"
      "kotlin.Long" -> "Long"
      "kotlin.Short" -> "Short"
      "kotlin.Byte" -> "Byte"
      "kotlin.Char" -> "Char"
      "kotlin.Boolean" -> "Boolean"
      "kotlin.String" -> "String"
      "kotlin.Any" -> "Any"
      "kotlin.Unit" -> "Unit"
      "kotlin.Pair" -> "Pair"
      "kotlin.Triple" -> "Triple"
      "kotlin.collections.List",
      "kotlin.collections.MutableList" -> "List"
      "kotlin.collections.Set",
      "kotlin.collections.MutableSet" -> "Set"
      "kotlin.collections.Map",
      "kotlin.collections.MutableMap" -> "Map"
      "kotlin.collections.Collection",
      "kotlin.collections.MutableCollection" -> "Collection"
      "kotlin.collections.Iterable",
      "kotlin.collections.MutableIterable" -> "Iterable"
      "kotlin.ranges.IntRange" -> "IntRange"
      "kotlin.ranges.LongRange" -> "LongRange"
      else -> if (qn.startsWith("kotlin.Function")) qn.substringAfterLast('.') else qn
    }

  private fun String.substituteTypeParams(typeParams: Map<String, String>): String {
    var result = this
    typeParams.forEach { (name, replacement) ->
      result = result.replace(Regex("\\b${Regex.escape(name)}\\b"), replacement)
    }
    return result
  }

  private fun renderType(type: KSType): String {
    val declaration = type.declaration
    val base =
      when (declaration) {
        is KSTypeParameter -> declaration.name.asString()
        is KSTypeAlias -> declaration.simpleName.asString()
        else ->
          declaration.qualifiedName?.asString()?.let(::simpleKotlinName)
            ?: declaration.simpleName.asString()
      }
    val args =
      if (type.arguments.isEmpty()) ""
      else
        type.arguments.joinToString(", ", "<", ">") { arg ->
          arg.type?.resolve()?.let { renderType(it) } ?: "*"
        }
    return base + args + if (type.isMarkedNullable) "?" else ""
  }

  private fun javaTypeName(
    type: KSType?,
    typeParams: Map<String, String> = emptyMap(),
    boxed: Boolean = false,
  ): TypeName {
    if (type == null) return TypeName.VOID
    val declaration = type.declaration
    if (declaration is KSTypeAlias) {
      return javaTypeName(declaration.type.resolve(), typeParams, boxed)
    }
    if (declaration is KSTypeParameter) {
      val mapped = typeParams[declaration.name.asString()]
      return if (mapped != null) ClassName.bestGuess(mapped) else ClassName.OBJECT
    }
    val qn = declaration.qualifiedName?.asString()
    val primitive =
      when (qn) {
        "kotlin.Int" -> TypeName.INT
        "kotlin.Float" -> TypeName.FLOAT
        "kotlin.Double" -> TypeName.DOUBLE
        "kotlin.Long" -> TypeName.LONG
        "kotlin.Short" -> TypeName.SHORT
        "kotlin.Byte" -> TypeName.BYTE
        "kotlin.Char" -> TypeName.CHAR
        "kotlin.Boolean" -> TypeName.BOOLEAN
        else -> null
      }
    if (primitive != null) {
      return if (boxed || type.isMarkedNullable) primitive.box() else primitive
    }
    if (qn == "kotlin.Unit") {
      return if (boxed) ClassName.get("kotlin", "Unit") else TypeName.VOID
    }
    val args =
      type.arguments.mapNotNull { argument ->
        argument.type?.resolve()?.let { javaTypeName(it, typeParams, boxed = true) }
      }
    val raw: TypeName =
      when (qn) {
        "kotlin.String" -> ClassName.get("java.lang", "String")
        "kotlin.Any" -> ClassName.OBJECT
        "kotlin.collections.List",
        "kotlin.collections.MutableList" -> ClassName.get("java.util", "List")
        "kotlin.collections.Set",
        "kotlin.collections.MutableSet" -> ClassName.get("java.util", "Set")
        "kotlin.collections.Map",
        "kotlin.collections.MutableMap" -> ClassName.get("java.util", "Map")
        "kotlin.collections.Collection",
        "kotlin.collections.MutableCollection" -> ClassName.get("java.util", "Collection")
        "kotlin.collections.Iterable",
        "kotlin.collections.MutableIterable" -> ClassName.get("java.lang", "Iterable")
        else -> {
          if (qn != null && qn.startsWith("kotlin.Function")) {
            ClassName.get("kotlin.jvm.functions", qn.substringAfterLast('.'))
          } else {
            ClassName.bestGuess(qn ?: declaration.simpleName.asString())
          }
        }
      }
    return if (args.isEmpty()) raw
    else ParameterizedTypeName.get(raw as ClassName, *args.toTypedArray())
  }

  private fun KSFunctionDeclaration.paramsKotlin(
    typeParams: Map<String, String>,
    defaults: List<String> = emptyList(),
  ): String =
    parameters
      .mapIndexed { index, parameter ->
        val name = parameter.name?.asString() ?: "arg"
        val default = defaults.getOrNull(index)?.takeIf { it.isNotEmpty() }
        buildString {
          append(name)
          append(": ")
          append(renderKotlinType(parameter.type, typeParams))
          if (default != null) {
            append(" = ")
            append(default)
          }
        }
      }
      .joinToString(", ")

  private fun KSFunctionDeclaration.argNames(): String =
    parameters.joinToString(", ") { it.name?.asString() ?: "arg" }

  private fun KSFunctionDeclaration.returnsUnit(): Boolean =
    returnType?.resolve()?.declaration?.qualifiedName?.asString() == "kotlin.Unit"

  // ---------------------------------------------------------------------------------------------
  // Output
  // ---------------------------------------------------------------------------------------------

  private fun writeKotlin(
    packageName: String,
    fileName: String,
    text: String,
    files: List<KSFile>,
  ) {
    val dependencies =
      if (files.isEmpty()) Dependencies(false) else Dependencies(false, *files.toTypedArray())
    codeGenerator.createNewFile(dependencies, packageName, fileName).bufferedWriter().use {
      it.write(text)
    }
  }

  private fun writeJava(
    packageName: String,
    fileName: String,
    javaFile: JavaFile,
    files: List<KSFile>,
  ) {
    val dependencies =
      if (files.isEmpty()) Dependencies(false) else Dependencies(false, *files.toTypedArray())
    codeGenerator.createNewFile(dependencies, packageName, fileName, "java").bufferedWriter().use {
      javaFile.writeTo(it)
    }
  }

  /** Writes a file under the KSP generated resources root; [path] is the full relative file name. */
  private fun writeResource(
    path: String,
    text: String,
    dependencies: Dependencies,
  ) {
    codeGenerator.createNewFileByPath(dependencies, path, "").bufferedWriter().use { it.write(text) }
  }

  @AutoService(SymbolProcessorProvider::class)
  class Provider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment) =
      TemplateApiProcessor(environment.codeGenerator, environment.logger)
  }
}

private object Annotations {
  const val ApiTemplate = "peroxicore.annotations.ApiTemplate"
  const val Actionable = "peroxicore.annotations.Actionable"
  const val ActionEnd = "peroxicore.annotations.ActionEnd"
  const val ToAction = "peroxicore.annotations.ToAction"
  const val ApiDoc = "peroxicore.annotations.ApiDoc"
  const val TemplateDoc = "peroxicore.annotations.TemplateDoc"
}
