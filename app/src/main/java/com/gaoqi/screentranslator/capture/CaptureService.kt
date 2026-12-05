package com.gaoqi.screentranslator.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import com.gaoqi.screentranslator.MainActivity
import com.gaoqi.screentranslator.R
import com.gaoqi.screentranslator.image.ImagePipeline
import com.gaoqi.screentranslator.store.AppSettings
import com.gaoqi.screentranslator.translate.BitmapTranslationProvider
import com.gaoqi.screentranslator.translate.CancelToken
import com.gaoqi.screentranslator.translate.CancelledException
import com.gaoqi.screentranslator.translate.TranslateException
import com.gaoqi.screentranslator.ui.BubbleView
import com.gaoqi.screentranslator.ui.Design.dpi
import com.gaoqi.screentranslator.ui.ResultView
import com.gaoqi.screentranslator.ui.ScanView
import com.gaoqi.screentranslator.ui.SelectionView
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/** Owns the screen-capture session, the floating bubble, and the select → translate → overlay flow. */
class CaptureService : Service() {
    override fun attachBaseContext(base: android.content.Context) { super.attachBaseContext(com.gaoqi.screentranslator.AppLocale.wrap(base)) }

    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val CHANNEL = "capture"
        private const val NOTIFICATION_ID = 7

        @Volatile var isRunning = false
            private set

