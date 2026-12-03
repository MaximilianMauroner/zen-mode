package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
  private var homeScrolledAt: Long? = null
  private var homeRevealedAt: Long? = null
  private var homeSubscriptionsAttempted = false
  private var homeExitAttempted = false
  private var homeCountdownConfirmed = false
  private val homeDeadline = DeadlineTask(Handler(Looper.getMainLooper()), decide = ::onHomeDeadline)
  private val policy = EnforcementStateMachine()
  private val pager = YouTubeShortsPager()
  private val exitResult = YouTubeShortsExitResult()
  private var shortsWindowId: Int? = null
  private var shortsPagerNode: AccessibilityNodeInfo? = null
  private var pipWindowId: Int? = null
  private var pipExit: PictureInPictureExit? = null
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
    val screen = YouTubeSurfaceDetector.inspect(root)
    observeHome(screen, event)
    observeShorts(root, event, screen.surface)
  }

  fun backgrounded() {
    cancelHomeVisit()
    val window = pictureInPictureWindow(service.windows)
    if (window == null || window.id != shortsWindowId) resetShortsVisit()
    if (::resultOverlay.isInitialized) resultOverlay.hide()
  }

  fun observePictureInPicture(event: AccessibilityEvent): Boolean {
    val windows = service.windows
    val pending = pipExit
    if (pending != null) {
      val elapsed = SystemClock.elapsedRealtime() - pending.requestedAtMs
      if (elapsed > 3_000L) {
        pipExit = null
      } else if (event.windowId == pending.windowId && windows.none { it.id == pending.windowId } &&
        (event.packageName?.toString() == YOUTUBE_PACKAGE ||
          (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED &&
            (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || event.windowChanges and AccessibilityEvent.WINDOWS_CHANGE_REMOVED != 0)))
      ) {
        pipExit = null
        recordYouTubeShortsStats(pending.pageIndex, EnforcementStatsOutcome.SUCCESS)
      }
    }
    val window = pictureInPictureWindow(windows)
    if (window == null) {
      if (pipWindowId != null && windows.none { it.id == pipWindowId }) {
        resetShortsVisit()
        stats.reset(EnforcementReason.YOUTUBE_SHORTS)
      }
      pipWindowId = null
      return false
    }
    pipWindowId = window.id
    val root = window.root ?: return true
    if (root.packageName?.toString() != YOUTUBE_PACKAGE || !root.isVisibleToUser) return true
    val sourceEvent = event.takeIf { it.packageName?.toString() == YOUTUBE_PACKAGE && it.windowId == window.id }
    observeShorts(root, sourceEvent, YouTubeSurfaceDetector.inspect(root).surface, window.id)
    return true
  }

  private fun pictureInPictureWindow(windows: List<AccessibilityWindowInfo>): AccessibilityWindowInfo? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
    return windows.singleOrNull {
      it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isInPictureInPictureMode &&
        it.root?.packageName?.toString() == YOUTUBE_PACKAGE
    }
  }

  private fun observeShorts(
    root: AccessibilityNodeInfo,
    event: AccessibilityEvent?,
    surface: YouTubeSurface,
    pictureInPictureWindowId: Int? = null,
  ) {
    val nowMs = System.currentTimeMillis()
    preferences.recordEvent(nowMs)
    val nodes = snapshotNodeSignals(root)
    val result = ShortsDetector.detect(nodes)
    runCatching {
      if (Diagnostics.isRecording(service)) Diagnostics.record(service, "youtube", JSONObject()
        .put("surface", surface.name).put("shorts", result.isShortsViewer).put("reason", result.reason)
        .put("pictureInPicture", pictureInPictureWindowId != null)
        .put("observationMode", preferences.observationMode).put("shortsEnabled", preferences.shortsEnabled)
        .put("homeEnabled", preferences.youtubeHomeEnabled).put("homeObserved", preferences.youtubeHomeObserved))
    }
    if (!result.isShortsViewer) {
      exitResult.confirmed(SystemClock.elapsedRealtime()) {
        surface == YouTubeSurface.HOME || YouTubeSurfaceDetector.showsHomeSection(root)
      }?.let { exit ->
        recordYouTubeShortsStats(exit.pageIndex, EnforcementStatsOutcome.SUCCESS)
        resultOverlay.show()
      }
      policy.reset()
      pager.reset()
      shortsWindowId = null
      shortsPagerNode = null
      stats.reset(EnforcementReason.YOUTUBE_SHORTS)
      return
    }
    preferences.recordDetection(nowMs, result.reason)
    if (preferences.observationMode || !preferences.shortsEnabled) {
      reset()
      stats.reset(EnforcementReason.YOUTUBE_SHORTS)
      return
    }
    val windowId = pictureInPictureWindowId ?: root.windowId
    val currentPager = root.findAccessibilityNodeInfosByViewId("$YOUTUBE_PACKAGE:id/reel_recycler")
      .singleOrNull { it.isVisibleToUser }
    if (shortsWindowId != windowId || (shortsPagerNode != null && currentPager != null && shortsPagerNode != currentPager)) {
      resetShortsVisit()
    }
    shortsWindowId = windowId
    if (currentPager != null) shortsPagerNode = currentPager
    val pageRoot = if (pictureInPictureWindowId != null) currentPager ?: return else root
    val pages = pageRoot.findAccessibilityNodeInfosByViewId("$YOUTUBE_PACKAGE:id/reel_player_page_container")
      .filter { it.isVisibleToUser }
    val page = if (pictureInPictureWindowId != null) pages.singleOrNull() else pages.firstOrNull()
    if (pictureInPictureWindowId != null && (page?.collectionItemInfo?.rowIndex ?: -1) < 0) return
    val pagerTransitionIndex = pager.stablePageIndex(
      isViewScrolled = event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED,
      sourceViewId = event?.source?.viewIdResourceName,
      fromIndex = event?.fromIndex ?: -1,
      toIndex = event?.toIndex ?: -1,
      scrollY = event?.scrollY ?: -1,
    )
    val pageIndex = page?.collectionItemInfo?.rowIndex ?: pagerTransitionIndex
    val dismissAvailable = root.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS }
    if (pictureInPictureWindowId != null) runCatching {
      if (Diagnostics.isRecording(service)) Diagnostics.record(service, "youtube_pip", JSONObject()
        .put("pageIndex", pageIndex).put("dismissAvailable", dismissAvailable))
    }
    if (policy.next(
        isShorts = true,
        pageIndex = pageIndex,
        nowMs = SystemClock.elapsedRealtime(),
        pagerTransitionIndex = pagerTransitionIndex,
        canAct = pictureInPictureWindowId == null ||
          (dismissAvailable && canEnforce() && pipExit?.windowId != pictureInPictureWindowId),
      ) == EnforcementAction.LEAVE_SHORTS
    ) {
      if (pictureInPictureWindowId != null) {
        dismissPictureInPicture(root, pictureInPictureWindowId)
        return
      }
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

  private fun dismissPictureInPicture(root: AccessibilityNodeInfo, windowId: Int) {
    val pageIndex = policy.pendingExitPageIndex() ?: return
    val dismissed = root.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
    runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "dismiss_pip_shorts").put("dismissed", dismissed), true) }
    if (dismissed) pipExit = PictureInPictureExit(windowId, pageIndex, SystemClock.elapsedRealtime())
  }

  private data class PictureInPictureExit(val windowId: Int, val pageIndex: Int, val requestedAtMs: Long)

  private fun resetShortsVisit() {
    policy.reset()
    pager.reset()
    exitResult.clear()
    shortsWindowId = null
    shortsPagerNode = null
  }

  fun reset() {
    cancelHomeVisit()
    resetShortsVisit()
    pipWindowId = null
    pipExit = null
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
      return
    }
    homeCountdownConfirmed = screen.incompleteWindowId == null &&
      (screen.surface == YouTubeSurface.HOME || homePolicy.hasScrolledHomeContinuity)
    if (homeActionVisit !== visit) scheduleHomeVisit(visit)
    if (isScroll) homeScrolledAt = SystemClock.elapsedRealtime()
    if (!homeDeadline.isPending && !homeExitAttempted &&
      (screen.surface == YouTubeSurface.HOME || homePolicy.hasScrolledHomeContinuity)
    ) {
      homeDeadline.scheduleAt(visit.deadlineElapsedMs)
    }
  }

  private fun currentHomeVisit(screen: YouTubeScreen, resultsScroll: Boolean = false): YouTubeHomeVisit? = homePolicy.observe(
    screen.surface, homeEnabled(), preferences.youtubeHomeObserved, SystemClock.elapsedRealtime(), screen.results, resultsScroll,
    screen.incompleteWindowId,
  )

  private fun scheduleHomeVisit(visit: YouTubeHomeVisit) {
    homeActionVisit = visit
    homeRevealTargets.clear()
    homeScrolledAt = null
    homeRevealedAt = null
    homeSubscriptionsAttempted = false
    homeExitAttempted = false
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
    val nowMs = SystemClock.elapsedRealtime()
    val remainingMs = visit.deadlineElapsedMs + HOME_NAVIGATION_RECOVERY_MS - nowMs
    if (screen.surface != YouTubeSurface.HOME && !homePolicy.hasScrolledHomeContinuity) {
      return if (remainingMs > 0) DeadlineDecision.RetryAfter(minOf(remainingMs, HOME_SCROLL_REST_MS))
      else DeadlineDecision.Complete
    }
    if (remainingMs <= 0) {
      homeExitAttempted = true
      service.exitEnforcedApp(YOUTUBE_PACKAGE)
      runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "exit_home_app"), true) }
      return DeadlineDecision.Complete
    }
    if (screen.surface == YouTubeSurface.HOME) {
      if (!homeSubscriptionsAttempted) {
        homeSubscriptionsAttempted = true
        val clicked = screen.subscriptions?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "leave_home").put("clicked", clicked), true) }
      }
      return DeadlineDecision.RetryAfter(remainingMs)
    }
    val scrolledAt = homeScrolledAt
    if (scrolledAt != null && nowMs - scrolledAt < HOME_SCROLL_REST_MS) {
      val revealedAt = homeRevealedAt
      if (revealedAt == null || scrolledAt - revealedAt >= HOME_SCROLL_REST_MS) homeRevealTargets.clear()
      return DeadlineDecision.RetryAfter(minOf(remainingMs, HOME_SCROLL_REST_MS - (nowMs - scrolledAt)))
    }
    val target = screen.revealNavigation
    if (target == null || homeRevealTargets.size >= 2 || !homeRevealTargets.add(target)) {
      return DeadlineDecision.RetryAfter(minOf(remainingMs, HOME_SCROLL_REST_MS))
    }
    val revealed = target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
    runCatching { Diagnostics.record(service, "youtube_action", JSONObject().put("action", "reveal_home_navigation").put("scrolled", revealed), true) }
    if (revealed) homeRevealedAt = nowMs
    return DeadlineDecision.RetryAfter(minOf(remainingMs, 1_000L))
  }

  fun cancelHomeVisit() {
    homeCountdownConfirmed = false
    homeDeadline.cancel()
    homePolicy.reset()
    homeActionVisit = null
    homeRevealTargets.clear()
    homeScrolledAt = null
    homeRevealedAt = null
    homeSubscriptionsAttempted = false
    homeExitAttempted = false
  }

  fun remainingTimeMs(nowElapsedMs: Long): Long? {
    if (!homeCountdownConfirmed || !homeEnabled() || !homeDeadline.isPending) return null
    return homeActionVisit?.let { it.deadlineElapsedMs - nowElapsedMs }?.takeIf { it > 0L }
  }

  private fun recordYouTubeShortsStats(pageIndex: Int?, outcome: EnforcementStatsOutcome): Boolean {
    if (pageIndex == null) return false
    return stats.record(EnforcementReason.YOUTUBE_SHORTS, outcome, "page:$pageIndex")
  }

  private companion object {
    const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    const val HOME_SCROLL_REST_MS = 500L
    const val HOME_NAVIGATION_RECOVERY_MS = 3_000L
  }
}
