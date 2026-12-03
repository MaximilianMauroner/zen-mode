package com.maxmauroner.zenguard

import android.view.accessibility.AccessibilityNodeInfo

internal data class YouTubeScreen(
  val surface: YouTubeSurface,
  val subscriptions: AccessibilityNodeInfo? = null,
  val results: AccessibilityNodeInfo? = null,
  val revealNavigation: AccessibilityNodeInfo? = null,
  val browse: AccessibilityNodeInfo? = null,
  val incompleteWindowId: Int? = null,
)

internal object YouTubeSurfaceDetector {
  private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
  private val topTabsBarIds = setOf("$YOUTUBE_PACKAGE:id/tabs_bar", "$YOUTUBE_PACKAGE:id/home_tabs_bar")
  private val preservedIds = listOf(
    "watch_player", "player_control", "search_edit", "search_query", "search_results",
    "search_suggestions", "channel_header", "channel_page", "channel_profile",
    "notification_panel", "notification_list", "history_list", "playlist_panel", "comment_thread",
  )
  private val adIds = setOf("ad_badge", "ad_info_button", "skip_ad_button", "ad_progress_text", "player_ad_label")
  private val navigationLabels = setOf("home", "shorts", "subs", "subscriptions", "you", "library")
  private val preservedSelectedLabels = setOf(
    "subs", "subscriptions", "you", "library", "history", "notifications", "search", "channel",
  )

  fun detect(nodes: List<NodeSignal>): YouTubeSurface {
    if (ShortsDetector.detect(nodes).isShortsViewer) return YouTubeSurface.SHORTS
    if (nodes.any { node -> preservedIds.any(node.viewId.lowercase()::contains) }) {
      return YouTubeSurface.OTHER
    }
    if (nodes.any { it.selected && labels(it).any(preservedSelectedLabels::contains) }) {
      return YouTubeSurface.OTHER
    }
    return YouTubeSurface.UNKNOWN
  }

  fun showsRegularPlayer(root: AccessibilityNodeInfo): Boolean {
    if (root.packageName?.toString() != YOUTUBE_PACKAGE) return false
    val nodes = visibleNodes(root) ?: return false
    val signals = nodes.map(::signal)
    val prefix = "$YOUTUBE_PACKAGE:id/"
    return !ShortsDetector.detect(signals).isShortsViewer &&
      signals.any { it.viewId == prefix + "watch_player" } &&
      signals.none { it.viewId.removePrefix(prefix) in adIds }
  }

