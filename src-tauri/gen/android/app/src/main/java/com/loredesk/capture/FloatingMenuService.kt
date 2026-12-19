package com.loredesk.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlin.math.abs

class FloatingMenuService : Service() {
  private lateinit var windowManager: WindowManager
  private var overlay: TextView? = null
  private var menu: LinearLayout? = null
  private var layoutParams: WindowManager.LayoutParams? = null
  private var menuLayoutParams: WindowManager.LayoutParams? = null
  private var selectionOverlay: AreaSelectionView? = null
  private var pinnedArea: View? = null

  override fun onCreate() {
    super.onCreate()
    isRunning = true
    createNotificationChannel()
    startAsForegroundService()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_HIDE) {
      getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putBoolean(KEY_FLOATING_ENABLED, false).apply()
      stopSelf()
      return START_NOT_STICKY
    }

    if (!Settings.canDrawOverlays(this)) {
      stopSelf()
      return START_NOT_STICKY
    }

    showFloatingMenu()
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onDestroy() {
    removeAreaSelector()
    removePinnedArea()
    removeFloatingMenu()
    isRunning = false
    super.onDestroy()
  }

  private fun startAsForegroundService() {
    val channelId = CHANNEL_ID
    val notificationIntent = packageManager.getLaunchIntentForPackage(packageName)
      ?.let {
        PendingIntent.getActivity(
          this,
          0,
          it,
          PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
      }

    val notification = NotificationCompat.Builder(this, channelId)
      .setSmallIcon(android.R.drawable.ic_menu_view)
      .setContentTitle("Capture yüzen düğmesi açık")
      .setContentText("Düğmeye dokunarak kısayolları aç.")
      .setContentIntent(notificationIntent)
      .setOngoing(true)
      .setCategory(Notification.CATEGORY_SERVICE)
      .build()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
      startForeground(
        NOTIFICATION_ID,
        notification,
        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
      )
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

    val channel = NotificationChannel(
      CHANNEL_ID,
      "Capture yüzen düğmesi",
      NotificationManager.IMPORTANCE_LOW
    ).apply {
      description = "Arka plandaki Capture yüzen düğmesinin bildirimi"
    }

    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun showFloatingMenu() {
    if (overlay != null || !Settings.canDrawOverlays(this)) return

    windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    val bubble = TextView(this).apply {
      text = "C"
      textSize = 21f
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER
      contentDescription = "Capture yüzen menüsünü aç"
      background = roundedBackground(Color.rgb(76, 105, 78), dp(28).toFloat())
      elevation = dp(8).toFloat()
      isClickable = true
      isFocusable = false
      setOnTouchListener(createDragListener())
    }

    overlay = bubble

    layoutParams = WindowManager.LayoutParams(
      dp(56),
      dp(56),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
      } else {
        WindowManager.LayoutParams.TYPE_PHONE
      },
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
      x = dp(10)
      y = 0
    }

    try {
      windowManager.addView(bubble, layoutParams)
    } catch (_: SecurityException) {
      overlay = null
      stopSelf()
    } catch (_: WindowManager.BadTokenException) {
      overlay = null
      stopSelf()
    }
  }

  private fun buildMenu(): LinearLayout {
    return LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(10), dp(8), dp(10), dp(8))
      background = roundedBackground(Color.rgb(37, 42, 37), dp(18).toFloat())
      elevation = dp(10).toFloat()
      addMenuAction("Alan seç") {
        beginAreaSelection()
      }
      addMenuAction("Alanı temizle") {
        clearSelectedArea()
      }
    }
  }

  private fun toggleDropdown() {
    if (menu != null) {
      hideDropdown()
      return
    }
    if (!Settings.canDrawOverlays(this)) return
    val dropdown = buildMenu()
    val params = WindowManager.LayoutParams(
      dp(196),
      WindowManager.LayoutParams.WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.END or Gravity.CENTER_VERTICAL
      x = (layoutParams?.x ?: dp(10)) + dp(56 + 8)
      y = layoutParams?.y ?: 0
    }
    try {
      windowManager.addView(dropdown, params)
      menu = dropdown
      menuLayoutParams = params
      (pinnedArea as? PinnedAreaView)?.setFrameVisible(true)
    } catch (_: Exception) {
      menu = null
      menuLayoutParams = null
    }
  }

  private fun hideDropdown() {
    val current = menu ?: return
    try { windowManager.removeView(current) } catch (_: IllegalArgumentException) { }
    menu = null
    menuLayoutParams = null
    (pinnedArea as? PinnedAreaView)?.setFrameVisible(false)
  }

  private fun updateDropdownPosition() {
    val current = menu ?: return
    val params = menuLayoutParams ?: return
    params.x = (layoutParams?.x ?: dp(10)) + dp(56 + 8)
    params.y = layoutParams?.y ?: 0
    try { windowManager.updateViewLayout(current, params) } catch (_: IllegalArgumentException) { }
  }

  private fun LinearLayout.addMenuAction(label: String, onClick: () -> Unit) {
    addView(TextView(this@FloatingMenuService).apply {
      text = label
      textSize = 14f
      setTextColor(Color.WHITE)
      gravity = Gravity.CENTER_VERTICAL
      minHeight = dp(48)
      setPadding(dp(10), dp(8), dp(10), dp(8))
      isClickable = true
      isFocusable = false
      setOnClickListener { onClick() }
    })
  }

  private fun createDragListener(): View.OnTouchListener {
    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
    var downX = 0f
    var downY = 0f
    var startX = 0
    var startY = 0
    var moved = false

    return View.OnTouchListener { _, event ->
      val params = layoutParams ?: return@OnTouchListener false

      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          downX = event.rawX
          downY = event.rawY
          startX = params.x
          startY = params.y
          moved = false
          true
        }

        MotionEvent.ACTION_MOVE -> {
          val deltaX = (event.rawX - downX).toInt()
          val deltaY = (event.rawY - downY).toInt()
          if (abs(deltaX) > touchSlop || abs(deltaY) > touchSlop) moved = true

          if (moved) {
            val maxX = resources.displayMetrics.widthPixels - dp(56)
            val maxY = resources.displayMetrics.heightPixels / 2 - dp(56)
            params.x = (startX - deltaX).coerceIn(0, maxX.coerceAtLeast(0))
            params.y = (startY + deltaY).coerceIn(-maxY, maxY)
            overlay?.let { view ->
              try {
                windowManager.updateViewLayout(view, params)
                updateDropdownPosition()
              } catch (_: IllegalArgumentException) {
                stopSelf()
              }
            }
          }
          true
        }

        MotionEvent.ACTION_UP -> {
          if (!moved) {
            toggleDropdown()
          }
          true
        }

        MotionEvent.ACTION_CANCEL -> true
        else -> false
      }
    }
  }

  private fun beginAreaSelection() {
    removePinnedArea()
    getSharedPreferences(ScreenOcrService.PREFERENCES, MODE_PRIVATE).edit()
      .putBoolean(ScreenOcrService.KEY_REGION_READY, false)
      .apply()
    if (ScreenOcrService.isCapturing) {
      startService(Intent(this, ScreenOcrService::class.java).apply {
        action = ScreenOcrService.ACTION_CLEAR_REGION
      })
    }
    if (selectionOverlay != null || !Settings.canDrawOverlays(this)) return

    hideDropdown()
    val selector = AreaSelectionView(this) { rect ->
      removeAreaSelector()
      if (rect.width() >= dp(24).toFloat() && rect.height() >= dp(24).toFloat()) {
        getSharedPreferences(ScreenOcrService.PREFERENCES, MODE_PRIVATE).edit()
          .putInt(ScreenOcrService.KEY_LEFT, rect.left.toInt())
          .putInt(ScreenOcrService.KEY_TOP, rect.top.toInt())
          .putInt(ScreenOcrService.KEY_RIGHT, rect.right.toInt())
          .putInt(ScreenOcrService.KEY_BOTTOM, rect.bottom.toInt())
          .putBoolean(ScreenOcrService.KEY_REGION_READY, true)
          .apply()
        showPinnedArea(rect)
        if (!ScreenOcrService.isCapturing) {
          val requestIntent = Intent(this, CaptureConsentActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
          }
          startActivity(requestIntent)
        }
      }
    }
    selectionOverlay = selector

    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.MATCH_PARENT,
      WindowManager.LayoutParams.MATCH_PARENT,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.START
    }

    try {
      windowManager.addView(selector, params)
    } catch (_: SecurityException) {
      selectionOverlay = null
    } catch (_: WindowManager.BadTokenException) {
      selectionOverlay = null
    }
  }

  private fun clearSelectedArea() {
    getSharedPreferences(ScreenOcrService.PREFERENCES, MODE_PRIVATE).edit()
      .putBoolean(ScreenOcrService.KEY_REGION_READY, false)
      .apply()
    removeAreaSelector()
    removePinnedArea()
    hideDropdown()
    if (ScreenOcrService.isCapturing) {
      startService(Intent(this, ScreenOcrService::class.java).apply {
        action = ScreenOcrService.ACTION_CLEAR_REGION
      })
    }
  }

  private fun showPinnedArea(rect: android.graphics.RectF) {
    val frame = PinnedAreaView(this).apply {
      setFrameVisible(menu != null)
      isClickable = true
      setOnTouchListener { touchedView, event ->
        if (event.actionMasked == MotionEvent.ACTION_UP) {
          if (!ScreenOcrService.isCapturing) {
            android.widget.Toast.makeText(
              this@FloatingMenuService,
              "Kelime seçmek için önce ekran aktarımını başlatıp izin ver.",
              android.widget.Toast.LENGTH_LONG
            ).show()
            return@setOnTouchListener true
          }
          val regionPrefs = getSharedPreferences(ScreenOcrService.PREFERENCES, MODE_PRIVATE)
          val regionLeft = regionPrefs.getInt(ScreenOcrService.KEY_LEFT, rect.left.toInt())
          val regionTop = regionPrefs.getInt(ScreenOcrService.KEY_TOP, rect.top.toInt())
          val regionRight = regionPrefs.getInt(ScreenOcrService.KEY_RIGHT, rect.right.toInt())
          val regionBottom = regionPrefs.getInt(ScreenOcrService.KEY_BOTTOM, rect.bottom.toInt())
          val tapX = regionLeft + event.x * (regionRight - regionLeft).coerceAtLeast(1) / touchedView.width.coerceAtLeast(1)
          val tapY = regionTop + event.y * (regionBottom - regionTop).coerceAtLeast(1) / touchedView.height.coerceAtLeast(1)
          val tapIntent = Intent(this@FloatingMenuService, ScreenOcrService::class.java).apply {
            action = ScreenOcrService.ACTION_SELECT_WORD
            putExtra(ScreenOcrService.EXTRA_TAP_X, tapX)
            putExtra(ScreenOcrService.EXTRA_TAP_Y, tapY)
          }
          try {
            ContextCompat.startForegroundService(this@FloatingMenuService, tapIntent)
          } catch (error: RuntimeException) {
            android.util.Log.e("CaptureOCR", "Kelime dokunuşu OCR servisine iletilemedi.", error)
            android.widget.Toast.makeText(
              this@FloatingMenuService,
              "Kelime seçimi başlatılamadı. Ekran aktarımını yeniden başlat.",
              android.widget.Toast.LENGTH_LONG
            ).show()
          }
        }
        true
      }
    }
    val params = WindowManager.LayoutParams(
      rect.width().toInt(),
      rect.height().toInt(),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = rect.left.toInt()
      y = rect.top.toInt()
    }

    try {
      windowManager.addView(frame, params)
      pinnedArea = frame
    } catch (_: SecurityException) {
      pinnedArea = null
    } catch (_: WindowManager.BadTokenException) {
      pinnedArea = null
    }
  }

  private fun removeAreaSelector() {
    val view = selectionOverlay ?: return
    try {
      windowManager.removeView(view)
    } catch (_: IllegalArgumentException) {
      // The selection window was already detached.
    }
    selectionOverlay = null
  }

  private fun removePinnedArea() {
    val view = pinnedArea ?: return
    try {
      windowManager.removeView(view)
    } catch (_: IllegalArgumentException) {
      // The pinned frame was already detached.
    }
    pinnedArea = null
  }

  private fun removeFloatingMenu() {
    hideDropdown()
    val view = overlay ?: return
    try {
      windowManager.removeView(view)
    } catch (_: IllegalArgumentException) {
      // The window was already detached.
    }
    overlay = null
  }

  private fun roundedBackground(color: Int, radius: Float) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = radius
  }

  private fun dp(value: Int): Int =
    (value * resources.displayMetrics.density).toInt()

  companion object {
    @Volatile
    var isRunning = false
      private set

    const val ACTION_HIDE = "com.loredesk.capture.action.HIDE_FLOATING_MENU"
    const val PREFERENCES = "capture_ui_settings"
    const val KEY_FLOATING_ENABLED = "floatingButtonEnabled"
    private const val CHANNEL_ID = "capture_floating_menu"
    private const val NOTIFICATION_ID = 42
  }
}

