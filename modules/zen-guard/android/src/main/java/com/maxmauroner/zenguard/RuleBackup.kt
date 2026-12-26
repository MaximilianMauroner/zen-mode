package com.maxmauroner.zenguard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Only used for enforcement while Room is unavailable. Never import this copy into Room. */
internal class RuleBackup(context: Context) {
  private val prefs = context.getSharedPreferences("zen_rule_backup", Context.MODE_PRIVATE)

  // A crash between a Room commit and publishing its backup must not restore an older revision.
  fun invalidate() {
    check(prefs.edit().clear().commit()) { "Could not invalidate saved rules" }
  }

  fun save(rows: List<AppPolicy>) {
    val data = JSONArray()
    for (row in rows) {
      data.put(JSONObject().put("name", row.packageName).put("revision", row.revision)
        .put("daily", row.daily)
        .put("visit", row.visit?.let { JSONArray(listOf(it.sessionMinutes, it.cooldownMinutes)) })
        .put("rolling", row.rolling?.let { JSONArray(listOf(it.allowanceMinutes, it.windowMinutes)) })
        .put("earn", row.earn?.let { JSONArray(listOf(it.habitPackage, it.habitMinutes, it.rewardMinutes)) }))
    }
    val json = data.toString()
    prefs.edit().putString("rows", json).putInt("checksum", json.hashCode()).apply()
  }

  fun read(): Map<String, AppPolicy>? = runCatching {
    val json = prefs.getString("rows", null) ?: return null
    require(prefs.contains("checksum") && prefs.getInt("checksum", 0) == json.hashCode())
    val data = JSONArray(json)
    List(data.length()) { index ->
      val row = data.getJSONObject(index)
      AppPolicy(
        row.getString("name"), row.getInt("revision"),
        if (row.has("daily")) row.getInt("daily") else null,
        row.optJSONArray("visit")?.let { IntentRule(it.getInt(0), it.getInt(1)) },
        row.optJSONArray("rolling")?.let { RollingRule(it.getInt(0), it.getInt(1)) },
        row.optJSONArray("earn")?.let { EarnRule(it.getString(0), it.getInt(1), it.getInt(2)) },
      )
    }.associateBy { it.packageName }
  }.getOrNull()
}
