package peroxicore.util

import kotlinx.datetime.*

/**
 * In-memory ring buffer of the most recent log events, backing the in-game log viewer.
 *
 * [peroxicore.PeroxiCore]'s logger feeds it from its appender, so everything that reaches arc's
 * log — the game's own messages included — shows up. The buffer is bounded so a chatty session
 * cannot grow without limit, and [version] lets the UI poll for changes instead of diffing lists.
 */
object DebugLog {
  /** Maximum number of retained events. */
  const val capacity = 500

  private val lock = Any()
  private val events = ArrayDeque<DebugLogLine>()

  /** Bumped on every change; compare against it to know when a UI rebuild is needed. */
  @Volatile
  var version: Int = 0
    private set

  /** Appends the already-formatted [text] of [event], dropping the oldest line when full. */
  fun record(event: LogEvent, text: String) {
    synchronized(lock) {
      if (events.size >= capacity) events.removeFirst()
      events.addLast(DebugLogLine(event.level, text, event.time))
      version++
    }
  }

  /** Copy of the retained lines, oldest first. */
  fun snapshot(): List<DebugLogLine> = synchronized(lock) { events.toList() }

  fun clear() {
    synchronized(lock) {
      events.clear()
      version++
    }
  }
}

/** One captured line: level, already-formatted text and its timestamp. */
class DebugLogLine(
  val level: LogLevel,
  val text: String,
  val time: LocalDateTime,
) {
  /** `HH:mm:ss`, enough for a debug viewer. */
  val timeText: String =
    buildString {
      append(time.hour.toString().padStart(2, '0'))
      append(':')
      append(time.minute.toString().padStart(2, '0'))
      append(':')
      append(time.second.toString().padStart(2, '0'))
    }
}
