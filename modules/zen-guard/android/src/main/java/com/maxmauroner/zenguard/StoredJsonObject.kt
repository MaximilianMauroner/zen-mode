package com.maxmauroner.zenguard

import android.content.SharedPreferences
import org.json.JSONException
import org.json.JSONObject

internal class StoredJsonObject(
  private val preferences: SharedPreferences,
  private val key: String,
  private val description: String,
) {
  fun readOrNull(): JSONObject? = try {
    JSONObject(preferences.getString(key, null) ?: "{}")
  } catch (_: JSONException) {
    null
  } catch (_: ClassCastException) {
    null
  }

  fun removePackages(names: Set<String>) {
    val values = readOrNull() ?: return
    if (names.none(values::has)) return
    names.forEach { values.remove(it) }
    preferences.edit().putString(key, values.toString()).apply()
  }

  fun read(): JSONObject = readOrNull() ?: throw IllegalStateException("The saved $description could not be read.")
}
