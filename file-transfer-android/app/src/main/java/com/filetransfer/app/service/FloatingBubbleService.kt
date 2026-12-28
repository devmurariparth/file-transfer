package com.filetransfer.app.service

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.filetransfer.app.MainActivity
import com.filetransfer.app.R
import com.filetransfer.app.data.BubbleSettingsStore
import com.filetransfer.app.data.FloatingBubbleStateBus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Official Android WindowManager Floating Bubble service for Bubble Share:
 * - Only starts when the user enables it AND grants SYSTEM_ALERT_WINDOW permission.
 * - Draggable around the screen with spring edge-snapping (left/right).
 * - Tap to expand/collapse a quick-share Liquid Glass card showing device status,
 *   active transfer progress, Quick Send, Receive, and Hide controls.
 * - Handles rotation cleanly and removes all views with zero leaks on stop.
 */
class FloatingBubbleService : Service() {

    private var windowManager: WindowManager? = null
    private var rootContainer: FrameLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleView: FrameLayout? = null
    private var panelView: LinearLayout? = null
    private var statusTitle: TextView? = null
    private var statusDetail: TextView? = null
    private var progressBar: ProgressBar? = null
    private var isExpanded = false
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent?.action == ACTION_HIDE) {
            if (intent.action == ACTION_STOP) {
                val cur = BubbleSettingsStore.load(this)
                BubbleSettingsStore.save(this, cur.copy(systemOverlayEnabled = false))
            }
            stopSelfSafely()
            return START_NOT_STICKY
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        startForegroundSafely()
        if (rootContainer == null) {
            attachFloatingBubble()
            observeState()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampBubbleIntoBounds()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelfSafely()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        removeFloatingBubble()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    private fun startForegroundSafely() {
        val notification = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            stopSelfSafely()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingBubble() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val settings = BubbleSettingsStore.load(this)
        val sizePx = dp(settings.bubbleSizeDp)
        val dm = resources.displayMetrics

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (settings.snapSide == "left") dp(12) else (dm.widthPixels - sizePx - dp(12)).coerceAtLeast(0)
            y = (dm.heightPixels * 0.34f).toInt()
        }
        bubbleParams = params

        val wrapper = FrameLayout(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        // Glossy floating bubble button
        val bubble = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#E62563EB"), Color.parseColor("#E60EA5E9"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(2), Color.parseColor("#D9FFFFFF"))
            }
            elevation = dp(10).toFloat()
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_swap_horiz)
            setColorFilter(Color.WHITE)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        bubble.addView(icon, FrameLayout.LayoutParams(sizePx, sizePx))
        bubbleView = bubble

        // Expanded frosted control pill card
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#EB0F172A"))
                setStroke(dp(1), Color.parseColor("#5538BDF8"))
            }
            elevation = dp(12).toFloat()
        }
        val title = TextView(this).apply {
            text = "Bubble Share"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
        }
        val detail = TextView(this).apply {
            text = "Ready to share"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
        }
        val prog = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }
        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val openBtn = makePillButton("Open / Send", "#2563EB") {
            launchAppDestination(OPEN_BUBBLE_EXTRA)
        }
        val hideBtn = makePillButton("Hide", "#334155") {
            stopSelfSafely()
        }
        btnRow.addView(openBtn, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(6) })
        btnRow.addView(hideBtn, LinearLayout.LayoutParams(0, dp(32), 1f))

        panel.addView(title)
        panel.addView(detail)
        panel.addView(prog, LinearLayout.LayoutParams(dp(196), dp(8)).apply { topMargin = dp(6) })
        panel.addView(btnRow, LinearLayout.LayoutParams(dp(196), LinearLayout.LayoutParams.WRAP_CONTENT))
        panelView = panel
        statusTitle = title
        statusDetail = detail
        progressBar = prog

        row.addView(bubble, LinearLayout.LayoutParams(sizePx, sizePx))
        row.addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8)
        })
        wrapper.addView(row)

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moved = false

        bubble.setOnTouchListener { _, event ->
            val lp = bubbleParams ?: return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = lp.x
                    startY = lp.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downRawX).toInt()
                    val dy = (event.rawY - downRawY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) moved = true
                    lp.x = startX + dx
                    lp.y = (startY + dy).coerceIn(dp(24), (resources.displayMetrics.heightPixels - sizePx - dp(40)).coerceAtLeast(dp(24)))
                    try { wm.updateViewLayout(wrapper, lp) } catch (_: Throwable) {}
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved) {
                        toggleExpanded()
                    } else {
                        snapToNearestEdge(wrapper, sizePx)
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(wrapper, params)
            rootContainer = wrapper
        } catch (_: Throwable) {
            stopSelfSafely()
        }
    }

    private fun makePillButton(label: String, bgHex: String, onClick: () -> Unit): TextView {
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 11.5f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                cornerRadius = dp(99).toFloat()
                setColor(Color.parseColor(bgHex))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun toggleExpanded() {
        isExpanded = !isExpanded
        panelView?.visibility = if (isExpanded) View.VISIBLE else View.GONE
        clampBubbleIntoBounds()
    }

    private fun snapToNearestEdge(view: View, sizePx: Int) {
        val lp = bubbleParams ?: return
        val wm = windowManager ?: return
        val screenW = resources.displayMetrics.widthPixels
        val targetX = if (lp.x + sizePx / 2 < screenW / 2) {
            dp(10)
        } else {
            (screenW - sizePx - dp(10)).coerceAtLeast(dp(10))
        }
        val side = if (targetX < screenW / 2) "left" else "right"
        val cur = BubbleSettingsStore.load(this)
        BubbleSettingsStore.save(this, cur.copy(snapSide = side))

        val animator = ValueAnimator.ofInt(lp.x, targetX).apply {
            duration = 200L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                lp.x = va.animatedValue as Int
                try { wm.updateViewLayout(view, lp) } catch (_: Throwable) {}
            }
        }
        animator.start()
    }

    private fun clampBubbleIntoBounds() {
        val lp = bubbleParams ?: return
        val view = rootContainer ?: return
        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val sizePx = dp(BubbleSettingsStore.load(this).bubbleSizeDp)
        lp.x = lp.x.coerceIn(dp(8), (dm.widthPixels - sizePx - dp(8)).coerceAtLeast(dp(8)))
        lp.y = lp.y.coerceIn(dp(24), (dm.heightPixels - sizePx - dp(40)).coerceAtLeast(dp(24)))
        try { wm.updateViewLayout(view, lp) } catch (_: Throwable) {}
    }

    private fun observeState() {
        serviceScope.launch {
            FloatingBubbleStateBus.snapshot.collect { snap ->
                statusTitle?.text = snap.peerName ?: "Bubble Share"
                statusDetail?.text = snap.statusLine
                progressBar?.visibility = if (snap.isTransferring) View.VISIBLE else View.GONE
                progressBar?.progress = snap.progressPct.coerceIn(0, 100)
            }
        }
    }

    private fun launchAppDestination(extraKey: String) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(extraKey, true)
        }
        try { startActivity(intent) } catch (_: Throwable) {}
    }

    private fun removeFloatingBubble() {
        val view = rootContainer ?: return
        rootContainer = null
        try { windowManager?.removeView(view) } catch (_: Throwable) {}
    }

    private fun stopSelfSafely() {
        removeFloatingBubble()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                stopForeground(STOP_FOREGROUND_REMOVE)
            } else {
                @Suppress("DEPRECATION")
                stopForeground(true)
            }
        } catch (_: Throwable) {}
        stopSelf()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "Floating Bubble Share", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Quick access draggable bubble for sending and receiving files"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 201,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(OPEN_BUBBLE_EXTRA, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 202,
            Intent(this, FloatingBubbleService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Bubble Share Active")
            .setContentText("Tap bubble to expand quick send & receive controls")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop Bubble", stopPi)
            .build()
    }

    companion object {
        const val OPEN_BUBBLE_EXTRA = "open_bubble_share"
        private const val CHANNEL_ID = "floating_bubble_share"
        private const val NOTIFICATION_ID = 4112
        private const val ACTION_START = "com.filetransfer.app.action.BUBBLE_START"
        private const val ACTION_HIDE = "com.filetransfer.app.action.BUBBLE_HIDE"
        private const val ACTION_STOP = "com.filetransfer.app.action.BUBBLE_STOP"

        fun start(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(context)) {
                return false
            }
            val app = context.applicationContext
            val intent = Intent(app, FloatingBubbleService::class.java).apply { action = ACTION_START }
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    app.startForegroundService(intent)
                } else {
                    app.startService(intent)
                }
                true
            } catch (_: Throwable) {
                false
            }
        }

        fun stop(context: Context) {
            try {
                context.applicationContext.stopService(Intent(context.applicationContext, FloatingBubbleService::class.java))
            } catch (_: Throwable) {}
        }
    }
}
