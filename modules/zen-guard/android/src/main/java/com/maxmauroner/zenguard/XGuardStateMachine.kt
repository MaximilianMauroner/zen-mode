package com.maxmauroner.zenguard

internal enum class XSurface { HOME, POST, VIDEO, OTHER, UNKNOWN }
internal enum class XAction { NONE, HOME_BREAK, HOME_UNAVAILABLE, LEAVE_VIDEO }
internal data class XVideoScrollSignal(
  val sourceIsPager: Boolean,
  val sourceOwnedByPager: Boolean,
  val scrollY: Int,
  val fromIndex: Int,
  val toIndex: Int,
)

/** Converts only a pager-owned, forward scroll into a policy transition. */
internal object XVideoAdvanceDetector {
  fun isAdvance(signal: XVideoScrollSignal): Boolean {
    if (!signal.sourceOwnedByPager) return false
    val indexedAdvance = signal.fromIndex >= 0 && signal.toIndex > signal.fromIndex
    return indexedAdvance || (signal.sourceIsPager && signal.scrollY > 0)
  }
}

internal data class XSettings(
  val allScreens: Boolean = false,
  val homeEnabled: Boolean = true,
  val videosEnabled: Boolean = true,
  val homeAllowanceMs: Long = 300_000L,
  val homeLockoutMs: Long = 3_600_000L,
)

/** The all-screen timer runs independently of the optional video pager action. */
internal class XGuardStateMachine {
  private var homeElapsedMs = 0L
  private var lastHomeAt: Long? = null
  private var homeBlockedUntil: Long? = null
  private var homeLockoutState = HomeFeedLockoutState.NONE
  private var unknownLockoutSinceMs: Long? = null
  private var homeObservationRequired = false
  private var storageUnavailable = false
  private var lastVideoExitAt: Long? = null
  /** When counting last stopped. A rest as long as a break gives the allowance back. */
  private var restingSinceMs: Long? = null
  private var restMs = XSettings().homeLockoutMs

  fun next(surface: XSurface, nowMs: Long, settings: XSettings, videoPagerAdvanced: Boolean = false): XAction {
    val now = nowMs.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
    restMs = settings.homeLockoutMs
    normalizeExpiredLockout(now)
    normalizeRest(now)

    val counts = settings.allScreens || surface == XSurface.HOME
    if (!counts && surface == XSurface.UNKNOWN) {
      pause(now, settings)
      homeObservationRequired = true
      return XAction.NONE
    }
    if (!settings.homeEnabled) {
      resetHomeSession()
      homeBlockedUntil = null
      homeLockoutState = HomeFeedLockoutState.NONE
      unknownLockoutSinceMs = null
      homeObservationRequired = false
    } else if (!counts) {
      // Leaving Home pauses the allowance. Hopping out and back does not refill it.
      pause(now, settings)
      if (!storageUnavailable) homeObservationRequired = false
    }
    if (surface != XSurface.VIDEO && surface != XSurface.UNKNOWN) lastVideoExitAt = null
    if (counts && settings.homeEnabled) {
      if (storageUnavailable) return XAction.HOME_UNAVAILABLE
      if (homeLockoutState == HomeFeedLockoutState.UNKNOWN) {
        val unknownSince = unknownLockoutSinceMs
        val lockoutElapsed = unknownSince?.let { elapsedMsSince(now, it) } ?: 0L
        if (unknownSince == null || lockoutElapsed < settings.homeLockoutMs.coerceAtLeast(0L)) {
          return XAction.HOME_UNAVAILABLE
        }
        // We waited a complete fresh-boot lockout interval without trusting wall time.
        homeLockoutState = HomeFeedLockoutState.NONE
        unknownLockoutSinceMs = null
        resetHomeSession()
        homeObservationRequired = true
      }
      val blockedUntil = homeBlockedUntil
      if (blockedUntil != null) {
        if (now < blockedUntil) return XAction.HOME_BREAK
        normalizeExpiredLockout(now)
      }
      // A reconnect or unverifiable root gap never contributes its whole gap to X usage.
      val chargedMs = if (homeObservationRequired) 0L else chargeHomeTime(now)
      homeObservationRequired = false
      lastHomeAt = now
      if (homeElapsedMs >= settings.homeAllowanceMs.coerceAtLeast(0L)) {
        beginLockout(now, settings, chargedMs)
        return XAction.HOME_BREAK
      }
    }
    if (surface == XSurface.VIDEO && settings.videosEnabled && videoPagerAdvanced) {
      if (lastVideoExitAt?.let { elapsedMsSince(now, it) < 900L } == true) return XAction.NONE
      lastVideoExitAt = now
      return XAction.LEAVE_VIDEO
    }
    return XAction.NONE
  }

