package com.maxmauroner.zenguard

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject

/** One intent-gated app: a fixed visit length plus downtime between visits. */
internal data class IntentRule(val sessionMinutes: Int, val cooldownMinutes: Int)

/**
 * Apps that always open with an intent question: confirming starts one timed
 * visit of the app's fixed length. Returning inside the visit resumes it
 * without asking again.
 *
 * Each app also carries a downtime in minutes: the quiet gap after a visit
 * ends before the next one can be asked for. While the downtime runs, opening
 * the app only shows when it opens again.
 *
 * Only deadlines survive service restarts. Media metadata stays in memory.
 */
internal class IntentAppStore(private val context: Context) {
  private val preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
  private val storedIntents = StoredJsonObject(preferences, KEY_INTENTS, "timed visits")
  private val storedLastEnds = StoredJsonObject(preferences, KEY_LAST_ENDS, "visit ends")

  /** Package name to its intent rule. Entries in the old shape are skipped. */
  fun legacyRules() = storedIntents.readOrNull()?.let(::parseIntents).orEmpty()
  fun enforcedIntents(): Map<String, IntentRule> = AppPolicies.effective(legacyRules(), AppPolicy::visit)

  fun intentsOrThrow(): Map<String, IntentRule> = AppPolicies.effective(parseIntents(storedIntents.read()), AppPolicy::visit)

  private fun parseIntents(raw: JSONObject): Map<String, IntentRule> =
    raw.keys().asSequence().mapNotNull { packageName ->
      val entry = raw.optJSONObject(packageName) ?: return@mapNotNull null
      val session = entry.optInt(KEY_SESSION, 0)
      val cooldown = entry.optInt(KEY_COOLDOWN, -1)
      if (session !in 1..MAX_SESSION_MINUTES || cooldown !in 0..MAX_COOLDOWN_MINUTES) return@mapNotNull null
      packageName to IntentRule(session, cooldown)
    }.toMap()

  fun setIntent(packageName: String, sessionMinutes: Int, cooldownMinutes: Int) {
    require(sessionMinutes in 1..MAX_SESSION_MINUTES) { "A visit must be between 1 and $MAX_SESSION_MINUTES minutes" }
    require(cooldownMinutes in 0..MAX_COOLDOWN_MINUTES) { "Downtime must be between 0 and $MAX_COOLDOWN_MINUTES minutes" }
    val raw = storedIntents.read()
    raw.put(packageName, JSONObject().put(KEY_SESSION, sessionMinutes).put(KEY_COOLDOWN, cooldownMinutes))
    check(preferences.edit().putString(KEY_INTENTS, raw.toString()).commit()) { "Could not save the timed visit" }
    AppLimitStore(context).clearPendingGuidedVisit(packageName)
  }

  fun removeIntent(packageName: String) {
    AppLimitStore(context).clearPendingGuidedVisit(packageName)
    val raw = storedIntents.read()
    if (raw.remove(packageName) == null) return
    preferences.edit().remove("visit_$packageName").putString(KEY_INTENTS, raw.toString()).apply()
    val ends = storedLastEnds.readOrNull() ?: return
    if (ends.remove(packageName) != null) preferences.edit().putString(KEY_LAST_ENDS, ends.toString()).apply()
  }

  private val boot: Int get() = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

  fun cancelGrant(packageName: String) {
    preferences.edit().remove("visit_$packageName").apply()
  }

  fun saveGrant(packageName: String, endElapsed: Long, endWall: Long, video: Boolean, revision: Int = AppPolicies.visitRevision(packageName)): Boolean {
    val value = JSONObject().put("boot", boot).put("elapsed", endElapsed).put("wall", endWall).put("video", video).put("revision", revision)
      .put("length", endElapsed - SystemClock.elapsedRealtime()).put("granted", revision)
    return preferences.edit().putString("visit_$packageName", value.toString()).commit()
  }

  /**
   * Moves a running visit to a stricter rule. It ends [limitMinutes] after its start, or now when
   * that has passed, so the rest that follows is never shortened by the edit.
   */
  fun shortenGrant(name: String, fromRevision: Int, toRevision: Int, limitMinutes: Int) {
    val value = storedGrant(name)?.takeIf { it.optInt("revision", 1) == fromRevision } ?: return
    val now = SystemClock.elapsedRealtime()
    val remaining = if (isThisBoot(value)) value.optLong("elapsed") - now else value.optLong("wall") - System.currentTimeMillis()
    // Earlier versions saved no length. Such a visit gets at most the new limit from now.
    val length = value.optLong("length", remaining)
    val cut = (length - limitMinutes * 60_000L).coerceIn(0L, remaining.coerceAtLeast(0L))
    value.put("boot", boot).put("elapsed", now + remaining - cut).put("wall", value.optLong("wall") - cut)
      .put("length", length - cut).put("granted", value.optInt("granted", fromRevision)).put("revision", toRevision)
    preferences.edit().putString("visit_$name", value.toString()).commit()
  }

