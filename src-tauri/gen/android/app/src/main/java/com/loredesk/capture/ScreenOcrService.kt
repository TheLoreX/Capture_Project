package com.loredesk.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.ProgressBar
import java.util.concurrent.Executors
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.abs

class ScreenOcrService : Service() {
  private data class OcrCapture(val bitmap: Bitmap, val region: Rect, val generation: Long)
  private data class WordHit(val text: String, val bounds: Rect)
  private data class OcrSnapshot(val generation: Long, val region: Rect, val words: List<WordHit>)

  private var projection: MediaProjection? = null
  private var virtualDisplay: VirtualDisplay? = null
  private var imageReader: ImageReader? = null
  private var workerThread: HandlerThread? = null
  private var worker: Handler? = null
  private var windowManager: WindowManager? = null
  @Volatile private var popup: View? = null
  private var popupTextView: TextView? = null
  private var answerPanel: View? = null
  private var answerPanelText: TextView? = null
  private var answerPanelProgress: ProgressBar? = null
  private var audioManager: AudioManager? = null
  private var audioFocusRequest: AudioFocusRequest? = null
  @Volatile private var chatPopupRequestId = 0L
  private val chatExecutor = Executors.newCachedThreadPool()
  private var debugOverlay: OcrDebugOverlayView? = null
  private var changeIndicator: View? = null
  private var changeIndicatorDismiss: Runnable? = null
  private var debugRegionKey: String? = null
  private var lastTapPoint: PointF? = null
  private var selectedWordBounds: Rect? = null
  private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
  private var lastFrameAt = 0L
  private var fastSamplingUntil = 0L
  private var lastFingerprint: IntArray? = null
  private var lastRegionKey: String? = null
  private var pendingCapture: OcrCapture? = null
  private var recognitionRunning = false
  @Volatile private var ocrInitializationFailed = false
  @Volatile private var lastOcrError: String? = null
  private var latestGeneration = 0L
  private var latestSnapshot: OcrSnapshot? = null
  private var pendingTap: PointF? = null
  private var popupDismissRunnable: Runnable? = null

  private val projectionCallback = object : MediaProjection.Callback() {
    override fun onStop() {
      releaseCapture()
      stopSelf()
    }
  }

  override fun onCreate() {
    super.onCreate()
    windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
    workerThread = HandlerThread("capture-screen-ocr").apply { start() }
    worker = Handler(workerThread!!.looper)
    createNotificationChannel()
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_CLEAR_REGION) {
      worker?.post { clearSelectedRegion() }
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_REFRESH_DEBUG_OVERLAY) {
      worker?.post { refreshDebugOverlay() }
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_SELECT_WORD) {
      val x = intent.getFloatExtra(EXTRA_TAP_X, Float.NaN)
      val y = intent.getFloatExtra(EXTRA_TAP_Y, Float.NaN)
      if (x.isFinite() && y.isFinite()) worker?.post { handleWordTap(x, y) }
      return START_NOT_STICKY
    }
    if (intent?.action != ACTION_START_CAPTURE || projection != null) return START_NOT_STICKY
    val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
    val resultData = if (Build.VERSION.SDK_INT >= 33) {
      intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
    } else {
      @Suppress("DEPRECATION")
      intent.getParcelableExtra(EXTRA_RESULT_DATA)
    } ?: return START_NOT_STICKY

    startAsForegroundService()
    val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    val mediaProjection = manager.getMediaProjection(resultCode, resultData) ?: return START_NOT_STICKY
    projection = mediaProjection
    isCapturing = true
    mediaProjection.registerCallback(projectionCallback, worker)

