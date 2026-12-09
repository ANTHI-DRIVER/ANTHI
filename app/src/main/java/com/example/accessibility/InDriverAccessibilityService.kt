package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.example.MainActivity
import com.example.R
import com.example.domain.OfferDecision
import com.example.domain.RideOfferInput
import com.example.voice.VoiceAnnouncer
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Servicio de Accesibilidad dedicado 100% a inDriver:
 * - Escanea la sábana y tarjetas de oferta sin bloqueo.
 * - Detecta "NO DISPONIBLE" y activa bloqueo de 30000 ms.
 * - Calcula distancia unificada en metros y $/km.
 * - Envía contraoferta automática o dispara clic rápido en milisegundos.
 * - Detecta fin y calificación de viaje para reanudar automáticamente el escaneo.
 * - Muestra burbuja flotante compacta y arrastrable con el ícono de la app + acceso rápido a escaneo y voz.
 */
class InDriverAccessibilityService : AccessibilityService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayRoot: View? = null
  private var iconFrame: FrameLayout? = null
  private var quickBar: LinearLayout? = null
  private var statusChip: TextView? = null
  private var toggleScanBtn: TextView? = null
  private var toggleVoiceBtn: TextView? = null
  private var isBubbleExpanded = false
  private var uiJob: Job? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    VoiceAnnouncer.init(applicationContext)
    ScannerRuntimeBus.setAccessibilityConnected(true)
    attachFloatingBubble()
    uiJob =
      serviceScope.launch {
        launch {
          ScannerRuntimeBus.telemetry.collectLatest { state ->
            updateBubbleUi(state)
          }
        }
        launch {
          VoiceAnnouncer.voiceEnabled.collectLatest { enabled ->
            toggleVoiceBtn?.text = if (enabled) "VOZ ON" else "VOZ OFF"
            toggleVoiceBtn?.setTextColor(
              if (enabled) Color.parseColor("#00E676") else Color.parseColor("#94A3B8")
            )
          }
        }
      }
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null) return
    val root = rootInActiveWindow ?: return
    if (!ScannerRuntimeBus.activeProfile.activated) return

    val allTexts = mutableListOf<String>()
    collectVisibleTexts(root, allTexts)
    val joinedLower = allTexts.joinToString(" | ").lowercase()

    // 1. Detectar fin y calificación de viaje para reanudar automáticamente el escaneo
    if (
      ScannerRuntimeBus.telemetry.value.inActiveRide &&
        (joinedLower.contains("calificar") ||
          joinedLower.contains("califica al pasajero") ||
          joinedLower.contains("viaje finalizado") ||
          joinedLower.contains("volver a solicitudes"))
    ) {
      clickActionNodeByText(root, listOf("listo", "enviar", "calificar", "omitir", "volver"))
      ScannerRuntimeBus.onRideCompletedAndRated()
      return
    }

    if (!ScannerRuntimeBus.telemetry.value.scannerEnabled) return

    // 2. Detectar "NO DISPONIBLE" para activar bloqueo de 30000 ms
    if (
      joinedLower.contains("no disponible") ||
        joinedLower.contains("ya no está disponible") ||
        joinedLower.contains("oferta tomada") ||
        joinedLower.contains("tomado por otro")
    ) {
      ScannerRuntimeBus.onNotAvailableDetected()
      return
    }

    // 3. Escanear tarjetas individuales de la sábana o la tarjeta de detalle abierta
    val candidateNodes = findCandidateCardNodes(root)
    for (cardNode in candidateNodes) {
      val cardTexts = mutableListOf<String>()
      collectVisibleTexts(cardNode, cardTexts)
      val parsedCard = parseOfferFromTexts(cardTexts) ?: continue
      val decision =
        ScannerRuntimeBus.evaluateAndRecord(parsedCard, fromAccessibility = true) ?: continue
      if (executeDecisionOnNode(cardNode, root, decision)) return
    }

    // Fallback: pantalla de oferta abierta directamente
    val parsedOffer = parseOfferFromTexts(allTexts) ?: return
    val decision = ScannerRuntimeBus.evaluateAndRecord(parsedOffer, fromAccessibility = true) ?: return
    executeDecisionOnNode(root, root, decision)
  }

  private fun executeDecisionOnNode(
    targetScope: AccessibilityNodeInfo,
    root: AccessibilityNodeInfo,
    decision: OfferDecision,
  ): Boolean {
    return when (decision) {
      is OfferDecision.AcceptFast -> {
        val clicked =
          clickActionNodeByText(targetScope, listOf("aceptar", "tomar", "confirmar")) ||
            clickActionNodeByText(root, listOf("aceptar", "tomar", "confirmar"))
        if (clicked) {
          true
        } else {
          findAcceptButtonRectAndTap(targetScope) || findAcceptButtonRectAndTap(root)
        }
      }

      is OfferDecision.SendCounterOffer -> {
        val entered =
          fillCounterOfferInput(targetScope, decision.counterFare) ||
            fillCounterOfferInput(root, decision.counterFare)
        if (entered) {
          clickActionNodeByText(root, listOf("ofrecer", "enviar", "contraoferta", "confirmar"))
        } else {
          // En sábana, abrir la tarjeta o seleccionar chip rápido de tarifa
          clickActionNodeByText(targetScope, listOf("${decision.counterFare}", "ofrecer")) ||
            tapNodeCenter(targetScope)
        }
      }

      is OfferDecision.Reject -> false
    }
  }

  private fun findCandidateCardNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
    val cards = mutableListOf<AccessibilityNodeInfo>()
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty() && cards.size < 12) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      if (
        cls.contains("RecyclerView") ||
          cls.contains("ListView") ||
          cls.contains("ScrollView")
      ) {
        for (i in 0 until node.childCount) {
          node.getChild(i)?.let { child ->
            if (child.childCount > 0) cards.add(child)
          }
        }
      } else {
        for (i in 0 until node.childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
    }
    return cards
  }

  private fun tapNodeCenter(node: AccessibilityNodeInfo): Boolean {
    if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
    val rect = Rect()
    node.getBoundsInScreen(rect)
    if (rect.isEmpty) return false
    val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
    val gesture =
      GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0L, 12L))
        .build()
    return dispatchGesture(gesture, null, null)
  }

  override fun onInterrupt() {
    Log.w(TAG, "Accessibility service interrupted")
  }

  override fun onDestroy() {
    super.onDestroy()
    ScannerRuntimeBus.setAccessibilityConnected(false)
    detachFloatingBubble()
    uiJob?.cancel()
    serviceScope.cancel()
  }

  private fun collectVisibleTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
    if (node == null || out.size > 120) return
    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
    for (i in 0 until node.childCount) {
      collectVisibleTexts(node.getChild(i), out)
    }
  }

  private fun parseOfferFromTexts(texts: List<String>): RideOfferInput? {
    val distances = mutableListOf<String>()
    var fare = 0
    var rating = 5.0
    var trips = 20
    val addresses = mutableListOf<String>()
    var hasStops = false
    var note = ""
    var vehicleHint = ""

    val distRegex = Regex("""\b\d+(?:[.,]\d+)?\s*(?:km|mts?|m)\b""", RegexOption.IGNORE_CASE)
    val fareRegex = Regex("""\$\s*([\d.,]{3,})""")
    val ratingRegex = Regex("""\b([1-5][.,]\d{1,2})\b""")
    val tripsRegex = Regex("""\((\d{1,5})\)|\b(\d{1,5})\s*viajes?\b""", RegexOption.IGNORE_CASE)

    for (line in texts) {
      val lower = line.lowercase()
      distRegex.findAll(line).forEach { m -> distances.add(m.value) }
      fareRegex.find(line)?.let { m ->
        val digits = m.groupValues[1].replace(".", "").replace(",", "").toIntOrNull()
        if (digits != null && digits >= 1000) fare = maxOf(fare, digits)
      }
      if (lower.contains("★") || lower.contains("estrella") || lower.contains("(")) {
        ratingRegex.find(line)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
          rating = it
        }
      }
      tripsRegex.find(line)?.let { m ->
        val count = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
        if (count != null) trips = count
      }
      if (lower.contains("parada") || lower.contains("stop")) hasStops = true
      if (lower.contains("nota:") || lower.contains("comentario:") || lower.contains("llevo ")) {
        note = line
      }
      if (lower.contains("moto")) vehicleHint = "moto"
      if (line.length in 6..80 && !line.startsWith("$") && distRegex.find(line) == null) {
        if (!lower.contains("aceptar") && !lower.contains("ofrecer") && !lower.contains("cancelar")) {
          addresses.add(line)
        }
      }
    }

    if (distances.size < 2 || fare <= 0) return null
    return RideOfferInput(
      id = "acc_${distances.first()}_${fare}",
      pickupRaw = distances[0],
      tripRaw = distances[1],
      fare = fare,
      passengerRating = rating,
      passengerTrips = trips,
      pickupAddress = addresses.getOrNull(0) ?: "",
      destinationAddress = addresses.getOrNull(1) ?: "",
      hasStops = hasStops,
      noteText = note,
      vehicleHint = vehicleHint,
    )
  }

  private fun clickActionNodeByText(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val label = (node.text?.toString() ?: node.contentDescription?.toString() ?: "").lowercase()
      if (keywords.any { label.contains(it) }) {
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) {
          target = target.parent
        }
        if (target != null && target.isClickable) {
          return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return false
  }

  private fun fillCounterOfferInput(root: AccessibilityNodeInfo, targetFare: Int): Boolean {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      if (cls.contains("EditText") && node.isEditable) {
        val args = Bundle().apply {
          putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, targetFare.toString())
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return false
  }

  private fun findAcceptButtonRectAndTap(root: AccessibilityNodeInfo): Boolean {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val label = (node.text?.toString() ?: "").lowercase()
      if (label.contains("aceptar") || label.contains("tomar")) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) {
          val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
          val gesture =
            GestureDescription.Builder()
              .addStroke(GestureDescription.StrokeDescription(path, 0L, 18L))
              .build()
          return dispatchGesture(gesture, null, null)
        }
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return false
  }

  private fun attachFloatingBubble() {
    if (overlayRoot != null) return
    val wm = getSystemService(WINDOW_SERVICE) as? WindowManager ?: return
    val density = resources.displayMetrics.density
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
      LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
      }

    // Mini barra colapsable con acceso rápido a estado de escaneo y voz (sin tapar la sábana)
    val miniBar =
      LinearLayout(this).apply {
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
      TextView(this).apply {
        text = "PAUSA"
        textSize = 11f
        setPadding(0, 0, dp(8), 0)
        setTextColor(Color.parseColor("#E2E8F0"))
      }
    statusChip = statusText

    val scanBtn =
      TextView(this).apply {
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
      TextView(this).apply {
        text = if (VoiceAnnouncer.voiceEnabled.value) "VOZ ON" else "VOZ OFF"
        textSize = 12f
        setPadding(dp(6), dp(4), dp(6), dp(4))
        setTextColor(
          if (VoiceAnnouncer.voiceEnabled.value) Color.parseColor("#00E676")
          else Color.parseColor("#94A3B8")
        )
        setOnClickListener {
          VoiceAnnouncer.setVoiceEnabled(!VoiceAnnouncer.voiceEnabled.value)
        }
      }
    toggleVoiceBtn = voiceBtn

    val openBtn =
      TextView(this).apply {
        text = "PANEL"
        textSize = 11f
        setPadding(dp(6), dp(4), dp(2), dp(4))
        setTextColor(Color.parseColor("#FFB300"))
        setOnClickListener {
          val intent =
            Intent(this@InDriverAccessibilityService, MainActivity::class.java).apply {
              addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
          startActivity(intent)
        }
      }

    miniBar.addView(statusText)
    miniBar.addView(scanBtn)
    miniBar.addView(voiceBtn)
    miniBar.addView(openBtn)

    // Botón flotante compacto con el ícono propio de la app (arrastrable)
    val iconSize = dp(52)
    val iconContainer =
      FrameLayout(this).apply {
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
      ImageView(this).apply {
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

    val touchSlop = ViewConfiguration.get(this).scaledTouchSlop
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

  private fun updateBubbleUi(state: RuntimeTelemetry) {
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
      (2 * resources.displayMetrics.density).toInt(),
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

  private fun detachFloatingBubble() {
    val root = overlayRoot ?: return
    try {
      val wm = getSystemService(WINDOW_SERVICE) as? WindowManager
      wm?.removeView(root)
    } catch (_: Exception) {}
    overlayRoot = null
  }

  companion object {
    private const val TAG = "InDriverAccService"
  }
}
