package com.maxmauroner.zenguard

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition

class ZenGuardModule : Module() {
  override fun definition() = ModuleDefinition {
    Name("ZenGuard")

    AsyncFunction("getStatus") {
      val context = requireNotNull(appContext.reactContext)
      val preferences = ZenGuardPreferences(context)
      val adultSites = AdultSiteRuleStore(context)
      val customHosts = adultSites.customHosts()
      val homeFeedStatus = HomeFeedStatusStore(context)
      val access = AccessibilityAccess.read(context)
      val packageManager = context.packageManager
      val nowElapsedMs = SystemClock.elapsedRealtime()
      val instagramHome = homeFeedStatus.instagram(nowElapsedMs)
      val xHome = homeFeedStatus.x(nowElapsedMs)
      val instagramBreakRemainingMs = remainingLockoutMs(instagramHome, nowElapsedMs)
      val xBreakRemainingMs = remainingLockoutMs(xHome, nowElapsedMs)
      val instagramUsageState = visibleUsageState(instagramHome)
      val xUsageState = visibleUsageState(xHome)
      val instagramUsedMs = if (instagramUsageState == HomeFeedUsageState.UNKNOWN) 0L else instagramHome.usedMs
      // After a reboot during a break the stored usage no longer says what is left.
      val xUsedMs = if (xHome.storageState == HomeFeedStorageState.AVAILABLE && xHome.lockoutState != HomeFeedLockoutState.UNKNOWN) xHome.usedMs else 0L
      mapOf(
        "endScreen" to preferences.endScreen.name.lowercase(),
        "showRemainingTime" to preferences.showRemainingTime,
        "available" to true,
        "serviceEnabled" to access.enabled,
        "serviceReady" to (access.enabled && AccessibilityAccess.isReady()),
        "serviceDisabledAt" to access.offPeriod?.since?.toDouble(),
        "serviceDisabledThrough" to access.offPeriod?.through?.toDouble(),
        "currentConsent" to preferences.hasCurrentConsent,
        "protectionEnabled" to (preferences.protectionEnabled && preferences.hasCurrentConsent),
        "observationMode" to preferences.observationMode,
        "shortsEnabled" to preferences.shortsEnabled,
        "youtubeHomeEnabled" to preferences.youtubeHomeEnabled,
        "youtubeHomeObserved" to preferences.youtubeHomeObserved,
        "youtubeHomeDetectionSupported" to true,
        "youtubeNotificationAccessGranted" to YouTubeNotificationAccess.isGranted(context),
        "allOfX" to preferences.allOfX,
        "xHomeEnabled" to preferences.xHomeEnabled,
        "xVideosEnabled" to preferences.xVideosEnabled,
        "xHomeMinutes" to preferences.xHomeMinutes,
        "xHomeUsedMs" to xUsedMs.toDouble(),
        "xHomeBreakRemainingMs" to xBreakRemainingMs.toDouble(),
        "xHomeUsageState" to xUsageState.name.lowercase(),
        "xObservationMode" to preferences.xObservationMode,
        "xSignalMask" to preferences.xSignalMask,
        "lastEventAt" to preferences.lastEventAt.toDouble(),
        "lastDetectionAt" to preferences.lastDetectionAt.toDouble(),
        "detectionCount" to preferences.detectionCount,
        "lastDetectionReason" to preferences.lastDetectionReason,
        "instagramObservationMode" to preferences.instagramObservationMode,
        "instagramWaitSeconds" to preferences.instagramWaitSeconds,
        "instagramReelsMinutes" to preferences.instagramReelsMinutes,
        "instagramHomeMinutes" to preferences.instagramHomeMinutes,
        "instagramHomeUsedMs" to instagramUsedMs.toDouble(),
        "instagramHomeBreakRemainingMs" to instagramBreakRemainingMs.toDouble(),
        "instagramHomeUsageState" to instagramUsageState.name.lowercase(),
        "instagramExploreBlocked" to preferences.instagramExploreBlocked,
        "instagramLastDetectionAt" to preferences.instagramLastDetectionAt.toDouble(),
        "instagramDetectionCount" to preferences.instagramDetectionCount,
        "instagramSignalMask" to preferences.instagramSignalMask,
        "instagramLastDetectionReason" to preferences.instagramLastDetectionReason,
        "adultSiteEnabled" to adultSites.enabled,
        "adultSiteCustomCount" to ((customHosts as? CustomHosts.Readable)?.hosts?.size ?: 0),
        "adultSiteListUnreadable" to (customHosts is CustomHosts.Unreadable),
        "browserSignalMask" to adultSites.browserSignalMask,
        "appAvailability" to mapOf(
          "youtube" to packageAvailability(packageManager, YOUTUBE_PACKAGE),
          "instagram" to packageAvailability(packageManager, INSTAGRAM_PACKAGE),
          "x" to packageAvailability(packageManager, X_PACKAGE),
        ),
        "browserAvailability" to mapOf(
          "chrome" to packageAvailability(packageManager, CHROME_PACKAGE),
          "samsungInternet" to packageAvailability(packageManager, SAMSUNG_INTERNET_PACKAGE),
          "opera" to packageAvailability(packageManager, OPERA_PACKAGE),
          "firefox" to packageAvailability(packageManager, FIREFOX_PACKAGE),
        ),
      )
    }

    AsyncFunction("setEndScreen") { value: String ->
      val choice = EndScreen.entries.firstOrNull { it.name.lowercase() == value }
        ?: throw IllegalArgumentException("Invalid end screen")
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).endScreen = choice
    }

