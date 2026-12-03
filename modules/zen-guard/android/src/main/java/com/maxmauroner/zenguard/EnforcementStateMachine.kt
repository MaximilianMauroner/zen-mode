package com.maxmauroner.zenguard

internal enum class EnforcementAction { NONE, LEAVE_SHORTS }

/** Allow the entry video for each Shorts visit; a different verified page ends that visit. */
internal class EnforcementStateMachine(private val cooldownMs: Long = 900) {
  private var firstPage: Int? = null
  private var viewerObserved = false
  private var exitPending = false
  private var pendingPageIndex: Int? = null
  private var lastActionAt: Long? = null

  fun next(
    isShorts: Boolean,
    pageIndex: Int?,
    nowMs: Long,
    pagerTransitionIndex: Int? = null,
    canAct: Boolean = true,
  ): EnforcementAction {
    if (!isShorts) {
      reset()
      return EnforcementAction.NONE
    }
    val wasObserved = viewerObserved
    viewerObserved = true
    if (exitPending) return leaveShorts(nowMs, pendingPageIndex, canAct)
    if (pagerTransitionIndex != null && wasObserved && firstPage == null) {
      return leaveShorts(nowMs, pagerTransitionIndex, canAct)
    }
    if (pageIndex == null || pageIndex < 0) return EnforcementAction.NONE
    val first = firstPage
    if (first == null) {
      firstPage = pageIndex
      return EnforcementAction.NONE
    }
    if (pageIndex == first) return EnforcementAction.NONE
    return leaveShorts(nowMs, pageIndex, canAct)
  }

  // An exit the caller cannot act on yet stays pending without starting the cooldown.
  private fun leaveShorts(nowMs: Long, pageIndex: Int?, canAct: Boolean): EnforcementAction {
    if (canAct && lastActionAt?.let { nowMs - it < cooldownMs } == true) return EnforcementAction.NONE
    exitPending = true
    if (pageIndex != null) pendingPageIndex = pageIndex
    if (!canAct) return EnforcementAction.NONE
    lastActionAt = nowMs
    return EnforcementAction.LEAVE_SHORTS
  }

  fun pendingExitPageIndex(): Int? = pendingPageIndex

  fun reset() {
    firstPage = null
    viewerObserved = false
    exitPending = false
    pendingPageIndex = null
    lastActionAt = null
  }
}
