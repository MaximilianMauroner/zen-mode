package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.util.ArrayDeque
import org.json.JSONObject
import org.json.JSONArray

internal class XOwner(
  private val service: AccessibilityService,
  private val stats: InterventionStats,
  private val canEnforce: () -> Boolean,
  private val cardVisible: () -> Boolean,
  private val onBlock: (Boolean) -> Unit,
) {
  private lateinit var preferences: ZenGuardPreferences
  private lateinit var homeFeedStatusStore: HomeFeedStatusStore
  private val policy = XGuardStateMachine()
  private var storageAvailable = true
  private var lastPublishedRuntime: HomeFeedRuntimeState? = null
  private var checkpoint: HomeFeedRuntimeState? = null
  private lateinit var overlay: XBreakOverlay
  private val handler by lazy { Handler(Looper.getMainLooper()) }
  private val deadline = DeadlineTask(handler) {
    observe(null)
    DeadlineDecision.Complete
  }
  private val ticker = object : Runnable {
    override fun run() {
      observe(null)
      handler.postDelayed(this, 1_000L)
    }
  }

  fun restore(preferences: ZenGuardPreferences, homeFeedStatusStore: HomeFeedStatusStore, nowElapsedMs: Long) {
    this.preferences = preferences
    this.homeFeedStatusStore = homeFeedStatusStore
    checkpoint = null
    lastPublishedRuntime = null
    val storedX = homeFeedStatusStore.x(nowElapsedMs)
    storageAvailable = storedX.storageState == HomeFeedStorageState.AVAILABLE
    policy.restore(
      HomeFeedRuntimeState(
        usedMs = storedX.usedMs,
        blockedUntilElapsedMs = storedX.blockedUntilElapsedMs,
        usageState = storedX.usageState,
        lockoutState = storedX.lockoutState,
        storageState = storedX.storageState,
        capturedAtElapsedMs = nowElapsedMs,
      ),
    )
    if (storageAvailable) publishHomeStatus()
  }

  fun start() {
    overlay = XBreakOverlay(
      service = service,
      onLeave = {
        if (canEnforce()) {
          policy.leaveBlockedSurface()
          overlay.hide()
          stats.reset(EnforcementReason.X_HOME)
          service.exitEnforcedApp(X_PACKAGE)
        }
      },
      onExpired = {
        policy.homeRuntimeState(SystemClock.elapsedRealtime())
        stats.reset(EnforcementReason.X_HOME)
        publishHomeStatus()
      },
    )
    handler.removeCallbacks(ticker)
    handler.postDelayed(ticker, 1_000L)
    if (preferences.allOfX) observe(null)
  }

  fun pause() = clearEnforcement(preserveHomeLockout = true)

  fun disable() = clearEnforcement(preserveHomeLockout = ::preferences.isInitialized && preferences.allOfX)

  fun screenOff(nowElapsedMs: Long) {
    deadline.cancel()
    policy.pause(nowElapsedMs, readSettings())
  }

  fun destroy(protectionActive: Boolean) {
    deadline.cancel()
    handler.removeCallbacksAndMessages(null)
    if (protectionActive) {
      policy.pause(SystemClock.elapsedRealtime(), readSettings())
      publishHomeStatus()
    } else {
      disable()
    }
    if (::overlay.isInitialized) overlay.hide()
  }

  private fun clearEnforcement(preserveHomeLockout: Boolean = false) {
    deadline.cancel()
    if (preserveHomeLockout && storageAvailable) {
      policy.pause(SystemClock.elapsedRealtime(), readSettings())
    } else {
      policy.reset()
    }
    stats.reset(EnforcementReason.X_HOME)
    stats.reset(EnforcementReason.X_VIDEOS)
    if (::overlay.isInitialized) overlay.hide()
    publishHomeStatus()
  }

  fun breakDue(): Boolean {
    if (!::preferences.isInitialized || !preferences.allOfX || !preferences.xHomeEnabled) return false
    val state = policy.homeRuntimeState(SystemClock.elapsedRealtime())
    return state.lockoutState != HomeFeedLockoutState.NONE ||
      state.storageState == HomeFeedStorageState.UNAVAILABLE || state.usedMs >= preferences.xHomeMinutes * 60_000L
  }

  fun observe(event: AccessibilityEvent?) {
    if (!canEnforce()) { trace("enforcement_unavailable"); return }
    val nowMs = SystemClock.elapsedRealtime()
    var settings = readSettings()
    if (!service.interactiveAndUnlocked() || cardVisible()) {
      deadline.cancel()
      if (overlay.isShowing) overlay.hide()
      trace("screen_off")
      policy.pause(nowMs, settings)
      publishHomeStatus()
      return
    }
    val activeRoot = service.rootInActiveWindow ?: run {
      deadline.cancel()
      trace("root_missing")
      policy.markUnverifiableGap(nowMs, settings)
      publishHomeStatus()
      return
    }
    val focused = if (settings.allScreens) service.focusedApplication() else activeRoot
    val root = focused?.takeIf { it.packageName?.toString() == X_PACKAGE } ?: xRootUnderBreak(activeRoot)
    if (root == null) {
      trace("other_app")
      if (overlay.isShowing && service.windows.any { it.root?.packageName?.toString() == X_PACKAGE }) return
      deadline.cancel()
      if (overlay.isShowing) overlay.hide()
      policy.pause(nowMs, settings)
      publishHomeStatus()
      return
    }
    val nodes = if (settings.allScreens && event == null) emptyList() else snapshotNodeSignals(root, idsOnly = true)
    val surface = XDetector.detect(nodes)
    val pager = if (surface == XSurface.VIDEO) findXNode(root) { isXVideoPager(it) } else null
    if (surface == XSurface.HOME) preferences.recordXSignal(ZenGuardPreferences.X_HOME_SIGNAL)
    if (pager != null) preferences.recordXSignal(ZenGuardPreferences.X_VIDEO_SIGNAL)
    if (preferences.xObservationMode && !settings.allScreens) { trace("observation_mode", surface, nodes); clearEnforcement(); return }
    settings = readSettings()
    if (!storageAvailable && (settings.allScreens || surface == XSurface.HOME) && settings.homeEnabled && event != null) {
      if (settings.allScreens) {
        // Retry the failed checkpoint without billing the gap. A corrupt cold start
        // has no trusted balance, so wait out a full break before granting time.
        val recovery = lastPublishedRuntime?.copy(usageState = HomeFeedUsageState.PAUSED)
          ?.normalizedAt(nowMs) ?: HomeFeedRuntimeState(
            usedMs = 0L,
            blockedUntilElapsedMs = null,
            usageState = HomeFeedUsageState.UNKNOWN,
            lockoutState = HomeFeedLockoutState.UNKNOWN,
            capturedAtElapsedMs = nowMs,
          )
        if (homeFeedStatusStore.recoverX(recovery)) {
          storageAvailable = true
          policy.restore(recovery, nowMs)
        }
      } else if (homeFeedStatusStore.recoverX(nowMs)) {
        storageAvailable = true
        policy.recoverStorage(nowMs)
      }
    }
    val source = event?.source
    val advanced = pager != null && event?.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED &&
      source != null && XVideoAdvanceDetector.isAdvance(
        XVideoScrollSignal(
          sourceIsPager = isXVideoPager(source),
          sourceOwnedByPager = isXVideoPagerOrDescendant(source),
          scrollY = event.scrollY,
          fromIndex = event.fromIndex,
          toIndex = event.toIndex,
        ),
      )
    val action = policy.next(surface, nowMs, settings, advanced)
    val remaining = remainingTimeMs(nowMs)
    if (remaining != null && remaining > 0) deadline.scheduleAt(nowMs + remaining) else deadline.cancel()
    when (action) {
      XAction.HOME_BREAK -> {
        val lockoutDeadline = policy.homeRuntimeState(nowMs).blockedUntilElapsedMs
        if (lockoutDeadline != null) {
          overlay.show(preferences.xHomeMinutes, lockoutDeadline) {
            recordXHomeStats(false, true, EnforcementStatsOutcome.SUCCESS, lockoutDeadline)
          }
        }
      }
      XAction.HOME_UNAVAILABLE -> overlay.showUnavailable()
      XAction.LEAVE_VIDEO -> {
        overlay.hide()
        // X's own Back control closes its viewer without docking playback into PiP.
        val back = findXNode(root) { it.contentDescription?.toString() == "Back" }
        var target = back
        var leftVideo = false
        var attempts = 0
        while (target != null && attempts++ < MAX_PARENT_CHAIN) {
          val candidate = target ?: break
          if (candidate.isClickable && candidate.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            leftVideo = true
            break
          }
          target = candidate.parent
        }
        runCatching { Diagnostics.record(service, "video_action", JSONObject().put("clickedBack", leftVideo), true) }
        if (leftVideo) {
          val callbackKey = event?.eventTime?.toString() ?: SystemClock.elapsedRealtime().toString()
          recordXVideoStats(callbackKey, EnforcementStatsOutcome.SUCCESS)
          Toast.makeText(service, R.string.zen_guard_x_video_blocked, Toast.LENGTH_SHORT).show()
        }
      }
      XAction.NONE -> if (settings.allScreens || surface != XSurface.UNKNOWN) {
        overlay.hide()
        stats.reset(EnforcementReason.X_HOME)
      }
    }
    publishHomeStatus(showUnavailableOnFailure = (settings.allScreens || surface == XSurface.HOME) && settings.homeEnabled)
    if (settings.allScreens) onBlock(action == XAction.HOME_BREAK || action == XAction.HOME_UNAVAILABLE || overlay.isShowing)
    trace("evaluated", surface, nodes, action, pager != null, advanced, event?.eventType)
  }

  private fun trace(reason: String, surface: XSurface? = null, nodes: List<NodeSignal> = emptyList(), action: XAction? = null, pager: Boolean = false, advanced: Boolean = false, eventType: Int? = null) {
    runCatching {
      if (!Diagnostics.isRecording(service)) return
      val runtime = lastPublishedRuntime
      val markers = setOf("scaffold_home_tabbed", "Search", "PostDetail", "MainLanding", "VideoTab")
      val data = JSONObject().put("reason", reason).put("surface", surface?.name ?: "unobserved")
        .put("markers", JSONArray(nodes.map { it.viewId }.filter { it in markers }.distinct().sorted()))
        .put("nodeCount", nodes.size).put("pager", pager).put("advanced", advanced)
        .put("eventType", eventType ?: JSONObject.NULL)
        .put("action", action?.name ?: "none").put("overlayShowing", ::overlay.isInitialized && overlay.isShowing)
        .put("homeEnabled", preferences.xHomeEnabled).put("videosEnabled", preferences.xVideosEnabled)
        .put("signalMask", preferences.xSignalMask).put("homeMinutes", preferences.xHomeMinutes)
        .put("observationMode", preferences.xObservationMode).put("usedMs", runtime?.usedMs ?: JSONObject.NULL)
        .put("usageState", runtime?.usageState?.name ?: "UNKNOWN").put("lockoutState", runtime?.lockoutState?.name ?: "UNKNOWN")
        .put("storageState", runtime?.storageState?.name ?: "UNKNOWN").put("blockedUntilElapsedMs", runtime?.blockedUntilElapsedMs ?: JSONObject.NULL)
        .put("freshObservationRequired", policy.requiresFreshHomeObservation())
      Diagnostics.record(service, "x", data)
    }
  }

  private fun xRootUnderBreak(activeRoot: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    if (!overlay.isShowing || activeRoot.packageName?.toString() != service.packageName) return null
    val topApp = service.windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
    return topApp.root?.takeIf { it.packageName?.toString() == X_PACKAGE }
  }

  /** X's observed pager is the full-screen scroll node two levels under VideoTab. */
  private fun isXVideoPager(node: AccessibilityNodeInfo): Boolean =
    node.isVisibleToUser && node.isScrollable && node.parent?.parent?.viewIdResourceName == "VideoTab"

  /** X can emit the pager's scroll event from one of its descendants. */
  private fun isXVideoPagerOrDescendant(node: AccessibilityNodeInfo): Boolean {
    var candidate: AccessibilityNodeInfo? = node
    var depth = 0
    while (candidate != null && depth++ <= MAX_PARENT_CHAIN) {
      if (isXVideoPager(candidate)) return true
      candidate = candidate.parent
    }
    return false
  }

  private fun findXNode(root: AccessibilityNodeInfo, matches: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
    val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
    queue.add(root to 0)
    var visited = 0
    while (queue.isNotEmpty() && visited++ < MAX_NODES) {
      val (node, depth) = queue.removeFirst()
      if (!node.isVisibleToUser) continue
      if (matches(node)) return node
      if (depth < MAX_DEPTH) for (index in 0 until node.childCount) node.getChild(index)?.let { queue.add(it to depth + 1) }
    }
    return null
  }


  fun publishHomeStatus(showUnavailableOnFailure: Boolean = false) {
    if (!::homeFeedStatusStore.isInitialized || !storageAvailable) return
    val nowElapsedMs = SystemClock.elapsedRealtime()
    val runtime = policy.homeRuntimeState(nowElapsedMs)
    lastPublishedRuntime = runtime
    val previous = checkpoint
    if (preferences.allOfX && previous != null &&
      previous.usageState == runtime.usageState && previous.lockoutState == runtime.lockoutState &&
      previous.blockedUntilElapsedMs == runtime.blockedUntilElapsedMs &&
      runtime.usedMs >= previous.usedMs && runtime.usedMs - previous.usedMs < 5_000L &&
      (runtime.usageState == HomeFeedUsageState.ACTIVE || runtime.usedMs == previous.usedMs)) return
    if (homeFeedStatusStore.recordX(runtime)) {
      checkpoint = runtime
      return
    }
    checkpoint = null

    storageAvailable = false
    policy.markStorageUnavailable()
    if (showUnavailableOnFailure && ::overlay.isInitialized) overlay.showUnavailable()
  }

  val isBlocking: Boolean get() = overlay.isShowing

  fun remainingTimeMs(nowElapsedMs: Long): Long? {
    if (!readSettings().homeEnabled || isBlocking) return null
    val runtime = policy.homeRuntimeState(nowElapsedMs)
    if (runtime.usageState != HomeFeedUsageState.ACTIVE) return null
    return (preferences.xHomeMinutes * 60_000L - runtime.usedMs).coerceAtLeast(0L)
  }

  private fun readSettings() = XSettings(
    allScreens = preferences.allOfX,
    homeEnabled = preferences.xHomeEnabled && (preferences.allOfX ||
      (!preferences.xObservationMode && preferences.hasXSignal(ZenGuardPreferences.X_HOME_SIGNAL))),
    videosEnabled = !preferences.xObservationMode && preferences.xVideosEnabled && preferences.hasXSignal(ZenGuardPreferences.X_VIDEO_SIGNAL),
    homeAllowanceMs = preferences.xHomeMinutes * 60_000L,
  )

  private fun recordXHomeStats(
    wasShowing: Boolean,
    overlayAttached: Boolean,
    outcome: EnforcementStatsOutcome,
    lockoutDeadlineElapsedMs: Long? = null,
  ): Boolean {
    if (wasShowing || !overlayAttached) return false
    val durableKey = lockoutDeadlineElapsedMs?.takeIf { it >= 0L }?.let { "x_home_lockout:$it" }
    return stats.record(EnforcementReason.X_HOME, outcome, "overlay", durableKey)
  }

  private fun recordXVideoStats(callbackKey: String, outcome: EnforcementStatsOutcome): Boolean =
    stats.record(EnforcementReason.X_VIDEOS, outcome, callbackKey)

  private companion object {
    const val X_PACKAGE = "com.twitter.android"
    const val MAX_NODES = 500
    const val MAX_DEPTH = 36
    const val MAX_PARENT_CHAIN = 8
  }
}