private class AreaSelectionView(
  context: android.content.Context,
  private val onFinished: (android.graphics.RectF) -> Unit
) : View(context) {
  private val density = resources.displayMetrics.density
  private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.argb(48, 88, 118, 91)
    style = android.graphics.Paint.Style.FILL
  }
  private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(88, 118, 91)
    style = android.graphics.Paint.Style.STROKE
    strokeWidth = 2.5f * density
  }
  private val shadePaint = android.graphics.Paint().apply { color = Color.argb(35, 0, 0, 0) }
  private var startX = 0f
  private var startY = 0f
  private var currentX = 0f
  private var currentY = 0f
  private var drawing = false

  init {
    isFocusable = false
    setLayerType(View.LAYER_TYPE_SOFTWARE, null)
  }

  override fun onDraw(canvas: android.graphics.Canvas) {
    super.onDraw(canvas)
    canvas.drawColor(Color.TRANSPARENT)
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shadePaint)
    if (drawing) {
      val rect = currentRect()
      canvas.drawRect(rect, fillPaint)
      canvas.drawRect(rect, strokePaint)
    }
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    when (event.actionMasked) {
      MotionEvent.ACTION_DOWN -> {
        startX = event.x
        startY = event.y
        currentX = startX
        currentY = startY
        drawing = true
        invalidate()
        return true
      }
      MotionEvent.ACTION_MOVE -> {
        currentX = event.x
        currentY = event.y
        invalidate()
        return true
      }
      MotionEvent.ACTION_UP -> {
        currentX = event.x
        currentY = event.y
        val rect = currentRect()
        drawing = false
        onFinished(rect)
        return true
      }
      MotionEvent.ACTION_CANCEL -> {
        drawing = false
        invalidate()
        return true
      }
    }
    return true
  }

  private fun currentRect() = android.graphics.RectF(
    minOf(startX, currentX),
    minOf(startY, currentY),
    maxOf(startX, currentX),
    maxOf(startY, currentY)
  )
}

private class PinnedAreaView(context: android.content.Context) : View(context) {
  private val density = resources.displayMetrics.density
  private var frameVisible = false
  private val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.argb(30, 88, 118, 91)
    style = android.graphics.Paint.Style.FILL
  }
  private val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
    color = Color.rgb(88, 118, 91)
    style = android.graphics.Paint.Style.STROKE
    strokeWidth = 2.5f * density
  }

  fun setFrameVisible(visible: Boolean) {
    frameVisible = visible
    invalidate()
  }

  override fun onDraw(canvas: android.graphics.Canvas) {
    super.onDraw(canvas)
    if (!frameVisible) return
    val inset = strokePaint.strokeWidth / 2f
    val rect = android.graphics.RectF(inset, inset, width - inset, height - inset)
    canvas.drawRect(rect, fillPaint)
    canvas.drawRect(rect, strokePaint)
  }
}








