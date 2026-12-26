package com.maxmauroner.zenguard

import android.content.Context
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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

/** A page that finishes loading while the rules database opens sends its last event too early. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ServiceStartupInspectionTest {
  private lateinit var context: Context
  private lateinit var load: DelayedRuleLoad
  private lateinit var controller: ServiceController<ZenGuardAccessibilityService>

  @Before fun setUp() {
    context = RuntimeEnvironment.getApplication()
    HomeFeedStatusFailureRegistry.clearForTests()
    Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
    ZenGuardPreferences(context).apply {
      acceptCurrentConsent()
      protectionEnabled = true
    }
    AdultSiteRuleStore(context).apply {
      enabled = true
      add("example.com")
    }
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    load = DelayedRuleLoad(context)
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    ZenGuardAccessibilityService::class.java.getDeclaredMethod("onServiceConnected").apply {
      isAccessible = true
    }.invoke(controller.get())
  }

  @After fun tearDown() {
    controller.destroy()
    load.close()
    HomeFeedStatusFailureRegistry.clearForTests()
  }

  @Test fun `a blocked page left still during startup is blocked without another event`() {
    show(page("example.com"))
    contentEvent()
    assertFalse(blockerShowing())

    finishLoading()

    assertTrue(blockerShowing())
    assertEquals(1L, blockedSites())
  }

  @Test fun `Instagram Explore left still during startup is blocked without another event`() {
    ZenGuardPreferences(context).instagramObservationMode = false
    show(node(INSTAGRAM).apply { viewIdResourceName = "$INSTAGRAM:id/explore_action_bar" })
    finishLoading()
    assertEquals(1L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.INSTAGRAM_EXPLORE.key] ?: 0L)
  }

  @Test fun `an allowed page left still during startup stays open`() {
    show(page("example.org"))
    contentEvent()
    finishLoading()
    assertFalse(blockerShowing())
  }

  @Test fun `switching away before the rules load leaves the new app alone`() {
    show(page("example.com"))
    contentEvent()
    show(node("app.other"))
    finishLoading()
    assertFalse(blockerShowing())
    assertEquals(0L, blockedSites())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an app card keeps priority over the startup page check`() {
    AppLimitStore(context).apply {
      setLimit(CHROME, 1)
      addUsage(CHROME, 60_000L, System.currentTimeMillis())
    }
    show(page("example.com"))
    contentEvent()
    finishLoading()
    assertFalse(blockerShowing())
    assertEquals(1L, EnforcementStatsStore(context).snapshot().counts[EnforcementReason.APP_LIMIT.key])
  }

  @Test fun `Android Settings stays open when the rules finish loading`() {
    show(node("com.android.settings"))
    finishLoading()
    assertFalse(blockerShowing())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  private fun finishLoading() {
    load.finish()
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20))
  }

  private fun page(host: String) = node(CHROME).apply {
    viewIdResourceName = "$CHROME:id/url_bar"
    text = host
  }

  private fun node(name: String) = AccessibilityNodeInfo.obtain().apply {
    packageName = name
    isVisibleToUser = true
  }

  private fun show(root: AccessibilityNodeInfo) {
    val window = AccessibilityWindowInfo().also {
      shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
      shadowOf(it).setRoot(root)
    }
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(root)
      setWindows(listOf(window))
    }
  }

  private fun contentEvent() {
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      packageName = CHROME
    })
  }

  private fun blockedSites() = EnforcementStatsStore(context).snapshot().counts[EnforcementReason.BLOCKED_SITE.key] ?: 0L

  private fun blockerShowing(): Boolean {
    val windows = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java))
    val matches = ArrayList<View>()
    windows.views.forEach {
      it.findViewsWithText(matches, context.getString(R.string.zen_guard_site_go_back), View.FIND_VIEWS_WITH_TEXT)
    }
    return matches.any { it.isAttachedToWindow }
  }

  private companion object {
    const val CHROME = "com.android.chrome"
    const val INSTAGRAM = "com.instagram.android"
  }
}
