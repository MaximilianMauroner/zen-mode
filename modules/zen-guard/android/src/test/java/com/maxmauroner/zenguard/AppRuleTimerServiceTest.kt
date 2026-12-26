package com.maxmauroner.zenguard

import android.animation.ValueAnimator
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.graphics.Rect
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Button
import android.widget.TextView
import java.time.Duration
import java.time.Instant
import java.util.TimeZone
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
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowWindowManagerImpl
import org.robolectric.util.ReflectionHelpers

/** Exercise the actual service with its own overlay above the guarded app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [AppRuleTimerServiceTest.AppWindowNodeShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class AppRuleTimerServiceTest {
  private lateinit var context: Context
  private lateinit var controller: ServiceController<ZenGuardAccessibilityService>
  private lateinit var originalZone: TimeZone
  private var destroyed = false

  /** Window roots are cloned, so view-ID queries must work on the cloned shadow tree too. */
  @Implements(AccessibilityNodeInfo::class)
  class AppWindowNodeShadow : ShadowAccessibilityNodeInfo() {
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
    originalZone = TimeZone.getDefault()
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    context = RuntimeEnvironment.getApplication()
    HomeFeedStatusFailureRegistry.clearForTests()
    Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
    ZenGuardPreferences(context).apply {
      acceptCurrentConsent()
      protectionEnabled = true
    }
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    val startElapsed = SystemClock.elapsedRealtime()
    val startWall = Instant.parse("2026-10-13T23:59:55Z").toEpochMilli()
    wholeApp().appRuleWallClock = { startWall + SystemClock.elapsedRealtime() - startElapsed }
    controller.get().javaClass.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(controller.get())
  }

  @After fun tearDown() {
    if (!destroyed) controller.destroy()
    TimeZone.setDefault(originalZone)
    HomeFeedStatusFailureRegistry.clearForTests()
  }

  @Test fun `rolling card updates and releases the same app at the first regained access without events`() {
    val rolling = RollingLimitStore(context)
    rolling.setRule(APP, 1, 15)
    val wallNow = wallNow()
    rolling.addUsage(APP, 60_000L, wallNow - 900_000L + 5_000L)
    rolling.addUsage(APP, 20_000L, wallNow)
    openApp(APP)
    showOverlayWindow(APP)
    assertTrue(texts().contains("Available again in 0:05"))
    val usageWhileBlocked = rolling.usedMs(APP, wallNow())

    advance(Duration.ofSeconds(1))
    assertTrue(texts().contains("Available again in 0:04"))
    assertEquals(usageWhileBlocked, rolling.usedMs(APP, wallNow()))
    assertEquals(1L, count(EnforcementReason.ROLLING_LIMIT))

    advance(Duration.ofSeconds(5))
    assertNull(overlay().requestedPackage())
    assertFalse(rolling.isOver(APP, wallNow()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an app with no earned time is closed and the card opens its habit app`() {
    installLauncher(OTHER_APP)
    EarnedTimeStore(context).setRule(APP, EarnRule(OTHER_APP, 30, 5))

    openApp(APP)
    showOverlayWindow(APP)

    assertEquals(AppRuleOverlayMode.EARN, overlay().mode)
    assertEquals(1L, count(EnforcementReason.EARNED_TIME))
    views().filterIsInstance<Button>().single { it.text == "Open $OTHER_APP" }.performClick()
    assertNull(overlay().requestedPackage())
    assertEquals(OTHER_APP, shadowOf(controller.get()).nextStartedActivity?.`package`)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `habit time earns time in proportion and using it closes the app again`() {
    installLauncher(OTHER_APP)
    val earned = EarnedTimeStore(context).apply { setRule(APP, EarnRule(OTHER_APP, 2, 1)) }

    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    advance(Duration.ofSeconds(60))
    val balance = earned.balanceMs(APP)
    assertTrue("balance=$balance", balance in 22_500L..30_000L)

    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    assertNull(overlay().requestedPackage())

    advance(Duration.ofSeconds(45))
    assertEquals(0L, earned.balanceMs(APP))
    assertEquals(AppRuleOverlayMode.EARN, overlay().mode)
  }

  @Test fun `existing circular habits cannot leave both apps permanently blocked`() {
    installLauncher(APP)
    installLauncher(OTHER_APP)
    val earned = EarnedTimeStore(context)
    earned.setRule(APP, EarnRule(OTHER_APP, 5, 1))
    earned.setRule(OTHER_APP, EarnRule(APP, 5, 1))
    for (name in listOf(APP, OTHER_APP)) {
      assertTrue(earned.rulesOrThrow().suspendedByCycle(name))
      showAppWindows(name)
      windowEvent(name)
      assertNull(overlay().requestedPackage())
    }
    earned.removeRule(OTHER_APP)
    assertFalse(earned.rulesOrThrow().suspendedByCycle(APP))
    openApp(APP)
    assertEquals(AppRuleOverlayMode.EARN, overlay().mode)
  }

  @Test fun `an earned-time app stays open while its habit app cannot be launched`() {
    EarnedTimeStore(context).setRule(APP, EarnRule(OTHER_APP, 30, 5))

    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(20))

    assertNull(overlay().requestedPackage())
    assertEquals(0L, count(EnforcementReason.EARNED_TIME))
  }

  @Test fun `end screen defaults to focus`() {
    assertEquals(EndScreen.FOCUS, ZenGuardPreferences(context).endScreen)
    context.getSharedPreferences("zen_guard_preferences", Context.MODE_PRIVATE).edit().putString("end_screen", "unknown").commit()
    assertEquals(EndScreen.FOCUS, ZenGuardPreferences(context).endScreen)
  }

  @Test fun `a failed Room read honors deletions and retries without opening settings`() = verifyRoomRetry(true)

  @Test fun `a damaged backup never resurrects legacy rules and recovery inspects live focus`() = verifyRoomRetry(false)

  private fun verifyRoomRetry(validBackup: Boolean) {
    fun field(name: String) = AppPolicies::class.java.getDeclaredField(name).apply { isAccessible = true }
    val worker = field("worker").get(AppPolicies) as java.util.concurrent.ExecutorService
    val daily = AppLimitStore(context)
    daily.setLimit(OTHER_APP, 1)
    daily.setLimit("pending.app", 7, guidedVisitPending = true)
    worker.submit {
      AppPolicies.replace(context, """[
        {"packageName":"$OTHER_APP","revision":1,"rule":null},
        {"packageName":"$APP","revision":0,"rule":{"mode":"visit","sessionMinutes":5,"cooldownMinutes":1}}
      ]""")
    }.get()
    val db = field("database").get(AppPolicies) as RuleDatabase
    try {
      if (!validBackup) {
        context.getSharedPreferences("zen_rule_backup", Context.MODE_PRIVATE).edit().putString("rows", "[]").commit()
      }
      val sql = db.openHelper.writableDatabase
      sql.execSQL("ALTER TABLE AppPolicy RENAME TO temporarily_missing")
      field("snapshot").set(AppPolicies, null)
      showAppWindows(APP)
      controller.get().javaClass.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(controller.get())
      worker.submit {}.get()
      advance(Duration.ofMillis(50))
      assertNull(daily.enforcedLimits()[OTHER_APP])
      assertEquals(7, daily.enforcedLimits()["pending.app"])
      assertEquals(if (validBackup) APP else null, overlay().requestedPackage())
      assertNull(field("snapshot").get(AppPolicies))
      assertFalse(AccessibilityAccess.isReady())

      sql.execSQL("ALTER TABLE temporarily_missing RENAME TO AppPolicy")
      advance(Duration.ofSeconds(3))
      worker.submit {}.get()
      advance(Duration.ofMillis(50))
      assertEquals(2, AppPolicies.revisions()[OTHER_APP])
      assertTrue(AccessibilityAccess.isReady())
      assertEquals(APP, overlay().requestedPackage())
    } finally {
      db.close()
      field("snapshot").set(AppPolicies, null)
      field("database").set(AppPolicies, null)
    }
  }

  @Test fun `daily limit shows the kids card`() {
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    openApp(APP)
    assertTrue(texts().contains("Time's up.\nGo play."))
    views().filterIsInstance<Button>().single().performClick()
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
  }

  @Implements(MediaController.TransportControls::class)
  class PlaybackControlsShadow {
    val commands = mutableListOf<String>()

    @Implementation
    protected fun pause() {
      commands.add("pause")
    }

    @Implementation
    protected fun stop() {
      commands.add("stop")
    }
  }

  @Test
  @Config(shadows = [PlaybackControlsShadow::class])
  fun `leaving a limit card controls only playing sessions from the exited app`() {
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(
      ComponentName(context, YouTubeNotificationAccess::class.java), true,
    )
    val manager = shadowOf(context.getSystemService(MediaSessionManager::class.java))
    fun session(packageName: String, state: Int, actions: Long): PlaybackControlsShadow {
      val media = Shadow.newInstanceOf(MediaController::class.java)
      val controls = Shadow.newInstanceOf(MediaController.TransportControls::class.java)
      ReflectionHelpers.setField(media, "mTransportControls", controls)
      shadowOf(media).setPackageName(packageName)
      shadowOf(media).setPlaybackState(PlaybackState.Builder().setState(state, 0L, 1f).setActions(actions).build())
      manager.addController(media)
      return Shadow.extract(controls)
    }

    val playing = session(APP, PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PAUSE)
    val stopOnly = session(APP, PlaybackState.STATE_PLAYING, PlaybackState.ACTION_STOP)
    val paused = session(APP, PlaybackState.STATE_PAUSED, PlaybackState.ACTION_PAUSE)
    val unrelated = session(OTHER_APP, PlaybackState.STATE_PLAYING, PlaybackState.ACTION_PAUSE)
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    openApp(APP)

    assertTrue(playing.commands.isEmpty())
    views().filterIsInstance<Button>().single().performClick()

    assertEquals(listOf("pause"), playing.commands)
    assertEquals(listOf("stop"), stopOnly.commands)
    assertTrue(paused.commands.isEmpty())
    assertTrue(unrelated.commands.isEmpty())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
  }

  @Test fun `daily limit with end screen off goes home without a card`() {
    ZenGuardPreferences(context).endScreen = EndScreen.OFF
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
  }

  @Test fun `off retries home on the next tick when the capped app remains in front`() {
    wholeApp().appRuleWallClock = { Instant.parse("2026-10-13T12:00:00Z").toEpochMilli() }
    ZenGuardPreferences(context).endScreen = EndScreen.OFF
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(6))
    assertEquals(2, shadowOf(controller.get()).globalActionsPerformed.size)
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
  }

  private fun showSplitCard(vararg panes: String) {
    val card = node(context.packageName)
    val cover = window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, card)
    shadowOf(cover).setActive(true)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(card)
      setWindows(listOf(cover) + panes.map { window(AccessibilityWindowInfo.TYPE_APPLICATION, node(it)) })
    }
  }

  @Test fun `split card stays over the first pane until it closes`() = verifySplitCard(APP, OTHER_APP)

  @Test fun `split card stays over the second pane until it closes`() = verifySplitCard(OTHER_APP, APP)

  private fun verifySplitCard(first: String, second: String) {
    advance(Duration.ofSeconds(6))
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    openApp(APP)
    showSplitCard(first, second)
    advance(Duration.ofMillis(2_100))
    assertEquals(APP, overlay().requestedPackage())
    showSplitCard(OTHER_APP)
    advance(Duration.ofMillis(1_100))
    assertNull(overlay().requestedPackage())
  }

  @Test fun `split card starts a visit in the second pane`() {
    IntentAppStore(context).setIntent(APP, 1, 0)
    openApp(APP)
    showSplitCard(OTHER_APP, APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until ") }.performClick()
    assertNull(overlay().requestedPackage())
    assertEquals(60_000L, wholeApp().privateField<IntentSessionTracker>("intentSessions").remainingMs(APP, SystemClock.elapsedRealtime()))
  }

  @Test fun `split screen focus alone blocks a spent app and releases the other app`() {
    advance(Duration.ofSeconds(6))
    val limits = AppLimitStore(context)
    limits.setLimit(APP, 1)
    limits.addUsage(APP, 60_000L, wallNow())
    limits.setLimit(OTHER_APP, 2)
    val spent = node(APP)
    val free = node(OTHER_APP)
    val left = window(AccessibilityWindowInfo.TYPE_APPLICATION, spent)
    val right = window(AccessibilityWindowInfo.TYPE_APPLICATION, free)
    fun focus(root: AccessibilityNodeInfo) {
      shadowOf(left).setActive(root === spent)
      shadowOf(right).setActive(root === free)
      shadowOf(controller.get()).apply {
        setWindows(listOf(left, right))
        setRootInActiveWindow(root)
      }
    }
    focus(free)
    windowEvent(OTHER_APP)
    advance(Duration.ofSeconds(2))
    focus(spent)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertEquals(APP, overlay().requestedPackage())
    advance(Duration.ofSeconds(3))
    focus(free)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
    assertNull(overlay().requestedPackage())
    assertEquals(2_000L, limits.usageToday(wallNow())[OTHER_APP])
  }

  @Test fun `daily cap covers the focused app with PiP above it`() = verifyPipCap(true)

  @Test fun `daily cap covers the focused app with PiP below it`() = verifyPipCap(false)

  private fun verifyPipCap(videoFirst: Boolean) {
    advance(Duration.ofSeconds(6))
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    val root = node(APP)
    val app = window(AccessibilityWindowInfo.TYPE_APPLICATION, root)
    shadowOf(app).setActive(true)
    val video = window(AccessibilityWindowInfo.TYPE_APPLICATION, node(OTHER_APP))
    shadowOf(video).setPictureInPicture(true)
    val apps = if (videoFirst) listOf(video, app) else listOf(app, video)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(root)
      setWindows(apps)
    }
    windowEvent(APP)
    assertEquals(APP, overlay().requestedPackage())
    val card = node(context.packageName)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(card)
      setWindows(listOf(window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, card)) + apps)
    }
    advance(Duration.ofSeconds(16))
    assertEquals(APP, overlay().requestedPackage())
    assertTrue(overlay().isShowing())
  }

  @Test fun `daily kids card survives window events and a tick`() {
    wholeApp().appRuleWallClock = { Instant.parse("2026-10-13T12:00:00Z").toEpochMilli() }
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    openApp(APP)
    showOverlayWindow(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(16))
    assertEquals(AppRuleOverlayMode.KIDS_END, overlay().mode)
    assertTrue(overlay().isShowing())
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
  }

  @Test fun `kids entrance plays once across window events and refresh`() {
    wholeApp().appRuleWallClock = { Instant.parse("2026-10-13T12:00:00Z").toEpochMilli() }
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    showAppWindows(APP)
    windowEvent(APP)
    val root = overlay().privateField<View>("root")
    val title = views().filterIsInstance<TextView>().single { it.text == "Time's up.\nGo play." }
    val button = views().filterIsInstance<Button>().single()
    assertTrue(title.alpha < 1f)
    assertTrue(title.scaleX < 1f)
    assertTrue(button.isEnabled)
    showOverlayWindow(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(2))
    assertEquals(1f, title.alpha, 0f)
    assertEquals(1f, title.scaleX, 0f)
    assertEquals(1f, title.scaleY, 0f)
    assertEquals(1f, button.alpha, 0f)
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    assertTrue(root === overlay().privateField<View>("root"))
    val currentTitle = views().filterIsInstance<TextView>().single { it.text == "Time's up.\nGo play." }
    val currentButton = views().filterIsInstance<Button>().single()
    assertEquals(1f, currentTitle.alpha, 0f)
    assertEquals(1f, currentTitle.scaleX, 0f)
    assertEquals(1f, currentButton.alpha, 0f)
  }

  @Test fun `hiding kids card ends entrance animators`() {
    ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    openApp(APP)
    val title = views().filterIsInstance<TextView>().single { it.text == "Time's up.\nGo play." }
    val button = views().filterIsInstance<Button>().single()
    val animators = overlay().privateField<List<android.animation.ObjectAnimator>>("entranceAnimators")
    animators.forEach { it.start() }
    assertTrue(animators.any { it.isStarted })
    overlay().hide()
    assertTrue(animators.none { it.isStarted })
    assertEquals(1f, title.alpha, 0f)
    assertEquals(1f, title.scaleX, 0f)
    assertEquals(1f, title.scaleY, 0f)
    assertEquals(1f, button.alpha, 0f)
  }

  @Test fun `kids entrance is immediate when animations are disabled`() {
    val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
    setScale.invoke(null, 0f)
    try {
      ZenGuardPreferences(context).endScreen = EndScreen.KIDS
      AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
      openApp(APP)
      val title = views().filterIsInstance<TextView>().single { it.text == "Time's up.\nGo play." }
      val button = views().filterIsInstance<Button>().single()
      assertEquals(1f, title.alpha, 0f)
      assertEquals(1f, title.scaleX, 0f)
      assertEquals(1f, title.scaleY, 0f)
      assertEquals(1f, button.alpha, 0f)
      assertTrue(button.isEnabled)
    } finally {
      setScale.invoke(null, 1f)
    }
  }

  @Test @Config(sdk = [24]) fun `kids entrance respects disabled animation on Android 7`() {
    Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    try {
      overlay().showKids(APP, APP, {}, {})
      val title = views().filterIsInstance<TextView>().single { it.text == "Time's up.\nGo play." }
      val button = views().filterIsInstance<Button>().single()
      assertEquals(1f, title.alpha, 0f)
      assertEquals(1f, title.scaleX, 0f)
      assertEquals(1f, button.alpha, 0f)
      assertTrue(button.isEnabled)
    } finally {
      Settings.Global.putFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    }
  }

  @Test fun `daily cap is recorded when a timed kids card is already showing`() {
    wholeApp().appRuleWallClock = { Instant.parse("2026-10-13T12:00:00Z").toEpochMilli() }
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    startTimedVisit()
    advance(Duration.ofMillis(60_020))
    showOverlayWindow(APP)
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, wallNow()) }
    windowEvent(APP)
    assertEquals(AppRuleOverlayMode.KIDS_END, overlay().mode)
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
  }

  @Test fun `timed visit with kids end screen shows the kids card`() {
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(APP)
    advance(Duration.ofMillis(60_020L))
    assertTrue(texts().contains("Time's up.\nGo play."))
  }

  @Test fun `timed visit with end screen off goes home without a card`() {
    ZenGuardPreferences(context).endScreen = EndScreen.OFF
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(APP)
    advance(Duration.ofMillis(60_020L))
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
  }

  @Test fun `timed kids card survives refresh and closes after an unobserved app switch`() {
    ZenGuardPreferences(context).endScreen = EndScreen.KIDS
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(APP)
    advance(Duration.ofMillis(60_020))
    windowEvent(APP)
    advance(Duration.ofSeconds(2))
    assertEquals(AppRuleOverlayMode.KIDS_END, overlay().mode)
    showAppWindows(OTHER_APP)
    advance(Duration.ofSeconds(2))
    assertNull(overlay().requestedPackage())
  }

  @Test fun `rolling and earned rules retain their cards under alternative end screens`() {
    installLauncher("habit.app")
    listOf(EndScreen.KIDS to APP, EndScreen.OFF to OTHER_APP).forEach { (screen, app) ->
      ZenGuardPreferences(context).endScreen = screen
      RollingLimitStore(context).apply { setRule(app, 1, 15); addUsage(app, 60_000L, wallNow()) }
      openApp(app)
      assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    }
    listOf(EndScreen.KIDS to "earned.kids", EndScreen.OFF to "earned.off").forEach { (screen, app) ->
      ZenGuardPreferences(context).endScreen = screen
      EarnedTimeStore(context).setRule(app, EarnRule("habit.app", 30, 5))
      openApp(app)
      assertEquals(AppRuleOverlayMode.EARN, overlay().mode)
    }
  }

  @Test fun `daily cap during a visit uses the selected end screen`() {
    listOf(EndScreen.KIDS to APP, EndScreen.OFF to OTHER_APP).forEach { (screen, app) ->
      ZenGuardPreferences(context).endScreen = screen
      IntentAppStore(context).setIntent(app, 1, 1)
      openApp(app)
      views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
      showAppWindows(app)
      AppLimitStore(context).apply { setLimit(app, 1); addUsage(app, 60_000L, wallNow()) }
      windowEvent(app)
      advance(Duration.ofMillis(20))
      if (screen == EndScreen.KIDS) assertEquals(AppRuleOverlayMode.KIDS_END, overlay().mode)
      else {
        assertNull(overlay().requestedPackage())
        assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
      }
    }
  }

  @Test fun `off stops dispatch to the feed and counts one stop per launch`() {
    ZenGuardPreferences(context).apply { endScreen = EndScreen.OFF; observationMode = false; shortsEnabled = true }
    AppLimitStore(context).apply { setLimit(YOUTUBE, 1); addUsage(YOUTUBE, 60_000L, wallNow()) }
    val (root, home) = youtubeRoot(1)
    showContentAppWindow(root)
    windowEvent(YOUTUBE)
    windowEvent(YOUTUBE)
    contentEvent(YOUTUBE)
    contentEvent(YOUTUBE)
    advance(Duration.ofMillis(20))
    assertTrue(shadowOf(home).performedActions.isEmpty())
    assertEquals(0, ZenGuardPreferences(context).detectionCount)
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    showContentAppWindow(root)
    windowEvent(YOUTUBE)
    assertEquals(2L, count(EnforcementReason.APP_LIMIT))
  }

  @Test fun `off stops feed dispatch after a timed visit expires`() {
    ZenGuardPreferences(context).apply { endScreen = EndScreen.OFF; observationMode = false; shortsEnabled = true }
    IntentAppStore(context).setIntent(YOUTUBE, 1, 1)
    openApp(YOUTUBE)
    showOverlayWindow(YOUTUBE)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    val (root, home) = youtubeRoot(1)
    showContentAppWindow(root)
    advance(Duration.ofMillis(60_020))
    contentEvent(YOUTUBE)
    contentEvent(YOUTUBE)
    assertTrue(shadowOf(home).performedActions.isEmpty())
    assertEquals(0, ZenGuardPreferences(context).detectionCount)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.contains(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
  }

  @Test fun `daily midnight reset closes an idle card and does not charge blocked time`() {
    val daily = AppLimitStore(context)
    daily.setLimit(APP, 1)
    daily.addUsage(APP, 60_000L, wallNow())
    openApp(APP)
    showOverlayWindow(APP)
    assertTrue(texts().contains("Available again in 0:05"))
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))

    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertFalse(daily.isOverBudget(APP, wallNow()))
    assertEquals(0L, daily.usageToday(wallNow())[APP] ?: 0L)
  }

  @Test fun `overlapping daily rolling and downtime rules release only when all have cleared`() {
    val now = wallNow()
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 60_000L, now) }
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, now - 900_000L + 10_000L)
    }
    IntentAppStore(context).apply { setIntent(APP, 1, 1); recordSessionEnd(APP, now - 45_000L, SystemClock.elapsedRealtime() - 45_000L) }
    openApp(APP)
    showOverlayWindow(APP)
    assertTrue(texts().contains("Available again in 0:15"))
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
    assertEquals(0L, count(EnforcementReason.ROLLING_LIMIT))
    assertEquals(1L, EnforcementStatsStore(context).snapshot().total)

    advance(Duration.ofSeconds(6))
    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    val diagnostic = "texts=${texts()}; wall=${wallNow()}; elapsed=${SystemClock.elapsedRealtime()}; " +
      "dailyAt=${AppLimitStore(context).availableAgainAt(APP, wallNow())}; " +
      "rollingAt=${RollingLimitStore(context).availableAgainAt(APP, wallNow())}; " +
      "cooldownMs=${IntentAppStore(context).cooldownRemainingMs(APP, wallNow())}"
    // The one-second display callback can sample just before this arbitrary read.
    assertTrue(diagnostic, texts().any { it == "Available again in 0:09" || it == "Available again in 0:10" })
    advance(Duration.ofSeconds(5))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    advance(Duration.ofSeconds(5))
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertTrue(texts().any { it.startsWith("1 min · until") })
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `untouched timed visit ends with a live downtime card then offers Start`() {
    ZenGuardPreferences(context).showRemainingTime = true
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    assertEquals(1L, count(EnforcementReason.TIMED_VISIT))
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    assertNull(overlay().requestedPackage())
    showAppWindows(APP)

    advance(Duration.ofSeconds(1))
    assertTrue(remainingTimeView()?.text.toString() in setOf("1:00 left", "0:59 left"))
    advance(Duration.ofSeconds(2))
    assertTrue(remainingTimeView()?.text.toString() in setOf("0:58 left", "0:57 left"))
    advance(Duration.ofMillis(57_020L))
    showOverlayWindow(APP)
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertNull(remainingTimeView())
    assertTrue(texts().contains("Available again in 1:00"))
    assertEquals(2L, count(EnforcementReason.TIMED_VISIT))
    advance(Duration.ofSeconds(1))
    assertTrue(texts().contains("Available again in 0:59"))
    assertEquals(2L, count(EnforcementReason.TIMED_VISIT))
    advance(Duration.ofSeconds(60))
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertTrue(texts().any { it.startsWith("1 min · until") })
  }

  @Test fun `saving an unchanged visit still ends it on time and starts its rest`() {
    startTimedVisit()
    try {
      advance(Duration.ofSeconds(50))
      saveVisitRule(sessionMinutes = 1, cooldownMinutes = 1)
      advance(Duration.ofSeconds(11))
      windowEvent(APP)
      assertEquals(APP, overlay().requestedPackage())
      assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    } finally {
      forgetLoadedRules()
    }
  }

  @Test fun `a stricter rule ends an overdue visit now and starts a full rest`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(110))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5)
    windowEvent(APP)
    assertResting(292_000L..300_000L)
  }

  @Test fun `a stricter rule ends the visit at the new limit without another event`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(30))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5)
    advance(Duration.ofSeconds(29))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(2))
    assertResting(298_000L..300_000L)
  }

  @Test fun `each stricter rule during one visit counts from its start`() = duringVisit(10, 5) {
    advance(Duration.ofSeconds(20))
    saveVisitRule(sessionMinutes = 5, cooldownMinutes = 5)
    advance(Duration.ofSeconds(20))
    saveVisitRule(sessionMinutes = 2, cooldownMinutes = 5)
    windowEvent(APP)
    saveVisitRule(sessionMinutes = 2, cooldownMinutes = 5)
    advance(Duration.ofSeconds(79))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(2))
    assertResting(298_000L..300_000L)
  }

  @Test fun `a stricter rule never extends a shorter chosen visit`() = duringVisit(5, 5, chosenMinutes = 1) {
    advance(Duration.ofSeconds(20))
    saveVisitRule(sessionMinutes = 3, cooldownMinutes = 5)
    saveVisitRule(sessionMinutes = 2, cooldownMinutes = 5)
    advance(Duration.ofSeconds(39))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(2))
    assertResting(298_000L..300_000L)
  }

  @Test fun `leaving and reopening a shortened visit resumes it but cannot avoid the rest`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(30))
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5)
    advance(Duration.ofSeconds(10))
    showAppWindows(APP)
    windowEvent(APP)
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(10))
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    advance(Duration.ofSeconds(40))
    showAppWindows(APP)
    windowEvent(APP)
    // The visit ended at 60 s and the app is back at 90 s, so 30 s of rest have passed.
    assertResting(268_000L..271_000L)
  }

  @Test fun `a shortened visit keeps its end across a service restart`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(30))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5)
    restartService()
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(28))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(3))
    assertResting(297_000L..300_000L)
  }

  @Test fun `a visit restored after a service restart is still shortened from its start`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(20))
    restartService()
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(10))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5)
    advance(Duration.ofSeconds(28))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(3))
    assertResting(297_000L..300_000L)
  }

  @Test fun `a longer rest keeps the visit and applies when it ends`() = duringVisit(1, 5) {
    advance(Duration.ofSeconds(30))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 10)
    windowEvent(APP)
    advance(Duration.ofSeconds(29))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(2))
    assertResting(598_000L..600_000L)
  }

  @Test fun `a new daily cap keeps the visit and its rest`() = duringVisit(1, 5) {
    advance(Duration.ofSeconds(30))
    saveVisitRule(sessionMinutes = 1, cooldownMinutes = 5, dailyMinutes = 10)
    windowEvent(APP)
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(31))
    assertResting(298_000L..300_000L)
  }

  @Test fun `a less strict rule still retires the visit and asks again`() {
    for ((minutes, rest) in listOf(3 to 5, 2 to 1, 1 to 1)) duringVisit(2, 5) {
      advance(Duration.ofSeconds(30))
      saveVisitRule(sessionMinutes = minutes, cooldownMinutes = rest)
      windowEvent(APP)
      assertEquals("$minutes/$rest", AppRuleOverlayMode.ASK, overlay().mode)
      assertEquals(0L, IntentAppStore(context).cooldownRemainingMs(APP, wallNow()))
    }
  }

  @Test fun `a removed rule leaves the app open without a card`() = duringVisit(2, 5) {
    advance(Duration.ofSeconds(30))
    saveRule("null")
    windowEvent(APP)
    advance(Duration.ofSeconds(120))
    assertNull(overlay().requestedPackage())
  }

  @Test fun `remaining time is optional and follows the active app and protection state`() {
    val preferences = ZenGuardPreferences(context)
    assertFalse(preferences.showRemainingTime)
    AppLimitStore(context).setLimit(APP, 2)
    showAppWindows(APP)
    windowEvent(APP)
    assertNull(remainingTimeView())

    preferences.showRemainingTime = true
    windowEvent(APP)
    val timer = requireNotNull(remainingTimeView())
    assertEquals("2:00 left", timer.text.toString())
    val params = timer.layoutParams as WindowManager.LayoutParams
    assertEquals(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY, params.type)
    assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
    assertTrue(params.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
    assertTrue(timer.alpha in 0f..<1f)
    advance(Duration.ofSeconds(2))
    assertEquals("1:58 left", remainingTimeView()?.text.toString())

    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    assertNull(remainingTimeView())
    showAppWindows(APP)
    windowEvent(APP)
    assertEquals("1:58 left", remainingTimeView()?.text.toString())

    preferences.showRemainingTime = false
    advance(Duration.ofSeconds(1))
    assertNull(remainingTimeView())
    preferences.showRemainingTime = true
    windowEvent(APP)
    assertTrue(remainingTimeView() != null)
    openSystemSettings()
    assertNull(remainingTimeView())
    showAppWindows(APP)
    windowEvent(APP)
    assertTrue(remainingTimeView() != null)
    turnScreenOff()
    assertNull(remainingTimeView())
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    windowEvent(APP)
    assertTrue(remainingTimeView() != null)
    preferences.protectionEnabled = false
    advance(Duration.ofSeconds(1))
    assertNull(remainingTimeView())
  }

  @Test fun `remaining time shows the shortest allowance and disappears on the limit card`() {
    ZenGuardPreferences(context).showRemainingTime = true
    IntentAppStore(context).setIntent(APP, 1, 1)
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 40_000L, wallNow())
    }
    openApp(APP)
    showOverlayWindow(APP)
    assertNull(remainingTimeView())
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(APP)
    windowEvent(APP)
    assertEquals("0:20 left", remainingTimeView()?.text.toString())
    advance(Duration.ofSeconds(2))
    assertEquals("0:18 left", remainingTimeView()?.text.toString())
    advance(Duration.ofSeconds(30))
    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertNull(remainingTimeView())
  }

  @Test fun `a burst of events reuses the decoded rolling history until time is banked`() {
    ZenGuardPreferences(context).showRemainingTime = true
    val history = wallNow() - 600_000L
    RollingLimitStore(context).apply {
      setRule(APP, 5, 60)
      for (name in listOf(APP, OTHER_APP)) repeat(50) { addUsage(name, 1_000L, history + it * 1_000L) }
    }
    val rolling = wholeApp().privateField<RollingLimitStore>("rollingLimits")
    fun events(): List<RollingEvent> = RollingLimitStore::class.java
      .getDeclaredMethod("readEvents", String::class.java).apply { isAccessible = true }
      .invoke(rolling, APP).let { @Suppress("UNCHECKED_CAST") (it as List<RollingEvent>) }
    showAppWindows(APP)
    windowEvent(APP)
    assertEquals("4:10 left", remainingTimeView()?.text.toString())

    val decoded = events()
    repeat(20) { contentEvent(APP) }
    assertTrue("a content event decoded the unchanged history again", decoded === events())

    advance(Duration.ofSeconds(6))
    contentEvent(APP)
    assertTrue("no time was banked", events().sumOf { it.durationMs } in 54_000L..56_000L)
    assertEquals("4:04 left", remainingTimeView()?.text.toString())

    // Another store instance, as the settings screen uses, must reach the countdown too.
    RollingLimitStore(context).addUsage(APP, 60_000L, wallNow())
    contentEvent(APP)
    assertEquals("3:04 left", remainingTimeView()?.text.toString())
  }

  @Test fun `remaining time follows an observed Instagram Home feed and clears on an unknown surface`() {
    ZenGuardPreferences(context).apply {
      showRemainingTime = true
      instagramObservationMode = true
      instagramHomeMinutes = 1
    }
    observeInstagramHome()
    assertNull(remainingTimeView())

    ZenGuardPreferences(context).instagramObservationMode = false
    observeInstagramHome()
    assertEquals("1:00 left", remainingTimeView()?.text.toString())
    advance(Duration.ofSeconds(2))
    assertEquals("0:58 left", remainingTimeView()?.text.toString())

    showContentAppWindow(node(INSTAGRAM))
    contentEvent(INSTAGRAM)
    assertNull(remainingTimeView())
  }

  @Test fun `stop times advance while the foreground window cannot be read`() {
    IntentAppStore(context).setIntent(APP, 5, 0)
    openApp(APP)
    shadowOf(controller.get()).apply { setRootInActiveWindow(null); setWindows(emptyList()) }
    val initial = texts().first { it.startsWith("1 min · until") }

    advance(Duration.ofSeconds(6))

    val end = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(wallNow() + 60_000L))
    assertTrue(texts().contains("1 min · until $end"))
    assertFalse(texts().contains(initial))
  }

  @Test fun `watch one video needs optional notification access`() {
    IntentAppStore(context).setIntent(YOUTUBE, 5, 5)
    openApp(YOUTUBE)
    assertFalse(texts().contains("Watch 1 video"))
    assertTrue(texts().any { it.startsWith("1 min · until") })
  }

  @Test fun `watch one video ends on changed playback without an accessibility title or new window event`() {
    shadowOf(context.getSystemService(NotificationManager::class.java)).setNotificationListenerAccessGranted(
      ComponentName(context, YouTubeNotificationAccess::class.java), true,
    )
    val media = Shadow.newInstanceOf(MediaController::class.java)
    val playback = shadowOf(media).apply { setPackageName(YOUTUBE) }
    shadowOf(context.getSystemService(MediaSessionManager::class.java)).addController(media)
    fun play(title: String, seekable: Boolean = true, mediaId: String? = null) {
      val metadata = MediaMetadata.Builder()
        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
      if (mediaId != null) {
        metadata.putString(MediaMetadata.METADATA_KEY_MEDIA_ID, mediaId)
        metadata.putString(MediaMetadata.METADATA_KEY_ARTIST, "Creator")
        metadata.putLong(MediaMetadata.METADATA_KEY_DURATION, 40_000L)
      }
      playback.setMetadata(metadata.build())
      playback.setPlaybackState(PlaybackState.Builder()
        .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
        .setActions(if (seekable) PlaybackState.ACTION_SEEK_TO else 0L)
        .build())
    }

    IntentAppStore(context).setIntent(YOUTUBE, 5, 5)
    openApp(YOUTUBE)
    showOverlayWindow(YOUTUBE)
    views().filterIsInstance<Button>().single { it.text == "Watch 1 video" }.performClick()

    play("First video")
    showContentAppWindow(regularVideo())
    contentEvent(YOUTUBE)
    play("Second video", seekable = false)
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    showContentAppWindow(node(YOUTUBE))
    contentEvent(YOUTUBE)
    assertNull(overlay().requestedPackage())

    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    play("First video", mediaId = "first")
    showContentAppWindow(regularVideo())
    windowEvent(YOUTUBE)
    contentEvent(YOUTUBE)
    assertNull(overlay().requestedPackage())

    play("First video", mediaId = "second")
    advance(Duration.ofSeconds(1))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertTrue(IntentAppStore(context).cooldownRemainingMs(YOUTUBE, wallNow()) > 0)
  }

  @Test fun `a daily cap shortens the offered visits and the granted visit`() {
    AppLimitStore(context).apply { setLimit(APP, 30); addUsage(APP, 25 * 60_000L, wallNow()) }
    IntentAppStore(context).setIntent(APP, 60, 0)
    openApp(APP)
    showOverlayWindow(APP)

    val starts = views().filterIsInstance<Button>().filter { it.text.contains(" min · until ") }.toList()
    assertEquals(listOf("1 min", "2 min", "5 min"), starts.map { it.text.toString().substringBefore(" · ") })
    val endsAt = android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(wallNow() + 5 * 60_000L))
    assertEquals("5 min · until $endsAt", starts.last().text.toString())

    starts.last().performClick()
    assertNull(overlay().requestedPackage())
    assertEquals(5 * 60_000L, wholeApp().privateField<IntentSessionTracker>("intentSessions").remainingMs(APP, SystemClock.elapsedRealtime()))
  }

  @Test fun `a part-minute left today names the cap end, not the rounded visit end`() {
    // 4:01 is left, so the cap end and the rounded 5-minute end fall in different clock minutes.
    AppLimitStore(context).apply { setLimit(APP, 30); addUsage(APP, 25 * 60_000L + 59_000L, wallNow()) }
    IntentAppStore(context).setIntent(APP, 60, 0)
    openApp(APP)
    showOverlayWindow(APP)

    val longest = views().filterIsInstance<Button>().single { it.text.startsWith("Use final 4:01") }
    val format = android.text.format.DateFormat.getTimeFormat(context)
    val capEndsAt = format.format(java.util.Date(wallNow() + 4 * 60_000L + 1_000L))
    assertTrue(capEndsAt != format.format(java.util.Date(wallNow() + 5 * 60_000L)))
    assertEquals("Use final 4:01 · until $capEndsAt", longest.text.toString())
  }

  @Test fun `a visit that spends the daily cap ends on the limit card, not a new question`() {
    advance(Duration.ofSeconds(6))
    AppLimitStore(context).setLimit(APP, 5)
    IntentAppStore(context).setIntent(APP, 5, 0)
    openApp(APP)
    showOverlayWindow(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("5 min · until") }.performClick()
    showAppWindows(APP)

    advance(Duration.ofMillis(5 * 60_000L + 20L))
    showOverlayWindow(APP)

    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertTrue(AppLimitStore(context).isOverBudget(APP, wallNow()))
  }

  @Test fun `overlay focus preserves the card and launcher escape closes it without a navigation action`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    windowEvent(context.packageName)
    advance(Duration.ofSeconds(1))
    assertEquals(APP, overlay().requestedPackage())
    assertEquals(1L, count(EnforcementReason.TIMED_VISIT))

    showAppWindows("com.android.launcher3")
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(20))
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an app card pauses and persists Instagram Home until a fresh Home observation`() {
    ZenGuardPreferences(context).apply {
      instagramObservationMode = false
      instagramHomeMinutes = 1
    }
    observeInstagramHome()
    advance(Duration.ofSeconds(20))
    observeInstagramHome()
    advance(Duration.ofSeconds(10))
    IntentAppStore(context).setIntent(INSTAGRAM, 1, 1)
    openApp(INSTAGRAM)
    showOverlayWindow(INSTAGRAM)

    val policy = controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramGuardStateMachine>("policy")
    val paused = policy.homeRuntimeState(SystemClock.elapsedRealtime())
    assertEquals(HomeFeedUsageState.PAUSED, paused.usageState)
    assertTrue(paused.usedMs in 30_000L..30_100L)
    assertEquals(paused.usedMs, HomeFeedStatusStore(context).instagram().usedMs)

    advance(Duration.ofSeconds(40))
    assertEquals(paused.usedMs, policy.homeRuntimeState(SystemClock.elapsedRealtime()).usedMs)
    assertEquals(paused.usedMs, HomeFeedStatusStore(context).instagram().usedMs)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    observeInstagramHome()
    val resumed = policy.homeRuntimeState(SystemClock.elapsedRealtime())
    assertEquals(paused.usedMs, resumed.usedMs)
    assertEquals(HomeFeedUsageState.ACTIVE, resumed.usageState)
    assertNull(policy.debugState(SystemClock.elapsedRealtime()).blockerReason)

    advance(Duration.ofSeconds(2))
    observeInstagramHome()
    assertEquals(paused.usedMs + 2_000L, HomeFeedStatusStore(context).instagram().usedMs)
  }

  @Test fun `an app card preserves an active Instagram Home rest`() {
    ZenGuardPreferences(context).apply {
      instagramObservationMode = false
      instagramHomeMinutes = 1
    }
    observeInstagramHome()
    advance(Duration.ofSeconds(61))
    observeInstagramHome()
    val policy = controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramGuardStateMachine>("policy")
    val resting = policy.homeRuntimeState(SystemClock.elapsedRealtime())
    assertEquals(HomeFeedLockoutState.ACTIVE, resting.lockoutState)

    IntentAppStore(context).setIntent(INSTAGRAM, 1, 1)
    openApp(INSTAGRAM)
    showOverlayWindow(INSTAGRAM)
    val stored = HomeFeedStatusStore(context).instagram()
    assertEquals(resting.blockedUntilElapsedMs, stored.blockedUntilElapsedMs)
    assertEquals(HomeFeedLockoutState.ACTIVE, stored.lockoutState)
    advance(Duration.ofSeconds(10))
    showOverlayWindow(instagramRoot("feed_recycler_view"))
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    advance(Duration.ofMillis(20))
    assertEquals(InstagramBlockReason.HOME_LIMIT, policy.debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertEquals(resting.blockedUntilElapsedMs, policy.homeRuntimeState(SystemClock.elapsedRealtime()).blockedUntilElapsedMs)
    assertTrue(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  @Test fun `a damaged app-rule store does not stop the service or the site guard`() {
    blockExampleSite()
    for ((file, key) in DAMAGEABLE_APP_RULE_KEYS) {
      context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putString(key, "{\"broken\"").commit()
      showAppWindows(APP)
      windowEvent(APP)
      advance(Duration.ofMillis(20))
      val stopsBefore = count(EnforcementReason.BLOCKED_SITE)
      showOverlayWindow(browserRoot(CHROME))
      contentEvent(CHROME)
      advance(Duration.ofMillis(20))
      assertEquals("$file/$key", stopsBefore + 1L, count(EnforcementReason.BLOCKED_SITE))
      siteButton(R.string.zen_guard_go_home)!!.performClick()
      context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().remove(key).commit()
    }
  }

  @Test fun `idle budget release applies suppressed Chrome and Firefox site rules`() {
    blockExampleSite()
    for (browser in listOf(CHROME, FIREFOX)) {
      val stopsBefore = count(EnforcementReason.BLOCKED_SITE)
      openExpiringBudget(browser)
      showOverlayWindow(browserRoot(browser))
      contentEvent(browser)
      assertEquals(stopsBefore, count(EnforcementReason.BLOCKED_SITE))

      advance(Duration.ofSeconds(6))

      assertNull(overlay().requestedPackage())
      assertTrue(siteBoundaryShowing())
      assertEquals(stopsBefore + 1L, count(EnforcementReason.BLOCKED_SITE))
      siteButton(R.string.zen_guard_go_home)!!.performClick()
    }
  }

  @Test fun `daily Chrome expiry keeps the card until screen-on site checks without an app event`() {
    blockExampleSite()
    val daily = AppLimitStore(context).apply {
      setLimit(CHROME, 1)
      addUsage(CHROME, 60_000L, wallNow())
    }
    openApp(CHROME)
    showOverlayWindow(browserRoot(CHROME))
    turnScreenOff()

    advance(Duration.ofSeconds(22))

    assertEquals(CHROME, overlay().requestedPackage())
    assertTrue(overlay().isShowing())
    assertTrue(hasPendingAppRuleRefresh())
    assertFalse(daily.isOverBudget(CHROME, wallNow()))
    assertEquals(0L, daily.usageToday(wallNow())[CHROME] ?: 0L)
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    assertFalse(siteBoundaryShowing())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertTrue(siteBoundaryShowing())
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `rolling Firefox expiry keeps the card and accounting paused until event-free screen-on`() {
    blockExampleSite()
    openExpiringBudget(FIREFOX)
    showOverlayWindow(browserRoot(FIREFOX))
    turnScreenOff()
    val rolling = RollingLimitStore(context)
    val offDuration = Duration.ofSeconds(22)
    val usageAfterBudgetExpiry = rolling.usedMs(FIREFOX, wallNow() + offDuration.toMillis())

    advance(offDuration)

    assertEquals(FIREFOX, overlay().requestedPackage())
    assertTrue(overlay().isShowing())
    assertTrue(hasPendingAppRuleRefresh())
    assertFalse(rolling.isOver(FIREFOX, wallNow()))
    assertEquals(usageAfterBudgetExpiry, rolling.usedMs(FIREFOX, wallNow()))
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    assertFalse(siteBoundaryShowing())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertTrue(siteBoundaryShowing())
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `Start checks the blocked site beneath the app question without a new event`() {
    blockExampleSite()
    IntentAppStore(context).setIntent(CHROME, 1, 1)
    openApp(CHROME)
    showOverlayWindow(browserRoot(CHROME))

    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    advance(Duration.ofMillis(20))

    assertNull(overlay().requestedPackage())
    assertTrue(siteBoundaryShowing())
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(CHROME, SystemClock.elapsedRealtime()))
  }

  @Test fun `Start opens a timed visit with the Pixel taskbar under the chooser`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    AppLimitStore(context).setLimit(APP, 60)
    openApp(APP)
    val start = views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }
    val screen = Rect(0, 0, 2560, 1600)
    val cardRoot = node(context.packageName)
    val card = window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, cardRoot).also {
      shadowOf(it).setActive(true)
      shadowOf(it).setBoundsInScreen(screen)
    }
    val taskbar = window(AccessibilityWindowInfo.TYPE_SYSTEM, node("com.google.android.apps.nexuslauncher"))
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(cardRoot)
      setWindows(listOf(card, taskbar))
    }

    start.performClick()
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)

    shadowOf(taskbar).setBoundsInScreen(screen)
    shadowOf(controller.get()).setWindows(listOf(card, taskbar))
    start.performClick()
    assertFalse(overlay().isShowing())

    shadowOf(controller.get()).apply {
      setRootInActiveWindow(taskbar.root)
      setWindows(listOf(taskbar))
    }
    contentEvent("com.google.android.apps.nexuslauncher")
    showAppWindows(APP)
    contentEvent(APP)
    assertFalse(overlay().isShowing())
    advance(Duration.ofSeconds(61))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertTrue(AppLimitStore(context).usageToday(wallNow()).getOrDefault(APP, 0L) >= 50_000L)
  }

  @Test fun `a queued Start while screen-off keeps the question and does not grant a visit`() {
    blockExampleSite()
    IntentAppStore(context).setIntent(CHROME, 1, 1)
    openApp(CHROME)
    showOverlayWindow(browserRoot(CHROME))
    val start = views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }
    turnScreenOff()

    start.performClick()
    advance(Duration.ofMillis(1_020))

    assertEquals(CHROME, overlay().requestedPackage())
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertTrue(hasPendingAppRuleRefresh())
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(CHROME, SystemClock.elapsedRealtime()))
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    assertFalse(siteBoundaryShowing())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    advance(Duration.ofMillis(20))

    assertNull(overlay().requestedPackage())
    assertTrue(siteBoundaryShowing())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(CHROME, SystemClock.elapsedRealtime()))
  }

  @Test fun `a stale Start after card dismissal cannot grant or bill while screen-off`() {
    val rolling = RollingLimitStore(context).apply { setRule(APP, 2, 15) }
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    val start = views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }
    views().filterIsInstance<Button>().single { it.text == "Not now" }.performClick()
    assertNull(overlay().requestedPackage())
    showAppWindows(APP)
    val usageBeforeQueuedStart = rolling.usedMs(APP, wallNow())
    turnScreenOff()

    start.performClick()
    advance(Duration.ofSeconds(16))

    assertNull(overlay().requestedPackage())
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertEquals(usageBeforeQueuedStart, rolling.usedMs(APP, wallNow()))
    assertFalse(hasPendingAppRuleRefresh())
    assertEquals(listOf(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    openApp(APP)
    showOverlayWindow(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    assertNull(overlay().requestedPackage())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
  }

  @Test fun `a polled switch applies the foreground browser rule without a new event`() {
    blockExampleSite()
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(browserRoot(CHROME))

    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertTrue(siteBoundaryShowing())
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `a polled switch retries release after the actual app window returns without an event`() {
    blockExampleSite()
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(browserRoot(CHROME))
      setWindows(emptyList())
    }
    advance(Duration.ofMillis(1_020))
    assertEquals(APP, overlay().requestedPackage())
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))

    showOverlayWindow(browserRoot(CHROME))
    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertTrue(siteBoundaryShowing())
    assertEquals(1L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `a keyboard window event hands off to the actual Explore app beneath the card`() {
    ZenGuardPreferences(context).instagramObservationMode = false
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(instagramRoot("explore_grid"))

    // The event belongs to the keyboard, not to Instagram or a fabricated app gesture.
    windowEvent("com.google.android.inputmethod.latin")
    advance(Duration.ofMillis(20))

    assertNull(overlay().requestedPackage())
    assertEquals(InstagramBlockReason.EXPLORE, instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertTrue(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  @Test fun `app downtime and the next question keep priority over a blocked site`() {
    blockExampleSite()
    IntentAppStore(context).apply { setIntent(CHROME, 1, 1); recordSessionEnd(CHROME, wallNow()) }
    openExpiringBudget(CHROME)
    showOverlayWindow(browserRoot(CHROME))

    advance(Duration.ofSeconds(6))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    advance(Duration.ofSeconds(60))
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
  }

  @Test fun `idle budget release guards direct Reels from the actual Instagram window`() {
    assertInstagramBudgetHandoff("clips_viewer_view_pager", InstagramBlockReason.REELS_ENTRY)
    assertEquals(1L, count(EnforcementReason.INSTAGRAM_REELS))
  }

  @Test fun `idle budget release guards Explore from the actual Instagram window`() {
    assertInstagramBudgetHandoff("explore_grid", InstagramBlockReason.EXPLORE)
  }

  @Test fun `screen-off budget expiry guards Reels on wake without an Instagram event`() {
    assertScreenOffInstagramBudgetHandoff("clips_viewer_view_pager", InstagramBlockReason.REELS_ENTRY)
  }

  @Test fun `screen-off budget expiry guards Explore on wake without an Instagram event`() {
    assertScreenOffInstagramBudgetHandoff("explore_grid", InstagramBlockReason.EXPLORE)
  }

  @Test fun `an active timed visit waits for screen-on Explore checks after its budget clears`() {
    ZenGuardPreferences(context).instagramObservationMode = false
    IntentAppStore(context).setIntent(INSTAGRAM, 1, 1)
    openApp(INSTAGRAM)
    showOverlayWindow(INSTAGRAM)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(INSTAGRAM)
    addExpiringBudget(INSTAGRAM)
    windowEvent(INSTAGRAM)
    advance(Duration.ofMillis(20))
    showOverlayWindow(instagramRoot("explore_grid"))
    turnScreenOff()
    val rolling = RollingLimitStore(context)
    val offDuration = Duration.ofSeconds(6)
    val usageAfterBudgetExpiry = rolling.usedMs(INSTAGRAM, wallNow() + offDuration.toMillis())

    advance(offDuration)

    assertEquals(INSTAGRAM, overlay().requestedPackage())
    assertTrue(hasPendingAppRuleRefresh())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(INSTAGRAM, SystemClock.elapsedRealtime()))
    assertNull(instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertFalse(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
    assertEquals(usageAfterBudgetExpiry, rolling.usedMs(INSTAGRAM, wallNow()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(INSTAGRAM, SystemClock.elapsedRealtime()))
    assertEquals(InstagramBlockReason.EXPLORE, instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertTrue(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  @Test fun `handoff leaves observation and unknown Instagram surfaces unblocked`() {
    openExpiringBudget(INSTAGRAM)
    showOverlayWindow(instagramRoot("explore_grid"))
    ZenGuardPreferences(context).instagramObservationMode = true
    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertNull(instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)

    ZenGuardPreferences(context).instagramObservationMode = false
    openExpiringBudget(INSTAGRAM)
    showOverlayWindow(instagramRoot("unrecognized_surface"))
    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertNull(instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertFalse(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  @Test fun `a background blocked browser is not the root used for a polled switch handoff`() {
    blockExampleSite()
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    val card = node(context.packageName)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(card)
      setWindows(listOf(
        window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, card),
        window(AccessibilityWindowInfo.TYPE_APPLICATION, node(OTHER_APP)),
        window(AccessibilityWindowInfo.TYPE_APPLICATION, browserRoot(CHROME)),
      ))
    }

    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertEquals(0L, count(EnforcementReason.BLOCKED_SITE))
    assertFalse(siteBoundaryShowing())
  }

  @Test fun `idle handoff exits a Short only when the actual collection row proves an advance`() {
    ZenGuardPreferences(context).apply { observationMode = false; shortsEnabled = true }
    val first = youtubeRoot(0)
    showContentAppWindow(first.first)
    contentEvent(YOUTUBE)
    openExpiringBudget(YOUTUBE)
    val advanced = youtubeRoot(1)
    showOverlayWindow(advanced.first)
    contentEvent(YOUTUBE)

    advance(Duration.ofSeconds(6))

    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(advanced.second).performedActions.contains(AccessibilityNodeInfo.ACTION_CLICK))
    assertEquals(1, controller.get().privateField<YouTubeOwner>("youtube").privateField<EnforcementStateMachine>("policy").pendingExitPageIndex())
  }

  @Test fun `idle handoff cannot invent a Shorts advance when collection metadata is absent`() {
    ZenGuardPreferences(context).apply { observationMode = false; shortsEnabled = true }
    showContentAppWindow(youtubeRoot(0).first)
    contentEvent(YOUTUBE)
    openExpiringBudget(YOUTUBE)
    val unknownPage = youtubeRoot(null)
    showOverlayWindow(unknownPage.first)

    advance(Duration.ofSeconds(6))

    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(unknownPage.second).performedActions.isEmpty())
    assertNull(controller.get().privateField<YouTubeOwner>("youtube").privateField<EnforcementStateMachine>("policy").pendingExitPageIndex())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `a polled app switch immediately enforces the new daily and rolling budgets`() {
    AppLimitStore(context).apply { setLimit(OTHER_APP, 1); addUsage(OTHER_APP, 60_000L, wallNow()) }
    RollingLimitStore(context).apply { setRule(OTHER_APP, 1, 15); addUsage(OTHER_APP, 60_000L, wallNow()) }

    switchUnderCard(OTHER_APP)

    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
    assertEquals(0L, count(EnforcementReason.ROLLING_LIMIT))
  }

  @Test fun `a polled app switch immediately enforces the new rolling allowance`() {
    RollingLimitStore(context).apply { setRule(OTHER_APP, 1, 15); addUsage(OTHER_APP, 60_000L, wallNow()) }

    switchUnderCard(OTHER_APP)

    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertEquals(1L, count(EnforcementReason.ROLLING_LIMIT))
  }

  @Test fun `a polled app switch asks before starting a new timed visit`() {
    IntentAppStore(context).setIntent(OTHER_APP, 2, 1)

    switchUnderCard(OTHER_APP)

    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertTrue(texts().any { it.startsWith("2 min · until") })
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(OTHER_APP, SystemClock.elapsedRealtime()))
    assertEquals(2L, count(EnforcementReason.TIMED_VISIT))
  }

  @Test fun `a polled app switch respects the new app downtime`() {
    IntentAppStore(context).apply { setIntent(OTHER_APP, 1, 1); recordSessionEnd(OTHER_APP, wallNow()) }

    switchUnderCard(OTHER_APP)

    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertTrue(texts().toString(), texts().any { it.startsWith("Available again in 0:") })
    assertFalse(texts().any { it.startsWith("Start ") })
    assertEquals(2L, count(EnforcementReason.TIMED_VISIT))
  }

  @Test fun `Android Settings is available beneath a card before its event arrives`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    setAppRuleSafety(AppRuleSafety.fromPackages(context.packageName, setOf("com.android.settings")))
    showOverlayWindow("com.android.settings")
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `global pause clears a card and cancels its refresh callback`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    ZenGuardPreferences(context).protectionEnabled = false
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
  }

  @Test fun `Settings while screen-off clears a card and rejects its queued Start`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    val start = views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }
    turnScreenOff()
    setAppRuleSafety(AppRuleSafety.fromPackages(context.packageName, setOf("com.android.settings")))
    showOverlayWindow("com.android.settings")

    start.performClick()
    advance(Duration.ofSeconds(1))

    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `global pause while screen-off clears a card and rejects its queued Start`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    val start = views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }
    turnScreenOff()
    ZenGuardPreferences(context).protectionEnabled = false

    start.performClick()
    advance(Duration.ofSeconds(1))

    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an early timed deadline still blocks at the actual grant expiry`() {
    startTimedVisit()
    advance(Duration.ofMillis(59_999L))
    val deadline = visitDeadline()
    val post = deadline.privateField<Runnable>("current")
    // Model the platform dispatching and consuming the deadline one millisecond early.
    deadline.privateField<android.os.Handler>("handler").removeCallbacks(post)
    post.run()
    assertNull(overlay().requestedPackage())
    assertTrue(deadline.isPending)
    advance(Duration.ofMillis(20L))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertTrue(texts().contains("Available again in 1:00"))
  }

  @Test fun `interruption while Room retries resumes the enforced cap`() {
    ReflectionHelpers.setField(controller.get(), "rulesReady", false)
    verifyInterruptedBudget(false)
  }

  @Test fun `interruption with active PiP resumes the ordinary app underneath`() {
    verifyInterruptedBudget(true)
  }

  private fun verifyInterruptedBudget(activePip: Boolean) {
    advance(Duration.ofSeconds(6))
    AppLimitStore(context).apply { setLimit(APP, 1); addUsage(APP, 58_000L, wallNow()) }
    showAppWindows(APP)
    windowEvent(APP)
    if (activePip) {
      val video = node(OTHER_APP)
      val pip = window(AccessibilityWindowInfo.TYPE_APPLICATION, video)
      shadowOf(pip).setPictureInPicture(true)
      shadowOf(pip).setActive(true)
      shadowOf(controller.get()).apply {
        setRootInActiveWindow(video)
        setWindows(listOf(pip, window(AccessibilityWindowInfo.TYPE_APPLICATION, node(APP))))
      }
    }
    controller.get().onInterrupt()
    advance(Duration.ofMillis(2100))
    assertEquals(APP, overlay().requestedPackage())
  }

  @Test fun `interruption keeps the daily deadline without another event`() {
    advance(Duration.ofSeconds(6))
    val limits = AppLimitStore(context)
    limits.setLimit(APP, 1)
    limits.addUsage(APP, 52_000L, wallNow())
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(2))
    controller.get().onInterrupt()
    advance(Duration.ofMillis(6100))
    assertEquals(APP, overlay().requestedPackage())
    assertEquals(60_000L, limits.usageToday(wallNow())[APP])
  }

  @Test fun `interruption recovery never bills the previous app in Settings`() {
    advance(Duration.ofSeconds(6))
    setAppRuleSafety(AppRuleSafety.fromPackages(context.packageName, setOf(SETTINGS)))
    val limits = AppLimitStore(context)
    limits.setLimit(APP, 1)
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(2))
    controller.get().onInterrupt()
    showAppWindows(SETTINGS)
    advance(Duration.ofSeconds(10))
    assertEquals(2_000L, limits.usageToday(wallNow())[APP])
    assertNull(overlay().requestedPackage())
  }

  @Test fun `a timed visit survives Settings and interruption then ends on time after an event-free return`() {
    advance(Duration.ofSeconds(7))
    startTimedVisit()
    openSystemSettings()
    controller.get().onInterrupt()
    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertTrue(visitDeadline().isPending)

    advance(Duration.ofSeconds(55))
    showAppWindows(APP)
    advance(Duration.ofSeconds(2))
    assertNull(overlay().requestedPackage())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertTrue(visitDeadline().isPending)

    advance(Duration.ofSeconds(4))
    assertEquals("The retained post ends the visit before the next usage tick", AppRuleOverlayMode.COOLDOWN, overlay().mode)
    assertTrue(overlay().isShowing())
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertTrue(IntentAppStore(context).cooldownRemainingMs(APP, wallNow()) > 0L)
    assertFalse(visitDeadline().isPending)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `a timed visit expiring in Settings is consumed and the next usage tick ends it`() {
    advance(Duration.ofSeconds(7))
    startTimedVisit()
    openSystemSettings()

    advance(Duration.ofSeconds(61))
    assertFalse(visitDeadline().isPending)
    assertNull(overlay().requestedPackage())
    assertEquals(0L, IntentAppStore(context).cooldownRemainingMs(APP, wallNow()))

    showAppWindows(APP)
    advance(Duration.ofSeconds(8))
    assertFalse(visitDeadline().isPending)
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    val cooldownMs = IntentAppStore(context).cooldownRemainingMs(APP, wallNow())
    assertTrue("Rest starts at the selected stop: $cooldownMs", cooldownMs in 49_000L..52_000L)
  }

  @Test fun `a timed deadline acts on the app in front when it runs`() {
    advance(Duration.ofSeconds(7))
    startTimedVisit()
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    assertTrue(visitDeadline().isPending)

    advance(Duration.ofSeconds(61))
    assertNull(overlay().requestedPackage())
    assertFalse(visitDeadline().isPending)
    assertEquals(0L, IntentAppStore(context).cooldownRemainingMs(APP, wallNow()))

    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    val cooldownMs = IntentAppStore(context).cooldownRemainingMs(APP, wallNow())
    assertTrue("Rest includes time away: $cooldownMs", cooldownMs in 58_000L..59_100L)
  }

  @Test fun `global pause cancels a pending timed visit`() {
    startTimedVisit()
    ZenGuardPreferences(context).protectionEnabled = false
    advance(Duration.ofSeconds(2))
    assertFalse(visitDeadline().isPending)
    assertFalse(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
  }

  @Test fun `a combined card predicts the cooldown that starts before its budget clears`() {
    startTimedVisit()
    advance(Duration.ofSeconds(55))
    val now = wallNow()
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, now - 900_000L + 10_000L)
    }
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    showOverlayWindow(APP)
    assertTrue(texts().toString(), texts().contains("Available again in 1:05"))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `a budget clearing at grant expiry includes the impending downtime`() {
    startTimedVisit()
    advance(Duration.ofSeconds(55))
    val now = wallNow()
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, now - 900_000L + 5_000L)
    }
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    showOverlayWindow(APP)
    assertTrue(texts().toString(), texts().contains("Available again in 1:05"))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `a budget that clears before the grant ends resumes the active visit`() {
    startTimedVisit()
    advance(Duration.ofSeconds(50))
    val now = wallNow()
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, now - 900_000L + 5_000L)
    }
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    showOverlayWindow(APP)
    assertTrue(texts().toString(), texts().contains("Available again in 0:05"))
    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `stored downtime cannot overstate access while an active grant survives a wall-clock change`() {
    IntentAppStore(context).recordSessionEnd(APP, wallNow() - 61_000L, SystemClock.elapsedRealtime() - 61_000L)
    startTimedVisit()
    advance(Duration.ofSeconds(50))
    val previousClock = wholeApp().appRuleWallClock
    wholeApp().appRuleWallClock = { previousClock() - 70_000L }
    assertEquals(0L, IntentAppStore(context).cooldownRemainingMs(APP, wallNow()))
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, wallNow() - 900_000L + 5_000L)
    }
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    showOverlayWindow(APP)
    assertTrue(texts().toString(), texts().contains("Available again in 0:05"))
    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertTrue(wholeApp().privateField<IntentSessionTracker>("intentSessions").isActive(APP, SystemClock.elapsedRealtime()))
  }

  @Test fun `a zero-minute downtime adds no future rest to a combined card`() {
    startTimedVisit()
    IntentAppStore(context).setIntent(APP, 1, 0)
    advance(Duration.ofSeconds(55))
    RollingLimitStore(context).apply {
      setRule(APP, 1, 15)
      addUsage(APP, 60_000L, wallNow() - 900_000L + 10_000L)
    }
    windowEvent(APP)
    advance(Duration.ofMillis(20))
    showOverlayWindow(APP)
    assertTrue(texts().toString(), texts().contains("Available again in 0:10"))
    assertFalse(texts().any { it.contains("will be available after the break") })
    advance(Duration.ofSeconds(11))
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an unobservable foreground retains the card and resumes billing only after verified release`() {
    val rolling = RollingLimitStore(context)
    rolling.setRule(APP, 1, 15)
    rolling.addUsage(APP, 60_000L, wallNow() - 900_000L + 5_000L)
    openApp(APP)
    shadowOf(controller.get()).apply { setRootInActiveWindow(null); setWindows(emptyList()) }
    advance(Duration.ofSeconds(6))
    assertEquals(APP, overlay().requestedPackage())
    assertFalse(rolling.isOver(APP, wallNow()))
    val usageBeforeRelease = rolling.usedMs(APP, wallNow())
    val verifiedAt = SystemClock.elapsedRealtime()
    showOverlayWindow(APP)
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      packageName = APP
    })
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    advance(Duration.ofSeconds(16))
    val used = rolling.usedMs(APP, wallNow())
    assertTrue(used > usageBeforeRelease)
    assertTrue(used <= usageBeforeRelease + SystemClock.elapsedRealtime() - verifiedAt)
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `Settings stops a retry while the active root remains unobservable`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    setAppRuleSafety(AppRuleSafety.fromPackages(context.packageName, setOf("com.android.settings")))
    shadowOf(controller.get()).apply { setRootInActiveWindow(null); setWindows(emptyList()) }
    advance(Duration.ofSeconds(1))
    assertEquals(APP, overlay().requestedPackage())
    shadowOf(controller.get()).setWindows(listOf(window(AccessibilityWindowInfo.TYPE_APPLICATION, node("com.android.settings"))))
    advance(Duration.ofSeconds(1))
    assertNull(overlay().requestedPackage())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  @Test fun `an untouched app visit reaches its daily budget without a new event`() {
    advance(Duration.ofSeconds(6))
    val daily = AppLimitStore(context)
    daily.setLimit(APP, 1)
    showAppWindows(APP)
    windowEvent(APP)
    assertNull(overlay().requestedPackage())
    advance(Duration.ofMillis(60_020L))
    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
    val used = daily.usageToday(wallNow())[APP]
    showOverlayWindow(APP)
    advance(Duration.ofSeconds(30))
    assertEquals(used, daily.usageToday(wallNow())[APP])
    assertEquals(1L, count(EnforcementReason.APP_LIMIT))
  }

  @Test fun `an untouched app visit reaches its rolling allowance without a new event`() {
    val rolling = RollingLimitStore(context)
    rolling.setRule(APP, 1, 15)
    showAppWindows(APP)
    windowEvent(APP)
    assertNull(overlay().requestedPackage())
    advance(Duration.ofMillis(60_020L))
    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertEquals(1L, count(EnforcementReason.ROLLING_LIMIT))
    val used = rolling.usedMs(APP, wallNow())
    showOverlayWindow(APP)
    advance(Duration.ofSeconds(30))
    assertEquals(used, rolling.usedMs(APP, wallNow()))
    assertEquals(1L, count(EnforcementReason.ROLLING_LIMIT))
  }

  @Test fun `the Home action leaves a card and does not reopen it on the next tick`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    views().filterIsInstance<Button>().single { it.text == "Not now" }.performClick()
    advance(Duration.ofSeconds(16))
    assertNull(overlay().requestedPackage())
    assertEquals(listOf(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME), shadowOf(controller.get()).globalActionsPerformed)
    assertEquals(1L, count(EnforcementReason.TIMED_VISIT))
  }

  @Test fun `a card canceled before attachment never counts`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    showAppWindows(APP)
    windowEvent(APP)
    assertEquals(0L, count(EnforcementReason.TIMED_VISIT))
    showAppWindows("other.app")
    windowEvent("other.app")
    advance(Duration.ofMillis(20))
    assertNull(overlay().requestedPackage())
    assertEquals(0L, EnforcementStatsStore(context).snapshot().total)
  }

  @Test fun `service teardown removes its timer card and callbacks`() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    controller.destroy()
    destroyed = true
    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    advance(Duration.ofSeconds(2))
    assertNull(overlay().requestedPackage())
  }

  @Test fun `service teardown cancels a pending timed visit`() {
    startTimedVisit()
    assertTrue(visitDeadline().isPending)
    controller.destroy()
    destroyed = true
    assertFalse(visitDeadline().isPending)
    advance(Duration.ofSeconds(61))
    assertNull(overlay().requestedPackage())
    assertEquals(0L, IntentAppStore(context).cooldownRemainingMs(APP, wallNow()))
  }

  @Test fun `daily clock stops when the screen turns off`() {
    advance(Duration.ofSeconds(6))
    val store = AppLimitStore(context)
    store.setLimit(APP, 10)
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(1))
    turnScreenOff()
    advance(Duration.ofSeconds(24))
    assertEquals(1_000L, store.usageToday(wallNow())[APP])
  }

  @Test fun `only the part after midnight belongs to the new day`() {
    val store = AppLimitStore(context)
    store.setLimit(APP, 10)
    showAppWindows(APP)
    windowEvent(APP)
    advance(Duration.ofSeconds(15))
    assertEquals(10_000L, store.usageToday(wallNow())[APP])
  }

  @Test fun `the final second of a daily cap blocks at the displayed deadline`() {
    advance(Duration.ofMillis(15100))
    val store = AppLimitStore(context)
    store.setLimit(APP, 1)
    store.addUsage(APP, 59_000L, wallNow())
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("Use final 0:01") }.performClick()
    showAppWindows(APP)
    advance(Duration.ofMillis(1050))
    assertEquals(AppRuleOverlayMode.LIMIT, overlay().mode)
    assertEquals(60_000L, store.usageToday(wallNow())[APP])
  }

  @Test fun `a ten minute absence includes a one minute rest`() {
    startTimedVisit()
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    advance(Duration.ofMinutes(10))
    openApp(APP)
    assertEquals(AppRuleOverlayMode.ASK, overlay().mode)
  }

  @Test fun `X starts counting immediately after a visit is granted during Room recovery`() {
    val x = "com.twitter.android"
    ZenGuardPreferences(context).useAllOfX()
    IntentAppStore(context).setIntent(x, 5, 0)
    openApp(x)
    ReflectionHelpers.setField(controller.get(), "rulesReady", false)
    showOverlayWindow(x)
    views().filterIsInstance<Button>().single { it.text.startsWith("5 min · until") }.performClick()
    showAppWindows(x)
    advance(Duration.ofMillis(50))
    val owner = controller.get().privateField<XOwner>("x")
    assertTrue(owner.remainingTimeMs(SystemClock.elapsedRealtime()) != null)
  }

  @Test fun `a five minute X break takes precedence over offering a second timed visit`() {
    val x = "com.twitter.android"
    ZenGuardPreferences(context).apply { useAllOfX(); xHomeMinutes = 5 }
    IntentAppStore(context).setIntent(x, 5, 0)
    openApp(x)
    showOverlayWindow(x)
    views().filterIsInstance<Button>().single { it.text.startsWith("5 min · until") }.performClick()
    showAppWindows(x)
    windowEvent(x)
    advance(Duration.ofMillis(300_100))
    assertNull(overlay().requestedPackage())
    assertTrue(siteButton(R.string.zen_guard_leave_x)?.isAttachedToWindow == true)
    showAppWindows(OTHER_APP)
    windowEvent(OTHER_APP)
    showAppWindows(x)
    windowEvent(x)
    advance(Duration.ofMillis(50))
    assertNull(overlay().requestedPackage())
    assertTrue(siteButton(R.string.zen_guard_leave_x)?.isAttachedToWindow == true)
  }

  /** Saves through the same path as the Limits editor. Room refuses the main thread. */
  private fun saveVisitRule(sessionMinutes: Int, cooldownMinutes: Int, dailyMinutes: Int? = null) =
    saveRule("""{"mode":"visit","sessionMinutes":$sessionMinutes,"cooldownMinutes":$cooldownMinutes,"dailyMinutes":$dailyMinutes}""")

  private fun saveRule(rule: String) {
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    try {
      worker.submit {
        AppPolicies.load(context)
        AppPolicies.replace(context, """[{"packageName":"$APP","revision":${AppPolicies.revision(APP)},"rule":$rule}]""")
      }.get()
    } finally {
      worker.shutdownNow()
    }
  }

  /** Starts a visit under a [minutes] limit with [rest] minutes of downtime, away from midnight. */
  private fun duringVisit(minutes: Int, rest: Int, chosenMinutes: Int = minutes, check: () -> Unit) {
    val wall = Instant.parse("2026-10-13T12:00:00Z").toEpochMilli() - SystemClock.elapsedRealtime()
    wholeApp().appRuleWallClock = { wall + SystemClock.elapsedRealtime() }
    try {
      saveVisitRule(minutes, rest)
      IntentAppStore(context).cancelGrant(APP)
      openApp(APP)
      showOverlayWindow(APP)
      views().filterIsInstance<Button>().single { it.text.startsWith("$chosenMinutes min · until") }.performClick()
      showAppWindows(APP)
      assertNull(overlay().requestedPackage())
      check()
      wholeApp().closeAppRuleOverlay()
    } finally {
      forgetLoadedRules()
    }
  }

  private fun assertResting(remainingMs: LongRange) {
    assertEquals(APP, overlay().requestedPackage())
    assertEquals(AppRuleOverlayMode.COOLDOWN, overlay().mode)
    val left = IntentAppStore(context).cooldownRemainingMs(APP, wallNow())
    assertTrue("rest left: $left", left in remainingMs)
  }

  private fun restartService() {
    val clock = wholeApp().appRuleWallClock
    controller.destroy()
    controller = Robolectric.buildService(ZenGuardAccessibilityService::class.java).create()
    wholeApp().appRuleWallClock = clock
    controller.get().javaClass.getDeclaredMethod("onServiceConnected").apply { isAccessible = true }.invoke(controller.get())
  }

  private fun forgetLoadedRules() {
    for (name in listOf("database", "snapshot")) {
      AppPolicies::class.java.getDeclaredField(name).apply { isAccessible = true }.set(AppPolicies, null)
    }
  }

  private fun startTimedVisit() {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    views().filterIsInstance<Button>().single { it.text.startsWith("1 min · until") }.performClick()
    showAppWindows(APP)
  }

  private fun switchUnderCard(packageName: String) {
    IntentAppStore(context).setIntent(APP, 1, 1)
    openApp(APP)
    showOverlayWindow(APP)
    // No window event: only the card's refresh can identify and enforce this switch.
    showOverlayWindow(packageName)
    advance(Duration.ofSeconds(1))
    assertEquals(packageName, overlay().requestedPackage())
    assertTrue(overlay().isShowing())
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())
  }

  private fun observeInstagramHome() {
    val root = node(INSTAGRAM).apply { viewIdResourceName = "$INSTAGRAM:id/feed_recycler_view" }
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(root)
      setWindows(listOf(window(AccessibilityWindowInfo.TYPE_APPLICATION, root)))
    }
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      packageName = INSTAGRAM
    })
  }

  private fun instagramPolicy(): InstagramGuardStateMachine = controller.get().privateField<InstagramOwner>("instagram").privateField("policy")

  private fun blockExampleSite() {
    AdultSiteRuleStore(context).apply { enabled = true; add("example.com") }
  }

  private fun addExpiringBudget(packageName: String) {
    RollingLimitStore(context).apply {
      setRule(packageName, 1, 15)
      addUsage(packageName, 60_000L, wallNow() - 900_000L + 5_000L)
    }
  }

  private fun openExpiringBudget(packageName: String) {
    addExpiringBudget(packageName)
    openApp(packageName)
  }

  private fun browserRoot(browser: String): AccessibilityNodeInfo = node(browser).apply {
    if (browser == FIREFOX) {
      viewIdResourceName = "ADDRESSBAR_URL_BOX"
      contentDescription = " example.com. Search or enter address"
    } else {
      viewIdResourceName = "$CHROME:id/url_bar"
      text = "example.com"
    }
  }

  private fun instagramRoot(id: String): AccessibilityNodeInfo = node(INSTAGRAM).apply {
    viewIdResourceName = "$INSTAGRAM:id/$id"
  }

  private fun assertInstagramBudgetHandoff(id: String, reason: InstagramBlockReason) {
    ZenGuardPreferences(context).instagramObservationMode = false
    openExpiringBudget(INSTAGRAM)
    showOverlayWindow(instagramRoot(id))
    contentEvent(INSTAGRAM)
    assertNull(instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    advance(Duration.ofSeconds(6))
    assertNull(overlay().requestedPackage())
    assertEquals(reason, instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertTrue(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  private fun assertScreenOffInstagramBudgetHandoff(id: String, reason: InstagramBlockReason) {
    ZenGuardPreferences(context).instagramObservationMode = false
    openExpiringBudget(INSTAGRAM)
    showOverlayWindow(instagramRoot(id))
    turnScreenOff()
    val rolling = RollingLimitStore(context)
    val offDuration = Duration.ofSeconds(22)
    val usageAfterBudgetExpiry = rolling.usedMs(INSTAGRAM, wallNow() + offDuration.toMillis())

    advance(offDuration)

    assertEquals(INSTAGRAM, overlay().requestedPackage())
    assertTrue(overlay().isShowing())
    assertTrue(hasPendingAppRuleRefresh())
    assertNull(instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertFalse(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
    assertEquals(usageAfterBudgetExpiry, rolling.usedMs(INSTAGRAM, wallNow()))
    assertTrue(shadowOf(controller.get()).globalActionsPerformed.isEmpty())

    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
    advance(Duration.ofMillis(1_020))

    assertNull(overlay().requestedPackage())
    assertFalse(hasPendingAppRuleRefresh())
    assertEquals(reason, instagramPolicy().debugState(SystemClock.elapsedRealtime()).blockerReason)
    assertTrue(controller.get().privateField<InstagramOwner>("instagram").privateField<InstagramIntervention>("intervention").isShowing)
  }

  private fun turnScreenOff() {
    shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
    context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
    shadowOf(Looper.getMainLooper()).idle()
  }

  private fun openSystemSettings() {
    setAppRuleSafety(AppRuleSafety.fromPackages(context.packageName, setOf(SETTINGS)))
    showAppWindows(SETTINGS)
    windowEvent(SETTINGS)
  }

  private fun hasPendingAppRuleRefresh(): Boolean = deadlineTask("getAppCardRefresh").isPending

  private fun visitDeadline(): DeadlineTask = deadlineTask("getVisitDeadline")

  private fun deadlineTask(getter: String): DeadlineTask =
    wholeApp().javaClass.getDeclaredMethod(getter).apply { isAccessible = true }.invoke(wholeApp()) as DeadlineTask

  private fun setAppRuleSafety(safety: AppRuleSafety) {
    controller.get().javaClass.getDeclaredField("appRuleSafety").apply { isAccessible = true }
      .set(controller.get(), safety)
    wholeApp().javaClass.getDeclaredField("appRuleSafety").apply { isAccessible = true }
      .set(wholeApp(), safety)
  }

  /** The fixture exposes real page metadata and records the native Home-tab action. */
  private fun youtubeRoot(rowIndex: Int?): Pair<AccessibilityNodeInfo, AccessibilityNodeInfo> {
    val page = node(YOUTUBE).apply {
      viewIdResourceName = "$YOUTUBE:id/reel_player_page_container"
      if (rowIndex != null) collectionItemInfo = AccessibilityNodeInfo.CollectionItemInfo.obtain(rowIndex, 1, 0, 1, false)
    }
    val home = node(YOUTUBE).apply { isClickable = true }
    // Robolectric clones share an existing action log; initialize it before cloning the window.
    assertTrue(shadowOf(home).performedActions.isEmpty())
    shadowOf(home).setOnPerformActionListener { action, _ -> action == AccessibilityNodeInfo.ACTION_CLICK }
    val item = node(YOUTUBE).also { shadowOf(it).addChild(home) }
    val tabs = node(YOUTUBE).apply { viewIdResourceName = "$YOUTUBE:id/pivot_bar" }
    shadowOf(tabs).addChild(item)
    val root = node(YOUTUBE)
    shadowOf(root).addChild(page)
    shadowOf(root).addChild(tabs)
    return root to home
  }

  private fun regularVideo(): AccessibilityNodeInfo {
    val root = node(YOUTUBE)
    shadowOf(root).addChild(node(YOUTUBE).apply { viewIdResourceName = "$YOUTUBE:id/watch_player" })
    return root
  }

  private fun contentEvent(packageName: String) {
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED).apply {
      this.packageName = packageName
    })
  }

  private fun showContentAppWindow(root: AccessibilityNodeInfo) {
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(root)
      setWindows(listOf(window(AccessibilityWindowInfo.TYPE_APPLICATION, root)))
    }
  }

  private fun wallNow() = wholeApp().appRuleWallClock()

  private fun installLauncher(packageName: String) {
    val info = ResolveInfo().apply {
      activityInfo = ActivityInfo().apply {
        this.packageName = packageName
        name = "$packageName.Main"
        applicationInfo = ApplicationInfo().apply { this.packageName = packageName }
      }
    }
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
    shadowOf(context.packageManager).addResolveInfoForIntent(launcher, info)
  }

  private fun openApp(packageName: String) {
    showAppWindows(packageName)
    windowEvent(packageName)
    advance(Duration.ofMillis(20))
    assertTrue(overlay().isShowing())
  }

  private fun windowEvent(packageName: String) {
    controller.get().onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED).apply {
      this.packageName = packageName
    })
  }

  private fun showAppWindows(packageName: String) {
    val node = node(packageName)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(node)
      setWindows(listOf(window(AccessibilityWindowInfo.TYPE_APPLICATION, node)))
    }
  }

  private fun showOverlayWindow(packageName: String) {
    showOverlayWindow(node(packageName))
  }

  private fun showOverlayWindow(appRoot: AccessibilityNodeInfo) {
    val node = node(context.packageName)
    shadowOf(controller.get()).apply {
      setRootInActiveWindow(node)
      setWindows(listOf(window(AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY, node), window(AccessibilityWindowInfo.TYPE_APPLICATION, appRoot)))
    }
  }

  private fun node(packageName: String) = AccessibilityNodeInfo.obtain().apply {
    this.packageName = packageName
    isVisibleToUser = true
  }

  private fun window(type: Int, root: AccessibilityNodeInfo) = AccessibilityWindowInfo().also {
    shadowOf(it).setType(type)
    shadowOf(it).setRoot(root)
  }

  private fun siteBoundaryShowing() = siteButton(R.string.zen_guard_site_go_back)?.isAttachedToWindow == true

  private fun siteButton(label: Int): Button? {
    val windows = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java))
    val matches = ArrayList<View>()
    windows.views.forEach { it.findViewsWithText(matches, context.getString(label), View.FIND_VIEWS_WITH_TEXT) }
    val buttons = matches.filterIsInstance<Button>()
    return if (buttons.isEmpty()) null else buttons.single()
  }

  private fun count(reason: EnforcementReason) = EnforcementStatsStore(context).snapshot().counts[reason.key] ?: 0L
  private fun advance(duration: Duration) { shadowOf(Looper.getMainLooper()).idleFor(duration) }
  private fun wholeApp(): WholeAppOwner = controller.get().privateField("wholeApp")
  private fun overlay(): AppRuleOverlay = wholeApp().privateField("appRuleOverlay")
  private fun texts(): List<String> = views().filterIsInstance<TextView>().map { it.text.toString() }.toList()
  private fun remainingTimeView(): TextView? {
    val windows = Shadow.extract<ShadowWindowManagerImpl>(controller.get().getSystemService(WindowManager::class.java))
    return windows.views.filterIsInstance<TextView>().singleOrNull { it.text.endsWith(" left") }
  }

  private fun views(): Sequence<View> {
    val root = overlay().privateField<View?>("root") ?: return emptySequence()
    fun children(view: View): Sequence<View> = sequence {
      yield(view)
      if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(children(view.getChildAt(index)))
    }
    return children(root)
  }

  @Suppress("UNCHECKED_CAST")
  private fun <T> Any.privateField(name: String): T = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this) as T

  private companion object {
    const val APP = "app.one"
    val DAMAGEABLE_APP_RULE_KEYS = listOf(
      "zen_guard_app_limits" to "limits",
      "zen_guard_app_limits" to "usage",
      "zen_guard_rolling_limits" to "rules",
      "zen_guard_rolling_limits" to "usage",
      "zen_guard_intent_apps" to "intents",
      "zen_guard_intent_apps" to "last_ends",
      "zen_guard_earned_time" to "rules",
      "zen_guard_earned_time" to "balances",
    )
    const val OTHER_APP = "app.two"
    const val INSTAGRAM = "com.instagram.android"
    const val CHROME = "com.android.chrome"
    const val FIREFOX = "org.mozilla.firefox"
    const val YOUTUBE = "com.google.android.youtube"
    const val SETTINGS = "com.android.settings"
  }
}
