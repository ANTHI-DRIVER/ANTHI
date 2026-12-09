package com.example.permissions

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.accessibility.AccessibilityManager
import com.example.accessibility.InDriverAccessibilityService

data class DevicePermissionsStatus(
  val batteryOptimizationIgnored: Boolean,
  val overlayAllowed: Boolean,
  val accessibilityEnabled: Boolean,
  val manufacturer: String,
  val isChineseOemNeedingAutoStart: Boolean,
  val isCompactDisplayRecommended: Boolean,
) {
  val allCoreReady: Boolean
    get() = batteryOptimizationIgnored && overlayAllowed && accessibilityEnabled
}

object DevicePermissionsChecker {

  fun inspect(context: Context): DevicePermissionsStatus {
    val pkg = context.packageName
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val batteryIgnored =
      try {
        pm?.isIgnoringBatteryOptimizations(pkg) == true
      } catch (_: Exception) {
        false
      }

    val overlayAllowed =
      try {
        Settings.canDrawOverlays(context)
      } catch (_: Exception) {
        false
      }

    val accessibilityEnabled = isAccessibilityServiceEnabled(context)

    val rawManufacturer = (Build.MANUFACTURER ?: "").trim()
    val lowerMfg = rawManufacturer.lowercase()
    val needsOemAutoStart =
      lowerMfg.contains("honor") ||
        lowerMfg.contains("huawei") ||
        lowerMfg.contains("xiaomi") ||
        lowerMfg.contains("redmi") ||
        lowerMfg.contains("poco")

    val currentDensity = context.resources.configuration.densityDpi
    val stableDensity = DisplayMetrics.DENSITY_DEVICE_STABLE
    val isAlreadySmallDisplay = currentDensity > 0 && stableDensity > 0 && currentDensity < stableDensity

    return DevicePermissionsStatus(
      batteryOptimizationIgnored = batteryIgnored,
      overlayAllowed = overlayAllowed,
      accessibilityEnabled = accessibilityEnabled,
      manufacturer = rawManufacturer.ifEmpty { "Android" },
      isChineseOemNeedingAutoStart = needsOemAutoStart,
      isCompactDisplayRecommended = !isAlreadySmallDisplay,
    )
  }

  private fun isAccessibilityServiceEnabled(context: Context): Boolean {
    val targetComponent = ComponentName(context, InDriverAccessibilityService::class.java)
    val flatName = targetComponent.flattenToString()
    val shortName = targetComponent.flattenToShortString()
    try {
      val enabledServices =
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: ""
      val tokens = enabledServices.split(":")
      if (
        tokens.any {
          it.equals(flatName, ignoreCase = true) || it.equals(shortName, ignoreCase = true)
        }
      ) {
        return true
      }
    } catch (_: Exception) {}

    return try {
      val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
      val enabled = am?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
      enabled?.any { info ->
        val serviceInfo = info.resolveInfo?.serviceInfo
        serviceInfo != null &&
          serviceInfo.packageName == context.packageName &&
          serviceInfo.name == InDriverAccessibilityService::class.java.name
      } == true
    } catch (_: Exception) {
      false
    }
  }

  fun openBatteryOptimizationSettings(context: Context) {
    val intent =
      Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    launchSafe(context, intent) { openAppDetailsSettings(context) }
  }

  fun openOverlaySettings(context: Context) {
    val intent =
      Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}"),
      ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    launchSafe(context, intent) { openAppDetailsSettings(context) }
  }

  fun openAccessibilitySettings(context: Context) {
    val intent =
      Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    launchSafe(context, intent)
  }

  fun openDisplaySettings(context: Context) {
    val intent =
      Intent(Settings.ACTION_DISPLAY_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      }
    launchSafe(context, intent)
  }

  fun openAppDetailsSettings(context: Context) {
    val intent =
      Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}"),
      ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
    launchSafe(context, intent)
  }

  private fun launchSafe(context: Context, intent: Intent, fallback: (() -> Unit)? = null) {
    try {
      context.startActivity(intent)
    } catch (_: Exception) {
      fallback?.invoke()
    }
  }
}
