package com.maxmauroner.zenguard

import java.time.LocalTime
import java.time.ZoneOffset
import java.util.TimeZone
import org.junit.rules.ExternalResource

/** DailyTally uses the JVM wall clock, independent of Robolectric's paused looper. */
class SameDayTallyRule : ExternalResource() {
  private lateinit var original: TimeZone

  override fun before() {
    original = TimeZone.getDefault()
    // Choose a fixed offset where local midnight is at least six hours away.
    val zone = if (LocalTime.now(ZoneOffset.UTC).hour in 6..17) "UTC" else "GMT+12:00"
    TimeZone.setDefault(TimeZone.getTimeZone(zone))
  }

  override fun after() {
    TimeZone.setDefault(original)
  }
}
