package com.maxmauroner.zenguard

import android.view.accessibility.AccessibilityNodeInfo

internal enum class YouTubeSurface { HOME, SHORTS, OTHER, UNKNOWN }

internal data class YouTubeHomeVisit(val startedElapsedMs: Long) {
  val deadlineElapsedMs: Long = startedElapsedMs + 10_000L
}

internal class YouTubeHomePolicy {
  private var visit: YouTubeHomeVisit? = null
  private var results: AccessibilityNodeInfo? = null
  private var hiddenNavigation = false
  private var resultsScrolled = false

  val canRevealNavigation: Boolean
    get() = hiddenNavigation && resultsScrolled

  fun observe(
    surface: YouTubeSurface,
    enabled: Boolean,
    observed: Boolean,
    nowElapsedMs: Long,
    currentResults: AccessibilityNodeInfo? = null,
    resultsScroll: Boolean = false,
  ): YouTubeHomeVisit? {
    if (!enabled || !observed) {
      reset()
      return null
    }
    if (surface == YouTubeSurface.HOME) {
      if (results != null && (results?.windowId != currentResults?.windowId ||
          (hiddenNavigation && results != currentResults))) reset()
      if (results != currentResults) resultsScrolled = false
      results = currentResults
      resultsScrolled = resultsScrolled || resultsScroll
      hiddenNavigation = false
      return visit ?: YouTubeHomeVisit(nowElapsedMs).also { visit = it }
    }
    if (surface == YouTubeSurface.UNKNOWN && currentResults != null && currentResults == results) {
      hiddenNavigation = true
      resultsScrolled = resultsScrolled || resultsScroll
      return visit
    }
    reset()
    return null
  }

  fun reset() {
    visit = null
    results = null
    hiddenNavigation = false
    resultsScrolled = false
  }
}
