package com.maxmauroner.zenguard

import androidx.room.Room
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RuleDatabaseTest {
  @Test fun staleBatchRollsBackIncludingEarlierRows() {
    val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RuleDatabase::class.java)
      .allowMainThreadQueries().build()
    try {
      val dao = db.rules()
      val first = AppPolicy("x", 1, 60, IntentRule(5, 10))
      dao.replace(listOf(first))
      assertEquals(listOf(first), dao.replace(listOf(first)))
      assertThrows(IllegalStateException::class.java) {
        dao.replace(listOf(AppPolicy("other", 1, 5), first.copy(daily = 120)))
      }
      assertEquals(listOf(first), dao.read())
      assertEquals(listOf(AppPolicy("x", 2)), dao.replace(listOf(AppPolicy("x", 2))))
    } finally { db.close() }
  }

  @Test fun savingTheSameRuleKeepsItsRevisionAndStillRejectsStaleEdits() {
    val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RuleDatabase::class.java)
      .allowMainThreadQueries().build()
    try {
      val dao = db.rules()
      val first = AppPolicy("x", 1, 60, IntentRule(5, 60))
      dao.replace(listOf(first))
      assertEquals(listOf(first), dao.replace(listOf(first.copy(revision = 2))))
      val tighter = first.copy(revision = 2, daily = 30)
      assertEquals(listOf(tighter), dao.replace(listOf(tighter)))
      assertThrows(IllegalStateException::class.java) { dao.replace(listOf(first.copy(revision = 2))) }
      assertEquals(listOf(tighter), dao.read())
    } finally { db.close() }
  }

  @Test fun importKeepsCombinedRulesAndNeverReplaysADeletion() {
    val context = RuntimeEnvironment.getApplication()
    fun database() = Room.databaseBuilder(context, RuleDatabase::class.java, "restart.db")
      .allowMainThreadQueries().build()
    val combined = AppPolicy("guarded", 1, 15, IntentRule(3, 5), RollingRule(5, 60), EarnRule("habit", 15, 5))
    val db = database()
    try {
      assertEquals(listOf(combined), db.rules().importLegacy(listOf(combined)))
      db.rules().replace(listOf(AppPolicy("guarded", 2)))
    } finally { db.close() }
    val reopened = database()
    try {
      assertEquals(listOf(AppPolicy("guarded", 2)), reopened.rules().importLegacy(listOf(combined)))
    } finally { reopened.close() }
  }

  @Test fun rejectExemptAndInvalidLimitsBeforeWriting() {
    val safety = AppRuleSafety.fromPackages("zen", setOf("settings"))
    fun parse(name: String, cap: Int) = AppPolicy.parse(JSONObject()
      .put("packageName", name).put("revision", 0)
      .put("rule", JSONObject().put("mode", "daily").put("minutes", cap)), safety)
    assertThrows(IllegalArgumentException::class.java) { parse("settings", 1) }
    assertThrows(IllegalArgumentException::class.java) { parse("app", 481) }
    assertEquals(60, parse("app", 60).daily)
  }
}
