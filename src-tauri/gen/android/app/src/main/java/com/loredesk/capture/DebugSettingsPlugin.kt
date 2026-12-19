package com.loredesk.capture

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import app.tauri.annotation.Command
import app.tauri.annotation.InvokeArg
import app.tauri.annotation.TauriPlugin
import app.tauri.plugin.Invoke
import app.tauri.plugin.JSObject
import app.tauri.plugin.Plugin

@InvokeArg
internal class SetDebugModeArgs {
  var enabled: Boolean = false
}

@InvokeArg
internal class ChatGptTestArgs { var input: String = "" }

@TauriPlugin
class DebugSettingsPlugin(private val activity: Activity) : Plugin(activity) {
  @Command
  fun getPermissionStatus(invoke: Invoke) {
    val uiPrefs = activity.getSharedPreferences(FloatingMenuService.PREFERENCES, Activity.MODE_PRIVATE)
    val capturePrefs = activity.getSharedPreferences(ScreenOcrService.PREFERENCES, Activity.MODE_PRIVATE)
    invoke.resolve(JSObject().apply {
      put("overlayPermissionGranted", Settings.canDrawOverlays(activity))
      put("floatingButtonEnabled", uiPrefs.getBoolean(FloatingMenuService.KEY_FLOATING_ENABLED, false) && Settings.canDrawOverlays(activity))
      put("screenShareActive", ScreenOcrService.isCapturing)
      put("debugEnabled", capturePrefs.getBoolean(ScreenOcrService.KEY_DEBUG_MODE, false))
      put("selectedAreaSet", capturePrefs.getBoolean(ScreenOcrService.KEY_REGION_READY, false))
    })
  }

  @Command
  fun setFloatingButton(invoke: Invoke) {
    val args = invoke.parseArgs(SetDebugModeArgs::class.java)
    val enabled = (activity as MainActivity).setFloatingButtonEnabled(args.enabled)
    invoke.resolve(JSObject().apply { put("enabled", enabled) })
  }

  @Command
  fun openOverlayPermissionSettings(invoke: Invoke) {
    (activity as MainActivity).openOverlayPermissionSettings()
    invoke.resolve(JSObject().apply { put("opened", true) })
  }

  @Command
  fun setScreenShare(invoke: Invoke) {
    val args = invoke.parseArgs(SetDebugModeArgs::class.java)
    (activity as MainActivity).setScreenShareEnabled(args.enabled)
    invoke.resolve(JSObject().apply { put("enabled", ScreenOcrService.isCapturing) })
  }

  @Command
  fun getDebugMode(invoke: Invoke) {
    val enabled = activity.getSharedPreferences(ScreenOcrService.PREFERENCES, Activity.MODE_PRIVATE)
      .getBoolean(ScreenOcrService.KEY_DEBUG_MODE, false)
    invoke.resolve(JSObject().apply { put("enabled", enabled) })
  }

  @Command
  fun setDebugMode(invoke: Invoke) {
    val args = invoke.parseArgs(SetDebugModeArgs::class.java)
    val prefs = activity.getSharedPreferences(ScreenOcrService.PREFERENCES, Activity.MODE_PRIVATE)
    prefs.edit().putBoolean(ScreenOcrService.KEY_DEBUG_MODE, args.enabled).apply()
    if (ScreenOcrService.isCapturing) {
      activity.startService(Intent(activity, ScreenOcrService::class.java).apply {
        action = ScreenOcrService.ACTION_REFRESH_DEBUG_OVERLAY
      })
    }
    invoke.resolve(JSObject().apply { put("enabled", args.enabled) })
  }
  @Command
  fun getChatGptConnection(invoke: Invoke) { invoke.resolve(ChatGptOAuthManager(activity).status()) }

  @Command
  fun connectChatGpt(invoke: Invoke) {
    Thread {
      try {
        val result = ChatGptOAuthManager(activity).connect()
        activity.runOnUiThread { invoke.resolve(result) }
      } catch (error: Throwable) {
        android.util.Log.e("CaptureChatGPT", "ChatGPT OAuth bağlantısı başarısız oldu: ${error.message ?: "bilinmeyen hata"}", error)
        activity.runOnUiThread { invoke.reject(error.message ?: "ChatGPT bağlantısı kurulamadı.") }
      }
    }.start()
  }

  @Command
  fun disconnectChatGpt(invoke: Invoke) {
    ChatGptOAuthManager(activity).disconnect()
    invoke.resolve(JSObject().apply { put("disconnected", true) })
  }

  @Command
  fun openChatGptUsage(invoke: Invoke) {
    activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://chatgpt.com/#settings/Usage")))
    invoke.resolve(JSObject().apply { put("opened", true) })
  }

  @Command
  fun sendChatGptTest(invoke: Invoke) {
    val input = invoke.parseArgs(ChatGptTestArgs::class.java).input.trim()
    if (input.isBlank()) { invoke.reject("Gönderilecek metin boş olamaz."); return }
    Thread {
      try {
        val responseText = StringBuilder()
        ChatGptOAuthManager(activity).streamWordResponse(input) { delta -> responseText.append(delta) }
        val response = responseText.toString().trim()
        check(response.isNotEmpty()) { "ChatGPT boş yanıt döndürdü." }
        activity.runOnUiThread { invoke.resolve(JSObject().apply { put("text", response) }) }
      } catch (error: Throwable) {
        activity.runOnUiThread { invoke.reject(error.message ?: "ChatGPT isteği başarısız oldu.") }
      }
    }.start()
  }
}
