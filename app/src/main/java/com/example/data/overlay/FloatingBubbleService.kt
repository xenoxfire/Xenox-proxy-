package com.example.data.overlay

import android.animation.ArgbEvaluator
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
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.data.vpn.TunnelStateHolder
import com.example.data.vpn.XenoxVpnService
import com.example.domain.model.TunnelStatus
import com.example.domain.repository.LogRepository
import com.example.domain.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.abs

@AndroidEntryPoint
class FloatingBubbleService : Service() {

    @Inject lateinit var tunnelStateHolder: TunnelStateHolder
    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var logRepository: LogRepository

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var windowManager: WindowManager? = null
    private var rootView: LinearLayout? = null
    private var bubbleBackground: GradientDrawable? = null
    private var stateLabelView: TextView? = null
    private var stateLabelBg: GradientDrawable? = null
    private var currentColor: Int = Color.parseColor("#64748B")
    private var colorAnimator: ValueAnimator? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var longPressRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startAsForeground()

        if (!Settings.canDrawOverlays(this)) {
            logRepository.warn(TAG, "Overlay permission missing; cannot display floating bubble.")
            scope.launch { settingsRepository.setFloatingBubbleEnabled(false) }
            stopSelf()
            return
        }

        windowManager = getSystemService(WindowManager::class.java)
        scope.launch {
            val settings = settingsRepository.getSettings()
            createBubble(settings.bubbleX, settings.bubbleY)
            observeTunnelState()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_HIDE) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        colorAnimator?.cancel()
        cancelLongPress()
        removeBubble()
        scope.cancel()
        super.onDestroy()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createBubble(savedX: Int, savedY: Int) {
        if (rootView != null) return
        val wm = windowManager ?: return

        val bubbleSizePx = dp(58)
        val initialStatus = tunnelStateHolder.state.value.status
        currentColor = colorForStatus(initialStatus)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            contentDescription = getString(R.string.cd_floating_bubble)
            isClickable = true
            isFocusable = true
        }

