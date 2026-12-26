package com.maxmauroner.zenguard

/**
 * Holds active intent sessions: which app was granted how much time.
 *
 * Times are monotonic elapsed-realtime milliseconds, so a wall-clock change
 * cannot stretch or shrink a session. The tracker keeps no clock of its own
 * and can be unit tested; every entry point takes the current time explicitly.
 */
internal class IntentSessionTracker(
  /** New end of a visit from the given rule revision that a stricter rule kept running, or null. */
  private val shortenedEnd: (packageName: String, revision: Int) -> Long? = { _, _ -> null },
) {
  private sealed interface Visit {
    data object Timed : Visit
    data object AwaitingVideo : Visit
    data class Watching(val video: YouTubeVideoIdentity) : Visit
  }

  private data class Session(val expiresAt: Long, val visit: Visit, val revision: Int)

  private val sessions = mutableMapOf<String, Session>()

  /** Grants [packageName] a visit of [durationMinutes] from [nowElapsedMs]. */
  fun grant(packageName: String, durationMinutes: Int, nowElapsedMs: Long, watchOneVideo: Boolean = false) {
    require(durationMinutes in 1..IntentAppStore.MAX_SESSION_MINUTES) {
      "An intent visit must be between 1 and ${IntentAppStore.MAX_SESSION_MINUTES} minutes"
    }
    grantUntil(packageName, nowElapsedMs + durationMinutes * 60_000L, watchOneVideo)
  }

  private fun current(packageName: String): Session? {
    val session = sessions[packageName] ?: return null
    val revision = AppPolicies.visitRevision(packageName)
    if (session.revision == revision) return session
    val end = shortenedEnd(packageName, session.revision) ?: return null
    return session.copy(expiresAt = minOf(session.expiresAt, end), revision = revision).also { sessions[packageName] = it }
  }

  fun deadline(packageName: String): Long? = current(packageName)?.expiresAt

  fun grantUntil(packageName: String, expiresAt: Long, watchOneVideo: Boolean = false, revision: Int = AppPolicies.visitRevision(packageName)) {
    val visit = if (watchOneVideo) Visit.AwaitingVideo else Visit.Timed
    sessions[packageName] = Session(expiresAt, visit, revision)
  }

  /** True while [packageName] still has time left on its granted session. */
  fun isActive(packageName: String, nowElapsedMs: Long): Boolean {
    return (deadline(packageName) ?: return false) > nowElapsedMs
  }

  /** Milliseconds left on [packageName]'s session, or zero. */
  fun remainingMs(packageName: String, nowElapsedMs: Long): Long =
    ((deadline(packageName) ?: 0L) - nowElapsedMs).coerceAtLeast(0L)

  fun isWatchingOneVideo(packageName: String, nowElapsedMs: Long): Boolean =
    isActive(packageName, nowElapsedMs) && sessions[packageName]?.visit != Visit.Timed

  fun startsSecondVideo(packageName: String, video: YouTubeVideoIdentity): Boolean {
    val session = current(packageName) ?: return false
    return when (val visit = session.visit) {
      Visit.Timed -> false
      Visit.AwaitingVideo -> {
        sessions[packageName] = session.copy(visit = Visit.Watching(video))
        false
      }
      is Visit.Watching -> {
        if (video.differsFrom(visit.video)) return true
        val enriched = visit.video.withDetailsFrom(video)
        if (enriched != visit.video) sessions[packageName] = session.copy(visit = Visit.Watching(enriched))
        false
      }
    }
  }

  /** Ends [packageName]'s session without recording downtime. Returns true when one was active. */
  fun end(packageName: String): Boolean = sessions.remove(packageName) != null

  /** Drops all sessions, for when the guard is switched off. */
  fun reset() {
    sessions.clear()
  }
}