        fun stop(context: Context) {
            context.startService(Intent(context, CaptureService::class.java).setAction(ACTION_STOP))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var thread: HandlerThread
    private lateinit var wm: WindowManager
    private lateinit var settings: AppSettings

    private var projection: MediaProjection? = null
    private var grabber: ScreenGrabber? = null
    private var bubble: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var selection: View? = null
    private var result: View? = null
    private var cancel: CancelToken? = null
    private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        settings = AppSettings(this)
        com.gaoqi.screentranslator.ui.Design.update(this)
        com.gaoqi.screentranslator.ui.Design.listeners.add(themeListener)
        thread = HandlerThread("capture").apply { start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                val code = intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED)
                @Suppress("DEPRECATION")
                val data: Intent? = intent.getParcelableExtra(EXTRA_DATA)
                // Must be foreground (mediaProjection type) before obtaining the projection.
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                } else startForeground(NOTIFICATION_ID, notification())
                if (data == null) { stopSelf(); return START_NOT_STICKY }
                startSession(code, data)
            }
        }
        return START_NOT_STICKY
    }

    private fun startSession(code: Int, data: Intent) {
        endSession()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val p = try { mpm.getMediaProjection(code, data) } catch (e: Exception) { null }
        if (p == null) { toast(getString(R.string.capture_start_failed)); stopSelf(); return }
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)
        grabber = ScreenGrabber(this, p, Handler(thread.looper)).also { it.start() }
        isRunning = true
        showBubble()
    }

    // ---------- bubble ----------

    private fun overlayType() = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY

    private fun showBubble() {
        if (bubble != null) return
        val size = dpi(60f)
        val screen = screenSize()
        val params = WindowManager.LayoutParams(
            size, size, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = settings.bubbleX.takeIf { it >= 0 } ?: (screen.x - size - dpi(4f))
            // First run: bottom-right corner, above the gesture bar and typical bottom tab bars.
            y = settings.bubbleY.takeIf { it >= 0 } ?: (screen.y - size - dpi(120f))
            clamp(this, screen)
        }
        val v = BubbleView(this,
            onTap = { startCapture() },
            onDrag = { dx, dy ->
                params.x += dx; params.y += dy
                clamp(params, screenSize())
                bubble?.let { wm.updateViewLayout(it, params) }
            },
            onDragEnd = { snapBubble() },
        )
        wm.addView(v, params)
        bubble = v; bubbleParams = params
    }

    private fun clamp(p: WindowManager.LayoutParams, screen: Point) {
        p.x = p.x.coerceIn(0, maxOf(0, screen.x - p.width))
        p.y = p.y.coerceIn(dpi(24f), maxOf(dpi(24f), screen.y - p.height - dpi(24f)))
    }

    /** Snap to the nearest edge, like system floating balls. */
    private fun snapBubble() {
        val p = bubbleParams ?: return; val v = bubble ?: return
        val screen = screenSize()
        val target = if (p.x + p.width / 2 < screen.x / 2) 0 else screen.x - p.width
        val from = p.x
        android.animation.ValueAnimator.ofInt(from, target).apply {
            duration = 180
            addUpdateListener { if (bubble != null) { p.x = it.animatedValue as Int; wm.updateViewLayout(v, p) } }
            start()
        }
        settings.bubbleX = target; settings.bubbleY = p.y
    }

    private fun setBubbleVisible(visible: Boolean) {
        bubble?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    // ---------- capture flow ----------

    private fun startCapture() {
        if (busy) return
        // Toggle: while a translation is shown, the bubble closes it instead of translating again.
        if (result != null) { dismissResult(); return }
        val provider = settings.provider
        if (!provider.isConfigured(settings.config(provider))) {
            toast(getString(R.string.need_credentials, provider.displayName))
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        val g = grabber ?: return
        busy = true
        dismissResult()
        grabber?.refreshSize()
        val mark = g.frameCount
        setBubbleVisible(false)
        worker.execute {
            // Wait for a frame rendered after the bubble disappeared.
            Thread.sleep(60)
            val frame = g.grabAfter(mark, 450)
            main.post {
                if (frame == null) {
                    busy = false; setBubbleVisible(true)
                    toast(getString(R.string.screenshot_failed))
                } else showScan(frame)
            }
        }
    }

    private fun fullScreenParams(focusable: Boolean): WindowManager.LayoutParams {
        val screen = screenSize()
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        if (!focusable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        return WindowManager.LayoutParams(screen.x, screen.y, overlayType(), flags, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0; y = 0
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
    }

    private fun showSelection(frame: Bitmap) {
        lateinit var view: SelectionView
        view = SelectionView(this, frame,
            onSelected = { rect -> translate(view, frame, rect) },
            onCancel = { cancel?.cancel(); finishCapture(frame) },
        )
        wm.addView(view, fullScreenParams(focusable = true))
        selection = view
    }

    private fun translate(view: SelectionView, frame: Bitmap, viewRect: RectF) {
        // Map view coordinates → frame pixels (view normally covers the whole screen 1:1).
        val loc = IntArray(2).also { view.getLocationOnScreen(it) }
        val screen = screenSize()
        val sx = frame.width.toFloat() / screen.x; val sy = frame.height.toFloat() / screen.y
        val screenRect = RectF(viewRect).apply { offset(loc[0].toFloat(), loc[1].toFloat()) }
        val px = Rect(
            (screenRect.left * sx).roundToInt(), (screenRect.top * sy).roundToInt(),
            (screenRect.right * sx).roundToInt(), (screenRect.bottom * sy).roundToInt(),
        )
        if (!px.intersect(0, 0, frame.width, frame.height)) { finishCapture(frame); return }
        val crop = Bitmap.createBitmap(frame, px.left, px.top, px.width(), px.height())
        val provider = settings.provider
        val config = settings.config(provider)
        val target = settings.target(provider)
        val token = CancelToken().also { cancel = it }
        view.translating = true
        worker.execute {
            val outcome = runCatching {
                val prepared = ImagePipeline.prepare(crop, provider.constraints, token)
                prepared.removePadding(provider.translate(prepared, target, config, token))
            }
            main.post {
                if (token.isCancelled) return@post
                cancel = null
                outcome.onSuccess { translated ->
                    finishCapture(frame)
                    showResult(translated, crop, screenRect)
                }.onFailure { e ->
                    view.translating = false
                    val msg = when (e) {
                        is TranslateException -> e.message
                        is CancelledException -> null
                        is OutOfMemoryError -> getString(R.string.out_of_memory)
                        else -> getString(R.string.translate_failed, e.javaClass.simpleName)
                    }
                    finishCapture(frame)
                    msg?.let { toast(it) }
                }
            }
        }
    }

    /** Full-screen mode: no selection, scan animation while the whole frame is translated. */
    private fun showScan(frame: Bitmap) {
        val token = CancelToken().also { cancel = it }
        val view = ScanView(this, frame, onCancel = { token.cancel(); cancel = null; finishCapture(frame) })
        wm.addView(view, fullScreenParams(focusable = true))
        selection = view
        val provider = settings.provider
        val config = settings.config(provider)
        val target = settings.target(provider)
        val started = android.os.SystemClock.uptimeMillis()
        worker.execute {
            val outcome = runCatching {
                if (provider is BitmapTranslationProvider) {
                    provider.translateBitmap(frame, target, config, token, statusBarHeight())
                } else {
                    val prepared = ImagePipeline.prepare(frame, provider.constraints, token)
                    prepared.removePadding(provider.translate(prepared, target, config, token))
                }
            }
            // Let the sweep complete at least one pass so the animation never flashes.
            val wait = 900 - (android.os.SystemClock.uptimeMillis() - started)
            main.postDelayed({
                if (token.isCancelled) return@postDelayed
                cancel = null
                outcome.onSuccess { translated ->
                    finishCapture(frame)
                    val s = screenSize()
                    showResult(translated, frame, RectF(0f, 0f, s.x.toFloat(), s.y.toFloat()), statusBarHeight().toFloat())
                }.onFailure { e ->
                    finishCapture(frame)
                    val msg = when (e) {
                        is TranslateException -> e.message
                        is CancelledException -> null
                        is OutOfMemoryError -> getString(R.string.out_of_memory)
                        else -> getString(R.string.translate_failed, e.javaClass.simpleName)
                    }
                    msg?.let { toast(it) }
                }
            }, maxOf(0L, wait))
        }
    }

    private fun statusBarHeight(): Int {
        val id = resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else dpi(24f)
    }

    private fun finishCapture(frame: Bitmap?) {
        selection?.let { runCatching { wm.removeView(it) } }
        selection = null
        busy = false
        setBubbleVisible(true)
    }

    private fun showResult(translated: Bitmap, original: Bitmap, at: RectF, topInset: Float = 0f) {
        dismissResult()
        val view = ResultView(this, translated, original, onClose = { dismissResult() }, topInset = topInset)
        val params = WindowManager.LayoutParams(
            at.width().roundToInt(), at.height().roundToInt(), overlayType(),
            // Focusable so back key / back gesture reach the result and close it.
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = at.left.roundToInt(); y = at.top.roundToInt()
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode =
                if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
        wm.addView(view, params)
        result = view
        // Some ROMs offset overlay windows (status bar / cutout); correct once after layout.
        view.post {
            val loc = IntArray(2).also { view.getLocationOnScreen(it) }
            val dx = at.left.roundToInt() - loc[0]; val dy = at.top.roundToInt() - loc[1]
            if ((dx != 0 || dy != 0) && result === view) {
                params.x += dx; params.y += dy
                runCatching { wm.updateViewLayout(view, params) }
            }
        }
        // Keep the bubble above the result so another capture is one tap away.
        bubble?.let { b -> bubbleParams?.let { p -> runCatching { wm.removeView(b); wm.addView(b, p) } } }
    }

    private fun dismissResult() {
        result?.let { runCatching { wm.removeView(it) } }
        result = null
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        com.gaoqi.screentranslator.ui.Design.update(this) // system light/dark switch
        grabber?.refreshSize()
        dismissResult()
        if (selection != null) { cancel?.cancel(); finishCapture(null) }
        bubbleParams?.let { p -> clamp(p, screenSize()); bubble?.let { runCatching { wm.updateViewLayout(it, p) } } }
    }

    // ---------- lifecycle ----------

    private val themeListener: () -> Unit = { main.post { bubble?.invalidate() } }

    private fun endSession() {
        cancel?.cancel(); cancel = null
        selection?.let { runCatching { wm.removeView(it) } }; selection = null
        dismissResult()
        bubble?.let { runCatching { wm.removeView(it) } }; bubble = null; bubbleParams = null
        grabber?.stop(); grabber = null
        projection?.let { runCatching { it.stop() } }; projection = null
        busy = false
        isRunning = false
    }

    override fun onDestroy() {
        com.gaoqi.screentranslator.ui.Design.listeners.remove(themeListener)
        endSession()
        worker.shutdownNow()
        thread.quitSafely()
        sendBroadcast(Intent(MainActivity.ACTION_STATE_CHANGED).setPackage(packageName))
        super.onDestroy()
    }

    // ---------- helpers ----------

    private fun screenSize(): Point {
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds; Point(b.width(), b.height())
        } else {
            @Suppress("DEPRECATION") Point().also { wm.defaultDisplay.getRealSize(it) }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW).apply {
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.notif_close), stop).build())
            .build()
    }
}
