package com.maxmauroner.zenguard

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DamagedAppRuleStoreTest {
  private lateinit var context: Context

  @Before fun setUp() {
    context = RuntimeEnvironment.getApplication()
  }

  @Test fun `damaged rules enforce nothing, refuse changes, and stay on disk`() {
    damage("zen_guard_app_limits", "limits")
    damage("zen_guard_rolling_limits", "rules")
    damage("zen_guard_intent_apps", "intents")
    damage("zen_guard_earned_time", "rules")
    val daily = AppLimitStore(context)
    val rolling = RollingLimitStore(context)
    val intents = IntentAppStore(context)
    val earned = EarnedTimeStore(context)

    assertTrue(daily.enforcedLimits().isEmpty() && rolling.enforcedRules().isEmpty() && intents.enforcedIntents().isEmpty() && earned.enforcedRules().isEmpty())
    val refusals = listOf(
      { daily.limitsOrThrow() }, { daily.setLimit(APP, 5) }, { daily.removeLimit(APP) }, { daily.removePendingGuidedCaps() },
      { rolling.rulesOrThrow() }, { rolling.setRule(APP, 5, 60) }, { rolling.removeRule(APP) },
      { intents.intentsOrThrow() }, { intents.setIntent(APP, 5, 0) }, { intents.removeIntent(APP) },
      { earned.rulesOrThrow() }, { earned.setRule(APP, EarnRule(OTHER_APP, 30, 5)) }, { earned.removeRule(APP) },
    )
    refusals.forEach { change -> assertThrows(IllegalStateException::class.java) { change() } }
    for ((file, key) in listOf(
      "zen_guard_app_limits" to "limits", "zen_guard_rolling_limits" to "rules",
      "zen_guard_intent_apps" to "intents", "zen_guard_earned_time" to "rules",
    )) assertEquals("$file/$key", DAMAGED, context.getSharedPreferences(file, Context.MODE_PRIVATE).getString(key, null))
  }

  @Test fun `damaged usage counts as none and the next banked time replaces it`() {
    val now = 1_800_000_000_000L
    val daily = AppLimitStore(context).apply { setLimit(APP, 5); addUsage(APP, 60_000L, now) }
    val rolling = RollingLimitStore(context).apply { setRule(APP, 5, 60); addUsage(APP, 60_000L, now) }
    val earned = EarnedTimeStore(context).apply { setRule(APP, EarnRule(OTHER_APP, 1, 1)); addUsage(OTHER_APP, 60_000L) }
    damage("zen_guard_app_limits", "usage")
    damage("zen_guard_rolling_limits", "usage")
    damage("zen_guard_earned_time", "balances")

    assertEquals(0L, daily.usageToday(now)[APP] ?: 0L)
    assertEquals(0L, rolling.usedMs(APP, now))
    assertEquals(0L, earned.balanceMs(APP))

    assertEquals(1_000L, daily.addUsage(APP, 1_000L, now))
    rolling.addUsage(APP, 1_000L, now)
    earned.addUsage(OTHER_APP, 1_000L)
    assertEquals(1_000L, rolling.usedMs(APP, now))
    assertEquals(1_000L, earned.balanceMs(APP))
  }

  private fun damage(file: String, key: String) {
    context.getSharedPreferences(file, Context.MODE_PRIVATE).edit().putString(key, DAMAGED).commit()
  }

  private companion object {
    const val APP = "app.one"
    const val OTHER_APP = "app.two"
    const val DAMAGED = "{\"broken\""
  }
}
