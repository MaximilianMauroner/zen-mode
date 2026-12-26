package com.maxmauroner.zenguard

import android.content.Context
import androidx.room.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

// A row with no limits is an explicit removal, so a legacy rule cannot reappear.
@Entity
internal data class AppPolicy(
  @PrimaryKey val packageName: String,
  val revision: Int,
  val daily: Int? = null,
  @Embedded val visit: IntentRule? = null,
  @Embedded val rolling: RollingRule? = null,
  @Embedded val earn: EarnRule? = null,
) {
  /**
   * True when this visit rule only narrows [previous], by the same measure as the settings lock.
   * A running visit then goes on under the new limit instead of being retired.
   */
  fun tightensVisitOf(previous: AppPolicy): Boolean {
    val old = previous.visit ?: return false
    val new = visit ?: return false
    return rolling == previous.rolling && earn == previous.earn &&
      new.sessionMinutes <= old.sessionMinutes && new.cooldownMinutes >= old.cooldownMinutes &&
      (previous.daily == null || (daily != null && daily <= previous.daily))
  }

  companion object {
    fun parse(command: JSONObject, safety: AppRuleSafety): AppPolicy {
      val name = command.getString("packageName")
      require(name.isNotBlank() && !safety.isExempt(name))
      val expected = command.getInt("revision")
      require(expected in 0 until Int.MAX_VALUE)
      val row = AppPolicy(name, expected + 1)
      if (command.get("rule") == JSONObject.NULL) return row
      val rule = command.getJSONObject("rule")
      fun minutes(key: String, range: IntRange = 1..480): Int =
        rule.getInt(key).also { require(it in range && rule.getDouble(key) == it.toDouble()) }
      return when (rule.getString("mode")) {
        "daily" -> row.copy(daily = minutes("minutes"))
        "visit" -> row.copy(
          daily = if (rule.isNull("dailyMinutes")) null else minutes("dailyMinutes"),
          visit = IntentRule(minutes("sessionMinutes", 1..60), minutes("cooldownMinutes", 0..180)),
        )
        "rolling" -> {
          val window = minutes("windowMinutes", 15..1440)
          row.copy(rolling = RollingRule(minutes("allowanceMinutes", 1..minOf(window, 480)), window))
        }
        "earn" -> {
          val habit = rule.getString("habitPackage")
          require(habit.isNotBlank() && habit != name && !safety.isExempt(habit))
          row.copy(earn = EarnRule(habit, minutes("habitMinutes"), minutes("rewardMinutes")))
        }
        else -> error("Unknown app rule")
      }
    }
  }
}

@Dao
internal abstract class RuleDao {
  @Query("SELECT * FROM AppPolicy") abstract fun read(): List<AppPolicy>
  @Insert(onConflict = OnConflictStrategy.REPLACE) protected abstract fun put(row: AppPolicy)

  @Insert(onConflict = OnConflictStrategy.IGNORE) protected abstract fun addMissing(rows: List<AppPolicy>)

  @Transaction
  open fun importLegacy(rows: List<AppPolicy>): List<AppPolicy> {
    addMissing(rows)
    return read()
  }

  @Transaction
  open fun replace(rows: List<AppPolicy>): List<AppPolicy> {
    require(rows.distinctBy { it.packageName }.size == rows.size)
    val existing = read().associateBy { it.packageName }
    val proposed = existing + rows.associateBy { it.packageName }
    for (row in rows) {
      val habit = row.earn?.habitPackage ?: continue
      if (existing[row.packageName]?.earn?.habitPackage == habit) continue
      require(habitCycleEntry(row.packageName) { proposed[it]?.earn?.habitPackage } == null) {
        "Choose a habit whose rules do not lead to a cycle."
      }
    }

    for (row in rows) {
      val previous = existing[row.packageName]
      if (previous == row) continue
      check(row.revision == (previous?.revision ?: 0) + 1) { "Rules changed. Review them and try again." }
      // A new revision retires the running visit, so saving the same rule must not create one.
      if (previous?.copy(revision = row.revision) == row) continue
      put(row)
    }
    return read()
  }
}

@Database(entities = [AppPolicy::class], version = 1, exportSchema = false)
internal abstract class RuleDatabase : RoomDatabase() {
  abstract fun rules(): RuleDao
}

/** A legacy import never replaces a newer revision or resurrects a removed rule. */
internal object AppPolicies {
  private const val NAME = "zen-rules.db"
  private val worker = Executors.newSingleThreadExecutor()
  private var database: RuleDatabase? = null
  @Volatile private var snapshot: Map<String, AppPolicy>? = null

