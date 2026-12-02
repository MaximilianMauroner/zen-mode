package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONObject

internal class YouTubeOwner(
  private val service: AccessibilityService,
  private val stats: InterventionStats,
  private val canEnforce: () -> Boolean = { true },
) {
  private lateinit var preferences: ZenGuardPreferences
  private var storedPreferences: SharedPreferences? = null
  private val homeSettingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
    if (key == null || key in ZenGuardPreferences.YOUTUBE_HOME_RESET_KEYS) cancelHomeVisit()
  }
  private val homePolicy = YouTubeHomePolicy()
  private var homeActionVisit: YouTubeHomeVisit? = null
  private val homeRevealTargets = mutableSetOf<AccessibilityNodeInfo>()
  private val homeDeadline = DeadlineTask(Handler(Looper.getMainLooper()), decide = ::onHomeDeadline)
  private val policy = EnforcementStateMachine()
  private val pager = YouTubeShortsPager()
  private val exitResult = YouTubeShortsExitResult()
  private lateinit var resultOverlay: YouTubeShortsResultOverlay

  fun onServiceConnected(preferences: ZenGuardPreferences) {
    cancelHomeVisit()
    this.preferences = preferences
    storedPreferences?.unregisterOnSharedPreferenceChangeListener(homeSettingsListener)
    storedPreferences = service.getSharedPreferences(ZenGuardPreferences.FILE_NAME, Context.MODE_PRIVATE).also {
      it.registerOnSharedPreferenceChangeListener(homeSettingsListener)
    }
    resultOverlay = YouTubeShortsResultOverlay(service)
  }

  fun observe(event: AccessibilityEvent?, observedRoot: AccessibilityNodeInfo? = service.rootInActiveWindow) {
    val root = observedRoot
    if (root == null || root.packageName?.toString() != YOUTUBE_PACKAGE) {
      cancelHomeVisit()
      return
    }
    val nowMs = System.currentTimeMillis()
    preferences.recordEvent(nowMs)
    val screen = YouTubeSurfaceDetector.inspect(root)
    observeHome(screen, event)
    val nodes = snapshotNodeSignals(root)
    val result = ShortsDetector.detect(nodes)
    runCatching {
      if (Diagnostics.isRecording(service)) Diagnostics.record(service, "youtube", JSONObject()
        .put("surface", screen.surface.name).put("shorts", result.isShortsViewer).put("reason", result.reason)
        .put("observationMode", preferences.observationMode).put("shortsEnabled", preferences.shortsEnabled)
        .put("homeEnabled", preferences.youtubeHomeEnabled).put("homeObserved", preferences.youtubeHomeObserved))
    }
    if (!result.isShortsViewer) {
      exitResult.confirmed(screen.surface, SystemClock.elapsedRealtime())?.let { exit ->
        recordYouTubeShortsStats(exit.pageIndex, EnforcementStatsOutcome.SUCCESS)
        resultOverlay.show()
      }
      policy.reset()
      pager.reset()
      stats.reset(EnforcementReason.YOUTUBE_SHORTS)
      return
    }
    preferences.recordDetection(nowMs, result.reason)
    if (preferences.observationMode || !preferences.shortsEnabled) {
      reset()
      stats.reset(EnforcementReason.YOUTUBE_SHORTS)
      return
    }
    // The pager's collection row stays constant during playback and changes with the video.
    val page = root.findAccessibilityNodeInfosByViewId("$YOUTUBE_PACKAGE:id/reel_player_page_container")
      .firstOrNull { it.isVisibleToUser }
    val pagerTransitionIndex = pager.stablePageIndex(
      isViewScrolled = event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED,
      sourceViewId = event?.source?.viewIdResourceName,
      fromIndex = event?.fromIndex ?: -1,
      toIndex = event?.toIndex ?: -1,
      scrollY = event?.scrollY ?: -1,
    )
    val pageIndex = page?.collectionItemInfo?.rowIndex ?: pagerTransitionIndex
    if (policy.next(
        isShorts = true,
        pageIndex = pageIndex,
        nowMs = SystemClock.elapsedRealtime(),
        pagerTransitionIndex = pagerTransitionIndex,
      ) == EnforcementAction.LEAVE_SHORTS
    ) {
      // Back/Home can put Premium Shorts into PiP. Use YouTube's own Home tab instead.
      val tabs = root.findAccessibilityNodeInfosByViewId("$YOUTUBE_PACKAGE:id/pivot_bar").firstOrNull()
      val homeTab = tabs?.getChild(0)?.getChild(0)
      val clicked = homeTab?.isClickable == true && homeTab.performAction(AccessibilityNodeInfo.ACTION_CLICK)
      runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "leave_shorts").put("clicked", clicked), true) }
      if (clicked) {
        exitResult.requested(policy.pendingExitPageIndex(), SystemClock.elapsedRealtime())
      }
    }
  }

  fun reset() {
    cancelHomeVisit()
    policy.reset()
    pager.reset()
    exitResult.clear()
    if (::resultOverlay.isInitialized) resultOverlay.hide()
  }

  fun destroy() {
    storedPreferences?.unregisterOnSharedPreferenceChangeListener(homeSettingsListener)
    storedPreferences = null
    reset()
  }

  private fun homeEnabled(): Boolean =
    preferences.hasCurrentConsent && preferences.protectionEnabled && preferences.youtubeHomeEnabled &&
      !preferences.observationMode && service.getSystemService(PowerManager::class.java).isInteractive

  private fun observeHome(screen: YouTubeScreen, event: AccessibilityEvent?) {
    if (screen.surface == YouTubeSurface.HOME) preferences.recordYouTubeHomeObserved()
    if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
      event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
      (screen.surface == YouTubeSurface.UNKNOWN && event?.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED)
    ) cancelHomeVisit()
    val isScroll = event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED
    val source = if (isScroll) event?.source else null
    val resultsScroll = source != null && if (screen.incompleteWindowId != null) {
      homePolicy.matchesResults(source)
    } else source == screen.results
    if (screen.surface == YouTubeSurface.UNKNOWN && isScroll && !resultsScroll &&
      (source == null || source != screen.browse)
    ) {
      cancelHomeVisit()
    }
    val visit = currentHomeVisit(screen, resultsScroll)
    if (visit == null) {
      cancelHomeVisit()
    } else if (homeActionVisit !== visit) {
      scheduleHomeVisit(visit)
    }
  }

  private fun currentHomeVisit(screen: YouTubeScreen, resultsScroll: Boolean = false): YouTubeHomeVisit? = homePolicy.observe(
    screen.surface, homeEnabled(), preferences.youtubeHomeObserved, SystemClock.elapsedRealtime(), screen.results, resultsScroll,
    screen.incompleteWindowId,
  )

  private fun scheduleHomeVisit(visit: YouTubeHomeVisit) {
    homeActionVisit = visit
    homeRevealTargets.clear()
    homeDeadline.scheduleAt(visit.deadlineElapsedMs)
  }

  private fun onHomeDeadline(): DeadlineDecision {
    if (!homeEnabled() || !canEnforce()) {
      cancelHomeVisit()
      return DeadlineDecision.Cancel
    }
    val root = service.rootInActiveWindow
    if (root == null) {
      cancelHomeVisit()
      return DeadlineDecision.Cancel
    }
    val screen = YouTubeSurfaceDetector.inspect(root)
    val visit = currentHomeVisit(screen)
    if (visit == null) {
      cancelHomeVisit()
      return DeadlineDecision.Cancel
    }
    if (homeActionVisit !== visit) {
      scheduleHomeVisit(visit)
      return DeadlineDecision.Complete
    }
    if (screen.incompleteWindowId != null) return DeadlineDecision.RetryAfter(100L)
    if (screen.surface == YouTubeSurface.HOME) {
      val clicked = screen.subscriptions?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
      runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "leave_home").put("clicked", clicked), true) }
      return DeadlineDecision.Complete
    }
    val target = screen.revealNavigation ?: return DeadlineDecision.Complete
    if (!homePolicy.canRevealNavigation || homeRevealTargets.size >= 2 || !homeRevealTargets.add(target)) {
      return DeadlineDecision.Complete
    }
    val revealed = target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "reveal_home_navigation").put("scrolled", revealed), true) }
    return if (revealed) DeadlineDecision.RetryAfter(1_000L) else DeadlineDecision.Complete
  }

  fun cancelHomeVisit() {
    homeDeadline.cancel()
    homePolicy.reset()
    homeActionVisit = null
    homeRevealTargets.clear()
  }

  private fun recordYouTubeShortsStats(pageIndex: Int?, outcome: EnforcementStatsOutcome): Boolean {
    if (pageIndex == null) return false
    return stats.record(EnforcementReason.YOUTUBE_SHORTS, outcome, "page:$pageIndex")
  }

  private companion object {
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"
  }
}
