package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
import android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.TextView
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class YouTubeHomeServiceTest {
  private lateinit var context: Context
  private lateinit var preferences: ZenGuardPreferences
  private lateinit var controller: ServiceController<ZenGuardAccessibilityService>
  private var destroyed = false

  @Before fun setUp() {
    context = RuntimeEnvironment.getApplication()
    HomeFeedStatusFailureRegistry.clearForTests()
    Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
    preferences = ZenGuardPreferences(context).apply {
      acceptCurrentConsent()
      protectionEnabled = true
      observationMode = false
      shortsEnabled = false
      youtubeHomeEnabled = true
    }
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    connect()
  }

  @After fun tearDown() {
    if (!destroyed) controller.destroy()
    HomeFeedStatusFailureRegistry.clearForTests()
  }

  @Test fun `idle Home switches to Subscriptions at ten seconds without another event`() {
    val tree = homeTree()
    enter(tree)
    assertTrue(preferences.youtubeHomeObserved)
    assertEquals(0L, preferences.lastDetectionAt)
    advance(9_999)
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `Home left still while the rules load gets its deadline without another event`() {
    controller.destroy()
    val load = DelayedRuleLoad(context)
    try {
      controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
      connect()
      val tree = homeTree()
      enter(tree)
      load.finish()
      advance(9_999)
      assertNoClick(tree)
      advance(1)
      assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    } finally {
      load.close()
    }
  }

  @Test fun `remaining time uses the Home deadline and disappears at expiry`() {
    preferences.showRemainingTime = true
    val tree = homeTree()
    enter(tree)
    val windows = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java))
    assertEquals("0:10 left", windows.views.filterIsInstance<TextView>().single().text.toString())
    advance(2_000)
    assertEquals("0:08 left", windows.views.filterIsInstance<TextView>().single().text.toString())
    advance(8_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    assertTrue(windows.views.filterIsInstance<TextView>().isEmpty())
  }

  @Test fun `continuous Home events cannot extend the visit or repeat a navigation attempt`() {
    val tree = homeTree()
    enter(tree)
    repeat(9) {
      advance(1_000)
      contentEvent()
    }
    assertNoClick(tree)
    advance(1_000)
    repeat(5) {
      contentEvent()
      advance(2_000)
    }
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `scrolling the same Home results keeps the deadline and reveals the tabs before switching`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(7_999)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    assertNoClick(tree)
    tree.bar.isVisibleToUser = true
    tree.bottom.isVisibleToUser = true
    contentEvent()
    advance(1_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `the collapsing pivot bar without visible selected controls preserves the results identity`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    tree.bar.isVisibleToUser = false
    contentEvent()
    tree.bottomHome.isVisibleToUser = false
    contentEvent()
    scrollEvent(tree)
    tree.bottom.isVisibleToUser = false
    contentEvent()
    advance(8_000)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    assertNoClick(tree)
    tree.bar.isVisibleToUser = true
    tree.bottom.isVisibleToUser = true
    tree.bottomHome.isVisibleToUser = true
    contentEvent()
    advance(1_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `a brief unavailable child during a scroll preserves the confirmed results visit`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    withUnavailableChild(tree.root) {
      contentEvent()
      advance(100)
    }
    scrollEvent(tree)
    advance(7_900)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
  }

  @Test fun `one incomplete read before a quiet pause keeps the same results visit`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    withUnavailableChild(tree.root) { contentEvent() }
    advance(425)
    contentEvent()
    advance(7_575)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
  }

  @Test fun `continued scrolling past the deadline waits for the list to rest before revealing`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    repeat(26) {
      scrollEvent(tree)
      advance(400)
    }
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    advance(100)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    assertNoClick(tree)
  }

  @Test fun `nonstop Home scrolling cannot postpone enforcement beyond the recovery window`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    repeat(27) {
      scrollEvent(tree)
      advance(400)
    }
    scrollEvent(tree)
    advance(199)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    advance(1)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
    repeat(30) {
      scrollEvent(tree)
      advance(400)
    }
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
    assertNoClick(tree)
  }

  @Test fun `a results scroll reported after the Home deadline retains the original recovery limit`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(9_900)
    hideNavigation(tree)
    contentEvent()
    advance(200)
    repeat(7) {
      scrollEvent(tree)
      advance(400)
    }
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    advance(100)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
  }

  @Test fun `late results continuity after the recovery window enforces the expired visit once`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(9_900)
    hideNavigation(tree)
    contentEvent()
    advance(4_100)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    scrollEvent(tree)
    advance(1)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
    scrollEvent(tree)
    advance(1_000)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
  }

  @Test fun `an unsuccessful reveal cannot leave the confirmed feed scrollable indefinitely`() {
    val tree = homeTree(compact = true)
    shadowOf(tree.browse).setOnPerformActionListener { _, _ -> false }
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(10_999)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    advance(1)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
  }

  @Test fun `a preserved surface at the recovery deadline prevents leaving YouTube`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(10_900)
    shadowOf(tree.root).addChild(node().apply { viewIdResourceName = "$YOUTUBE:id/search_results" })
    advance(100)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `ambiguous navigation at the recovery deadline prevents leaving YouTube`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(10_900)
    tree.bar.isVisibleToUser = true
    tree.subscriptions.isSelected = true
    advance(100)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `an incomplete tree at the recovery deadline cannot authorize an exit`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(10_900)
    withUnavailableChild(tree.root) { advance(500) }
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `a reveal undone by more scrolling is repeated once the list rests`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(8_000)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    advance(600)
    scrollEvent(tree)
    advance(400)
    scrollEvent(tree)
    advance(499)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    advance(1)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD, ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    tree.bar.isVisibleToUser = true
    tree.bottom.isVisibleToUser = true
    contentEvent()
    advance(1_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `an incomplete tree that does not recover promptly loses Home attribution`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    withUnavailableChild(tree.root) {
      contentEvent()
      advance(301)
      contentEvent()
    }
    scrollEvent(tree)
    advance(10_000)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `the expanded top bar still requires the results scroll to reveal the bottom bar`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(8_000)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    tree.bar.isVisibleToUser = true
    contentEvent()
    advance(1_000)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.content).performedActions)
    assertNoClick(tree)
    tree.bottom.isVisibleToUser = true
    contentEvent()
    advance(1_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `an initially hidden results list cannot arm Home or reveal navigation`() {
    val tree = homeTree(compact = true)
    hideNavigation(tree)
    enter(tree)
    scrollEvent(tree)
    advance(20_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `missing navigation without a results scroll cannot reveal the tabs`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    contentEvent()
    advance(10_000)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an unrelated scroll breaks Home continuity`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED).apply {
      packageName = YOUTUBE
      shadowOf(this).setSourceNode(node())
    })
    advance(10_000)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `replacing the scrolled results list breaks Home continuity`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    val replacement = homeTree(compact = true)
    hideNavigation(replacement)
    showRoot(replacement.root)
    scrollEvent(replacement)
    advance(10_000)
    assertTrue(shadowOf(replacement.browse).performedActions.isEmpty())
    assertNoClick(replacement)
  }

  @Test fun `revealing navigation never switches without fresh positive Home detection`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    advance(8_000)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
    advance(3_000)
    assertNoClick(tree)
    assertEquals(listOf(ACTION_SCROLL_BACKWARD), shadowOf(tree.browse).performedActions)
  }

  @Test fun `a window change while navigation is hidden breaks Home continuity`() {
    val tree = homeTree(compact = true)
    enter(tree)
    advance(2_000)
    hideNavigation(tree)
    scrollEvent(tree)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
      packageName = YOUTUBE
    })
    advance(10_000)
    assertTrue(shadowOf(tree.browse).performedActions.isEmpty())
    assertNoClick(tree)
  }

  @Test fun `a failed Subscriptions click is attempted once before leaving YouTube`() {
    val tree = homeTree()
    shadowOf(tree.subscriptions).setOnPerformActionListener { _, _ -> false }
    enter(tree)
    advance(10_000)
    contentEvent()
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
  }

  @Test fun `a confirmed Subscriptions switch cancels the recovery deadline`() {
    val tree = homeTree()
    enter(tree)
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    tree.home.isSelected = false
    tree.subscriptions.isSelected = true
    advance(3_000)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `a successful click without a confirmed switch still ends the Home visit`() {
    val tree = homeTree()
    enter(tree)
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    advance(3_000)
    assertEquals(listOf(GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
  }

  @Test fun `deadline resolves the current tree instead of clicking a stale target`() {
    val stale = homeTree()
    enter(stale)
    advance(5_000)
    val current = homeTree()
    showRoot(current.root)
    advance(5_000)
    assertNoClick(stale)
    assertEquals(listOf(ACTION_CLICK), shadowOf(current.subscriptions).performedActions)
  }

  @Test fun `leaving Home cancels the visit and returning starts a full new window`() {
    val tree = homeTree()
    enter(tree)
    advance(5_000)
    showRoot(node())
    contentEvent()
    showRoot(tree.root)
    contentEvent()
    advance(5_000)
    assertNoClick(tree)
    advance(5_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `returning to Zen Mode cancels the Home visit`() {
    val tree = homeTree()
    enter(tree)
    advance(5_000)
    showRoot(node().apply { packageName = context.packageName })
    val backgroundYouTube = AccessibilityWindowInfo().also {
      shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      shadowOf(it).setRoot(tree.root)
    }
    shadowOf(controller.get()).setWindows(controller.get().windows + backgroundYouTube)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
      packageName = context.packageName
    })
    showRoot(tree.root)
    advance(10_000)
    assertNoClick(tree)
    contentEvent()
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `a foreign active root at the deadline cancels instead of navigating`() {
    val tree = homeTree()
    enter(tree)
    showRoot(homeTree().root.apply { packageName = "another.app" })
    advance(10_000)
    showRoot(tree.root)
    advance(10_000)
    assertNoClick(tree)
  }

  @Test fun `an unknown or absent active root at the deadline cancels instead of navigating`() {
    for (root in listOf(node(), null)) {
      val tree = homeTree()
      enter(tree)
      if (root == null) shadowOf(controller.get()).setRootInActiveWindow(null) else showRoot(root)
      advance(10_000)
      showRoot(tree.root)
      advance(10_000)
      assertNoClick(tree)
    }
  }

  @Test fun `watch search channel and other preserved surfaces veto a retained selected Home tab`() {
    for (id in listOf("watch_player", "search_results", "search_edit_text", "channel_header", "reel_recycler", "notification_panel", "playlist_panel")) {
      val tree = homeTree()
      enter(tree)
      shadowOf(tree.root).addChild(node().apply { viewIdResourceName = "$YOUTUBE:id/$id" })
      advance(10_000)
      assertNoClick(tree)
    }
  }

  @Test fun `a Home label outside the navigation bar cannot arm the rule`() {
    val tree = homeTree()
    tree.bar.viewIdResourceName = ""
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `a selected Home tab alone cannot identify a Home feed`() {
    val tree = homeTree()
    tree.content.viewIdResourceName = ""
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `Home content without a selected Home control fails open`() {
    val tree = homeTree()
    tree.home.isSelected = false
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `selected state and semantics can live on a child of the navigation control`() {
    val tree = homeTree()
    tree.home.contentDescription = ""
    tree.home.isSelected = false
    shadowOf(tree.home).addChild(node().apply {
      text = "Home"
      isSelected = true
    })
    tree.subscriptions.contentDescription = ""
    shadowOf(tree.subscriptions).addChild(node().apply { text = "Subscriptions" })
    enter(tree)
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `conflicting selected tabs fail open`() {
    val tree = homeTree()
    tree.subscriptions.isSelected = true
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `an invisible or disabled Subscriptions target fails open at the deadline`() {
    for (hide in listOf(true, false)) {
      val tree = homeTree()
      enter(tree)
      if (hide) tree.subscriptions.isVisibleToUser = false else tree.subscriptions.isEnabled = false
      advance(10_000)
      assertNoClick(tree)
    }
  }

  @Test fun `duplicate Home controls fail open`() {
    val tree = homeTree()
    shadowOf(tree.bar).addChild(topTab("Home"))
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `duplicate Subscriptions controls and content lookalikes are never clicked`() {
    val tree = homeTree()
    val duplicate = topTab("Subs")
    shadowOf(tree.bar).addChild(duplicate)
    enter(tree)
    advance(10_000)
    assertNoClick(tree)
    assertTrue(shadowOf(duplicate).performedActions.isEmpty())

    val contentOnly = homeTree()
    contentOnly.subscriptions.contentDescription = "Unknown"
    val lookalike = topTab("Subs")
    shadowOf(contentOnly.content).addChild(lookalike)
    enter(contentOnly)
    advance(10_000)
    assertNoClick(contentOnly)
    assertTrue(shadowOf(lookalike).performedActions.isEmpty())
  }

  @Test fun `Subscriptions resolves by semantics when the tab order changes`() {
    val tree = homeTree(subscriptionsFirst = true)
    enter(tree)
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
    assertTrue(shadowOf(tree.home).performedActions.isEmpty())
  }

  @Test fun `observation records a positive Home signal without navigation`() {
    preferences.observationMode = true
    val tree = homeTree()
    enter(tree)
    advance(20_000)
    assertTrue(preferences.youtubeHomeObserved)
    assertTrue(preferences.hasRequiredYouTubeSignals())
    assertNoClick(tree)
    preferences.observationMode = false
    contentEvent()
    advance(9_999)
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `Home tabs bar from the current YouTube layout records readiness and switches to Subs`() {
    preferences.observationMode = true
    val tree = homeTree(compact = true)
    enter(tree)
    advance(20_000)
    assertTrue(preferences.youtubeHomeObserved)
    assertNoClick(tree)
    preferences.observationMode = false
    contentEvent()
    advance(9_999)
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `two recognized Home tabs bars are ambiguous`() {
    val tree = homeTree(compact = true)
    shadowOf(tree.root).addChild(node().apply { viewIdResourceName = "$YOUTUBE:id/tabs_bar" })
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `tabs outside the browse container cannot identify Home`() {
    val tree = homeTree(compact = true)
    tree.bar.viewIdResourceName = ""
    shadowOf(tree.root).addChild(homeTree(compact = true).bar)
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `results inside the tabs bar cannot identify Home content`() {
    val tree = homeTree(compact = true)
    tree.content.viewIdResourceName = ""
    shadowOf(tree.bar).addChild(homeTree(compact = true).content)
    enter(tree)
    advance(10_000)
    assertFalse(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `disabled Home never navigates even with a previously observed signal`() {
    preferences.youtubeHomeEnabled = false
    val tree = homeTree()
    enter(tree)
    advance(20_000)
    assertTrue(preferences.youtubeHomeObserved)
    assertNoClick(tree)
  }

  @Test fun `changing settings before the deadline cancels even if enabled again`() {
    val tree = homeTree()
    enter(tree)
    advance(5_000)
    preferences.youtubeHomeEnabled = false
    preferences.youtubeHomeEnabled = true
    shadowOf(Looper.getMainLooper()).idle()
    advance(10_000)
    assertNoClick(tree)
    contentEvent()
    advance(10_000)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `observation and paused protection cancel an armed deadline`() {
    for (observe in listOf(true, false)) {
      preferences.observationMode = false
      preferences.protectionEnabled = true
      val tree = homeTree()
      enter(tree)
      if (observe) preferences.observationMode = true else preferences.protectionEnabled = false
      advance(10_000)
      assertNoClick(tree)
    }
  }

  @Test fun `screen off cancels the visit`() {
    val tree = homeTree()
    enter(tree)
    val power = shadowOf(context.getSystemService(PowerManager::class.java))
    power.setIsInteractive(false)
    context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
    shadowOf(Looper.getMainLooper()).idle()
    power.setIsInteractive(true)
    advance(10_000)
    assertNoClick(tree)
  }

  @Test fun `interrupt reconnect and destroy cancel pending Home actions`() {
    val tree = homeTree()
    enter(tree)
    controller.get().onInterrupt()
    advance(10_000)
    assertNoClick(tree)
    contentEvent()
    // Reconnecting checks the app in front. Another app is there, so only the old deadline could click.
    showRoot(node().apply { packageName = "app.other" })
    connect()
    showRoot(tree.root)
    advance(10_000)
    assertNoClick(tree)
    contentEvent()
    controller.destroy()
    destroyed = true
    advance(10_000)
    assertNoClick(tree)
  }

  @Test fun `reconnecting on Home starts a new ten seconds`() {
    val tree = homeTree()
    enter(tree)
    advance(6_000)
    connect()
    advance(9_999)
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `a settings window cancels the deadline before its accessibility event`() {
    val tree = homeTree()
    enter(tree)
    val safety = AppRuleSafety.fromPackages(context.packageName, setOf("com.android.settings"))
    controller.get().javaClass.getDeclaredField("appRuleSafety").apply { isAccessible = true }.set(controller.get(), safety)
    val settingsRoot = node().apply { packageName = "com.android.settings" }
    val settings = AccessibilityWindowInfo().also {
      shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      shadowOf(it).setRoot(settingsRoot)
    }
    shadowOf(controller.get()).setWindows(listOf(settings))
    advance(10_000)
    assertNoClick(tree)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `Home top tab opens Subs after ten seconds`() {
    val tree = homeTree()
    enter(tree)
    assertTrue(preferences.youtubeHomeObserved)
    advance(9_999)
    assertNoClick(tree)
    advance(1)
    assertEquals(listOf(ACTION_CLICK), shadowOf(tree.subscriptions).performedActions)
  }

  @Test fun `top Subs selection cancels a Home visit`() {
    val tree = homeTree()
    enter(tree)
    advance(5_000)
    tree.home.isSelected = false
    tree.subscriptions.isSelected = true
    contentEvent()
    advance(10_000)
    assertNoClick(tree)
  }

  @Test fun `top tab Home fails open on other or incomplete screens`() {
    for (id in listOf("search_edit_text", "watch_player", "channel_header")) {
      val tree = homeTree()
      shadowOf(tree.root).addChild(node().apply { viewIdResourceName = "$YOUTUBE:id/$id" })
      enter(tree)
      advance(10_000)
      assertNoClick(tree)
    }
    val noResults = homeTree()
    noResults.content.viewIdResourceName = ""
    enter(noResults)
    advance(10_000)
    assertNoClick(noResults)
  }

  @Test fun `top tab Home requires one selected Home and one clickable Subs`() {
    val multipleSelected = homeTree()
    multipleSelected.subscriptions.isSelected = true
    enter(multipleSelected)
    advance(10_000)
    assertNoClick(multipleSelected)

    val duplicateSubs = homeTree()
    shadowOf(duplicateSubs.bar).addChild(topTab("Subs"))
    enter(duplicateSubs)
    advance(10_000)
    assertNoClick(duplicateSubs)

    val notClickable = homeTree()
    notClickable.subscriptions.isClickable = false
    enter(notClickable)
    advance(10_000)
    assertNoClick(notClickable)
  }

  @Test fun `top Home tab outside selected bottom Home fails open`() {
    val tree = homeTree()
    tree.bottomHome.isSelected = false
    enter(tree)
    advance(10_000)
    assertNoClick(tree)
  }

  private data class HomeTree(
    val root: AccessibilityNodeInfo,
    val bar: AccessibilityNodeInfo,
    val home: AccessibilityNodeInfo,
    val subscriptions: AccessibilityNodeInfo,
    val content: AccessibilityNodeInfo,
    val bottomHome: AccessibilityNodeInfo,
    val browse: AccessibilityNodeInfo,
    val bottom: AccessibilityNodeInfo,
  )

  // Synthetic reconstruction of the captured YouTube 21.45.82 Home structure.
  private fun homeTree(subscriptionsFirst: Boolean = false, compact: Boolean = false): HomeTree {
    val root = node()
    val browse = node().apply {
      viewIdResourceName = "$YOUTUBE:id/browse_fragment_layout_coordinator_layout"
      className = "android.widget.ScrollView"
      isScrollable = true
      addAction(ACTION_SCROLL_BACKWARD)
      shadowOf(this).setOnPerformActionListener { action, _ -> action == ACTION_SCROLL_BACKWARD }
    }
    val appbar = node().apply { viewIdResourceName = "$YOUTUBE:id/appbar_layout" }
    val bar = node().apply {
      viewIdResourceName = "$YOUTUBE:id/${if (compact) "home_tabs_bar" else "tabs_bar"}"
      className = "android.widget.HorizontalScrollView"
    }
    val home = topTab("Home").apply { isSelected = true }
    val subscriptions = topTab("Subs")
    val content = node().apply {
      viewIdResourceName = "$YOUTUBE:id/results"
      className = "android.support.v7.widget.RecyclerView"
      isScrollable = true
      addAction(ACTION_SCROLL_BACKWARD)
      shadowOf(this).setOnPerformActionListener { action, _ -> action == ACTION_SCROLL_BACKWARD }
    }
    val contents = node().apply {
      viewIdResourceName = "$YOUTUBE:id/${if (compact) "view_pager" else "pane_fragment_contents"}"
    }
    val bottom = node().apply { viewIdResourceName = "$YOUTUBE:id/pivot_bar" }
    val bottomHome = tab("Home").apply { isSelected = true }
    shadowOf(bottom).addChild(bottomHome)
    val tabs = if (subscriptionsFirst) listOf(subscriptions, home) else listOf(home, subscriptions)
    tabs.forEach { shadowOf(bar).addChild(it) }
    if (compact) {
      shadowOf(browse).addChild(bar)
    } else {
      shadowOf(appbar).addChild(bar)
      shadowOf(browse).addChild(appbar)
    }
    shadowOf(contents).addChild(content)
    shadowOf(browse).addChild(contents)
    shadowOf(root).addChild(browse)
    shadowOf(root).addChild(bottom)
    return HomeTree(root, bar, home, subscriptions, content, bottomHome, browse, bottom)
  }

  private fun topTab(label: String): AccessibilityNodeInfo = tab(label).apply {
    viewIdResourceName = "$YOUTUBE:id/tabs_bar_text_tab_view"
    className = "android.widget.Button"
  }

  private fun tab(label: String): AccessibilityNodeInfo = node().apply {
    contentDescription = label
    isClickable = true
    assertTrue(shadowOf(this).performedActions.isEmpty())
    shadowOf(this).setOnPerformActionListener { action, _ -> action == ACTION_CLICK }
  }

  private fun node(): AccessibilityNodeInfo = AccessibilityNodeInfo.obtain().apply {
    packageName = YOUTUBE
    isVisibleToUser = true
    isEnabled = true
  }

  private fun enter(tree: HomeTree) {
    showRoot(tree.root)
    contentEvent()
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

  private fun withUnavailableChild(root: AccessibilityNodeInfo, block: () -> Unit) {
    val shadow = shadowOf(root)
    val field = shadow.javaClass.getDeclaredField("children").apply { isAccessible = true }
    val children = field.get(shadow) as List<*>
    field.set(shadow, children + listOf(null))
    try {
      block()
    } finally {
      field.set(shadow, children)
    }
  }

  private fun hideNavigation(tree: HomeTree) {
    tree.bar.isVisibleToUser = false
    tree.bottom.isVisibleToUser = false
  }

  private fun scrollEvent(tree: HomeTree) {
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_VIEW_SCROLLED).apply {
      packageName = YOUTUBE
      shadowOf(this).setSourceNode(tree.content)
    })
  }

  private fun contentEvent() {
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      packageName = YOUTUBE
    })
  }

  private fun assertNoClick(tree: HomeTree) {
    assertTrue(shadowOf(tree.subscriptions).performedActions.isEmpty())
  }

  private fun advance(milliseconds: Long) {
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds))
  }

  private fun connect() {
    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(controller.get())
  }

  private companion object {
    const val YOUTUBE = "com.google.android.youtube"
  }
}
