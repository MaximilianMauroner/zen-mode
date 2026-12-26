package com.maxmauroner.zenguard

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VisitContractTest {
  @Test fun sharedVisitAndRestBoundaries() {
    val data = requireNotNull(javaClass.getResourceAsStream("/visits-v1.json")).bufferedReader().use { it.readText() }
    val cases = JSONArray(data)
    for (i in 0 until cases.length()) {
      val item = cases.getJSONObject(i)
      val store = IntentAppStore(RuntimeEnvironment.getApplication())
      val sessions = IntentSessionTracker()
      val minutes = item.getInt("visitMinutes")
      val now = item.getLong("elapsedMs")
      val app = "app.$i"
      store.setIntent(app, minutes, item.getInt("restMinutes"))
      sessions.grant(app, minutes, 0)
      val active = sessions.isActive(app, now)
      assertEquals(item.getBoolean("active"), active)
      if (!active) store.recordSessionEnd(app, requireNotNull(sessions.deadline(app)), requireNotNull(sessions.deadline(app)))
      assertEquals(item.getBoolean("resting"), store.cooldownRemainingMs(app, now, now) > 0)
    }
  }
}
