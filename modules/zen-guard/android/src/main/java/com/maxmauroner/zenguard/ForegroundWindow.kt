package com.maxmauroner.zenguard

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo

internal fun AccessibilityService.interactiveAndUnlocked(): Boolean =
  getSystemService(PowerManager::class.java).isInteractive && !getSystemService(KeyguardManager::class.java).isKeyguardLocked

internal fun AccessibilityService.focusedApplication(): AccessibilityNodeInfo? {
  val windows = windows
  val apps = windows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && (android.os.Build.VERSION.SDK_INT < 26 || !it.isInPictureInPictureMode) }
  val active = rootInActiveWindow
  val keyboard = windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD && it.isActive }
  if (keyboard) return apps.singleOrNull { it.isFocused }?.root ?: apps.singleOrNull()?.root
  if (active == null) return null
  if (windows.isEmpty()) return active
  val focused = apps.singleOrNull { it.isFocused } ?: apps.singleOrNull { it.isActive } ?: apps.singleOrNull()
  return focused?.root?.takeIf { it.packageName == active.packageName }
}