    val metrics = resources.displayMetrics
    val width = metrics.widthPixels
    val height = metrics.heightPixels
    val densityDpi = metrics.densityDpi
    val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    imageReader = reader
    reader.setOnImageAvailableListener({ source -> handleFrame(source) }, worker)
    virtualDisplay = mediaProjection.createVirtualDisplay(
      "Capture OCR",
      width,
      height,
      densityDpi,
      DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
      reader.surface,
      null,
      worker
    )
    return START_NOT_STICKY
  }

  override fun onBind(intent: Intent?): IBinder? = null

  private fun startAsForegroundService() {
    val notification = NotificationCompat.Builder(this, CHANNEL_ID)
      .setSmallIcon(android.R.drawable.ic_menu_search)
      .setContentTitle("Capture OCR hazır")
      .setContentText("Seçili alan değiştiğinde metin tanınır.")
      .setOngoing(true)
      .setCategory(Notification.CATEGORY_SERVICE)
      .build()

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      startForeground(NOTIFICATION_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val channel = NotificationChannel(CHANNEL_ID, "Capture OCR", NotificationManager.IMPORTANCE_LOW)
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
  }

  private fun handleFrame(reader: ImageReader) {
    val image = try { reader.acquireLatestImage() } catch (_: IllegalStateException) { null } ?: return
    try {
      val now = android.os.SystemClock.elapsedRealtime()
      val interval = if (now < fastSamplingUntil) ACTIVE_FRAME_INTERVAL_MS else IDLE_FRAME_INTERVAL_MS
      if (now - lastFrameAt < interval) return
      lastFrameAt = now
      val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
      if (!prefs.getBoolean(KEY_REGION_READY, false) || popup != null) return
      val regionKey = listOf(KEY_LEFT, KEY_TOP, KEY_RIGHT, KEY_BOTTOM)
        .joinToString(":") { prefs.getInt(it, 0).toString() }
      if (regionKey != lastRegionKey) {
        lastRegionKey = regionKey
        lastFingerprint = null
        invalidateOcrSnapshot()
      }
      val region = selectedRegion(image, prefs) ?: return
      val fingerprint = fingerprint(image, region)
      val previous = lastFingerprint
      if (previous == null || changedEnough(previous, fingerprint)) {
        if (previous != null && prefs.getBoolean(KEY_DEBUG_MODE, false)) showChangeIndicator(region)
        lastFingerprint = fingerprint
        fastSamplingUntil = now + ACTIVE_MODE_HOLD_MS
        invalidateOcrSnapshot()
        val bitmap = cropSelectedRegion(image, region) ?: return
        pendingCapture?.bitmap?.recycle()
        pendingCapture = OcrCapture(bitmap, Rect(region), latestGeneration)
        worker?.removeCallbacks(debounceRunnable)
        worker?.postDelayed(debounceRunnable, SETTLE_DELAY_MS)
      }
    } finally {
      image.close()
    }
  }

  private val debounceRunnable = Runnable { recognizeLatest() }

  private fun showChangeIndicator(region: Rect) {
    if (!Settings.canDrawOverlays(this)) return
    val manager = windowManager ?: return
    changeIndicatorDismiss?.let { worker?.removeCallbacks(it) }
    changeIndicator?.let { runCatching { manager.removeView(it) } }
    val marker = TextView(this).apply {
      text = "•"
      textSize = 30f
      gravity = Gravity.CENTER
      setTextColor(Color.WHITE)
      background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(82, 119, 91)) }
      elevation = dp(4).toFloat()
    }
    val params = WindowManager.LayoutParams(dp(34), dp(34),
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT).apply {
      gravity = Gravity.TOP or Gravity.START
      x = (region.centerX() - dp(17)).coerceAtLeast(0)
      y = (region.centerY() - dp(17)).coerceAtLeast(0)
    }
    runCatching { manager.addView(marker, params); changeIndicator = marker }
    changeIndicatorDismiss = Runnable {
      runCatching { manager.removeView(marker) }
      if (changeIndicator === marker) changeIndicator = null
      changeIndicatorDismiss = null
    }.also { worker?.postDelayed(it, CHANGE_INDICATOR_DURATION_MS) }
  }

  private fun invalidateOcrSnapshot() {
    latestGeneration += 1L
    latestSnapshot = null
    selectedWordBounds = null
    refreshDebugOverlay()
  }

  private fun clearSelectedRegion() {
    getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit().putBoolean(KEY_REGION_READY, false).apply()
    lastRegionKey = null
    lastFingerprint = null
    pendingTap = null
    selectedWordBounds = null
    latestSnapshot = null
    latestGeneration += 1L
    worker?.removeCallbacks(debounceRunnable)
    pendingCapture?.bitmap?.recycle()
    pendingCapture = null
    removePopup()
    removeAnswerPanel()
    changeIndicatorDismiss?.let { worker?.removeCallbacks(it) }
    changeIndicator?.let { runCatching { windowManager?.removeView(it) } }
    changeIndicator = null
    changeIndicatorDismiss = null
    removeDebugOverlay()
  }

  private fun selectedRegion(image: Image, prefs: android.content.SharedPreferences): Rect? {
    val left = prefs.getInt(KEY_LEFT, 0).coerceIn(0, image.width)
    val top = prefs.getInt(KEY_TOP, 0).coerceIn(0, image.height)
    val right = prefs.getInt(KEY_RIGHT, 0).coerceIn(left, image.width)
    val bottom = prefs.getInt(KEY_BOTTOM, 0).coerceIn(top, image.height)
    return if (right > left && bottom > top) Rect(left, top, right, bottom) else null
  }

  private fun fingerprint(image: Image, region: Rect): IntArray {
    val plane = image.planes.first()
    val source = plane.buffer.duplicate()
    val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
    for (sampleY in 0 until SAMPLE_SIZE) {
      val y = region.top + ((sampleY + 0.5f) * region.height() / SAMPLE_SIZE).toInt()
      for (sampleX in 0 until SAMPLE_SIZE) {
        val x = region.left + ((sampleX + 0.5f) * region.width() / SAMPLE_SIZE).toInt()
        val offset = y * plane.rowStride + x * plane.pixelStride
        val red = source.get(offset).toInt() and 0xff
        val green = source.get(offset + 1).toInt() and 0xff
        val blue = source.get(offset + 2).toInt() and 0xff
        pixels[sampleY * SAMPLE_SIZE + sampleX] = (red * 299 + green * 587 + blue * 114) / 1000
      }
    }
    return pixels
  }

  private fun cropSelectedRegion(image: Image, region: Rect): Bitmap? {
    val plane = image.planes.firstOrNull() ?: return null
    val pixelStride = plane.pixelStride
    val source = plane.buffer.duplicate()
    val width = region.width()
    val height = region.height()
    val colors = IntArray(width * height)
    for (y in 0 until height) {
      val sourceRow = (region.top + y) * plane.rowStride + region.left * pixelStride
      for (x in 0 until width) {
        val offset = sourceRow + x * pixelStride
        val red = source.get(offset).toInt() and 0xff
        val green = source.get(offset + 1).toInt() and 0xff
        val blue = source.get(offset + 2).toInt() and 0xff
        // VirtualDisplay screenshots can provide a zero alpha byte even though
        // the RGB channels contain the visible, already-composited screen.
        // Preserve the screen colors and make the OCR bitmap fully opaque.
        colors[y * width + x] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
      }
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
      it.setHasAlpha(false)
      it.setPixels(colors, 0, width, 0, 0, width, height)
    }
  }

  private fun changedEnough(previous: IntArray, current: IntArray): Boolean {
    var changed = 0
    for (i in current.indices) {
      if (abs(current[i] - previous[i]) >= PIXEL_DELTA) changed++
    }
    return changed >= MIN_CHANGED_PIXELS
  }

  private fun recognizeLatest() {
    if (recognitionRunning) return
    val capture = pendingCapture ?: return
    pendingCapture = null
    recognitionRunning = true
    if (ocrInitializationFailed) {
      capture.bitmap.recycle()
      recognitionRunning = false
      return
    }
    val callbackExecutor = java.util.concurrent.Executor { task -> worker?.post { task.run() } }
    try {
    recognizer.process(InputImage.fromBitmap(capture.bitmap, 0))
      .addOnSuccessListener(callbackExecutor) { result ->
        val words = result.textBlocks.flatMap { block ->
          block.lines.flatMap { line ->
            line.elements.mapNotNull { element ->
              val box = element.boundingBox ?: return@mapNotNull null
              WordHit(element.text, Rect(box).apply { offset(capture.region.left, capture.region.top) })
            }
          }
        }
        if (capture.generation == latestGeneration) {
          lastOcrError = null
          latestSnapshot = OcrSnapshot(capture.generation, Rect(capture.region), words)
          if (words.isEmpty()) {
            android.util.Log.w("CaptureOCR", "ML Kit completed without word boxes. textBlocks=${result.textBlocks.size}, textLength=${result.text.length}, region=${capture.region}")
          }
          getSharedPreferences(PREFERENCES, MODE_PRIVATE).edit()
            .putString(KEY_LATEST_TEXT, result.text.trim())
            .apply()
          refreshDebugOverlay()
          resolvePendingTap()
        }
      }
      .addOnFailureListener(callbackExecutor) { error ->
        if (capture.generation == latestGeneration) {
          lastOcrError = error.message ?: error.javaClass.simpleName
          android.util.Log.e("CaptureOCR", "ML Kit text recognition failed.", error)
          latestSnapshot = OcrSnapshot(capture.generation, Rect(capture.region), emptyList())
          refreshDebugOverlay()
          resolvePendingTap()
        }
      }
      .addOnCompleteListener(callbackExecutor) {
        capture.bitmap.recycle()
        recognitionRunning = false
        if (pendingCapture != null) recognizeLatest()
      }
    } catch (error: Throwable) {
      ocrInitializationFailed = true
      lastOcrError = error.message ?: error.javaClass.simpleName
      android.util.Log.e("CaptureOCR", "ML Kit recognizer initialization failed; OCR paused for this capture session.", error)
      if (!capture.bitmap.isRecycled) capture.bitmap.recycle()
      recognitionRunning = false
      if (capture.generation == latestGeneration) {
        latestSnapshot = OcrSnapshot(capture.generation, Rect(capture.region), emptyList())
        refreshDebugOverlay()
        resolvePendingTap()
      }
    }
  }

  private fun handleWordTap(screenX: Float, screenY: Float) {
    val point = PointF(screenX, screenY)
    lastTapPoint = point
    val snapshot = latestSnapshot
    if (snapshot == null || snapshot.generation != latestGeneration) {
      pendingTap = point
      selectedWordBounds = null
      refreshDebugOverlay()
      return
    }
    showWordAt(snapshot, point)
  }

  private fun resolvePendingTap() {
    val point = pendingTap ?: return
    val snapshot = latestSnapshot ?: return
    if (snapshot.generation != latestGeneration) return
    pendingTap = null
    showWordAt(snapshot, point)
  }

  private fun showWordAt(snapshot: OcrSnapshot, point: PointF) {
    val x = point.x.toInt()
    val y = point.y.toInt()
    val exactHits = snapshot.words.filter { it.bounds.contains(x, y) }
    val hit = exactHits.minByOrNull { boundsArea(it.bounds) }
      ?: findPaddedHit(snapshot, x, y)
    selectedWordBounds = hit?.bounds
    refreshDebugOverlay()
    if (hit?.text.isNullOrBlank()) {
      removePopup()
      val ocrError = lastOcrError
      val message = if (ocrError != null) "OCR çalışmadı: $ocrError" else "OCR metin bulamadı. Alanın içindeki metni ve OCR kutularını kontrol et."
      android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show()
      return
    }
    val fullText = snapshot.words.joinToString(" ") { it.text }.trim()
    requestChatAnswer(hit!!.text, fullText)
  }

  private fun findPaddedHit(snapshot: OcrSnapshot, x: Int, y: Int): WordHit? {
    val padding = dp(6).coerceAtLeast(1)
    val candidates = snapshot.words.mapNotNull { word ->
      val hitBounds = expandedHitBounds(word, snapshot.words, snapshot.region, padding)
      if (hitBounds.contains(x, y)) word to distanceSquared(word.bounds, x, y) else null
    }.sortedBy { it.second }
    if (candidates.isEmpty()) return null
    if (candidates.size > 1 && candidates[0].second == candidates[1].second) return null
    return candidates.first().first
  }

  private fun expandedHitBounds(word: WordHit, words: List<WordHit>, region: Rect, padding: Int): Rect {
    val bounds = word.bounds
    val sameLine = words.asSequence().filter { it !== word && sameTextLine(bounds, it.bounds) }.toList()
    val sameColumn = words.asSequence().filter { it !== word && overlapRatio(bounds.left, bounds.right, it.bounds.left, it.bounds.right) >= 0.3f }.toList()

    val leftNeighborGap = sameLine.asSequence()
      .filter { it.bounds.right <= bounds.left }
      .maxOfOrNull { bounds.left - it.bounds.right }
    val rightNeighborGap = sameLine.asSequence()
      .filter { it.bounds.left >= bounds.right }
      .minOfOrNull { it.bounds.left - bounds.right }
    val upperNeighborGap = sameColumn.asSequence()
      .filter { it.bounds.bottom <= bounds.top }
      .maxOfOrNull { bounds.top - it.bounds.bottom }
    val lowerNeighborGap = sameColumn.asSequence()
      .filter { it.bounds.top >= bounds.bottom }
      .minOfOrNull { it.bounds.top - bounds.bottom }

    fun allowed(amount: Int, gap: Int?, edgeRoom: Int) =
      if (gap == null) minOf(amount, edgeRoom) else minOf(amount, gap.coerceAtLeast(0) / 2)

    val left = allowed(padding, leftNeighborGap, bounds.left - region.left)
    val right = allowed(padding, rightNeighborGap, region.right - bounds.right)
    val top = allowed(padding, upperNeighborGap, bounds.top - region.top)
    val bottom = allowed(padding, lowerNeighborGap, region.bottom - bounds.bottom)
    return Rect(
      (bounds.left - left).coerceAtLeast(region.left),
      (bounds.top - top).coerceAtLeast(region.top),
      (bounds.right + right).coerceAtMost(region.right),
      (bounds.bottom + bottom).coerceAtMost(region.bottom)
    )
  }

  private fun sameTextLine(first: Rect, second: Rect): Boolean {
    val intersection = (minOf(first.bottom, second.bottom) - maxOf(first.top, second.top)).coerceAtLeast(0)
    val minHeight = minOf(first.height(), second.height()).coerceAtLeast(1)
    return intersection.toFloat() / minHeight >= 0.45f
  }

  private fun overlapRatio(firstStart: Int, firstEnd: Int, secondStart: Int, secondEnd: Int): Float {
    val overlap = (minOf(firstEnd, secondEnd) - maxOf(firstStart, secondStart)).coerceAtLeast(0)
    val minWidth = minOf(firstEnd - firstStart, secondEnd - secondStart).coerceAtLeast(1)
    return overlap.toFloat() / minWidth
  }

  private fun boundsArea(bounds: Rect) = bounds.width().toLong() * bounds.height().toLong()

  private fun distanceSquared(bounds: Rect, x: Int, y: Int): Long {
    val dx = when {
      x < bounds.left -> bounds.left - x
      x >= bounds.right -> x - bounds.right + 1
      else -> 0
    }
    val dy = when {
      y < bounds.top -> bounds.top - y
      y >= bounds.bottom -> y - bounds.bottom + 1
      else -> 0
    }
    return dx.toLong() * dx + dy.toLong() * dy
  }

  private fun refreshDebugOverlay() {
    val prefs = getSharedPreferences(PREFERENCES, MODE_PRIVATE)
    if (!prefs.getBoolean(KEY_DEBUG_MODE, false) ||
      !prefs.getBoolean(KEY_REGION_READY, false) ||
      !Settings.canDrawOverlays(this)
    ) {
      removeDebugOverlay()
      return
    }

    val left = prefs.getInt(KEY_LEFT, 0)
    val top = prefs.getInt(KEY_TOP, 0)
    val right = prefs.getInt(KEY_RIGHT, 0)
    val bottom = prefs.getInt(KEY_BOTTOM, 0)
    val width = right - left
    val height = bottom - top
    if (width <= 0 || height <= 0) {
      removeDebugOverlay()
      return
    }

    val regionKey = "$left:$top:$right:$bottom"
    if (debugOverlay != null && debugRegionKey != regionKey) removeDebugOverlay()
    val words = latestSnapshot
      ?.takeIf { it.generation == latestGeneration }
      ?.words
      ?.map { word -> DebugWord(word.text, Rect(word.bounds).apply { offset(-left, -top) }) }
      ?: emptyList()
    val selected = selectedWordBounds?.let { Rect(it).apply { offset(-left, -top) } }
    val tap = lastTapPoint?.let { PointF(it.x - left, it.y - top) }
    val view = debugOverlay
    if (view != null) {
      view.update(words, selected, tap)
      return
    }

    val debugView = OcrDebugOverlayView(this).apply { update(words, selected, tap) }
    val params = WindowManager.LayoutParams(
      width,
      height,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.START
      x = left
      y = top
    }
    try {
      windowManager?.addView(debugView, params)
      debugOverlay = debugView
      debugRegionKey = regionKey
    } catch (_: Exception) {
      debugOverlay = null
      debugRegionKey = null
    }
  }

  private fun removeDebugOverlay() {
    val current = debugOverlay ?: return
    try { windowManager?.removeView(current) } catch (_: IllegalArgumentException) { }
    debugOverlay = null
    debugRegionKey = null
  }

  private fun requestChatAnswer(word: String, fullText: String) {
    val debugPopupEnabled = getSharedPreferences(PREFERENCES, MODE_PRIVATE).getBoolean(KEY_DEBUG_MODE, false)
    val account = ChatGptOAuthManager(this)
    if (!account.status().optBoolean("connected")) {
      android.widget.Toast.makeText(this, "ChatGPT'yi kullanmak için önce Ayarlar’dan bağlan.", android.widget.Toast.LENGTH_LONG).show()
      return
    }

    val prompt = OCR_PROMPT_TEMPLATE
      .replace("{{pickedWord}}", word)
      .replace("{{fullText}}", fullText)
      .replace("{{translationLanguage}}", DEFAULT_TRANSLATION_LANGUAGE)
    showAnswerPanel(word)
    if (debugPopupEnabled) showWordPopup(word, autoDismiss = true)
    val requestId = ++chatPopupRequestId
    val answer = StringBuilder()
    chatExecutor.execute {
      try {
        account.streamWordResponse(prompt) { delta ->
          answer.append(delta)
          worker?.post {
            if (requestId == chatPopupRequestId && answerPanel != null) {
              updateAnswerPanel(answer.toString(), loading = true)
            }
          }
        }
        worker?.post {
          if (requestId == chatPopupRequestId && answerPanel != null) updateAnswerPanel(answer.toString(), loading = false)
        }
      } catch (error: Throwable) {
        worker?.post {
          if (requestId == chatPopupRequestId && answerPanel != null) updateAnswerPanel("Yanıt alınamadı. ${error.message ?: "Bağlantını kontrol et."}", loading = false)
        }
      }
    }
  }

  private fun showAnswerPanel(word: String) {
    if (!Settings.canDrawOverlays(this)) return
    val manager = windowManager ?: return
    removeAnswerPanel()
    acquireMediaAudioFocus()
    val content = TextView(this).apply { text = "“$word” için yanıt hazırlanıyor…"; textSize = 15f; setTextColor(Color.rgb(45, 54, 46)); setPadding(dp(16), dp(12), dp(16), dp(16)) }
    val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { isIndeterminate = true }
    val header = TextView(this).apply { text = "ChatGPT  ·  Çeviri"; textSize = 13f; setTextColor(Color.rgb(82, 119, 91)); setPadding(dp(16), dp(16), dp(16), dp(8)) }
    val panel = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(18).toFloat(); setStroke(dp(1), Color.rgb(224, 231, 222)) }
      elevation = dp(10).toFloat(); isClickable = true
      addView(header); addView(progress, LinearLayout.LayoutParams(-1, dp(3))); addView(content)
    }
    val width = (resources.displayMetrics.widthPixels * 0.78f).toInt().coerceAtMost(dp(420))
    val params = WindowManager.LayoutParams(width, WindowManager.LayoutParams.WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
      PixelFormat.TRANSLUCENT).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL; x = dp(12) }
    panel.setOnTouchListener { _, event ->
      if (event.action == android.view.MotionEvent.ACTION_OUTSIDE) {
        removeAnswerPanel()
        true
      } else false
    }
    runCatching { manager.addView(panel, params); answerPanel = panel; answerPanelText = content; answerPanelProgress = progress }
  }

  private fun updateAnswerPanel(text: String, loading: Boolean) {
    answerPanelText?.text = text.ifBlank { "Yanıt alınamadı." }
    answerPanelProgress?.visibility = if (loading) View.VISIBLE else View.GONE
  }

  private fun removeAnswerPanel() {
    answerPanel?.let { runCatching { windowManager?.removeView(it) } }
    answerPanel = null; answerPanelText = null; answerPanelProgress = null
    audioFocusRequest?.let { request -> audioManager?.abandonAudioFocusRequest(request) }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      @Suppress("DEPRECATION")
      audioManager?.abandonAudioFocus(null)
    }
    audioFocusRequest = null
  }

  private fun acquireMediaAudioFocus() {
    val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
    audioManager = manager
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
          .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
          .build())
        .setOnAudioFocusChangeListener { }
        .setWillPauseWhenDucked(true)
        .build()
      audioFocusRequest = request
      manager.requestAudioFocus(request)
    } else {
      @Suppress("DEPRECATION")
      manager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
    }
  }

  private fun showWordPopup(message: String, autoDismiss: Boolean) {
    if (!Settings.canDrawOverlays(this)) return
    removePopup()
    val card = TextView(this).apply {
      text = message.take(MAX_POPUP_CHARS)
      textSize = 15f
      setTextColor(Color.WHITE)
      setPadding(dp(18), dp(14), dp(18), dp(14))
      maxLines = 12
      ellipsize = android.text.TextUtils.TruncateAt.END
      background = GradientDrawable().apply {
        setColor(Color.rgb(37, 42, 37))
        cornerRadius = dp(16).toFloat()
      }
      elevation = dp(10).toFloat()
      isClickable = true
      setOnClickListener { removePopup() }
    }
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT,
      WindowManager.LayoutParams.WRAP_CONTENT,
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
      PixelFormat.TRANSLUCENT
    ).apply {
      gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
      y = dp(48)
    }
    try {
      windowManager?.addView(card, params)
      popup = card
      popupTextView = card
      if (autoDismiss) schedulePopupDismiss()
    } catch (_: Exception) {
      popup = null
      popupTextView = null
    }
  }

  private fun updateWordPopup(message: String, autoDismiss: Boolean) {
    val current = popupTextView ?: return
    current.text = message.take(MAX_POPUP_CHARS)
    if (autoDismiss) schedulePopupDismiss()
  }

  private fun schedulePopupDismiss() {
    popupDismissRunnable?.let { worker?.removeCallbacks(it) }
    popupDismissRunnable = Runnable { removePopup() }.also { worker?.postDelayed(it, POPUP_DURATION_MS) }
  }

  private fun removePopup() {
    popupDismissRunnable?.let { worker?.removeCallbacks(it) }
    popupDismissRunnable = null
    chatPopupRequestId++
    popupTextView = null
    val current = popup ?: return
    try { windowManager?.removeView(current) } catch (_: IllegalArgumentException) { }
    popup = null
  }

  private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

  private fun releaseCapture() {
    worker?.removeCallbacks(debounceRunnable)
    pendingCapture?.bitmap?.recycle()
    pendingCapture = null
    pendingTap = null
    latestSnapshot = null
    virtualDisplay?.release()
    virtualDisplay = null
    imageReader?.setOnImageAvailableListener(null, null)
    imageReader?.close()
    imageReader = null
    projection?.unregisterCallback(projectionCallback)
    projection = null
    isCapturing = false
    removeAnswerPanel()
    removePopup()
    removeDebugOverlay()
  }

  override fun onDestroy() {
    releaseCapture()
    chatExecutor.shutdownNow()
    workerThread?.quitSafely()
    workerThread = null
    recognizer.close()
    super.onDestroy()
  }

  companion object {
    private const val DEFAULT_TRANSLATION_LANGUAGE = "Turkish"
    private const val OCR_PROMPT_TEMPLATE = "Source Word: {{pickedWord}}\nContext: {{fullText}}\nTranslation Language: {{translationLanguage}}\n\nReturn the answer in this format:\n\n[Source Word]\n\n[1. Primary one-word translation\n2. Alternative one-word translation\n3. Alternative one-word translation]\n\n[Brief explanation of the word in the given context (2–3 sentences)]"
    @Volatile
    var isCapturing = false
      private set

    const val ACTION_START_CAPTURE = "com.loredesk.capture.action.START_SCREEN_OCR"
    const val ACTION_SELECT_WORD = "com.loredesk.capture.action.SELECT_OCR_WORD"
    const val ACTION_REFRESH_DEBUG_OVERLAY = "com.loredesk.capture.action.REFRESH_DEBUG_OVERLAY"
    const val ACTION_CLEAR_REGION = "com.loredesk.capture.action.CLEAR_OCR_REGION"
    const val EXTRA_RESULT_CODE = "capture.resultCode"
    const val EXTRA_RESULT_DATA = "capture.resultData"
    const val EXTRA_TAP_X = "capture.tapX"
    const val EXTRA_TAP_Y = "capture.tapY"
    const val PREFERENCES = "capture_live_ocr"
    const val KEY_REGION_READY = "regionReady"
    const val KEY_DEBUG_MODE = "ocrDebugMode"
    const val KEY_LEFT = "regionLeft"
    const val KEY_TOP = "regionTop"
    const val KEY_RIGHT = "regionRight"
    const val KEY_BOTTOM = "regionBottom"
    const val KEY_LATEST_TEXT = "latestText"
    private const val CHANNEL_ID = "capture_screen_ocr"
    private const val NOTIFICATION_ID = 43
    private const val IDLE_FRAME_INTERVAL_MS = 500L
    private const val ACTIVE_FRAME_INTERVAL_MS = 200L
    private const val CHANGE_INDICATOR_DURATION_MS = 450L
    private const val ACTIVE_MODE_HOLD_MS = 2000L
    private const val SETTLE_DELAY_MS = 180L
    private const val POPUP_DURATION_MS = 3500L
    private const val MAX_POPUP_CHARS = 1000
    private const val SAMPLE_SIZE = 20
    private const val PIXEL_DELTA = 24
    private const val MIN_CHANGED_PIXELS = 5
  }
}








