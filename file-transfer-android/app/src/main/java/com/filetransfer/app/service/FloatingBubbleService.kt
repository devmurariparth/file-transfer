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
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.filetransfer.app.FileTransferViewModel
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
 * Redesigned official Android WindowManager Floating Bubble service:
 * - Fixes right-edge clipping (expands panel LEFT when snapped right, RIGHT when snapped left).
 * - Persists Hide/Disable state back to BubbleSettingsStore & FloatingBubbleStateBus.
 * - Persists vertical position across restarts and clamps cleanly on screen rotation.
 * - Uses scaledTouchSlop for reliable tap vs drag, cancels animators on destroy (zero leaks).
 * - Shows live peer status, active transfer progress, speed (MB/s), Send, Receive & Hide actions.
 */
class FloatingBubbleService : Service() {

    private var windowManager: WindowManager? = null
    private var rootContainer: LinearLayout? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var bubbleView: FrameLayout? = null
    private var bubbleIcon: ImageView? = null
    private var panelView: LinearLayout? = null
    private var statusDot: View? = null
    private var statusTitle: TextView? = null
    private var statusDetail: TextView? = null
    private var progressBar: ProgressBar? = null
    private var snapAnimator: ValueAnimator? = null
    private var isExpanded = false
    private var snapSide = "right"
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || intent?.action == ACTION_HIDE) {
            disableAndPersist()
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
        } else {
            applyLiveSettings()
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        collapsePanel()
        clampBubbleIntoBounds()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelfSafely()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cancelSnapAnimator()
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

    private fun disableAndPersist() {
        val cur = BubbleSettingsStore.load(this)
        BubbleSettingsStore.save(this, cur.copy(systemOverlayEnabled = false))
        FloatingBubbleStateBus.notifyOverlayHiddenByUser()
    }

    private fun cancelSnapAnimator() {
        snapAnimator?.cancel()
        snapAnimator = null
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

    private fun applyLiveSettings() {
        val settings = BubbleSettingsStore.load(this)
        val sizePx = dp(settings.bubbleSizeDp)
        bubbleView?.layoutParams = LinearLayout.LayoutParams(sizePx, sizePx)
        val pad = (sizePx * 0.16f).toInt().coerceAtLeast(dp(8))
        bubbleIcon?.setPadding(pad, pad, pad, pad)
        bubbleIcon?.layoutParams = FrameLayout.LayoutParams(sizePx, sizePx)
        rootContainer?.alpha = settings.bubbleOpacity.coerceIn(0.65f, 1.0f)
        bubbleView?.requestLayout()
        clampBubbleIntoBounds()
    }

    private fun rebuildRowOrder() {
        val row = rootContainer ?: return
        val bubble = bubbleView ?: return
        val panel = panelView ?: return
        val sizePx = dp(BubbleSettingsStore.load(this).bubbleSizeDp)

        row.removeAllViews()
        val bubbleLp = LinearLayout.LayoutParams(sizePx, sizePx)
        val panelLp = LinearLayout.LayoutParams(dp(224), LinearLayout.LayoutParams.WRAP_CONTENT)
        if (snapSide == "right") {
            // Open LEFT of the bubble so panel NEVER clips off the right screen edge
            panelLp.marginEnd = dp(8)
            row.addView(panel, panelLp)
            row.addView(bubble, bubbleLp)
        } else {
            panelLp.marginStart = dp(8)
            row.addView(bubble, bubbleLp)
            row.addView(panel, panelLp)
        }
    }

    private fun updateWindowGravityForSide() {
        val lp = bubbleParams ?: return
        lp.gravity = Gravity.TOP or if (snapSide == "right") Gravity.END else Gravity.START
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachFloatingBubble() {
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm
        val settings = BubbleSettingsStore.load(this)
        snapSide = settings.snapSide
        val sizePx = dp(settings.bubbleSizeDp)
        val dm = resources.displayMetrics
        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop.coerceAtLeast(dp(6))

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
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or if (snapSide == "right") Gravity.END else Gravity.START
            x = dp(10)
            y = (dm.heightPixels * settings.bubblePosYFraction).toInt()
                .coerceIn(dp(40), (dm.heightPixels - sizePx - dp(64)).coerceAtLeast(dp(40)))
        }
        bubbleParams = params

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            alpha = settings.bubbleOpacity.coerceIn(0.65f, 1.0f)
        }

        // High-contrast glossy floating bubble orb (crisp vector emblem, readable on light & dark wallpapers)
        val bubble = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#FF2563EB"), Color.parseColor("#FF0284C7"))
            ).apply {
                shape = GradientDrawable.OVAL
                setStroke(dp(3), Color.parseColor("#FFFFFFFF"))
            }
            elevation = dp(14).toFloat()
        }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_bubble_drop)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = (sizePx * 0.16f).toInt().coerceAtLeast(dp(8))
            setPadding(pad, pad, pad, pad)
        }
        bubble.addView(icon, FrameLayout.LayoutParams(sizePx, sizePx))
        bubbleView = bubble
        bubbleIcon = icon

        // Expanded Liquid Glass quick control card
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(Color.parseColor("#F00B1220"))
                setStroke(dp(1), Color.parseColor("#6638BDF8"))
            }
            elevation = dp(14).toFloat()
        }

        val headRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dot = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F59E0B"))
            }
        }
        val title = TextView(this).apply {
            text = "Bubble Share"
            setTextColor(Color.WHITE)
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        }
        headRow.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(7) })
        headRow.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val detail = TextView(this).apply {
            text = "Tap Send or Receive"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 11.5f
            maxLines = 2
            setPadding(0, dp(3), 0, 0)
        }
        val prog = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            visibility = View.GONE
        }

        val btnRow1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val sendBtn = makePillButton("Quick Send", "#2563EB") {
            collapsePanel()
            launchAppDestination(OPEN_BUBBLE_EXTRA)
        }
        val recvBtn = makePillButton("Receive", "#0F766E") {
            collapsePanel()
            launchAppDestination(OPEN_RECEIVE_EXTRA)
        }
        btnRow1.addView(sendBtn, LinearLayout.LayoutParams(0, dp(32), 1f).apply { marginEnd = dp(6) })
        btnRow1.addView(recvBtn, LinearLayout.LayoutParams(0, dp(32), 1f))

        val btnRow2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(6), 0, 0)
        }
        val appBtn = makePillButton("Open App", "#334155") {
            collapsePanel()
            launchAppDestination(OPEN_BUBBLE_EXTRA)
        }
        val hideBtn = makePillButton("Hide", "#7F1D1D") {
            disableAndPersist()
            stopSelfSafely()
        }
        btnRow2.addView(appBtn, LinearLayout.LayoutParams(0, dp(30), 1f).apply { marginEnd = dp(6) })
        btnRow2.addView(hideBtn, LinearLayout.LayoutParams(0, dp(30), 1f))

        panel.addView(headRow)
        panel.addView(detail)
        panel.addView(prog, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(6) })
        panel.addView(btnRow1)
        panel.addView(btnRow2)

        panelView = panel
        statusDot = dot
        statusTitle = title
        statusDetail = detail
        progressBar = prog
        rootContainer = row

        rebuildRowOrder()

        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var startCenterX = 0f
        var moved = false

        bubble.setOnTouchListener { _, event ->
            val lp = bubbleParams ?: return@setOnTouchListener false
            val screenW = resources.displayMetrics.widthPixels
            val screenH = resources.displayMetrics.heightPixels
            val curSize = dp(BubbleSettingsStore.load(this).bubbleSizeDp)

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSnapAnimator()
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = lp.y
                    startCenterX = if (snapSide == "right") (screenW - lp.x - curSize / 2f) else (lp.x + curSize / 2f)
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        moved = true
                        if (isExpanded) collapsePanel()
                    }
                    if (moved) {
                        val absX = (startCenterX + dx - curSize / 2f).toInt().coerceIn(0, (screenW - curSize).coerceAtLeast(0))
                        lp.gravity = Gravity.TOP or Gravity.START
                        lp.x = absX
                        lp.y = (startY + dy.toInt()).coerceIn(dp(28), (screenH - curSize - dp(48)).coerceAtLeast(dp(28)))
                        try { wm.updateViewLayout(row, lp) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!moved) {
                        toggleExpanded()
                    } else {
                        snapToNearestEdge(row, curSize)
                    }
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(row, params)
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
        updateWindowGravityForSide()
        rebuildRowOrder()
        clampBubbleIntoBounds()
    }

    private fun collapsePanel() {
        if (!isExpanded) return
        isExpanded = false
        panelView?.visibility = View.GONE
        clampBubbleIntoBounds()
    }

    private fun snapToNearestEdge(view: View, sizePx: Int) {
        val lp = bubbleParams ?: return
        val wm = windowManager ?: return
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val isLeft = (lp.x + sizePx / 2) < (screenW / 2)
        val targetStartX = if (isLeft) dp(10) else (screenW - sizePx - dp(10)).coerceAtLeast(dp(10))
        snapSide = if (isLeft) "left" else "right"

        val yFrac = (lp.y.toFloat() / screenH.coerceAtLeast(1)).coerceIn(0.08f, 0.84f)
        val cur = BubbleSettingsStore.load(this)
        BubbleSettingsStore.save(this, cur.copy(snapSide = snapSide, bubblePosYFraction = yFrac))

        cancelSnapAnimator()
        snapAnimator = ValueAnimator.ofInt(lp.x, targetStartX).apply {
            duration = if (cur.animationsEnabled) 210L else 0L
            interpolator = DecelerateInterpolator()
            addUpdateListener { va ->
                if (rootContainer == null) {
                    cancel()
                    return@addUpdateListener
                }
                lp.x = va.animatedValue as Int
                try { wm.updateViewLayout(view, lp) } catch (_: Throwable) {}
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (rootContainer == null) return
                    lp.gravity = Gravity.TOP or if (snapSide == "right") Gravity.END else Gravity.START
                    lp.x = dp(10)
                    rebuildRowOrder()
                    try { wm.updateViewLayout(view, lp) } catch (_: Throwable) {}
                }
            })
            start()
        }
    }

    private fun clampBubbleIntoBounds() {
        val lp = bubbleParams ?: return
        val view = rootContainer ?: return
        val wm = windowManager ?: return
        val dm = resources.displayMetrics
        val sizePx = dp(BubbleSettingsStore.load(this).bubbleSizeDp)
        lp.gravity = Gravity.TOP or if (snapSide == "right") Gravity.END else Gravity.START
        lp.x = dp(10)
        lp.y = lp.y.coerceIn(dp(28), (dm.heightPixels - sizePx - dp(48)).coerceAtLeast(dp(28)))
        try { wm.updateViewLayout(view, lp) } catch (_: Throwable) {}
    }

    private fun observeState() {
        serviceScope.launch {
            FloatingBubbleStateBus.snapshot.collect { snap ->
                val connected = !snap.peerName.isNullOrBlank()
                (statusDot?.background as? GradientDrawable)?.setColor(
                    Color.parseColor(if (connected) "#10B981" else "#F59E0B")
                )
                statusTitle?.text = snap.peerName ?: "Bubble Share"
                val speedTxt = if (snap.isTransferring && snap.speedBytesPerSec > 0L) {
                    " • ${FileTransferViewModel.formatSpeed(snap.speedBytesPerSec)}"
                } else ""
                statusDetail?.text = if (snap.isTransferring) {
                    "${snap.activeFileName.ifBlank { "Transferring" }} (${snap.progressPct}%)$speedTxt"
                } else {
                    snap.statusLine
                }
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
        cancelSnapAnimator()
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
            .setContentText("Tap bubble to expand Quick Send & Receive controls")
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop Bubble", stopPi)
            .build()
    }

    companion object {
        const val OPEN_BUBBLE_EXTRA = "open_bubble_share"
        const val OPEN_RECEIVE_EXTRA = "open_quick_receive"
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