  fun pause(nowMs: Long? = null, settings: XSettings? = null) {
    if (storageUnavailable) {
      lastHomeAt = null
      homeObservationRequired = true
      return
    }
    val now = nowMs?.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
    if (settings != null) restMs = settings.homeLockoutMs
    // A finished rest clears the old time before it can be held against a lower allowance.
    if (now != null) normalizeRest(now)
    if (homeLockoutState == HomeFeedLockoutState.NONE && now != null) {
      val chargedMs = chargeHomeTime(now)
      if (settings != null && homeElapsedMs >= settings.homeAllowanceMs.coerceAtLeast(0L)) {
        beginLockout(now, settings, chargedMs)
      }
    }
    lastHomeAt = null
  }

  /** Ends the known interval and marks the following Home visit as requiring fresh evidence. */
  fun markUnverifiableGap(nowMs: Long, settings: XSettings? = null) {
    pause(nowMs, settings)
    homeObservationRequired = true
  }

  fun leaveBlockedSurface() { lastHomeAt = null }

  fun reset() {
    resetHomeSession()
    homeBlockedUntil = null
    homeLockoutState = HomeFeedLockoutState.NONE
    unknownLockoutSinceMs = null
    homeObservationRequired = false
    lastVideoExitAt = null
    restingSinceMs = null
  }

  /**
   * Restores only durable usage and known lockout state. A persisted ACTIVE session is never
   * resumed: without foreground continuity, the next verified Home observation starts a new
   * interval at that observation's monotonic timestamp.
   */
  fun restore(state: HomeFeedRuntimeState, nowMs: Long = state.capturedAtElapsedMs ?: 0L) {
    val normalized = state.normalizedAt(nowMs)
    homeElapsedMs = normalized.usedMs.coerceIn(0L, HOME_FEED_MAX_SAFE_USAGE_MS)
    storageUnavailable = normalized.storageState == HomeFeedStorageState.UNAVAILABLE
    homeLockoutState = normalized.lockoutState
    homeBlockedUntil = if (homeLockoutState == HomeFeedLockoutState.ACTIVE) {
      normalized.blockedUntilElapsedMs
    } else {
      null
    }
    unknownLockoutSinceMs = if (homeLockoutState == HomeFeedLockoutState.UNKNOWN) {
      nowMs.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
    } else {
      null
    }
    homeObservationRequired = storageUnavailable ||
      normalized.usageState == HomeFeedUsageState.ACTIVE ||
      normalized.usageState == HomeFeedUsageState.UNKNOWN ||
      homeLockoutState == HomeFeedLockoutState.UNKNOWN
    // Never restore the active timestamp. This is the core service-gap boundary.
    lastHomeAt = null
    lastVideoExitAt = null
    // When counting stopped is not stored, so the rest starts over.
    restingSinceMs = nowMs.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
  }

  fun markStorageUnavailable() {
    storageUnavailable = true
    homeLockoutState = HomeFeedLockoutState.UNKNOWN
    homeBlockedUntil = null
    unknownLockoutSinceMs = null
    homeObservationRequired = true
    lastHomeAt = null
  }

  /** Starts a new measurable Home interval after storage has accepted a fresh observation. */
  fun recoverStorage(nowMs: Long) {
    homeElapsedMs = 0L
    homeBlockedUntil = null
    homeLockoutState = HomeFeedLockoutState.NONE
    unknownLockoutSinceMs = null
    storageUnavailable = false
    homeObservationRequired = false
    lastHomeAt = nowMs.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
  }

  fun requiresFreshHomeObservation(): Boolean = homeObservationRequired

