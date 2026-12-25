package com.maxmauroner.zenguard

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class AdultSiteRuleStoreTest {
  private lateinit var preferences: SharedPreferences
  private lateinit var store: AdultSiteRuleStore

  @Before fun setUp() {
    val context: Context = RuntimeEnvironment.getApplication()
    preferences = context.getSharedPreferences("zen_guard_adult_sites", Context.MODE_PRIVATE)
    store = AdultSiteRuleStore(context)
  }

  @Test fun `a new install has no added sites and the blocker off`() {
    assertEquals(CustomHosts.Readable(emptySet()), store.customHosts())
    assertFalse(store.enabled)
  }

  @Test fun `added sites are read back`() {
    store.add("example.com")
    store.add("https://Second.example/path")
    assertEquals(CustomHosts.Readable(setOf("example.com", "second.example")), store.customHosts())
  }

  @Test fun `invalid JSON is unreadable, not an empty list`() {
    store.add("example.com")
    listOf("", "[\"example.com\"", "{\"hosts\":[]}", "example.com").forEach { damaged ->
      preferences.edit().putString(CUSTOM_HOSTS, damaged).commit()
      assertEquals(damaged, CustomHosts.Unreadable(setOf("example.com")), store.customHosts())
    }
  }

  @Test fun `a list stored as the wrong type is unreadable`() {
    preferences.edit().putInt(CUSTOM_HOSTS, 3).commit()
    assertEquals(CustomHosts.Unreadable(emptySet()), store.customHosts())
  }

  @Test fun `a damaged list keeps built-in rules and leaves unrelated pages alone`() {
    assertFalse(AdultSitePolicy.isBlocked("example.org", store.customHosts()))
    preferences.edit().putString(CUSTOM_HOSTS, DAMAGED).commit()
    assertFalse(AdultSitePolicy.isBlocked("example.org", store.customHosts()))
    assertTrue(AdultSitePolicy.isBlocked(AdultSiteCatalog.HOSTS.first(), store.customHosts()))
  }

  @Test fun `damaged list uses the last saved hosts including removals`() {
    store.add("one.example")
    store.add("two.example")
    store.remove("one.example")
    preferences.edit().putString(CUSTOM_HOSTS, DAMAGED).commit()
    assertTrue(AdultSitePolicy.isBlocked("www.two.example", store.customHosts()))
    assertFalse(AdultSitePolicy.isBlocked("one.example", store.customHosts()))
  }

  @Test fun `add and remove refuse to write over an unreadable list`() {
    preferences.edit().putString(CUSTOM_HOSTS, DAMAGED).commit()
    assertThrows(IllegalStateException::class.java) { store.add("example.com") }
    assertThrows(IllegalStateException::class.java) { store.remove("example.com") }
    assertEquals(DAMAGED, preferences.getString(CUSTOM_HOSTS, null))
  }

  @Test fun `a reset makes the list writable again`() {
    preferences.edit().putString(CUSTOM_HOSTS, DAMAGED).commit()
    store.resetCustomHosts()
    assertEquals(CustomHosts.Readable(emptySet()), store.customHosts())
    store.add("example.com")
    assertEquals(CustomHosts.Readable(setOf("example.com")), store.customHosts())
  }

  @Test fun `a missing list with a backup keeps blocking and refuses edits until a reset`() {
    store.add("example.com")
    preferences.edit().remove(CUSTOM_HOSTS).commit()

    assertEquals(CustomHosts.Unreadable(setOf("example.com")), store.customHosts())
    assertTrue(AdultSitePolicy.isBlocked("www.example.com", store.customHosts()))
    assertThrows(IllegalStateException::class.java) { store.add("second.example") }
    assertThrows(IllegalStateException::class.java) { store.remove("example.com") }
    assertEquals(CustomHosts.Unreadable(setOf("example.com")), store.customHosts())

    store.resetCustomHosts()
    assertEquals(CustomHosts.Readable(emptySet()), store.customHosts())
    store.add("second.example")
    assertEquals(CustomHosts.Readable(setOf("second.example")), store.customHosts())
  }

  @Test fun `a list with a damaged entry keeps the lost site and refuses edits`() {
    store.add("one.example")
    store.add("two.example")
    listOf("[\"one.example\",\"???\"]", "[\"one.example\",null]", "[\"one.example\",3.5]").forEach { damaged ->
      preferences.edit().putString(CUSTOM_HOSTS, damaged).commit()
      assertEquals(damaged, CustomHosts.Unreadable(setOf("one.example", "two.example")), store.customHosts())
      assertThrows(IllegalStateException::class.java) { store.add("three.example") }
      assertEquals(damaged, preferences.getString(CUSTOM_HOSTS, null))
    }
  }

  @Test fun `a damaged entry without a backup keeps the valid sites blocked`() {
    preferences.edit().putString(CUSTOM_HOSTS, "[\"one.example\",\"???\"]").commit()
    assertTrue(AdultSitePolicy.isBlocked("one.example", store.customHosts()))
  }

  @Test fun `an upgraded list gets a backup without an edit`() {
    preferences.edit().putString(CUSTOM_HOSTS, "[\"example.com\"]").commit()
    assertEquals(CustomHosts.Readable(setOf("example.com")), store.customHosts())

    preferences.edit().remove(CUSTOM_HOSTS).commit()
    assertEquals(CustomHosts.Unreadable(setOf("example.com")), store.customHosts())
  }

  @Test fun `an upgraded list stays editable and removals reach the backup`() {
    preferences.edit().putString(CUSTOM_HOSTS, "[\"one.example\",\"two.example\"]").commit()
    store.customHosts()
    store.remove("one.example")
    preferences.edit().remove(CUSTOM_HOSTS).commit()
    assertEquals(CustomHosts.Unreadable(setOf("two.example")), store.customHosts())
  }

  @Test fun `an emptied list that goes missing needs no reset`() {
    store.add("example.com")
    store.remove("example.com")
    preferences.edit().remove(CUSTOM_HOSTS).commit()
    assertEquals(CustomHosts.Readable(emptySet()), store.customHosts())
    store.add("second.example")
    assertEquals(CustomHosts.Readable(setOf("second.example")), store.customHosts())
  }

  @Test fun `an enabled flag stored as the wrong type counts as on`() {
    preferences.edit().putString(ENABLED, "false").commit()
    assertTrue(store.enabled)
    store.enableDefault()
    assertTrue(store.enabled)
  }

  private companion object {
    const val CUSTOM_HOSTS = "custom_hosts"
    const val ENABLED = "enabled"
    const val DAMAGED = "[\"example.com\""
  }
}
