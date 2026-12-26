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

  @Test fun earnedTimeRejectsCyclesInTheFinalGraphAndRollsBackTheBatch() {
    val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RuleDatabase::class.java)
      .allowMainThreadQueries().build()
    fun earn(name: String, habit: String, revision: Int = 1) =
      AppPolicy(name, revision, earn = EarnRule(habit, 5, 1))
    try {
      val dao = db.rules()
      val first = earn("a", "b")
      dao.replace(listOf(first))
      assertThrows(IllegalArgumentException::class.java) { dao.replace(listOf(earn("b", "a"))) }
      assertThrows(IllegalArgumentException::class.java) {
        dao.replace(listOf(earn("b", "c"), earn("c", "a")))
      }
      assertEquals(listOf(first), dao.read())
      assertEquals(2, dao.replace(listOf(earn("b", "c"))).size)
      // Reversing an edge and removing the old one together is valid in either order.
      assertEquals(2, dao.replace(listOf(earn("b", "a", 2), AppPolicy("a", 2))).size)
    } finally { db.close() }
  }

  @Test fun changedHabitCannotPointIntoAnExistingCycle() {
    val db = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), RuleDatabase::class.java)
      .allowMainThreadQueries().build()
    fun earn(name: String, habit: String) = AppPolicy(name, 1, earn = EarnRule(habit, 5, 1))
    try {
      val dao = db.rules()
      dao.importLegacy(listOf(earn("b", "c"), earn("c", "b")))
      assertThrows(IllegalArgumentException::class.java) { dao.replace(listOf(earn("a", "b"))) }
      assertEquals(2, dao.read().size)
      dao.replace(listOf(AppPolicy("c", 2)))
      assertEquals(3, dao.replace(listOf(earn("a", "b"))).size)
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
