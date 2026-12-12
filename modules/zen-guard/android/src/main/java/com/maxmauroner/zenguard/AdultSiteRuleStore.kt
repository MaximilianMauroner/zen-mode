package com.maxmauroner.zenguard

import android.content.Context
import org.json.JSONArray
import org.json.JSONException

internal sealed interface CustomHosts {
  data class Readable(val hosts: Set<String>) : CustomHosts
  data class Unreadable(val lastKnown: Set<String>) : CustomHosts
}

/** App-private website rules used directly by the service while JavaScript is not running. */
internal class AdultSiteRuleStore(context: Context) {
  private val preferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

  var enabled: Boolean
    get() = try {
      preferences.getBoolean(KEY_ENABLED, false)
    } catch (_: ClassCastException) {
      ENABLED_WHEN_UNREADABLE
    }
    set(value) = preferences.edit().putBoolean(KEY_ENABLED, value).apply()

  fun enableDefault() {
    if (!preferences.contains(KEY_ENABLED)) enabled = true
  }

  val browserSignalMask: Int
    get() = try {
      preferences.getInt(KEY_BROWSER_SIGNAL_MASK, 0)
    } catch (_: ClassCastException) {
      0
    }

  fun recordBrowserSignal(mask: Int) {
    if (browserSignalMask and mask == mask) return
    preferences.edit().putInt(KEY_BROWSER_SIGNAL_MASK, browserSignalMask or mask).apply()
  }

  fun customHosts(): CustomHosts {
    val hosts = readHosts(KEY_CUSTOM_HOSTS)
    if (hosts != null) return CustomHosts.Readable(hosts)
    return CustomHosts.Unreadable(readHosts(KEY_VERIFIED_HOSTS).orEmpty())
  }

  private fun readHosts(key: String): Set<String>? {
    val raw = try {
      JSONArray(preferences.getString(key, "[]") ?: "[]")
    } catch (_: ClassCastException) {
      return null
    } catch (_: JSONException) {
      return null
    }
    return buildSet {
      for (index in 0 until raw.length()) {
        val value = raw.optString(index)
        try {
          add(AdultSitePolicy.canonicalRule(value))
        } catch (_: IllegalArgumentException) {
          // A corrupt or legacy entry cannot broaden enforcement.
        }
      }
    }.take(AdultSitePolicy.MAX_CUSTOM_HOSTS).toSet()
  }

  fun add(input: String): String {
    val host = AdultSitePolicy.canonicalRule(input)
    val current = requireReadableHosts()
    if (host in current) return host
    require(current.size < AdultSitePolicy.MAX_CUSTOM_HOSTS) { "You can block up to 100 additional sites" }
    write(current + host)
    return host
  }

  fun remove(input: String) {
    write(requireReadableHosts() - AdultSitePolicy.canonicalRule(input))
  }

  fun resetCustomHosts() = write(emptySet())

  private fun requireReadableHosts(): Set<String> = when (val current = customHosts()) {
    is CustomHosts.Readable -> current.hosts
    is CustomHosts.Unreadable -> error("The blocked sites list cannot be read. Reset it first.")
  }

  private fun write(hosts: Set<String>) {
    val json = JSONArray()
    hosts.sorted().forEach(json::put)
    val encoded = json.toString()
    check(preferences.edit().putString(KEY_CUSTOM_HOSTS, encoded)
      .putString(KEY_VERIFIED_HOSTS, encoded).commit()) { "Could not save your blocked sites." }
  }

  companion object {
    private const val ENABLED_WHEN_UNREADABLE = true
    private const val FILE_NAME = "zen_guard_adult_sites"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_VERIFIED_HOSTS = "verified_hosts"
    private const val KEY_CUSTOM_HOSTS = "custom_hosts"
    private const val KEY_BROWSER_SIGNAL_MASK = "browser_signal_mask"
  }
}
