package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal fun AccessibilityService.interactiveAndUnlocked(): Boolean =
  getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal fun AccessibilityWindowInfo.isOrdinaryApp(): Boolean =
  type == AccessibilityWindowInfo.TYPE_APPLICATION && (android.os.Build.VERSION.SDK_INT < 26 || !isInPictureInPictureMode)

internal fun List<AccessibilityWindowInfo>.foregroundWindow(cardTarget: String? = null): AccessibilityWindowInfo? {
  val apps = filter { it.isOrdinaryApp() }
  val focused = apps.singleOrNull { it.isFocused }
  if (any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.isActive }) {
    return focused ?: apps.singleOrNull()
  }
  focused?.let { return it }
  apps.singleOrNull { it.isActive }?.let { return it }
  if (none { it.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }) return apps.singleOrNull()
  // The card can take focus from both panes. Z order alone cannot identify its target.
  if (cardTarget != null) {
    apps.firstOrNull { it.root?.packageName?.toString() == cardTarget }?.let { return it }
  }
  return apps.firstOrNull()
}

internal fun AccessibilityService.focusedApplication(): AccessibilityNodeInfo? {
  val windows = windows
  val focused = windows.foregroundWindow()
  val active = rootInActiveWindow
  val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.isActive }
  if (keyboard) return focused?.root
  if (active == null) return null
  if (windows.isEmpty()) return active
  // Android can move the active root to the floating video while its controls are visible.
  if (android.os.Build.VERSION.SDK_INT >= 26 && windows.any {
      it.isActive && it.isInPictureInPictureMode && it.root?.packageName == active.packageName
    }) return focused?.root
  return focused?.root?.takeIf { it.packageName == active.packageName }
}
