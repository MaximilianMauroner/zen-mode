package com.maxmauroner.zenguard

import android.content.Context
import java.util.concurrent.Executors
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RuleRemovalTest {
  @Test fun removalErasesUsageAndDeadlinesBeforeRestartAndReadding() {
    val context = RuntimeEnvironment.getApplication()
    val worker = Executors.newSingleThreadExecutor()
    fun field(name: String) = AppPolicies::class.java.getDeclaredField(name).apply { isAccessible = true }
    fun close() {
      (field("database").get(AppPolicies) as? RuleDatabase)?.close()
      field("database").set(AppPolicies, null)
      field("snapshot").set(AppPolicies, null)
    }
    fun prefs(file: String) = context.getSharedPreferences("zen_guard_$file", Context.MODE_PRIVATE)
    val rolling = RollingLimitStore(context)
    val daily = AppLimitStore(context)
    val visits = IntentAppStore(context)
    val earned = EarnedTimeStore(context)
    val now = 1_800_000_000_000L
    try {
      for (name in listOf("gone", "keep")) {
        rolling.setRule(name, 1, 15)
        rolling.addUsage(name, 60_000L, now)
        daily.setLimit(name, 1)
        daily.addUsage(name, 1_000L, now - 86_400_000L)
        daily.addUsage(name, 1_000L, now)
        visits.setIntent(name, 5, 5)
        visits.recordSessionEnd(name, now)
        assertTrue(visits.saveGrant(name, 300_000L, now + 300_000L, false))
        earned.setRule(name, EarnRule("habit", 1, 1))
      }
      earned.addUsage("habit", 1_000L)
      worker.submit {
        AppPolicies.replace(context, """[{"packageName":"gone","revision":1,"rule":null}]""")
      }.get()
      val retained = mutableListOf<String>()
      if (prefs("intent_apps").contains("visit_gone")) retained.add("visit deadline")
      assertTrue(prefs("intent_apps").contains("visit_keep"))
      for ((file, key) in listOf("rolling_limits" to "usage", "intent_apps" to "last_ends",
          "app_limits" to "usage", "app_limits" to "previous_usage", "earned_time" to "balances")) {
        val entries = JSONObject(prefs(file).getString(key, null)!!)
        if (entries.has("gone")) retained.add("$file.$key")
        assertTrue(key, entries.has("keep"))
      }
      close()
      worker.submit {
        AppPolicies.replace(context, """[{"packageName":"gone","revision":2,
          "rule":{"mode":"rolling","allowanceMinutes":1,"windowMinutes":15}}]""")
      }.get()
      val reused = RollingLimitStore(context).usedMs("gone", now)
      if (reused != 0L) retained.add("reused $reused ms")
      assertEquals(emptyList<String>(), retained)
      assertEquals(60_000L, RollingLimitStore(context).usedMs("keep", now))
    } finally {
      close()
      worker.shutdownNow()
    }
  }
}
