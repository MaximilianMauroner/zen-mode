package com.maxmauroner.zenguard

import android.content.Context
import android.os.PowerManager
import android.os.Looper
import java.time.Duration
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS
import android.view.accessibility.AccessibilityWindowInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [YouTubeShortsServiceTest.ShortsNodeShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class YouTubeShortsServiceTest {
  private lateinit var context: Context
  private lateinit var controller: ServiceController<ZenGuardAccessibilityService>

  @Implements(AccessibilityNodeInfo::class)
  class ShortsNodeShadow : ShadowAccessibilityNodeInfo() {
    @RealObject private lateinit var node: AccessibilityNodeInfo

    @Implementation
    protected fun findAccessibilityNodeInfosByViewId(viewId: String): MutableList<AccessibilityNodeInfo> {
      val matches = mutableListOf<AccessibilityNodeInfo>()
      fun visit(current: AccessibilityNodeInfo) {
        if (current.viewIdResourceName == viewId) matches.add(current)
        for (index in 0 until current.childCount) current.getChild(index)?.let(::visit)
      }
      visit(node)
      return matches
    }
  }

  @Before fun setUp() {
    context = RuntimeEnvironment.getApplication()
    HomeFeedStatusFailureRegistry.clearForTests()
    Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
    ZenGuardPreferences(context).apply {
      acceptCurrentConsent()
      protectionEnabled = true
      observationMode = false
      shortsEnabled = true
    }
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(controller.get())
  }

  @After fun tearDown() {
    controller.destroy()
    Diagnostics.clear(context)
    HomeFeedStatusFailureRegistry.clearForTests()
  }

  @Test fun `diagnostics record guard decisions without screen text or other app names`() {
    val tree = shortsTree()
    tree.page.text = "private video text"
    showRoot(tree.root)
    Diagnostics.start(context, true, 60_000L)
    controller.get().onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    showRoot(AccessibilityNodeInfo.obtain().apply {
      packageName = "private.example.app"
      isVisibleToUser = true
    })
    controller.get().onAccessibilityEvent(event(TYPE_WINDOW_STATE_CHANGED, null, packageName = "private.example.app"))
    Diagnostics.finish(context, "user")
    val recording = Diagnostics.status(context)["json"] as String
    val events = JSONObject(recording).getJSONArray("events")
    assertTrue((0 until events.length()).any { events.getJSONObject(it).optString("kind") == "youtube" && events.getJSONObject(it).getJSONObject("data").optBoolean("shorts") })
    assertFalse(recording.contains("private video text"))
    assertFalse(recording.contains("private.example.app"))
  }

  @Test fun `a Shorts page advance in the same PiP window dismisses it and counts only the confirmed exit`() {
    val tree = shortsTree(rowIndex = 2)
    val window = shortsWindow(tree, pictureInPicture = false)
    val foreground = foreignRoot()
    val service = controller.get()
    shadowOf(service).setRootInActiveWindow(tree.root)
    shadowOf(service).setWindows(listOf(window))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    shadowOf(window).setPictureInPicture(true)
    showPip(window, foreground)
    service.onAccessibilityEvent(event(TYPE_WINDOW_STATE_CHANGED, null, packageName = context.packageName))
    assertTrue(shadowOf(tree.root).performedActions.isEmpty())
    setPage(tree, 3)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, -1, -1, 0).apply { shadowOf(this).setWindowId(window.id) })
    assertEquals(listOf(ACTION_DISMISS), shadowOf(tree.root).performedActions)
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertEquals(0L, shortsInterventions())
    service.onAccessibilityEvent(windowsChanged(7850, AccessibilityEvent.WINDOWS_CHANGE_REMOVED))
    assertEquals(0L, shortsInterventions())
    showRoot(foreground)
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_REMOVED))
    assertEquals(1L, shortsInterventions())
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_REMOVED))
    assertEquals(1L, shortsInterventions())
  }

  @Test fun `the dismissed YouTube window can disappear before its window removal event`() {
    val tree = shortsTree(rowIndex = 2)
    val window = shortsWindow(tree, pictureInPicture = true)
    val foreground = foreignRoot()
    val service = controller.get()
    showPip(window, foreground)
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_ADDED))
    setPage(tree, 3)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager).apply { shadowOf(this).setWindowId(window.id) })
    assertEquals(listOf(ACTION_DISMISS), shadowOf(tree.root).performedActions)
    assertEquals(0L, shortsInterventions())
    showRoot(foreground)
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null).apply { shadowOf(this).setWindowId(window.id) })
    assertEquals(1L, shortsInterventions())
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_REMOVED))
    assertEquals(1L, shortsInterventions())
  }

  @Test fun `PiP waits until the system menu releases its dismiss action`() {
    val tree = shortsTree(rowIndex = 2)
    val window = shortsWindow(tree, pictureInPicture = true)
    val service = controller.get()
    showPip(window, foreignRoot())
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_ADDED))
    tree.root.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
    setPage(tree, 3)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, -1, -1, 0).apply { shadowOf(this).setWindowId(window.id) })
    assertTrue(shadowOf(tree.root).performedActions.isEmpty())
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(2_000))
    tree.root.addAction(ACTION_DISMISS)
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS))
    assertEquals(listOf(ACTION_DISMISS), shadowOf(tree.root).performedActions)
  }

  @Test fun `PiP events without a dismiss action do not delay the dismissal once the menu closes`() {
    val tree = shortsTree(rowIndex = 1)
    val window = shortsWindow(tree, pictureInPicture = true)
    val service = controller.get()
    showPip(window, foreignRoot())
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_ADDED))
    tree.root.removeAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_DISMISS)
    setPage(tree, 2)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, -1, -1, 0).apply { shadowOf(this).setWindowId(window.id) })
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1_000))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null).apply { shadowOf(this).setWindowId(window.id) })
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    tree.root.addAction(ACTION_DISMISS)
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null).apply { shadowOf(this).setWindowId(window.id) })
    assertEquals(listOf(ACTION_DISMISS), shadowOf(tree.root).performedActions)
  }

  @Test fun `a regular PiP video or a Shorts PiP without a page index cannot trigger dismissal`() {
    val tree = shortsTree()
    val window = shortsWindow(tree, pictureInPicture = true)
    val service = controller.get()
    showPip(window, foreignRoot())
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_ADDED))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 2, 3, 1).apply { shadowOf(this).setWindowId(window.id) })
    tree.pager.viewIdResourceName = "$YOUTUBE:id/watch_player"
    tree.page.viewIdResourceName = ""
    tree.progress.viewIdResourceName = ""
    setPage(tree, 3)
    service.onAccessibilityEvent(windowsChanged(window.id, AccessibilityEvent.WINDOWS_CHANGE_BOUNDS))
    assertTrue(shadowOf(tree.root).performedActions.isEmpty())
    assertEquals(0L, shortsInterventions())
  }

  @Test fun `metadata-free pager advance requests Home only after settlement without counting an exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()
    assertNull(tree.page.collectionItemInfo)

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertNull(tree.page.collectionItemInfo)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `reconnecting the same service preserves a partial pager advance without counting an exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()
    assertNull(tree.page.collectionItemInfo)

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())

    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(service)
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertNull(tree.page.collectionItemInfo)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    val snapshot = EnforcementStatsStore(context).snapshot()
    assertEquals(0L, snapshot.total)
    assertEquals(0L, snapshot.counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `content changes cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `progress scrolls cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.progress, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `scrolls without a source cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, null, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a negative from index cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, -1, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a negative to index cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, -1, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a negative scroll position cannot prime a pager advance`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, -1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a partial gesture without a baseline does not request Home`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `repeated partial callbacks wait for settlement before requesting Home`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a gesture that snaps back to its baseline does not request Home`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `leaving Shorts discards a partial pager gesture`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    showRoot(AccessibilityNodeInfo.obtain().apply {
      packageName = YOUTUBE
      isVisibleToUser = true
    })
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    showRoot(tree.root)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `switching apps discards a partial pager gesture`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    showRoot(AccessibilityNodeInfo.obtain().apply {
      packageName = "other.app"
      isVisibleToUser = true
    })
    service.onAccessibilityEvent(event(TYPE_WINDOW_STATE_CHANGED, null, packageName = "other.app"))
    showRoot(tree.root)
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `a different visible collection row requests Home without scroll evidence`() {
    val tree = shortsTree(rowIndex = 6)
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    tree.page.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(7, 1, 0, 1, false)
    showRoot(tree.root)
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))

    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `observation mode does not request Home for a valid pager advance`() {
    ZenGuardPreferences(context).observationMode = true
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `disabled Shorts protection does not request Home for a valid pager advance`() {
    ZenGuardPreferences(context).shortsEnabled = false
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `disabled global protection does not request Home for a valid pager advance`() {
    ZenGuardPreferences(context).protectionEnabled = false
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `an unsuccessful Home click has no global fallback and does not count an exit`() {
    val tree = shortsTree()
    shadowOf(tree.home).setOnPerformActionListener { _, _ -> false }
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `an unavailable Home click has no global fallback and does not count an exit`() {
    val tree = shortsTree()
    tree.home.isClickable = false
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `selected Home in an unknown tree does not confirm a requested exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)

    tree.pager.viewIdResourceName = ""
    tree.page.viewIdResourceName = ""
    tree.progress.viewIdResourceName = ""
    tree.home.isSelected = true
    showRoot(tree.root)
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))

    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  @Test fun `Home that reopens on its remembered Subs tab confirms a requested exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)

    showRoot(homeSectionTree(selectedTopTab = "Subs", selectedBottomTab = "Home"))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))

    assertEquals(1L, shortsInterventions())
  }

  @Test fun `a top tab bar under another bottom tab does not confirm a requested exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))

    showRoot(homeSectionTree(selectedTopTab = "Subs", selectedBottomTab = "You"))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))
    showRoot(homeSectionTree(selectedTopTab = null, selectedBottomTab = "Home"))
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))

    assertEquals(0L, shortsInterventions())
  }

  @Test fun `an ordinary watch observation does not confirm a requested exit`() {
    val tree = shortsTree()
    showRoot(tree.root)
    val service = controller.get()

    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 6, 0))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 6, 7, 1))
    service.onAccessibilityEvent(event(TYPE_VIEW_SCROLLED, tree.pager, 7, 7, 1))
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)

    tree.pager.viewIdResourceName = ""
    tree.page.viewIdResourceName = "$YOUTUBE:id/watch_player"
    tree.progress.viewIdResourceName = ""
    tree.home.isSelected = true
    showRoot(tree.root)
    service.onAccessibilityEvent(event(TYPE_WINDOW_CONTENT_CHANGED, null))

    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.home).performedActions)
    assertTrue(shadowOf(service).globalActionsPerformed.isEmpty())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L)
  }

  private data class ShortsTree(
    val root: AccessibilityNodeInfo,
    val pager: AccessibilityNodeInfo,
    val page: AccessibilityNodeInfo,
    val progress: AccessibilityNodeInfo,
    val home: AccessibilityNodeInfo,
  )

  private fun shortsTree(rowIndex: Int? = null): ShortsTree {
    fun node() = AccessibilityNodeInfo.obtain().apply {
      packageName = YOUTUBE
      isVisibleToUser = true
    }
    val root = node()
    val pager = node().apply { viewIdResourceName = "$YOUTUBE:id/reel_recycler" }
    val page = node().apply {
      viewIdResourceName = "$YOUTUBE:id/reel_player_page_container"
      if (rowIndex != null) collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(rowIndex, 1, 0, 1, false)
    }
    val progress = node().apply { viewIdResourceName = "$YOUTUBE:id/reel_progress_bar" }
    val home = node().apply { isClickable = true }
    // Cloned nodes share the action log only if it exists before the first clone.
    assertTrue(shadowOf(home).performedActions.isEmpty())
    shadowOf(home).setOnPerformActionListener { action, _ -> action == ACTION_CLICK }
    val item = node().also { shadowOf(it).addChild(home) }
    val tabs = node().apply { viewIdResourceName = "$YOUTUBE:id/pivot_bar" }
    shadowOf(tabs).addChild(item)
    shadowOf(page).addChild(progress)
    shadowOf(pager).addChild(page)
    shadowOf(root).addChild(pager)
    shadowOf(root).addChild(tabs)
    return ShortsTree(root, pager, page, progress, home)
  }

  private fun homeSectionTree(selectedTopTab: String?, selectedBottomTab: String): AccessibilityNodeInfo {
    fun node(id: String = "", label: String = "", selected: Boolean = false) = AccessibilityNodeInfo.obtain().apply {
      packageName = YOUTUBE
      isVisibleToUser = true
      viewIdResourceName = id
      contentDescription = label
      isSelected = selected
    }
    val topBar = node("$YOUTUBE:id/home_tabs_bar")
    listOf("Home", "Subs").forEach { label ->
      val tab = node("$YOUTUBE:id/tabs_bar_text_tab_view").apply {
        className = "android.widget.Button"
        isClickable = true
        isEnabled = true
      }
      shadowOf(tab).addChild(node(label = label, selected = label == selectedTopTab))
      shadowOf(topBar).addChild(tab)
    }
    val browse = node("$YOUTUBE:id/browse_fragment_layout_coordinator_layout")
    shadowOf(browse).addChild(topBar)
    val pivot = node("$YOUTUBE:id/pivot_bar")
    listOf("Home", "Shorts", "You").forEach { label ->
      shadowOf(pivot).addChild(node(label = label, selected = label == selectedBottomTab))
    }
    return node().also { root ->
      shadowOf(root).addChild(browse)
      shadowOf(root).addChild(pivot)
    }
  }

  private fun shortsInterventions(): Long =
    EnforcementStatsStore(context).snapshot().counts[EnforcementReason.YOUTUBE_SHORTS.key] ?: 0L

  private fun setPage(tree: ShortsTree, row: Int) {
    tree.page.collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(row, 1, 0, 1, false)
  }

  private fun shortsWindow(tree: ShortsTree, pictureInPicture: Boolean): AccessibilityWindowInfo =
    AccessibilityWindowInfo().also { window ->
      shadowOf(window).apply {
        setId(7802)
        setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        setPictureInPicture(pictureInPicture)
        setRoot(tree.root)
      }
      shadowOf(tree.root).setAccessibilityWindowInfo(window)
      tree.root.addAction(ACTION_DISMISS)
      assertTrue(shadowOf(tree.root).performedActions.isEmpty())
      shadowOf(tree.root).setOnPerformActionListener { action, _ -> action == ACTION_DISMISS }
    }

  private fun foreignRoot(): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
    packageName = context.packageName
    isVisibleToUser = true
  }

  private fun showPip(pip: AccessibilityWindowInfo, foreground: AccessibilityNodeInfo) {
    showRoot(foreground)
    shadowOf(controller.get()).setWindows(controller.get().windows + pip)
  }

  private fun windowsChanged(id: Int, changes: Int): AccessibilityEvent =
    event(TYPE_WINDOWS_CHANGED, null, packageName = "com.android.systemui").apply {
      shadowOf(this).setWindowId(id)
      AccessibilityEvent::class.java.getMethod("setWindowChanges", Int::class.javaPrimitiveType).invoke(this, changes)
    }

  private fun showRoot(root: AccessibilityNodeInfo) {
    val window = AccessibilityWindowInfo().also {
      shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      shadowOf(it).setRoot(root)
    }
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(root)
      setWindows(listOf(window))
    }
  }

  private fun event(
    type: Int,
    source: AccessibilityNodeInfo?,
    fromIndex: Int = -1,
    toIndex: Int = -1,
    scrollY: Int = -1,
    packageName: String = YOUTUBE,
  ): AccessibilityEvent = AccessibilityEvent.obtain(type).apply {
    this.packageName = packageName
    this.fromIndex = fromIndex
    this.toIndex = toIndex
    this.scrollY = scrollY
    shadowOf(this).setSourceNode(source)
  }

  private companion object {
    const val YOUTUBE = "com.google.android.youtube"
  }
}