  @Volatile private var fallback: Map<String, AppPolicy>? = null

  @Synchronized private fun dao(context: Context): RuleDao {
    val db = database ?: Room.databaseBuilder(context.applicationContext, RuleDatabase::class.java, NAME)
      .build().also { database = it }
    return db.rules()
  }

  @Synchronized fun load(context: Context) {
    if (snapshot != null) return
    val limits = AppLimitStore(context)
    val daily = limits.legacyRules()
    val visits = IntentAppStore(context).legacyRules()
    val rolling = RollingLimitStore(context).legacyRules()
    val earn = EarnedTimeStore(context).legacyRules()
    val names = daily.keys + visits.keys + rolling.keys + earn.keys
    val rows = names.filterNot(limits::hasPendingGuidedVisit).map { name ->
      AppPolicy(name, 1, daily[name], visits[name], rolling[name], earn[name])
    }
    publish(context, dao(context).importLegacy(rows))
    // Replay removals if the process died between committing Room and flushing preferences.
    clearRemovedUsage(context, checkNotNull(snapshot).values)
  }

  private fun publish(context: Context, rows: List<AppPolicy>) {
    snapshot = rows.associateBy { it.packageName }
    fallback = null
    RuleBackup(context).save(rows)
  }

  fun preload(context: Context, ready: (Boolean) -> Unit) {
    if (snapshot != null || !context.getDatabasePath(NAME).exists()) return ready(true)
    worker.execute {
      val loaded = synchronized(this) {
        try {
          load(context)
          true
        } catch (failure: RuntimeException) {
          android.util.Log.e("ZenGuard", "Cannot load app rules: ${failure.javaClass.simpleName}")
          // Never substitute pre-import rules when the authoritative store is unavailable.
          fallback = RuleBackup(context).read().orEmpty()
          false
        }
      }
      android.os.Handler(context.mainLooper).post { ready(loaded) }
    }
  }

  fun revisions() = snapshot.orEmpty().mapValues { it.value.revision }

  fun revision(name: String) = (snapshot ?: fallback)?.get(name)?.revision ?: 0

  // A grant made before the first import belongs to the imported rule (revision one).
  fun visitRevision(name: String) = revision(name).coerceAtLeast(1)

  @Synchronized fun replace(context: Context, json: String) {
    load(context)
    val commands = JSONArray(json)
    val safety = AppRuleSafety.resolve(context)
    val rows = List(commands.length()) { AppPolicy.parse(commands.getJSONObject(it), safety) }
    RuleBackup(context).invalidate()
    try {
      val before = checkNotNull(snapshot)
      val after = dao(context).replace(rows)
      // Carry running visits over before the service can see the new revisions.
      val visits = IntentAppStore(context)
      for (policy in after) {
        val previous = before[policy.packageName] ?: continue
        if (policy.revision == previous.revision || !policy.tightensVisitOf(previous)) continue
        visits.shortenGrant(policy.packageName, previous.revision, policy.revision, requireNotNull(policy.visit).sessionMinutes)
      }
      publish(context, after)
    } catch (failure: RuntimeException) {
      RuleBackup(context).save(checkNotNull(snapshot).values.toList())
      throw failure
    }
    clearRemovedUsage(context, rows)
  }

  private fun clearRemovedUsage(context: Context, rows: Collection<AppPolicy>) {
    val removed = rows.filter { it.daily == null && it.visit == null && it.rolling == null && it.earn == null }
      .mapTo(mutableSetOf()) { it.packageName }
    if (removed.isEmpty()) return
    AppLimitStore(context).clearUsage(removed)
    RollingLimitStore(context).clearUsage(removed)
    IntentAppStore(context).clearUsage(removed)
    EarnedTimeStore(context).clearUsage(removed)
  }

  fun <T : Any> effective(
    legacy: Map<String, T>,
    select: (AppPolicy) -> T?,
    pending: (String) -> Boolean = { false },
  ): Map<String, T> {
    val rows = snapshot ?: fallback?.let { saved ->
      // Unfinished guided caps deliberately stay outside Room. Even a tombstone wins over them.
      val current = legacy.filterKeys { it !in saved && pending(it) }
      return current + saved.values.mapNotNull { row -> select(row)?.let { row.packageName to it } }
    } ?: return legacy
    if (rows.isEmpty()) return legacy
    val current = legacy.toMutableMap()
    for ((name, row) in rows) {
      val rule = select(row)
      if (rule == null) current.remove(name) else current[name] = rule
    }
    return current
  }
}