  /** Home can reopen on its remembered top tab: bottom Home is selected and one top tab in the browse page is selected. */
  fun showsHomeSection(root: AccessibilityNodeInfo): Boolean {
    if (root.packageName?.toString() != YOUTUBE_PACKAGE || !root.isVisibleToUser) return false
    val nodes = visibleNodes(root) ?: return false
    if (ShortsDetector.detect(nodes.map(::signal)).isShortsViewer) return false
    val browse = nodes.singleOrNull {
      it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/browse_fragment_layout_coordinator_layout"
    } ?: return false
    val topBar = nodes.singleOrNull { it.viewIdResourceName in topTabsBarIds } ?: return false
    if (topBar !in (visibleNodes(browse) ?: return false)) return false
    val tabs = topTabs(visibleNodes(topBar) ?: return false)
    if (tabs.count { tab -> visibleNodes(tab)?.any { it.isSelected } == true } != 1) return false
    val pivotBar = nodes.singleOrNull { it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/pivot_bar" } ?: return false
    return selectedNavigationLabels(visibleNodes(pivotBar) ?: return false) == setOf("home")
  }

  fun inspect(root: AccessibilityNodeInfo): YouTubeScreen {
    if (root.packageName?.toString() != YOUTUBE_PACKAGE || !root.isVisibleToUser) {
      return YouTubeScreen(YouTubeSurface.UNKNOWN)
    }
    var unavailableChild = false
    val nodes = visibleNodes(root) { unavailableChild = true } ?: return YouTubeScreen(
      YouTubeSurface.UNKNOWN, incompleteWindowId = root.windowId.takeIf { unavailableChild },
    )
    val surface = detect(nodes.map(::signal))
    if (surface != YouTubeSurface.UNKNOWN) return YouTubeScreen(surface)
    if (nodes.any { it.className?.toString() == "android.widget.EditText" }) {
      return YouTubeScreen(YouTubeSurface.OTHER)
    }
    return inspectBrowse(nodes)
  }

  private fun inspectBrowse(nodes: List<AccessibilityNodeInfo>): YouTubeScreen {
    val unknown = YouTubeScreen(YouTubeSurface.UNKNOWN)
    val browse = nodes.singleOrNull {
      it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/browse_fragment_layout_coordinator_layout"
    } ?: return unknown
    val browseNodes = visibleNodes(browse) ?: return unknown
    val results = browseNodes.singleOrNull {
      it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/results" &&
        it.className?.toString() == "android.support.v7.widget.RecyclerView"
    } ?: return unknown
    val topBars = nodes.filter { it.viewIdResourceName in topTabsBarIds }
    val pivotBars = nodes.filter { it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/pivot_bar" }
    if (topBars.size > 1 || pivotBars.size > 1) return unknown
    val topBar = topBars.singleOrNull()
    val pivotBar = pivotBars.singleOrNull()
    val subscriptions = if (topBar != null) {
      if (topBar !in browseNodes) return unknown
      val topTabNodes = visibleNodes(topBar) ?: return unknown
      if (results in topTabNodes) return unknown
      selectedHomeSubscriptions(topTabNodes) ?: return unknown
    } else null
    val bottomHomeSelected = if (pivotBar != null) {
      val selectedLabels = selectedNavigationLabels(visibleNodes(pivotBar) ?: return unknown)
      if (selectedLabels.isNotEmpty() && selectedLabels != setOf("home")) return unknown
      selectedLabels == setOf("home")
    } else false
    if (subscriptions != null && bottomHomeSelected) return YouTubeScreen(YouTubeSurface.HOME, subscriptions, results)
    // Missing navigation is only a continuity signal for a previously identified results list.
    if (!results.isScrollable) return unknown
    return YouTubeScreen(
      YouTubeSurface.UNKNOWN, results = results, browse = browse,
      revealNavigation = if (subscriptions == null) browse else results,
    )
  }

  private fun selectedNavigationLabels(navigation: List<AccessibilityNodeInfo>): Set<String> =
    navigation.filter { it.isSelected }.flatMap { labels(signal(it)) }.filter(navigationLabels::contains).toSet()

  private fun topTabs(topTabNodes: List<AccessibilityNodeInfo>): List<AccessibilityNodeInfo> = topTabNodes.filter {
    it.viewIdResourceName == "$YOUTUBE_PACKAGE:id/tabs_bar_text_tab_view" &&
      it.className?.toString() == "android.widget.Button"
  }

  private fun selectedHomeSubscriptions(topTabNodes: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
    val tabs = topTabs(topTabNodes)
    val home = tabs.singleOrNull { controlLabels(it) == setOf("home") } ?: return null
    val subscriptions = tabs.singleOrNull {
      val labels = controlLabels(it)
      labels == setOf("subs") || labels == setOf("subscriptions")
    } ?: return null
    if (!subscriptions.isEnabled || !subscriptions.isClickable) return null
    val selected = tabs.filter { tab -> visibleNodes(tab)?.any { it.isSelected } == true }
    return subscriptions.takeIf { selected.singleOrNull() == home }
  }

  private fun controlLabels(control: AccessibilityNodeInfo): Set<String> =
    visibleNodes(control)?.flatMap { labels(signal(it)) }?.filter(navigationLabels::contains)?.toSet().orEmpty()

  private fun labels(node: NodeSignal): List<String> =
    listOf(node.text, node.description).map { it.trim().lowercase() }.filter { it.isNotEmpty() }

  private fun signal(node: AccessibilityNodeInfo) = NodeSignal(
    viewId = node.viewIdResourceName.orEmpty(),
    text = node.text?.toString().orEmpty(),
    description = node.contentDescription?.toString().orEmpty(),
    selected = node.isSelected,
  )

  private fun visibleNodes(root: AccessibilityNodeInfo, onUnavailableChild: () -> Unit = {}): List<AccessibilityNodeInfo>? {
    val nodes = mutableListOf<AccessibilityNodeInfo>()
    val pending = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
    pending.add(root to 0)
    while (pending.isNotEmpty()) {
      val (node, depth) = pending.removeFirst()
      if (!node.isVisibleToUser) continue
      if (nodes.size >= 500 || depth > 36 || node.packageName?.toString() != YOUTUBE_PACKAGE) return null
      nodes.add(node)
      for (index in 0 until node.childCount) {
        val child = node.getChild(index) ?: run {
          onUnavailableChild()
          return null
        }
        pending.add(child to depth + 1)
      }
    }
    return nodes
  }
}