    AsyncFunction("setShowRemainingTime") { enabled: Boolean ->
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).showRemainingTime = enabled
    }

    AsyncFunction("acknowledgeServiceDisabled") { disabledThrough: Double ->
      AccessibilityAccess.acknowledge(requireNotNull(appContext.reactContext), disabledThrough.toLong())
    }

    AsyncFunction("startDiagnostics") { durationSeconds: Int ->
      val context = requireNotNull(appContext.reactContext)
      Diagnostics.start(context, AccessibilityAccess.isEnabled(context), durationSeconds.toLong() * 1_000L)
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("stopDiagnostics") {
      Diagnostics.finish(requireNotNull(appContext.reactContext), "user")
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("clearDiagnostics") {
      Diagnostics.clear(requireNotNull(appContext.reactContext))
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("shareDiagnostics") { reportText: String ->
      Diagnostics.share(requireNotNull(appContext.reactContext), reportText)
    }

    AsyncFunction("getDiagnostics") {
      Diagnostics.status(requireNotNull(appContext.reactContext))
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("getEnforcementStats") {
      val snapshot = EnforcementStatsStore(requireNotNull(appContext.reactContext)).snapshot()
      mapOf(
        "total" to snapshot.total.toDouble(),
        "counts" to snapshot.counts.mapValues { (_, count) -> count.toDouble() },
        "lastEventAt" to snapshot.lastEventAt.toDouble(),
      )
    }

    AsyncFunction("getAdultSiteSettings") {
      val store = AdultSiteRuleStore(requireNotNull(appContext.reactContext))
      val customHosts = store.customHosts()
      mapOf(
        "available" to true,
        "enabled" to store.enabled,
        "customHosts" to (customHosts as? CustomHosts.Readable)?.hosts.orEmpty().sorted(),
        "customHostsUnreadable" to (customHosts is CustomHosts.Unreadable),
        "browserSignalMask" to store.browserSignalMask,
      )
    }

    AsyncFunction("setAdultSiteBlockingEnabled") { enabled: Boolean ->
      AdultSiteRuleStore(requireNotNull(appContext.reactContext)).enabled = enabled
    }

    AsyncFunction("addBlockedDomain") { input: String ->
      AdultSiteRuleStore(requireNotNull(appContext.reactContext)).add(input)
    }

    AsyncFunction("removeBlockedDomain") { host: String ->
      AdultSiteRuleStore(requireNotNull(appContext.reactContext)).remove(host)
    }

    AsyncFunction("resetBlockedDomains") {
      AdultSiteRuleStore(requireNotNull(appContext.reactContext)).resetCustomHosts()
    }

    AsyncFunction("openBrowserCheck") {
      val context = requireNotNull(appContext.reactContext)
      val intent = Intent(Intent.ACTION_VIEW, Uri.parse(BROWSER_CHECK_URL)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
    }

    AsyncFunction("replaceRules") { json: String ->
      AppPolicies.replace(requireNotNull(appContext.reactContext), json)
    }

    AsyncFunction("derivePasscode") { salt: String, passcode: String, sha1: Boolean ->
      val iterations = if (sha1) 1_300_000 else 600_000
      val algorithm = if (sha1) "PBKDF2WithHmacSHA1" else "PBKDF2WithHmacSHA256"
      val spec = javax.crypto.spec.PBEKeySpec(passcode.toCharArray(), salt.toByteArray(), iterations, 256)
      try {
        javax.crypto.SecretKeyFactory.getInstance(algorithm).generateSecret(spec)
          .encoded.joinToString("") { "%02x".format(it) }
      } finally {
        spec.clearPassword()
      }
    }

    /** Launchable apps, excluding Zen Mode and the system Settings escape path. */
    AsyncFunction("getInstalledApps") {
      val context = requireNotNull(appContext.reactContext)
      val packageManager = context.packageManager
      val appRuleSafety = AppRuleSafety.resolve(context)
      val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      packageManager.queryIntentActivities(launcher, 0)
        .asSequence()
        .map { it.activityInfo.packageName }
        .distinct()
        .filterNot(appRuleSafety::isExempt)
        .map { packageName ->
          mapOf(
            "packageName" to packageName,
            "label" to labelFor(packageManager, packageName),
          )
        }
        .sortedBy { (it["label"] as String).lowercase() }
        .toList()
    }

    AsyncFunction("getRuleSnapshot") {
      val context = requireNotNull(appContext.reactContext)
      synchronized(AppPolicies) {
        AppPolicies.load(context)
        val now = System.currentTimeMillis()
        val limitsStore = AppLimitStore(context)
        val usage = limitsStore.usageToday(now)
        val limits = limitsStore.limitsOrThrow().map { (packageName, minutes) ->
          mapOf(
            "packageName" to packageName,
            "label" to labelFor(context.packageManager, packageName),
            "minutes" to minutes,
            "usedMs" to (usage[packageName] ?: 0L).toDouble(),
            "guidedVisitPending" to limitsStore.hasPendingGuidedVisit(packageName),
          )
        }.sortedBy { (it["label"] as String).lowercase() }
        val intentsStore = IntentAppStore(context)
        val intents = intentsStore.intentsOrThrow().map { (packageName, rule) ->
          val end = intentsStore.visitEnd(packageName, now)
          val restEnd = if (end != null && end <= now) end + rule.cooldownMinutes * 60_000L
            else now + intentsStore.cooldownRemainingMs(packageName, now)
          mapOf(
            "packageName" to packageName,
            "label" to labelFor(context.packageManager, packageName),
            "endsAt" to end?.takeIf { it > now }?.toDouble(),
            "restUntil" to restEnd.takeIf { it > now }?.toDouble(),
            "sessionMinutes" to rule.sessionMinutes,
            "cooldownMinutes" to rule.cooldownMinutes,
          )
        }.sortedBy { (it["label"] as String).lowercase() }
        val rollingStore = RollingLimitStore(context)
        val rolling = rollingStore.rulesOrThrow().map { (packageName, rule) ->
          mapOf(
            "packageName" to packageName,
            "label" to labelFor(context.packageManager, packageName),
            "allowanceMinutes" to rule.allowanceMinutes,
            "windowMinutes" to rule.windowMinutes,
            "availableAt" to rollingStore.availableAgainAt(packageName, now)?.toDouble(),
            "usedMs" to rollingStore.usedMs(packageName, now).toDouble(),
          )
        }.sortedBy { (it["label"] as String).lowercase() }
        val earnStore = EarnedTimeStore(context)
        val savedEarn = earnStore.rulesOrThrow()
        val earn = savedEarn.map { (packageName, rule) ->
          mapOf(
            "packageName" to packageName,
            "label" to labelFor(context.packageManager, packageName),
            "habitPackage" to rule.habitPackage,
            "habitLabel" to labelFor(context.packageManager, rule.habitPackage),
            "habitMinutes" to rule.habitMinutes,
            "rewardMinutes" to rule.rewardMinutes,
            "suspendedByCycle" to savedEarn.suspendedByCycle(packageName),
            "balanceMs" to earnStore.balanceMs(packageName).toDouble(),
          )
        }.sortedBy { (it["label"] as String).lowercase() }
        mapOf(
          "now" to now.toDouble(),
          "revisions" to AppPolicies.revisions(),
          "limits" to limits,
          "intents" to intents,
          "rolling" to rolling,
          "earn" to earn,
        )
      }
    }

    AsyncFunction("removePendingGuidedCaps") {
      val context = requireNotNull(appContext.reactContext)
      AppLimitStore(context).removePendingGuidedCaps()
    }

    AsyncFunction("openAccessibilitySettings") {
      val context = requireNotNull(appContext.reactContext)
      val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
      context.startActivity(intent)
    }

    AsyncFunction("openYouTubeNotificationSettings") {
      val context = requireNotNull(appContext.reactContext)
      context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    AsyncFunction("openYouTube") {
      val context = requireNotNull(appContext.reactContext)
      val intent = context.packageManager.getLaunchIntentForPackage(YOUTUBE_PACKAGE)
        ?: throw IllegalStateException("The YouTube app is not installed")
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }

    AsyncFunction("openInstagram") {
      val context = requireNotNull(appContext.reactContext)
      if (!InstagramIntentHelper.openInstagram(context)) {
        throw IllegalStateException("The Instagram app is not installed or cannot be opened")
      }
    }.runOnQueue(Queues.MAIN)

    AsyncFunction("setProtectionEnabled") { enabled: Boolean ->
      val context = requireNotNull(appContext.reactContext)
      val preferences = ZenGuardPreferences(context)
      check(!enabled || preferences.hasCurrentConsent) {
        "Accept the current accessibility disclosure before enabling protection"
      }
      preferences.protectionEnabled = enabled
    }

    AsyncFunction("hasCurrentConsent") {
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).hasCurrentConsent
    }

    AsyncFunction("acceptCurrentConsent") {
      check(ZenGuardPreferences(requireNotNull(appContext.reactContext)).acceptCurrentConsent()) {
        "Could not save accessibility consent"
      }
    }

    AsyncFunction("setObservationMode") { enabled: Boolean ->
      val context = requireNotNull(appContext.reactContext)
      val preferences = ZenGuardPreferences(context)
      if (!enabled && !preferences.hasRequiredYouTubeSignals()) {
        throw IllegalStateException("Open each enabled YouTube feed before starting protection")
      }
      preferences.observationMode = enabled
    }

    AsyncFunction("openX") {
      val context = requireNotNull(appContext.reactContext)
      val intent = context.packageManager.getLaunchIntentForPackage(X_PACKAGE)
        ?: throw IllegalStateException("The X app is not installed")
      context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    AsyncFunction("setYouTubeSettings") { shortsEnabled: Boolean, homeEnabled: Boolean ->
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).apply {
        this.shortsEnabled = shortsEnabled
        youtubeHomeEnabled = homeEnabled
      }
      Unit
    }

    /**
     * Enabling a feed never re-enters observation. Each X feed waits for its own
     * observed signal, so turning Videos on cannot pause an already-running Home
     * rule. An unobserved feed simply does not enforce until its signal appears.
     */
    AsyncFunction("setXSettings") { homeEnabled: Boolean, videosEnabled: Boolean, homeMinutes: Int ->
      require(homeMinutes in 1..30) { "Home time must be between 1 and 30 minutes" }
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).apply {
        xHomeEnabled = homeEnabled
        xVideosEnabled = videosEnabled
        xHomeMinutes = homeMinutes
      }
      Unit
    }

    AsyncFunction("enableAllXScreens") {
      ZenGuardPreferences(requireNotNull(appContext.reactContext)).useAllOfX()
    }

    AsyncFunction("setXObservationMode") { enabled: Boolean ->
      val preferences = ZenGuardPreferences(requireNotNull(appContext.reactContext))
      val required = preferences.requiredXSignals()
      check(enabled || preferences.xSignalMask and required == required) { "Check the selected X features before starting protection" }
      preferences.xObservationMode = enabled
    }

    AsyncFunction("setInstagramObservationMode") { enabled: Boolean ->
      val context = requireNotNull(appContext.reactContext)
      val preferences = ZenGuardPreferences(context)
      if (!enabled && preferences.instagramSignalMask and REQUIRED_INSTAGRAM_SIGNALS != REQUIRED_INSTAGRAM_SIGNALS) {
        throw IllegalStateException("Direct Messages and Reels signals must be observed before enforcement can be enabled")
      }
      preferences.instagramObservationMode = enabled
    }

    AsyncFunction("setInstagramSettings") {
        waitSeconds: Int,
        reelsMinutes: Int,
        homeMinutes: Int,
        exploreBlocked: Boolean,
      ->
      require(waitSeconds in 15..300) { "Wait must be between 15 and 300 seconds" }
      require(reelsMinutes in 1..15) { "Reels time must be between 1 and 15 minutes" }
      require(homeMinutes in 1..30) { "Home time must be between 1 and 30 minutes" }
      val context = requireNotNull(appContext.reactContext)
      ZenGuardPreferences(context).apply {
        instagramWaitSeconds = waitSeconds
        instagramReelsMinutes = reelsMinutes
        instagramHomeMinutes = homeMinutes
        instagramExploreBlocked = exploreBlocked
      }
      Unit
    }
  }

  private fun remainingLockoutMs(status: HomeFeedStatus, nowElapsedMs: Long): Long =
    if (status.lockoutState == HomeFeedLockoutState.ACTIVE) {
      status.blockedUntilElapsedMs?.let { deadline -> if (deadline > nowElapsedMs) deadline - nowElapsedMs else 0L } ?: 0L
    } else {
      0L
    }

  private fun visibleUsageState(status: HomeFeedStatus): HomeFeedUsageState = when {
    status.storageState == HomeFeedStorageState.UNAVAILABLE -> HomeFeedUsageState.UNKNOWN
    status.lockoutState == HomeFeedLockoutState.UNKNOWN -> HomeFeedUsageState.UNKNOWN
    else -> status.usageState
  }

  /** Human-readable app name, falling back to the package when it cannot be resolved. */
  private fun labelFor(packageManager: PackageManager, packageName: String): String = try {
    packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
  } catch (_: PackageManager.NameNotFoundException) {
    packageName
  }

  /** Package visibility is explicitly limited by the module manifest queries. */
  private fun packageAvailability(packageManager: PackageManager, packageName: String): String = try {
    val application = packageManager.getApplicationInfo(packageName, 0)
    if (application.enabled) "installed" else "disabled"
  } catch (_: PackageManager.NameNotFoundException) {
    "absent"
  } catch (_: SecurityException) {
    "unknown"
  }

  companion object {
    private const val X_PACKAGE = "com.twitter.android"
    private const val YOUTUBE_PACKAGE = "com.google.android.youtube"
    private const val INSTAGRAM_PACKAGE = "com.instagram.android"
    private const val CHROME_PACKAGE = "com.android.chrome"
    private const val SAMSUNG_INTERNET_PACKAGE = "com.sec.android.app.sbrowser"
    private const val OPERA_PACKAGE = "com.opera.browser"
    private const val FIREFOX_PACKAGE = "org.mozilla.firefox"
    private const val REQUIRED_INSTAGRAM_SIGNALS = 3
    private const val BROWSER_CHECK_URL = "https://example.com"
  }
}
