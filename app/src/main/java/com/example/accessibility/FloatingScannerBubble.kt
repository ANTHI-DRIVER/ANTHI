package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.MainActivity
import com.example.R
import com.example.voice.VoiceAnnouncer
import kotlin.math.abs

/**
 * Burbuja flotante compacta y arrastrable para controlar el escaneo y la voz TTS
 * directamente sobre la pantalla de inDriver.
 */
class FloatingScannerBubble(private val service: AccessibilityService) {

  private var overlayRoot: View? = null
  private var iconFrame: FrameLayout? = null
  private var quickBar: LinearLayout? = null
  private var statusChip: TextView? = null
  private var toggleScanBtn: TextView? = null
  private var toggleVoiceBtn: TextView? = null
  private var isBubbleExpanded = false

  fun attach() {
    if (overlayRoot != null) return
    val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
    val density = service.resources.displayMetrics.density
    fun dp(value: Int): Int = (value * density).toInt()

    val params =
      WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
          WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
      ).apply {
        gravity = Gravity.TOP or Gravity.END
        x = dp(12)
        y = dp(140)
      }

    val rootRow =
      LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    val miniBar =
      LinearLayout(service).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(6), dp(10), dp(6))
        visibility = View.GONE
        background =
          GradientDrawable().apply {
            setColor(Color.parseColor("#EC0B0F14"))
            cornerRadius = dp(24).toFloat()
            setStroke(dp(1), Color.parseColor("#334155"))
          }
        layoutParams =
          LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
          ).apply { marginEnd = dp(8) }
      }
    quickBar = miniBar

    val statusText =
      TextView(service).apply {
        text = "PAUSA"
        textSize = 11f
        setPadding(0, 0, dp(8), 0)
        setTextColor(Color.parseColor("#E2E8F0"))
      }
    statusChip = statusText

    val scanBtn =
      TextView(service).apply {
        text = "INICIAR"
        textSize = 12f
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setTextColor(Color.parseColor("#00E676"))
        setOnClickListener {
          val next = !ScannerRuntimeBus.telemetry.value.scannerEnabled
          ScannerRuntimeBus.setScannerEnabled(next)
          if (next) VoiceAnnouncer.announceScanResumed()
        }
      }
    toggleScanBtn = scanBtn

    val voiceBtn =
      TextView(service).apply {
        text = if (VoiceAnnouncer.voiceEnabled.value) "VOZ ON" else "VOZ OFF"
        textSize = 12f
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setTextColor(
          if (VoiceAnnouncer.voiceEnabled.value) Color.parseColor("#00E676")
          else Color.parseColor("#94A3B8")
        )
        setOnClickListener {
          val next = !VoiceAnnouncer.voiceEnabled.value
          ScannerRuntimeBus.toggleVoiceFromBubble(service.applicationContext, next)
        }
      }
    toggleVoiceBtn = voiceBtn

    val openBtn =
      TextView(service).apply {
        text = "PANEL"
        textSize = 11f
        setPadding(dp(6), dp(4), dp(2), dp(4))
        setTextColor(Color.parseColor("#FFB300"))
        setOnClickListener {
          val intent =
            Intent(service, MainActivity::class.java).apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
          service.startActivity(intent)
        }
      }

    miniBar.addView(statusText)
    miniBar.addView(scanBtn)
    miniBar.addView(voiceBtn)
    miniBar.addView(openBtn)

    val iconSize = dp(52)
    val iconContainer =
      FrameLayout(service).apply {
        layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
        setPadding(dp(3), dp(3), dp(3), dp(3))
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#FF0B1218"))
            setStroke(dp(2), Color.parseColor("#64748B"))
          }
        elevation = dp(6).toFloat()
        contentDescription = "Botón flotante RutaPilot"
      }
    iconFrame = iconContainer

    val appIconView =
      ImageView(service).apply {
        setImageResource(R.mipmap.ic_launcher_round)
        scaleType = ImageView.ScaleType.CENTER_CROP
        layoutParams =
          FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
          )
        clipToOutline = true
        outlineProvider = ViewOutlineProvider.BACKGROUND
        background =
          GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
          }
      }
    iconContainer.addView(appIconView)

    rootRow.addView(miniBar)
    rootRow.addView(iconContainer)

    val touchSlop = ViewConfiguration.get(service).scaledTouchSlop
    var initialX = 0
    var initialY = 0
    var touchX = 0f
    var touchY = 0f
    var isDragging = false

    iconContainer.setOnTouchListener { _, event ->
      when (event.action) {
        MotionEvent.ACTION_DOWN -> {
          initialX = params.x
          initialY = params.y
          touchX = event.rawX
          touchY = event.rawY
          isDragging = false
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - touchX
          val dy = event.rawY - touchY
          if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
            isDragging = true
            params.x = (initialX - dx.toInt()).coerceAtLeast(0)
            params.y = (initialY + dy.toInt()).coerceAtLeast(0)
            wm.updateViewLayout(rootRow, params)
          }
          true
        }
        MotionEvent.ACTION_UP -> {
          if (!isDragging) {
            isBubbleExpanded = !isBubbleExpanded
            quickBar?.visibility = if (isBubbleExpanded) View.VISIBLE else View.GONE
            wm.updateViewLayout(rootRow, params)
          }
          true
        }
        else -> false
      }
    }

    try {
      wm.addView(rootRow, params)
      overlayRoot = rootRow
    } catch (e: Exception) {
      Log.w(TAG, "Unable to attach accessibility overlay: ${e.message}")
    }
  }

  fun updateUi(state: RuntimeTelemetry) {
    val root = overlayRoot ?: return
    root.visibility = if (state.bubbleVisible) View.VISIBLE else View.GONE
    val ringColor =
      when {
        state.zoneAlert != null -> Color.parseColor("#FF4757")
        state.lockoutRemainingMs > 0 -> Color.parseColor("#FFB300")
        state.scannerEnabled -> Color.parseColor("#00E676")
        else -> Color.parseColor("#64748B")
      }
    (iconFrame?.background as? GradientDrawable)?.setStroke(
      (2 * service.resources.displayMetrics.density).toInt(),
      ringColor,
    )
    statusChip?.text =
      when {
        state.lockoutRemainingMs > 0 -> "${(state.lockoutRemainingMs + 999) / 1000}s"
        state.zoneAlert != null -> "ZONA!"
        state.scannerEnabled -> "ACTIVO"
        else -> "PAUSA"
      }
    statusChip?.setTextColor(ringColor)
    toggleScanBtn?.text = if (state.scannerEnabled) "DETENER" else "INICIAR"
    toggleScanBtn?.setTextColor(
      if (state.scannerEnabled) Color.parseColor("#FF4757") else Color.parseColor("#00E676")
    )
  }

  fun updateVoiceEnabled(enabled: Boolean) {
    toggleVoiceBtn?.text = if (enabled) "VOZ ON" else "VOZ OFF"
    toggleVoiceBtn?.setTextColor(
      if (enabled) Color.parseColor("#00E676") else Color.parseColor("#94A3B8")
    )
  }

  fun detach() {
    val root = overlayRoot ?: return
    try {
      val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
      wm?.removeView(root)
    } catch (_: Exception) {}
    overlayRoot = null
  }

  companion object {
    private const val TAG = "FloatingScannerBubble"
  }
}