        val circle = FrameLayout(this).apply {
            elevation = dp(8).toFloat()
            layoutParams = LinearLayout.LayoutParams(bubbleSizePx, bubbleSizePx)
        }
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(currentColor)
            setStroke(dp(3), Color.parseColor("#E6FFFFFF"))
        }
        circle.background = bg
        bubbleBackground = bg

        val emojiView = TextView(this).apply {
            text = "\uD83D\uDEE1\uFE0F"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        circle.addView(emojiView)
        root.addView(circle)

        val labelBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(10).toFloat()
            setColor(currentColor)
            setStroke(dp(1), Color.parseColor("#CCFFFFFF"))
        }
        stateLabelBg = labelBg

        val label = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = labelBg
            setPadding(dp(7), dp(2), dp(7), dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(-8)
            }
        }
        stateLabelView = label
        root.addView(label)
        applyLabel(initialStatus)

        val metrics = resources.displayMetrics
        val defaultX = metrics.widthPixels - bubbleSizePx - dp(16)
        val defaultY = metrics.heightPixels / 3
        val startX = if (savedX >= 0) savedX.coerceIn(0, (metrics.widthPixels - bubbleSizePx).coerceAtLeast(0)) else defaultX
        val startY = if (savedY >= 0) savedY.coerceIn(0, (metrics.heightPixels - bubbleSizePx - dp(16)).coerceAtLeast(0)) else defaultY

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
        val longPressTimeout = ViewConfiguration.getLongPressTimeout().toLong()
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false
        var longPressed = false

        root.setOnTouchListener { view: View, event: MotionEvent ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    longPressed = false

                    cancelLongPress()
                    val r = Runnable {
                        longPressed = true
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        hideBubbleKeepingProxyState()
                    }
                    longPressRunnable = r
                    mainHandler.postDelayed(r, longPressTimeout)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (!isDragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        isDragging = true
                        cancelLongPress()
                    }
                    if (isDragging && !longPressed) {
                        val maxW = (resources.displayMetrics.widthPixels - bubbleSizePx).coerceAtLeast(0)
                        val maxH = (resources.displayMetrics.heightPixels - bubbleSizePx - dp(16)).coerceAtLeast(0)
                        params.x = (initialX + dx).coerceIn(0, maxW)
                        params.y = (initialY + dy).coerceIn(0, maxH)
                        try {
                            wm.updateViewLayout(view, params)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress()
                    if (longPressed) {
                        true
                    } else if (!isDragging) {
                        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                        onBubbleTapped()
                        true
                    } else {
                        val curX = params.x
                        val curY = params.y
                        scope.launch(Dispatchers.IO) {
                            settingsRepository.setBubblePosition(curX, curY)
                        }
                        true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    cancelLongPress()
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, params)
            rootView = root
            layoutParams = params
            logRepository.info(TAG, "Floating bubble shown.")
        } catch (e: Exception) {
            logRepository.error(TAG, "Failed to attach floating bubble: ${e.message}")
            stopSelf()
        }
    }

    private fun onBubbleTapped() {
        val status = tunnelStateHolder.state.value.status
        // Tapping ON, CONNECTING, or red ERROR turns the proxy fully OFF (clears kill-switch too)
        if (status == TunnelStatus.CONNECTED || status == TunnelStatus.CONNECTING || status == TunnelStatus.ERROR) {
            XenoxVpnService.stop(this)
            return
        }
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent != null) {
            val appIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(MainActivity.EXTRA_REQUEST_VPN_AND_CONNECT, true)
            }
            startActivity(appIntent)
        } else {
            XenoxVpnService.start(this)
        }
    }

    private fun hideBubbleKeepingProxyState() {
        logRepository.info(TAG, "Floating bubble hidden by long press (proxy state unchanged).")
        scope.launch {
            settingsRepository.setFloatingBubbleEnabled(false)
            stopSelf()
        }
    }

    private fun observeTunnelState() {
        scope.launch {
            tunnelStateHolder.state.collectLatest { snapshot ->
                animateToStatus(snapshot.status)
            }
        }
    }

    private fun animateToStatus(status: TunnelStatus) {
        val targetColor = colorForStatus(status)
        applyLabel(status)
        if (targetColor == currentColor) return

        colorAnimator?.cancel()
        val start = currentColor
        colorAnimator = ValueAnimator.ofObject(ArgbEvaluator(), start, targetColor).apply {
            duration = 280L
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                currentColor = c
                bubbleBackground?.setColor(c)
                stateLabelBg?.setColor(c)
                rootView?.invalidate()
            }
            start()
        }
    }

    private fun applyLabel(status: TunnelStatus) {
        val label = stateLabelView ?: return
        when (status) {
            TunnelStatus.CONNECTED -> {
                label.text = "ON"
                label.visibility = View.VISIBLE
            }
            TunnelStatus.ERROR -> {
                label.text = "ERROR"
                label.visibility = View.VISIBLE
            }
            TunnelStatus.CONNECTING, TunnelStatus.DISCONNECTED -> {
                label.visibility = View.GONE
            }
        }
    }

    private fun colorForStatus(status: TunnelStatus): Int = when (status) {
        TunnelStatus.CONNECTED -> Color.parseColor("#10B981") // Green
        TunnelStatus.CONNECTING -> Color.parseColor("#F59E0B") // Yellow
        TunnelStatus.ERROR -> Color.parseColor("#EF4444") // Red
        TunnelStatus.DISCONNECTED -> Color.parseColor("#64748B") // Grey
    }

    private fun cancelLongPress() {
        longPressRunnable?.let { mainHandler.removeCallbacks(it) }
        longPressRunnable = null
    }

    private fun removeBubble() {
        rootView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
        rootView = null
        layoutParams = null
        bubbleBackground = null
        stateLabelView = null
        stateLabelBg = null
    }

    private fun startAsForeground() {
        val openApp = PendingIntent.getActivity(
            this, 20,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_xenox)
            .setContentTitle("Xenox floating button active")
            .setContentText("Tap to toggle proxy • Long-press to hide")
            .setOngoing(true)
            .setContentIntent(openApp)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Floating Button",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    companion object {
        private const val TAG = "Bubble"
        private const val CHANNEL_ID = "xenox_bubble_channel"
        private const val NOTIFICATION_ID = 4102
        const val ACTION_HIDE = "com.example.action.HIDE_BUBBLE"

        fun show(context: Context) {
            if (!Settings.canDrawOverlays(context)) return
            val intent = Intent(context, FloatingBubbleService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (_: Exception) {
            }
        }

        fun hide(context: Context) {
            val intent = Intent(context, FloatingBubbleService::class.java)
            try {
                context.stopService(intent)
            } catch (_: Exception) {
            }
        }
    }
}
