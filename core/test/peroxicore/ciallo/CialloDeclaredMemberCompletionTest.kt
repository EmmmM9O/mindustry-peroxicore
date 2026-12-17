package peroxicore.ciallo

import kotlin.test.*

/**
 * Type-directed completion for `@x.` where `@x` is only declared in the buffer.
 *
 * The interpreter never ran, so `@x` is absent from the environment; the completer instead infers
 * the type of the expression assigned by `@x local|mount|set …` and expands that type's members.
 */
class CialloDeclaredMemberCompletionTest {
  private fun complete(source: String, cursor: Int = source.length): List<String> =
    CialloEditorCompleter(CialloEnvironment(output = { }))
      .complete(source, cursor)
      .map { it.label }

  @Test
  fun intDeclarationOffersNumericMembers() {
    val names = complete("@n local 3\n@n.")
    assertTrue("@n.add" in names, names.toString())
    assertTrue("@n.toFloat" in names, names.toString())
    // A string-only member must not appear on an Int.
    assertTrue("@n.upper" !in names, names.toString())
  }

  @Test
  fun stringDeclarationOffersTextMembers() {
    val names = complete("@s local \"hi\"\n@s.")
    assertTrue("@s.upper" in names, names.toString())
    assertTrue("@s.startsWith" in names, names.toString())
    // A numeric-only member must not appear on a String.
    assertTrue("@s.negate" !in names, names.toString())
  }

  @Test
  fun arrayDeclarationOffersCollectionMembers() {
    val names = complete("@a local [1, 2]\n@a.")
    assertTrue("@a.size" in names, names.toString())
    assertTrue("@a.map" in names, names.toString())
  }

  @Test
  fun timeDeclarationOffersTimeMembers() {
    val names = complete("@t local 5s\n@t.")
    assertTrue("@t.millis" in names, names.toString())
    assertTrue("@t.seconds" in names, names.toString())
  }

  @Test
  fun booleanDeclarationOffersBoolMembers() {
    val names = complete("@b local true\n@b.")
    assertTrue("@b.not" in names, names.toString())
  }

  @Test
  fun mountWorksTheSameAsLocal() {
    val names = complete("@n mount 42\n@n.")
    assertTrue("@n.add" in names, names.toString())
  }

  @Test
  fun setChangesTheDeclaredType() {
    // The last assignment wins, matching top-to-bottom execution.
    val names = complete("@v local 1\n@v set \"text\"\n@v.")
    assertTrue("@v.upper" in names, names.toString())
    assertTrue("@v.negate" !in names, names.toString())
  }

  @Test
  fun unknownTypeFallsBackToTheFreeNameList() {
    val names = complete("@x local something\n@x.")
    // No members can be inferred, but the completion itself must not throw.
    assertNotNull(names)
  }

  @Test
  fun memberPrefixFiltersByType() {
    val names = complete("@n local 3\n@n.to")
    assertTrue("@n.toFloat" in names, names.toString())
    assertTrue("@n.toInt" in names, names.toString())
    // `toString` is on most types, so it is allowed; `toUpper` is not a numeric member.
    assertTrue("@n.upper" !in names, names.toString())
  }

  @Test
  fun declarationDetailShowsTheType() {
    val source = "@n local 3\n@n"
    val completion =
      CialloEditorCompleter(CialloEnvironment(output = { }))
        .complete(source, source.length)
        .single { it.label == "@n" }
    assertEquals("int", completion.detail)
  }

  @Test
  fun receiverAssignmentDeclaresTheTarget() {
    assertTrue(complete("3 localTo @n\n@n").any { it == "@n" }, "")
    val names = complete("3 localTo @n\n@n.")
    assertTrue("@n.add" in names, names.toString())
    assertTrue("@n.upper" !in names, names.toString())
  }

  @Test
  fun mountToAndSetToWorkTheSameWay() {
    assertTrue("@s.upper" in complete("\"hi\" mountTo @s\n@s.").toString(), "")
    assertTrue("@s.upper" in complete("\"hi\" setTo @s\n@s.").toString(), "")
  }

  @Test
  fun dottedReceiverAssignmentDeclaresTheTarget() {
    val names = complete("3.mountTo(@n)\n@n.")
    assertTrue("@n.add" in names, names.toString())
  }
}
