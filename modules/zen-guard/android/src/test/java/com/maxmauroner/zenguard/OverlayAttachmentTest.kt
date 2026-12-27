package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.drawable.StateListDrawable
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers
import java.time.Duration

/** The real service counts a boundary only after Android attaches it, not when addView returns. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [OverlayAttachmentTest.SiteWindowManager::class])
@LooperMode(LooperMode.Mode.PAUSED)
class OverlayAttachmentTest {
  @Test fun `blocking panes name themselves and show keyboard focus on every action`() {
    fun descendants(view: View): List<View> = listOf(view) + if (view is ViewGroup) {
      (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
    } else emptyList()

    fun checkPane(): List<View> {
      runLayoutPass()
      val pane = siteViews().single()
      assertTrue(!pane.accessibilityPaneTitle.isNullOrBlank())
      val views = descendants(pane)
      val buttons = views.filterIsInstance<Button>()
      assertTrue(buttons.isNotEmpty())
      for (button in buttons) {
        val states = button.background as StateListDrawable
        states.state = intArrayOf()
        val resting = states.current
        states.state = intArrayOf(android.R.attr.state_focused)
        assertTrue(resting !== states.current)
      }
      return views
    }

    val ask = AppRuleOverlay(service)
    ask.showAsk(NOTES, "Notes", listOf(5, 10), System.currentTimeMillis(), null, {}, {}, {})
    val mark = checkPane().filterIsInstance<ZenStillMarkView>().single()
    assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, mark.importantForAccessibility)
    ask.hide()
    val pause = XBreakOverlay(service, {}, {})
    pause.show(5, android.os.SystemClock.elapsedRealtime() + 60_000L) {}
    checkPane()
    pause.hide()
  }

  @Test fun `remaining time announces once per final minute including a new short visit`() {
    val manager = shadowOf(service.getSystemService(android.view.accessibility.AccessibilityManager::class.java))
    manager.setEnabled(true)
    fun announcements() = manager.sentAccessibilityEvents.count { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
    var remaining: Long? = 90_000L
    val timer = RemainingTimeOverlay(service, { true }, { remaining })
    fun refresh(time: Long?, expected: Int) {
      remaining = time
      timer.refresh()
      runLayoutPass()
      assertEquals(expected, announcements())
    }
    refresh(90_000L, 0)
    refresh(60_000L, 1)
    refresh(59_000L, 1)
    refresh(null, 1)
    refresh(45_000L, 2)
    refresh(70_000L, 2)
    refresh(60_000L, 3)
    timer.stop()
  }

  private lateinit var context: Context
  private lateinit var controller: ServiceController<ZenGuardAccessibilityService>
  private val service get() = controller.get()

  @get:Rule val tallyDay = SameDayTallyRule()

  @Before fun setUp() {
    SiteWindowManager.failNextAdd = false
    SiteWindowManager.addRequests = 0
    context = RuntimeEnvironment.getApplication()
    HomeFeedStatusFailureRegistry.clearForTests()
    Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
    val preferences = ZenGuardPreferences(context)
    preferences.acceptCurrentConsent()
    preferences.protectionEnabled = true
    preferences.instagramObservationMode = false
    AdultSiteRuleStore(context).apply {
      enabled = true
      add(BLOCKED_HOST)
    }
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(service)
    val safety = AppRuleSafety.fromPackages(context.packageName, setOf("com.android.settings"))
    ReflectionHelpers.setField(service, "appRuleSafety", safety)
    ReflectionHelpers.setField(ReflectionHelpers.getField<WholeAppOwner>(service, "wholeApp"), "appRuleSafety", safety)
  }

  @After fun tearDown() {
    controller.destroy()
    HomeFeedStatusFailureRegistry.clearForTests()
  }

  @Test fun `a site boundary counts once after the delayed attachment`() {
    visitSite(BLOCKED_HOST)
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))

    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))

    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
    assertEquals(1L, stats().total)
  }

  @Test fun `a site boundary hidden before attachment never counts`() {
    visitSite(BLOCKED_HOST)
    leaveBrowser()
    runLayoutPass()
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `a later separate site boundary counts again`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    visitSite(ALLOWED_HOST)
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(2L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `a later site boundary counts after Home dismisses the first`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteHome()
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertTrue(siteViews().singleOrNull()?.isAttachedToWindow == true)
    assertEquals(2L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `Home before attachment rejects the old boundary and counts its replacement`() {
    visitSite(BLOCKED_HOST)
    val lateAttach = pendingAttachment()
    pressSiteHome()
    lateAttach()
    runLayoutPass()
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))

    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `replacement before attachment counts only the current boundary`() {
    visitSite(BLOCKED_HOST)
    val lateAttach = pendingAttachment()
    visitSite(ALLOWED_HOST)
    visitSite(BLOCKED_HOST)
    lateAttach()
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `interrupt before attachment rejects the old boundary`() {
    visitSite(BLOCKED_HOST)
    service.onInterrupt()
    runLayoutPass()
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))

    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `repeat observations before attachment request one boundary`() {
    visitSite(BLOCKED_HOST)
    visitSite(BLOCKED_HOST)
    assertEquals(1, SiteWindowManager.addRequests)
    assertEquals(0L, stats().total)
    runLayoutPass()
    assertEquals(1L, stats().total)
  }

  @Test fun `a failed attachment counts zero and a later observation can retry`() {
    SiteWindowManager.failNextAdd = true
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())

    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `protection off before attachment ends the boundary`() {
    visitSite(BLOCKED_HOST)
    ZenGuardPreferences(context).protectionEnabled = false
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())
  }

  @Test fun `Settings before attachment ends the boundary without a Settings event`() {
    visitSite(BLOCKED_HOST)
    shadowOf(service).setRootInActiveWindow(node("com.android.settings"))
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())
  }

  @Test fun `foreground loss cancels a queued Back recheck`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    leaveBrowser()
    shadowOf(service).setRootInActiveWindow(addressBar(BLOCKED_HOST))
    runRecheck()
    assertTrue(siteViews().isEmpty())
    assertEquals(1L, stats().total)
  }

  @Test fun `Back keeps a blocked boundary and clears it after an allowed observation`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    runRecheck()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
    assertEquals(1, siteViews().size)
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)

    pressSiteButton(R.string.zen_guard_site_go_back)
    shadowOf(service).setRootInActiveWindow(addressBar(ALLOWED_HOST))
    runRecheck()
    assertTrue(siteViews().isEmpty())
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(2L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `protection off during a queued Back recheck ends the boundary`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    ZenGuardPreferences(context).protectionEnabled = false
    runRecheck()
    assertTrue(siteViews().isEmpty())
    assertEquals(1L, stats().total)
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)
  }

  @Test fun `site protection off during a queued Back recheck ends the boundary`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    AdultSiteRuleStore(context).enabled = false
    runRecheck()
    assertTrue(siteViews().isEmpty())
    assertEquals(1L, stats().total)
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)
  }

  @Test fun `a queued Back recheck reads live Settings safety without a Settings event`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    shadowOf(service).setRootInActiveWindow(node("com.android.settings"))
    runRecheck()
    assertTrue(siteViews().isEmpty())
    assertEquals(1L, stats().total)
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)
  }

  @Test fun `Home cancels the old Back recheck before a replacement in the same browser`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_site_go_back)
    pressSiteHome()
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    shadowOf(service).setRootInActiveWindow(addressBar(ALLOWED_HOST))
    runRecheck()
    assertEquals(1, siteViews().size)
    assertEquals(2L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `damaged site rules keep unrelated pages open and explain the saved block`() {
    damageSiteList()
    visitSite(ALLOWED_HOST)
    runLayoutPass()
    assertTrue(siteViews().isEmpty())
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertTrue(siteBoundaryShows(R.string.zen_guard_site_list_unreadable_detail))
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))

    AdultSiteRuleStore(context).resetCustomHosts()
    visitSite(ALLOWED_HOST)
    assertTrue(siteViews().isEmpty())
  }

  @Test fun `a site list that becomes unreadable replaces the ordinary boundary`() {
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertTrue(siteBoundaryShows(R.string.zen_guard_site_detail))

    damageSiteList()
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertTrue(siteBoundaryShows(R.string.zen_guard_site_list_unreadable_detail))
    assertEquals(1, siteViews().size)
  }

  @Test fun `an enabled flag of the wrong type keeps the site boundary`() {
    sitePreferences().edit().putString("enabled", "false").commit()
    visitSite(BLOCKED_HOST)
    runLayoutPass()
    assertEquals(1, siteViews().size)
  }

  @Test fun `destroy and reconnect reject the old attachment and accept a fresh boundary`() {
    visitSite(BLOCKED_HOST)
    val lateAttach = pendingAttachment()
    controller.destroy()
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(service)
    visitSite(BLOCKED_HOST)
    lateAttach()
    assertEquals(0L, stats().total)
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `an Instagram boundary counts once after the delayed attachment`() {
    observeExplore()
    assertEquals(0L, count(EnforcementReason.INSTAGRAM_EXPLORE))

    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_EXPLORE))
  }

  @Test fun `repeat Instagram observations count one stop and one attachment`() {
    observeExplore()
    observeExplore()
    runLayoutPass()
    observeExplore()
    runLayoutPass()
    assertEquals(1, stoppedToday())
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_EXPLORE))
    assertTrue(siteViews().single().isAttachedToWindow)
  }

  @Test fun `repeat Instagram observations before attachment request one boundary`() {
    observeExplore()
    observeExplore()
    assertEquals(1, SiteWindowManager.addRequests)
    runLayoutPass()
    assertEquals(1L, stats().total)
  }

  @Test fun `Settings before Instagram attachment ends the boundary without a Settings event`() {
    observeExplore()
    shadowOf(service).setRootInActiveWindow(node("com.android.settings"))
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())
  }

  @Test fun `protection off before Instagram attachment ends the boundary`() {
    observeExplore()
    ZenGuardPreferences(context).protectionEnabled = false
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())
  }

  @Test fun `Open Messages ends an Explore boundary so a later visit counts again`() {
    observeExplore()
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_open_messages)
    assertTrue(siteViews().isEmpty())
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_BACK), shadowOf(service).globalActionsPerformed)

    openInstagramInbox()
    observeExplore()
    runLayoutPass()
    assertEquals(2, stoppedToday())
    assertEquals(2L, count(EnforcementReason.INSTAGRAM_EXPLORE))
  }

  @Test fun `Go to messages ends a Home boundary so the next one counts again`() {
    lockInstagramHome()
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_go_to_messages)
    assertTrue(siteViews().isEmpty())

    openInstagramInbox()
    observeInstagramHome()
    runLayoutPass()
    assertEquals(2, stoppedToday())
    assertEquals(2L, count(EnforcementReason.INSTAGRAM_HOME))
  }

  @Test fun `Go home leaves a Home boundary through the launcher`() {
    lockInstagramHome()
    runLayoutPass()
    pressSiteButton(R.string.zen_guard_go_home)
    assertTrue(siteViews().isEmpty())
    assertEquals(listOf(AccessibilityService.GLOBAL_ACTION_HOME), shadowOf(service).globalActionsPerformed)
  }

  @Test fun `an ended Instagram boundary ignores its late attachment`() {
    observeExplore()
    val lateAttach = pendingAttachment()
    deliver(NOTES, node(NOTES), AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    observeExplore()
    lateAttach()
    assertEquals(0L, stats().total)

    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_EXPLORE))
    assertEquals(2, stoppedToday())
  }

  @Test fun `a failed Instagram attachment counts zero and a later observation retries`() {
    SiteWindowManager.failNextAdd = true
    observeExplore()
    runLayoutPass()
    assertEquals(0L, stats().total)
    assertTrue(siteViews().isEmpty())

    observeExplore()
    runLayoutPass()
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_EXPLORE))
    assertEquals(1, stoppedToday())
  }

  @Test fun `a Settings event removes an attached Instagram boundary`() {
    observeExplore()
    runLayoutPass()
    deliver("com.android.settings", node("com.android.settings"), AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
    assertTrue(siteViews().isEmpty())
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_EXPLORE))
  }

  private fun observeExplore() = deliver(INSTAGRAM, node(INSTAGRAM, "$INSTAGRAM:id/explore_grid"))

  private fun observeInstagramHome() = deliver(INSTAGRAM, node(INSTAGRAM, "$INSTAGRAM:id/feed_recycler_view"))

  private fun openInstagramInbox() = deliver(INSTAGRAM, node(INSTAGRAM, "$INSTAGRAM:id/direct_inbox"))

  private fun lockInstagramHome() {
    observeInstagramHome()
    ShadowSystemClock.advanceBy(Duration.ofMinutes(5))
    observeInstagramHome()
  }

  private fun stoppedToday() = DailyTally(context).counts(System.currentTimeMillis()).stopped

  private fun visitSite(host: String) =
    deliver(CHROME, addressBar(host))

  private fun addressBar(host: String) = node(CHROME, "$CHROME:id/url_bar").apply { text = host }

  /** Leaving for an app with no browser window clears the site boundary unconditionally. */
  private fun leaveBrowser() =
    deliver(NOTES, node(NOTES), AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)

  private fun siteViews(): List<View> =
    Shadow.extract<ShadowWindowManagerImpl>(service.getSystemService(WindowManager::class.java)).views

  private fun sitePreferences() = context.getSharedPreferences("zen_guard_adult_sites", Context.MODE_PRIVATE)

  private fun damageSiteList() {
    sitePreferences().edit().putString("custom_hosts", "[\"example.com\"").commit()
  }

  private fun siteBoundaryShows(text: Int): Boolean {
    val matches = ArrayList<View>()
    siteViews().single().findViewsWithText(matches, service.getString(text), View.FIND_VIEWS_WITH_TEXT)
    return matches.isNotEmpty()
  }

  private fun pressSiteHome() = pressSiteButton(R.string.zen_guard_go_home)

  private fun pressSiteButton(label: Int) {
    val matches = ArrayList<View>()
    siteViews().forEach {
      it.findViewsWithText(matches, service.getString(label), View.FIND_VIEWS_WITH_TEXT)
    }
    matches.filterIsInstance<Button>().single().performClick()
  }

  private fun pendingAttachment(): () -> Unit {
    val view = siteViews().single()
    val listenerInfo = ReflectionHelpers.getField<Any>(view, "mListenerInfo")
    val listeners = ReflectionHelpers.getField<List<View.OnAttachStateChangeListener>>(
      listenerInfo, "mOnAttachStateChangeListeners",
    ).toList()
    return { listeners.forEach { it.onViewAttachedToWindow(view) } }
  }

  private fun runRecheck() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350))

  @Implements(className = "android.view.WindowManagerImpl", isInAndroidSdk = false)
  class SiteWindowManager : ShadowWindowManagerImpl() {
    @Implementation
    override fun addView(view: View, params: ViewGroup.LayoutParams) {
      addRequests++
      if (failNextAdd) {
        failNextAdd = false
        throw WindowManager.BadTokenException("Rejected test boundary")
      }
      super.addView(view, params)
    }

    companion object {
      var failNextAdd = false
      var addRequests = 0
    }
  }

  private fun deliver(
    packageName: String,
    root: AccessibilityNodeInfo,
    type: Int = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
  ) {
    shadowOf(service).setRootInActiveWindow(root)
    service.onAccessibilityEvent(AccessibilityEvent.obtain(type).apply { this.packageName = packageName })
  }

  private fun node(packageName: String, viewId: String? = null) = AccessibilityNodeInfo.obtain().apply {
    this.packageName = packageName
    viewIdResourceName = viewId
    isVisibleToUser = true
  }

  private fun runLayoutPass() = shadowOf(Looper.getMainLooper()).idle()

  private fun stats() = EnforcementStatsStore(context).snapshot()

  private fun count(reason: EnforcementReason) = stats().counts[reason.key]

  private companion object {
    const val CHROME = "com.android.chrome"
    const val INSTAGRAM = "com.instagram.android"
    const val NOTES = "com.example.notes"
    const val BLOCKED_HOST = "blocked.example"
    const val ALLOWED_HOST = "allowed.example"
  }
}
