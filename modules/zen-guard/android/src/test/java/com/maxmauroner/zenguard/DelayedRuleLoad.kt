package com.maxmauroner.zenguard

import android.content.Context
import android.os.Looper
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import org.robolectric.Shadows.shadowOf

/** Holds the real rules database load open, as on a cold start, until [finish]. */
internal class DelayedRuleLoad(context: Context) {
  private val worker = field("worker").get(AppPolicies) as ExecutorService
  private val gate = CountDownLatch(1)

  init {
    forget()
    worker.submit { AppPolicies.load(context) }.get()
    field("snapshot").set(AppPolicies, null)
    worker.submit { gate.await() }
  }

  fun finish() {
    gate.countDown()
    worker.submit {}.get()
    shadowOf(Looper.getMainLooper()).idle()
  }

  fun close() {
    gate.countDown()
    worker.submit {}.get()
    forget()
  }

  private fun forget() {
    field("database").set(AppPolicies, null)
    field("snapshot").set(AppPolicies, null)
  }

  private fun field(name: String) = AppPolicies::class.java.getDeclaredField(name).apply { isAccessible = true }
}
