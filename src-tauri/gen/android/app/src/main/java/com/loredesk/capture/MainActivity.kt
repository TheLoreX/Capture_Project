package com.loredesk.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

class MainActivity : TauriActivity() {
  private var captureConsentRequested = false

  private val screenCaptureLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) { result ->
    captureConsentRequested = false
    val resultData = result.data
    if (result.resultCode == Activity.RESULT_OK && resultData != null) {
      val serviceIntent = Intent(this, ScreenOcrService::class.java).apply {
        action = ScreenOcrService.ACTION_START_CAPTURE
        putExtra(ScreenOcrService.EXTRA_RESULT_CODE, result.resultCode)
        putExtra(ScreenOcrService.EXTRA_RESULT_DATA, resultData)
      }
      ContextCompat.startForegroundService(this, serviceIntent)
    }
  }

  private val overlayPermissionLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) {
    if (Settings.canDrawOverlays(this) &&
      getSharedPreferences(FloatingMenuService.PREFERENCES, MODE_PRIVATE)
        .getBoolean(FloatingMenuService.KEY_FLOATING_ENABLED, false)
    ) startFloatingButtonService()
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    enableEdgeToEdge()
    super.onCreate(savedInstanceState)
  }

  override fun onResume() {
    super.onResume()
    val prefs = getSharedPreferences(FloatingMenuService.PREFERENCES, MODE_PRIVATE)
    if (Settings.canDrawOverlays(this) && prefs.getBoolean(FloatingMenuService.KEY_FLOATING_ENABLED, false)) {
      startFloatingButtonService()
    }
  }

  override fun onUserLeaveHint() {
    super.onUserLeaveHint()
    val enabled = getSharedPreferences(FloatingMenuService.PREFERENCES, MODE_PRIVATE)
      .getBoolean(FloatingMenuService.KEY_FLOATING_ENABLED, false)
    if (enabled && Settings.canDrawOverlays(this)) startFloatingButtonService()
  }

  fun setFloatingButtonEnabled(enabled: Boolean): Boolean {
    if (enabled && !Settings.canDrawOverlays(this)) return false
    val preferences = getSharedPreferences(FloatingMenuService.PREFERENCES, MODE_PRIVATE)
    // Persist the disabled state before stopping the service so onResume cannot restart it.
    if (!preferences.edit().putBoolean(FloatingMenuService.KEY_FLOATING_ENABLED, enabled).commit()) {
      return false
    }
    if (!enabled) {
      stopService(Intent(this, FloatingMenuService::class.java))
      return false
    }
    startFloatingButtonService()
    return true
  }

  fun openOverlayPermissionSettings() {
    val settingsIntent = Intent(
      Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
      Uri.parse("package:$packageName")
    )
    overlayPermissionLauncher.launch(settingsIntent)
  }

  fun setScreenShareEnabled(enabled: Boolean) {
    if (!enabled) {
      stopService(Intent(this, ScreenOcrService::class.java))
      return
    }
    requestScreenCapturePermission()
  }

  private fun requestScreenCapturePermission() {
    if (ScreenOcrService.isCapturing || captureConsentRequested || isFinishing || isDestroyed) return
    captureConsentRequested = true
    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
  }

  private fun startFloatingButtonService() {
    val serviceIntent = Intent(this, FloatingMenuService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      startForegroundService(serviceIntent)
    } else {
      startService(serviceIntent)
    }
  }

  companion object {
  }
}