  /** Snapshot for presentation and persistence; it also normalizes an expired lockout in memory. */
  fun homeRuntimeState(nowMs: Long): HomeFeedRuntimeState {
    val now = nowMs.coerceIn(0L, HOME_FEED_MAX_SAFE_TIMESTAMP_MS)
    normalizeExpiredLockout(now)
    normalizeRest(now)
    val pendingMs = if (
      !storageUnavailable &&
      homeLockoutState == HomeFeedLockoutState.NONE &&
      !homeObservationRequired
    ) {
      lastHomeAt?.let { elapsedMsSince(now, it) } ?: 0L
    } else {
      0L
    }
    val usageState = when {
      storageUnavailable || homeLockoutState == HomeFeedLockoutState.UNKNOWN || homeObservationRequired -> HomeFeedUsageState.UNKNOWN
      lastHomeAt != null && homeLockoutState == HomeFeedLockoutState.NONE -> HomeFeedUsageState.ACTIVE
      else -> HomeFeedUsageState.PAUSED
    }
    return HomeFeedRuntimeState(
      usedMs = saturatingUsageAdd(homeElapsedMs, pendingMs),
      blockedUntilElapsedMs = homeBlockedUntil,
      usageState = usageState,
      lockoutState = homeLockoutState,
      storageState = if (storageUnavailable) HomeFeedStorageState.UNAVAILABLE else HomeFeedStorageState.AVAILABLE,
      capturedAtElapsedMs = now,
    ).normalizedAt(now)
  }

  /** Adds the time since the last observation and returns how much that was. */
  private fun chargeHomeTime(nowMs: Long): Long {
    val chargedMs = lastHomeAt?.let { elapsedMsSince(nowMs, it) } ?: 0L
    homeElapsedMs = saturatingUsageAdd(homeElapsedMs, chargedMs)
    if (lastHomeAt != null) restingSinceMs = nowMs
    return chargedMs
  }

  private fun normalizeRest(nowMs: Long) {
    val since = restingSinceMs ?: return
    if (lastHomeAt != null || storageUnavailable || homeLockoutState != HomeFeedLockoutState.NONE) return
    if (elapsedMsSince(nowMs, since) < restMs) return
    homeElapsedMs = 0L
    restingSinceMs = null
    // Nothing is left to verify, so the full allowance can be shown.
    homeObservationRequired = false
  }

  /**
   * A late callback starts the break when the allowance ran out. Only the [chargedMs] just added can
   * be late: earlier time was allowed then, even if a lower allowance has been set since.
   */
  private fun beginLockout(nowMs: Long, settings: XSettings, chargedMs: Long) {
    val overrun = (homeElapsedMs - settings.homeAllowanceMs).coerceIn(0L, chargedMs)
    homeElapsedMs = settings.homeAllowanceMs
    homeBlockedUntil = saturatingTimestampAdd((nowMs - overrun).coerceAtLeast(0L), settings.homeLockoutMs)
    homeLockoutState = HomeFeedLockoutState.ACTIVE
    unknownLockoutSinceMs = null
    lastHomeAt = null
  }

  private fun normalizeExpiredLockout(nowMs: Long) {
    if (homeLockoutState == HomeFeedLockoutState.ACTIVE && homeBlockedUntil != null && nowMs >= homeBlockedUntil!!) {
      // A completed lockout is a clean new visit boundary. Do not serialize allowance-exhausted
      // usage together with a cleared deadline, or the next Home observation will re-lock.
      homeElapsedMs = 0L
      homeBlockedUntil = null
      homeLockoutState = HomeFeedLockoutState.NONE
      unknownLockoutSinceMs = null
      lastHomeAt = null
      homeObservationRequired = false
    }
    if (homeLockoutState == HomeFeedLockoutState.ACTIVE && homeBlockedUntil == null) {
      homeLockoutState = HomeFeedLockoutState.UNKNOWN
      unknownLockoutSinceMs = nowMs
      homeObservationRequired = true
      lastHomeAt = null
    }
  }

  private fun resetHomeSession() {
    homeElapsedMs = 0L
    lastHomeAt = null
    restingSinceMs = null
  }
}

/** IDs observed in X's Compose accessibility tree. Post text is never a surface signal. */
internal object XDetector {
  fun detect(nodes: List<NodeSignal>): XSurface = when {
    nodes.any { it.viewId == "scaffold_home_tabbed" } -> XSurface.HOME
    nodes.any { it.viewId == "Search" } -> XSurface.OTHER
    nodes.any { it.viewId == "PostDetail" } -> XSurface.POST
    nodes.any { it.viewId == "MainLanding" } -> XSurface.OTHER
    nodes.any { it.viewId == "VideoTab" } -> XSurface.VIDEO
    else -> XSurface.UNKNOWN
  }
}
