package com.maxmauroner.zenguard

import android.os.SystemClock
import android.provider.Settings
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisitRecoveryTest {
  private val app = "guarded"
  private val context get() = RuntimeEnvironment.getApplication()
  private fun boot(count: Int) = Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, count)

  @Before @After fun forgetLoadedRules() {
    for (name in listOf("database", "snapshot")) {
      AppPolicies::class.java.getDeclaredField(name).apply { isAccessible = true }.set(AppPolicies, null)
    }
  }

  @Test fun savingAnUnchangedVisitKeepsItsGrantLiveAndAfterRestart() {
    val name = "unchanged.app"
    val store = IntentAppStore(context)
    val sessions = IntentSessionTracker()
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun save(revision: Int) = worker.submit {
      AppPolicies.replace(context, """[{"packageName":"$name","revision":$revision,"rule":{"mode":"visit","sessionMinutes":5,"cooldownMinutes":60,"dailyMinutes":null}}]""")
    }.get()
    try {
      save(0)
      boot(7)
      assertTrue(store.saveGrant(name, 300_000, 700_000, false))
      sessions.grantUntil(name, 300_000)
      save(AppPolicies.revision(name))

      assertEquals(300_000L, sessions.deadline(name))
      val restored = IntentSessionTracker()
      store.restoreGrants(restored, 290_000, 690_000)
      assertEquals(10_000L, restored.remainingMs(name, 290_000))
      store.restoreGrants(IntentSessionTracker(), 310_000, 710_000)
      assertEquals(3_590_000L, store.cooldownRemainingMs(name, 710_000, 310_000))
    } finally {
      worker.shutdownNow()
    }
  }

  private fun <T> offMainThread(work: () -> T): T {
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    try { return worker.submit(java.util.concurrent.Callable { work() }).get() } finally { worker.shutdownNow() }
  }

  private fun save(name: String, minutes: Int, rest: Int) = offMainThread {
    AppPolicies.load(context)
    AppPolicies.replace(context, """[{"packageName":"$name","revision":${AppPolicies.revision(name)},"rule":{"mode":"visit","sessionMinutes":$minutes,"cooldownMinutes":$rest,"dailyMinutes":null}}]""")
  }

  /** The app process ends, so only the database and the saved grant remain. */
  private fun restartProcess() {
    val database = AppPolicies::class.java.getDeclaredField("database").apply { isAccessible = true }.get(AppPolicies) as RuleDatabase
    offMainThread { database.close() }
    forgetLoadedRules()
    offMainThread { AppPolicies.load(context) }
  }

  @Test fun aStricterRuleSurvivesAProcessRestart() {
    val name = "shortened.app"
    boot(7)
    save(name, 2, 5)
    val store = IntentAppStore(context)
    val start = SystemClock.elapsedRealtime()
    assertTrue(store.saveGrant(name, start + 120_000, 820_000, false))
    save(name, 1, 5)
    restartProcess()

    val running = IntentSessionTracker()
    store.restoreGrants(running, start + 30_000, 730_000)
    assertEquals(30_000L, running.remainingMs(name, start + 30_000))

    store.restoreGrants(IntentSessionTracker(), start + 90_000, 790_000)
    assertEquals(270_000L, store.cooldownRemainingMs(name, 790_000, start + 90_000))
  }

  @Test fun aStricterRuleAfterARebootCountsFromTheVisitStart() {
    val name = "rebooted.app"
    boot(7)
    save(name, 10, 5)
    val store = IntentAppStore(context)
    // Ten minutes were granted and six are left by the wall clock. The old uptime means nothing now.
    assertTrue(store.saveGrant(name, SystemClock.elapsedRealtime() + 600_000, System.currentTimeMillis() + 360_000, false))
    boot(8)
    save(name, 5, 5)

    val sessions = IntentSessionTracker()
    store.restoreGrants(sessions, SystemClock.elapsedRealtime(), System.currentTimeMillis())
    assertEquals(60_000.0, sessions.remainingMs(name, SystemClock.elapsedRealtime()).toDouble(), 10_000.0)
  }

  @Test fun aGrantSavedByAnEarlierVersionGetsAtMostTheNewLimit() {
    val name = "earlier.app"
    boot(7)
    save(name, 10, 5)
    val now = SystemClock.elapsedRealtime()
    val saved = org.json.JSONObject().put("boot", 7).put("elapsed", now + 500_000).put("wall", 1_500_000).put("video", false).put("revision", 1)
    context.getSharedPreferences("zen_guard_intent_apps", android.content.Context.MODE_PRIVATE).edit().putString("visit_$name", saved.toString()).commit()
    save(name, 2, 5)

    val sessions = IntentSessionTracker()
    IntentAppStore(context).restoreGrants(sessions, now, 1_000_000)
    assertEquals(120_000L, sessions.remainingMs(name, now))
  }

  @Test fun crossingMidnightInBothDirectionsPreservesBothDays() {
    val store = AppLimitStore(context)
    val today = 1_800_000_000_000L
    val tomorrow = today + 86_400_000L
    store.addUsage(app, 42_000, today)
    store.addUsage(app, 8_000, tomorrow)
    assertEquals(42_000L, store.usageToday(today)[app])
    store.addUsage(app, 5_000, today)
    assertEquals(47_000L, store.usageToday(today)[app])
    assertEquals(8_000L, store.usageToday(tomorrow)[app])
  }

  @Test fun replacingAVisitInvalidatesThePreviousGrantEvenAfterRestart() {
    val name = "replaced.app"
    val store = IntentAppStore(context)
    val sessions = IntentSessionTracker()
    val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
    fun replace(revision: Int, rule: String) {
      worker.submit {
        AppPolicies.replace(context, """[{"packageName":"$name","revision":$revision,"rule":$rule}]""")
      }.get()
    }
    try {
      replace(0, """{"mode":"visit","sessionMinutes":60,"cooldownMinutes":0}""")
      boot(7)
      assertTrue(store.saveGrant(name, 3_600_000, 4_000_000, false))
      sessions.grantUntil(name, 3_600_000)
      assertTrue(sessions.isActive(name, 1_000))
      replace(1, "null")
      replace(2, """{"mode":"visit","sessionMinutes":1,"cooldownMinutes":5}""")

      assertFalse(sessions.isActive(name, 2_000))
      assertNull(sessions.deadline(name))
      assertNull(store.visitEnd(name, 402_000))
      val restored = IntentSessionTracker()
      store.restoreGrants(restored, 2_000, 402_000)
      assertFalse(restored.isActive(name, 2_000))
    } finally {
      worker.shutdownNow()
    }
  }

  @Test fun restUsesElapsedTimeAfterRestartDespiteClockCorrections() {
    boot(7)
    val wall = 1_800_000_000_000L
    IntentAppStore(context).apply {
      setIntent(app, 5, 5)
      recordSessionEnd(app, wall)
    }
    val restored = IntentAppStore(context)
    for (delta in listOf(-86_400_000L, 86_400_000L)) {
      assertEquals(300_000L, restored.cooldownRemainingMs(app, wall + delta))
    }
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(5))
    assertEquals(0L, restored.cooldownRemainingMs(app, wall - 86_400_000L))
  }

  @Test fun rebootBoundsRestWhenWallTimeMovesBackwards() {
    boot(7)
    val store = IntentAppStore(context)
    store.setIntent(app, 5, 5)
    store.recordSessionEnd(app, 90_000_000L)
    boot(8)
    assertEquals(300_000L, store.cooldownRemainingMs(app, 1_000L))
    org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(5))
    assertEquals(0L, store.cooldownRemainingMs(app, 301_000L))
  }

  @Test fun activeVisitIgnoresWallClockChangesWithinOneBoot() {
    boot(7)
    IntentAppStore(context).apply {
      setIntent(app, 5, 1)
      assertTrue(saveGrant(app, 310_000, 900_000, false))
    }
    val sessions = IntentSessionTracker()
    IntentAppStore(context).restoreGrants(sessions, 70_000, 200_000)
    assertEquals(240_000L, sessions.remainingMs(app, 70_000))
  }

  @Test fun rebootDoesNotResetTheVisitOrMoveRestToTheReturnTime() {
    boot(7)
    val store = IntentAppStore(context)
    store.setIntent(app, 5, 1)
    assertTrue(store.saveGrant(app, 310_000, 900_000, false))
    boot(8)
    val sessions = IntentSessionTracker()
    store.restoreGrants(sessions, 2_000, 895_000)
    assertEquals(5_000L, sessions.remainingMs(app, 2_000))
    store.restoreGrants(IntentSessionTracker(), 40_000, 933_000)
    assertEquals(27_000L, store.cooldownRemainingMs(app, 933_000, 40_000))
    assertNull(store.visitEnd(app, 933_000))
    assertEquals(0L, store.cooldownRemainingMs(app, 1_000_000, 107_000))
  }
}
