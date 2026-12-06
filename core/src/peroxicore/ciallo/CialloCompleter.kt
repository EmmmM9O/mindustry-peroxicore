package peroxicore.ciallo

import org.jline.reader.*

/**
 * The console's jline completer for Ciallo.
 *
 * All the vocabulary lives in [CialloCandidates], so this class only adapts it to jline's API.
 * It is deliberately tiny because the Android embed artifact excludes `CialloCompleter*.class`.
 */
internal class CialloCompleter(
  environment: CialloEnvironment,
  globalScope: CialloScope,
) : Completer {
  private val candidates = CialloCandidates(environment, globalScope)

  override fun complete(reader: LineReader, line: ParsedLine, out: MutableList<Candidate>) {
    for (candidate in candidates.forWord(line.word())) {
      out += Candidate(candidate.text)
    }
  }

  /** The plain candidate texts, for tests and callers that do not need kinds. */
  fun candidatesFor(word: String): List<String> = candidates.forWord(word).map { it.text }

  /** Candidates with their metadata. */
  fun candidatesDetail(word: String): List<CialloCandidate> = candidates.forWord(word)
}
