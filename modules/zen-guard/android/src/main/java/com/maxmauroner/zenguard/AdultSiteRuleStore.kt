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

  /**
   * Every write saves the list twice. A missing list with a filled backup, or a list with an
   * invalid entry, is damage: keep blocking everything still known and refuse edits until a reset.
   */
  fun customHosts(): CustomHosts {
    val saved = readHosts(KEY_CUSTOM_HOSTS)
    if (saved?.intact == true) {
      if (!preferences.contains(KEY_VERIFIED_HOSTS)) saveMissingBackup()
      return CustomHosts.Readable(saved.hosts)
    }
    val backup = readHosts(KEY_VERIFIED_HOSTS)
    val nothingWasSaved = backup == null || (backup.intact && backup.hosts.isEmpty())
    if (saved == null && nothingWasSaved) return CustomHosts.Readable(emptySet())
    return CustomHosts.Unreadable(saved?.hosts.orEmpty() + backup?.hosts.orEmpty())
  }

  private class StoredHosts(val hosts: Set<String>, val intact: Boolean)

  /** Null means the key was never written. */
  private fun readHosts(key: String): StoredHosts? {
    if (!preferences.contains(key)) return null
    val raw = try {
      JSONArray(preferences.getString(key, null).orEmpty())
    } catch (_: ClassCastException) {
      return StoredHosts(emptySet(), intact = false)
    } catch (_: JSONException) {
      return StoredHosts(emptySet(), intact = false)
    }
    var intact = true
    val hosts = buildSet {
      for (index in 0 until raw.length()) {
        try {
          add(AdultSitePolicy.canonicalRule(raw.opt(index) as? String ?: ""))
        } catch (_: IllegalArgumentException) {
          // An invalid entry cannot broaden enforcement, but the site it stood for is lost.
          intact = false
        }
      }
    }
    return StoredHosts(hosts.take(AdultSitePolicy.MAX_CUSTOM_HOSTS).toSet(), intact)
  }

  /** Lists saved before backups existed get one on their first read. */
  private fun saveMissingBackup() = synchronized(WRITE_LOCK) {
    if (preferences.contains(KEY_VERIFIED_HOSTS)) return
    preferences.edit().putString(KEY_VERIFIED_HOSTS, preferences.getString(KEY_CUSTOM_HOSTS, null)).apply()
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

  private fun write(hosts: Set<String>) = synchronized(WRITE_LOCK) {
    val json = JSONArray()
    hosts.sorted().forEach(json::put)
    val encoded = json.toString()
    check(preferences.edit().putString(KEY_CUSTOM_HOSTS, encoded)
      .putString(KEY_VERIFIED_HOSTS, encoded).commit()) { "Could not save your blocked sites." }
  }

  companion object {
    private val WRITE_LOCK = Any()
    private const val ENABLED_WHEN_UNREADABLE = true
    private const val FILE_NAME = "zen_guard_adult_sites"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_VERIFIED_HOSTS = "verified_hosts"
    private const val KEY_CUSTOM_HOSTS = "custom_hosts"
    private const val KEY_BROWSER_SIGNAL_MASK = "browser_signal_mask"
  }
}