  /** The new end of a visit granted at or before [sessionRevision] that a stricter rule kept running. */
  fun shortenedEnd(name: String, sessionRevision: Int): Long? =
    currentGrant(name)?.takeIf { it.optInt("granted", Int.MAX_VALUE) <= sessionRevision }?.optLong("elapsed")

  private fun isThisBoot(grant: JSONObject) = boot >= 0 && grant.optInt("boot", -1) == boot

  private fun storedGrant(name: String): JSONObject? =
    StoredJsonObject(preferences, "visit_$name", "visit deadline").readOrNull()?.takeIf { it.has("wall") }

  private fun currentGrant(name: String): JSONObject? =
    storedGrant(name)?.takeIf { it.optInt("revision", 1) == AppPolicies.visitRevision(name) }

  fun visitEnd(name: String, wall: Long): Long? {
    val value = currentGrant(name) ?: return null
    return if (isThisBoot(value)) wall + value.optLong("elapsed") - SystemClock.elapsedRealtime()
    else value.optLong("wall")
  }

  fun restoreGrants(tracker: IntentSessionTracker, elapsed: Long, wall: Long) {
    for ((name, rule) in enforcedIntents()) {
      val value = currentGrant(name) ?: continue
      val remaining = if (isThisBoot(value)) value.optLong("elapsed") - elapsed
        else value.optLong("wall") - wall
      if (remaining <= 0 || value.optBoolean("video")) {
        recordSessionEnd(name, wall + minOf(0L, remaining), elapsed + minOf(0L, remaining))
      } else {
        tracker.grantUntil(name, elapsed + minOf(remaining, rule.sessionMinutes * 60_000L), revision = value.optInt("revision", 1))
      }
    }
  }

  /** Remembers when a visit for [packageName] ended, starting its downtime. */
  fun recordSessionEnd(packageName: String, nowWallMs: Long, elapsed: Long = android.os.SystemClock.elapsedRealtime()) {
    val ends = storedLastEnds.readOrNull() ?: JSONObject()
    ends.put(packageName, endRecord(nowWallMs, elapsed))
    preferences.edit().remove("visit_$packageName").putString(KEY_LAST_ENDS, ends.toString()).apply()
  }

  private fun endRecord(wall: Long, elapsed: Long) =
    JSONObject().put("wall", wall).put("elapsed", elapsed).put("boot", boot)

  /** Milliseconds until [packageName] can be asked for again, or zero. */
  fun cooldownRemainingMs(packageName: String, nowWallMs: Long, elapsed: Long = android.os.SystemClock.elapsedRealtime()): Long {
    val cooldownMs = (enforcedIntents()[packageName]?.cooldownMinutes ?: return 0) * 60_000L
    if (cooldownMs <= 0L) return 0L
    val ends = storedLastEnds.readOrNull() ?: return 0L
    val record = ends.optJSONObject(packageName)
    val age = if (boot >= 0 && record?.optInt("boot", -1) == boot && record.has("elapsed")) {
      elapsed - record.getLong("elapsed")
    } else {
      // Old records contain just a wall timestamp. Anchor once on the current boot.
      val wall = record?.optLong("wall") ?: ends.optLong(packageName)
      if (wall <= 0L) return 0L
      val since = (nowWallMs - wall).coerceAtLeast(0L)
      if (boot >= 0) {
        ends.put(packageName, endRecord(wall, elapsed - since))
        preferences.edit().putString(KEY_LAST_ENDS, ends.toString()).apply()
      }
      since
    }
    return cooldownMs - age.coerceIn(0L, cooldownMs)
  }

  fun clearUsage(names: Set<String>) {
    storedLastEnds.removePackages(names)
    val edit = preferences.edit()
    names.forEach { edit.remove("visit_$it") }
    edit.apply()
  }

  companion object {
    const val MAX_SESSION_MINUTES = 60
    const val MAX_COOLDOWN_MINUTES = 180
    private const val FILE_NAME = "zen_guard_intent_apps"
    private const val KEY_INTENTS = "intents"
    private const val KEY_SESSION = "session"
    private const val KEY_COOLDOWN = "cooldown"
    private const val KEY_LAST_ENDS = "last_ends"
  }
}
