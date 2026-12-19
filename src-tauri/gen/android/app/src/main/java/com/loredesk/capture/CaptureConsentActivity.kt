package com.loredesk.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/** Transparent separate-task trampoline so capture consent does not show the Tauri UI. */
class CaptureConsentActivity : ComponentActivity() {
  private val screenCaptureLauncher = registerForActivityResult(
    ActivityResultContracts.StartActivityForResult()
  ) { result ->
    val resultData = result.data
    if (result.resultCode == Activity.RESULT_OK && resultData != null) {
      val serviceIntent = Intent(this, ScreenOcrService::class.java).apply {
        action = ScreenOcrService.ACTION_START_CAPTURE
        putExtra(ScreenOcrService.EXTRA_RESULT_CODE, result.resultCode)
        putExtra(ScreenOcrService.EXTRA_RESULT_DATA, resultData)
      }
      ContextCompat.startForegroundService(this, serviceIntent)
    }
    finish()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (savedInstanceState != null) return

    val prefs = getSharedPreferences(ScreenOcrService.PREFERENCES, MODE_PRIVATE)
    if (ScreenOcrService.isCapturing ||
      !prefs.getBoolean(ScreenOcrService.KEY_REGION_READY, false) ||
      !Settings.canDrawOverlays(this)
    ) {
      finish()
      return
    }

    val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    screenCaptureLauncher.launch(manager.createScreenCaptureIntent())
  }
}
