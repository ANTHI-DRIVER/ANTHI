package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Servicio de Accesibilidad dedicado 100% a inDriver:
 * - Escanea la sábana y tarjetas de oferta sin bloqueo.
 * - Detecta "NO DISPONIBLE" y activa bloqueo de 30000 ms.
 * - Calcula distancia unificada en metros y $/km.
 * - Ejecuta espera de detalle (500 ms), clic/toque físico por coordenadas y flujo completo de contraoferta.
 * - Solo anuncia por voz cuando la siguiente actualización de pantalla confirma aceptación o envío.
 * - Detecta fin y calificación de viaje para reanudar automáticamente el escaneo.
 * - Muestra burbuja flotante compacta y arrastrable con el ícono de la app + acceso rápido a escaneo y voz.
 */
class InDriverAccessibilityService : AccessibilityService() {

  private sealed interface PendingActionVerification {
    val offerKey: String
    val openedDetailFromList: Boolean
    val createdAtMs: Long

    data class Accept(
      val decision: OfferDecision.AcceptFast,
      override val offerKey: String,
      override val openedDetailFromList: Boolean,
      override val createdAtMs: Long,
    ) : PendingActionVerification

    data class CounterOffer(
      val decision: OfferDecision.SendCounterOffer,
      override val offerKey: String,
      override val openedDetailFromList: Boolean,
      override val createdAtMs: Long,
    ) : PendingActionVerification
  }

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private var overlayRoot: View? = null
  private var iconFrame: FrameLayout? = null
  private var quickBar: LinearLayout? = null
  private var statusChip: TextView? = null
  private var toggleScanBtn: TextView? = null
  private var toggleVoiceBtn: TextView? = null
  private var isBubbleExpanded = false
  private var uiJob: Job? = null
  private var actionJob: Job? = null

  private val skippedOfferUntilMs = ConcurrentHashMap<String, Long>()
  @Volatile private var isExecutingAction = false
  @Volatile private var pendingVerification: PendingActionVerification? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    VoiceAnnouncer.init(applicationContext)
    ScannerRuntimeBus.setAccessibilityConnected(true)
    attachFloatingBubble()
    uiJob =
      serviceScope.launch {
        launch {
          ScannerRuntimeBus.telemetry.collectLatest { state ->
            if (!state.scannerEnabled) {
              actionJob?.cancel()
              isExecutingAction = false
              pendingVerification = null
            }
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
      pendingVerification = null
      isExecutingAction = false
      actionJob?.cancel()
      clickActionNodeByTextSync(root, listOf("listo", "enviar", "calificar", "omitir", "volver"))
      ScannerRuntimeBus.onRideCompletedAndRated()
      return
    }

    if (!ScannerRuntimeBus.telemetry.value.scannerEnabled) {
      pendingVerification = null
      isExecutingAction = false
      actionJob?.cancel()
      return
    }

    // 2. Detectar "NO DISPONIBLE" primero para cancelar cualquier confirmación/voz pendiente
    if (containsNotAvailable(joinedLower)) {
      pendingVerification = null
      isExecutingAction = false
      actionJob?.cancel()
      ScannerRuntimeBus.onNotAvailableDetected()
      return
    }

    // 3. Verificar en la actualización de ventana si la acción previa realmente se confirmó
    if (pendingVerification != null) {
      if (verifyPendingActionOnScreen(root, joinedLower)) {
        return
      }
      // Mientras esperamos confirmación dentro de la ventana de verificación, no lanzar otro clic
      if (pendingVerification != null) return
    }

    // Evitar solapar secuencias de clic / espera de 500 ms
    if (isExecutingAction || actionJob?.isActive == true) return

    // 4. Escanear tarjetas individuales de la sábana o la tarjeta de detalle abierta
    val candidateNodes = findCandidateCardNodes(root)
    for (cardNode in candidateNodes) {
      val cardTexts = mutableListOf<String>()
      collectVisibleTexts(cardNode, cardTexts)
      val parsedCard = parseOfferFromTexts(cardTexts) ?: continue
      val offerKey = buildOfferKey(parsedCard)
      if (isOfferTemporarilySkipped(offerKey)) continue
      val decision =
        ScannerRuntimeBus.evaluateAndRecord(parsedCard, fromAccessibility = true) ?: continue
      when (decision) {
        is OfferDecision.AcceptFast,
        is OfferDecision.SendCounterOffer -> {
          val cardBounds = Rect().also { cardNode.getBoundsInScreen(it) }
          val alreadyOnDetail = hasDetailActionControls(root)
          launchDecisionSequence(
            decision = decision,
            offerKey = offerKey,
            alreadyOnDetail = alreadyOnDetail,
            cardToOpen = if (alreadyOnDetail) null else cardNode,
            cardFallbackBounds = cardBounds,
          )
          return
        }
        is OfferDecision.Reject -> markOfferSkipped(offerKey, REJECTED_OFFER_COOLDOWN_MS)
      }
    }

    // Fallback: pantalla de oferta abierta directamente
    val parsedOffer = parseOfferFromTexts(allTexts) ?: return
    val offerKey = buildOfferKey(parsedOffer)
    if (isOfferTemporarilySkipped(offerKey)) return
    val decision = ScannerRuntimeBus.evaluateAndRecord(parsedOffer, fromAccessibility = true) ?: return
    when (decision) {
      is OfferDecision.AcceptFast,
      is OfferDecision.SendCounterOffer -> {
        val alreadyOnDetail = hasDetailActionControls(root)
        launchDecisionSequence(
          decision = decision,
          offerKey = offerKey,
          alreadyOnDetail = alreadyOnDetail,
          cardToOpen = null,
          cardFallbackBounds = Rect(),
        )
      }
      is OfferDecision.Reject -> markOfferSkipped(offerKey, REJECTED_OFFER_COOLDOWN_MS)
    }
  }

  private fun launchDecisionSequence(
    decision: OfferDecision,
    offerKey: String,
    alreadyOnDetail: Boolean,
    cardToOpen: AccessibilityNodeInfo?,
    cardFallbackBounds: Rect,
  ) {
    actionJob?.cancel()
    isExecutingAction = true
    actionJob =
      serviceScope.launch {
        var openedDetailFromList = false
        try {
          if (!alreadyOnDetail) {
            val opened =
              when {
                cardToOpen != null -> clickOrTapNode(cardToOpen)
                !cardFallbackBounds.isEmpty ->
                  dispatchTapAndAwait(
                    cardFallbackBounds.centerX().toFloat(),
                    cardFallbackBounds.centerY().toFloat(),
                  )
                else -> false
              }
            if (opened) {
              openedDetailFromList = true
              delay(DETAIL_LOAD_DELAY_MS)
            }
          }

          val currentRoot = rootInActiveWindow ?: return@launch
          if (checkAndHandleNotAvailable(currentRoot)) return@launch

          when (decision) {
            is OfferDecision.AcceptFast ->
              executeAcceptFlow(currentRoot, decision, offerKey, openedDetailFromList)
            is OfferDecision.SendCounterOffer ->
              executeCounterOfferFlow(currentRoot, decision, offerKey, openedDetailFromList)
            is OfferDecision.Reject -> Unit
          }
        } finally {
          isExecutingAction = false
          actionJob = null
        }
      }
  }

  private suspend fun executeAcceptFlow(
    detailRoot: AccessibilityNodeInfo,
    decision: OfferDecision.AcceptFast,
    offerKey: String,
    openedDetailFromList: Boolean,
  ) {
    var workingRoot = detailRoot
    var acceptNode =
      findActionNodeByKeywords(workingRoot, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS)
    if (acceptNode == null) {
      delay(220L)
      workingRoot = rootInActiveWindow ?: return
      if (checkAndHandleNotAvailable(workingRoot)) return
      acceptNode =
        findActionNodeByKeywords(workingRoot, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS)
    }
    if (acceptNode == null || !clickOrTapNode(acceptNode)) {
      val latestRoot = rootInActiveWindow ?: workingRoot
      if (!checkAndHandleNotAvailable(latestRoot)) {
        dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
      }
      return
    }

    pendingVerification =
      PendingActionVerification.Accept(
        decision = decision,
        offerKey = offerKey,
        openedDetailFromList = openedDetailFromList,
        createdAtMs = System.currentTimeMillis(),
      )
    scheduleVerificationSafetyCheck(pendingVerification!!)
  }

  private suspend fun executeCounterOfferFlow(
    initialRoot: AccessibilityNodeInfo,
    decision: OfferDecision.SendCounterOffer,
    offerKey: String,
    openedDetailFromList: Boolean,
  ) {
    var workingRoot = initialRoot
    var editField = findEditableEditText(workingRoot)

    // 1. Abrir el control de contraoferta si el campo numérico aún no está visible
    if (editField == null) {
      val editTrigger = findPriceEditTrigger(workingRoot)
      if (editTrigger == null || !clickOrTapNode(editTrigger)) {
        val latestRoot = rootInActiveWindow ?: workingRoot
        if (!checkAndHandleNotAvailable(latestRoot)) {
          dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
        }
        return
      }
      delay(COUNTER_INPUT_DELAY_MS)
      workingRoot = rootInActiveWindow ?: return
      if (checkAndHandleNotAvailable(workingRoot)) return
      editField = findEditableEditText(workingRoot)
    }

    // Si no abrió el campo de monto, descartar de inmediato sin bucle ni bloqueo
    if (editField == null) {
      dismissOrRejectOffer(workingRoot, offerKey, openedDetailFromList)
      return
    }

    // 2. Enfocar, ingresar el valor estipulado y verificar que sea visible y coincida exactamente
    clickOrTapNode(editField)
    editField.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    delay(80L)

    workingRoot = rootInActiveWindow ?: workingRoot
    if (checkAndHandleNotAvailable(workingRoot)) return
    val activeEdit = findEditableEditText(workingRoot) ?: editField
    val targetFareText = decision.counterFare.toString()
    val injected = setTextOrPaste(activeEdit, targetFareText)
    delay(120L)

    val verifyRoot = rootInActiveWindow ?: workingRoot
    if (checkAndHandleNotAvailable(verifyRoot)) return
    if (!injected || !verifyCounterAmountVisible(verifyRoot, targetFareText)) {
      dismissOrRejectOffer(verifyRoot, offerKey, openedDetailFromList)
      return
    }

    // 3. Buscar y pulsar el botón de enviar oferta; si falla, descartar de inmediato
    val submitNode =
      findActionNodeByKeywords(verifyRoot, COUNTER_SUBMIT_KEYWORDS, EXCLUDED_ACTION_KEYWORDS)
        ?: findActionNodeByKeywords(
          verifyRoot,
          listOf(targetFareText, "ofrecer"),
          EXCLUDED_ACTION_KEYWORDS,
        )
    if (submitNode == null || !clickOrTapNode(submitNode)) {
      val latestRoot = rootInActiveWindow ?: verifyRoot
      if (!checkAndHandleNotAvailable(latestRoot)) {
        dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
      }
      return
    }

    pendingVerification =
      PendingActionVerification.CounterOffer(
        decision = decision,
        offerKey = offerKey,
        openedDetailFromList = openedDetailFromList,
        createdAtMs = System.currentTimeMillis(),
      )
    scheduleVerificationSafetyCheck(pendingVerification!!)
  }

  private fun verifyCounterAmountVisible(root: AccessibilityNodeInfo, expectedDigits: String): Boolean {
    val editNode = findEditableEditText(root) ?: return false
    if (!editNode.isVisibleToUser) return false
    val currentDigits = editNode.text?.toString()?.filter { it.isDigit() } ?: ""
    return currentDigits == expectedDigits
  }

  private fun checkAndHandleNotAvailable(root: AccessibilityNodeInfo): Boolean {
    val texts = mutableListOf<String>()
    collectVisibleTexts(root, texts)
    if (containsNotAvailable(texts.joinToString(" | ").lowercase())) {
      pendingVerification = null
      ScannerRuntimeBus.onNotAvailableDetected()
      return true
    }
    return false
  }

  private fun buildOfferKey(offer: RideOfferInput): String =
    "${offer.pickupAddress.trim().lowercase()}|${offer.destinationAddress.trim().lowercase()}|${offer.pickupRaw}|${offer.tripRaw}|${offer.fare}"

  private fun isOfferTemporarilySkipped(offerKey: String): Boolean {
    val now = System.currentTimeMillis()
    val until = skippedOfferUntilMs[offerKey] ?: return false
    if (now >= until) {
      skippedOfferUntilMs.remove(offerKey)
      return false
    }
    return true
  }

  private fun markOfferSkipped(offerKey: String, cooldownMs: Long) {
    val now = System.currentTimeMillis()
    skippedOfferUntilMs[offerKey] = now + cooldownMs
    if (skippedOfferUntilMs.size > 64) {
      skippedOfferUntilMs.entries.removeIf { it.value <= now }
    }
  }

  private fun isMainRequestListScreen(root: AccessibilityNodeInfo): Boolean {
    if (findCandidateCardNodes(root).isNotEmpty()) return true
    val texts = mutableListOf<String>()
    collectVisibleTexts(root, texts)
    val joined = texts.joinToString(" | ").lowercase()
    return joined.contains("pulse nuevamente") || joined.contains("presiona de nuevo")
  }

  private suspend fun dismissOrRejectOffer(
    root: AccessibilityNodeInfo,
    offerKey: String,
    allowNavigateBackFromDetail: Boolean,
  ) {
    markOfferSkipped(offerKey, DISMISSED_OFFER_COOLDOWN_MS)
    pendingVerification = null
    if (checkAndHandleNotAvailable(root)) return

    val onMainList = isMainRequestListScreen(root)
    val keywords = if (onMainList) LIST_CARD_SKIP_KEYWORDS else DETAIL_DISMISS_KEYWORDS
    val rejectNode = findActionNodeByKeywords(root, keywords, emptyList())
    val dismissed = if (rejectNode != null) clickOrTapNode(rejectNode) else false

    // Nunca enviar GLOBAL_ACTION_BACK en la pantalla principal de solicitudes (evita aviso de salida)
    if (!dismissed && allowNavigateBackFromDetail && !onMainList) {
      performGlobalAction(GLOBAL_ACTION_BACK)
    }
  }

  private fun scheduleVerificationSafetyCheck(expectedPending: PendingActionVerification) {
    serviceScope.launch {
      try {
        delay(380L)
        if (pendingVerification !== expectedPending) return@launch
        val root = rootInActiveWindow ?: return@launch
        if (checkAndHandleNotAvailable(root)) return@launch
        val allTexts = mutableListOf<String>()
        collectVisibleTexts(root, allTexts)
        if (verifyPendingActionOnScreen(root, allTexts.joinToString(" | ").lowercase(), expectedPending)) {
          return@launch
        }

        // Segunda comprobación breve; si sigue sin confirmarse, rechazar/descartar sin bloquear la cesta
        delay(800L)
        if (pendingVerification !== expectedPending) return@launch
        val latestRoot = rootInActiveWindow ?: return@launch
        if (checkAndHandleNotAvailable(latestRoot)) return@launch
        val latestTexts = mutableListOf<String>()
        collectVisibleTexts(latestRoot, latestTexts)
        if (!verifyPendingActionOnScreen(latestRoot, latestTexts.joinToString(" | ").lowercase(), expectedPending)) {
          dismissOrRejectOffer(
            latestRoot,
            expectedPending.offerKey,
            expectedPending.openedDetailFromList,
          )
        }
      } finally {
        if (pendingVerification === expectedPending) {
          pendingVerification = null
        }
        if (actionJob == null) {
          isExecutingAction = false
        }
      }
    }
  }

  private fun verifyPendingActionOnScreen(
    root: AccessibilityNodeInfo,
    joinedLower: String,
    currentPending: PendingActionVerification? = pendingVerification,
  ): Boolean {
    val pending = currentPending ?: return false
    val elapsed = System.currentTimeMillis() - pending.createdAtMs
    if (elapsed > VERIFICATION_TIMEOUT_MS) {
      pendingVerification = null
      return false
    }

    return when (pending) {
      is PendingActionVerification.Accept -> {
        val acceptBtnStillVisible =
          findActionNodeByKeywords(root, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null
        val acceptedStateVisible = ACCEPTED_STATE_KEYWORDS.any { joinedLower.contains(it) }
        if (acceptedStateVisible || !acceptBtnStillVisible) {
          pendingVerification = null
          ScannerRuntimeBus.confirmServiceTaken(pending.decision)
          true
        } else {
          false
        }
      }

      is PendingActionVerification.CounterOffer -> {
        val counterSentVisible = COUNTER_SENT_KEYWORDS.any { joinedLower.contains(it) }
        val submitStillVisible =
          findActionNodeByKeywords(root, COUNTER_SUBMIT_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null
        val editStillVisible = findEditableEditText(root) != null
        if (counterSentVisible || (!submitStillVisible && !editStillVisible)) {
          pendingVerification = null
          ScannerRuntimeBus.confirmCounterOfferSent(pending.decision)
          true
        } else {
          false
        }
      }
    }
  }

  private fun containsNotAvailable(joinedLower: String): Boolean =
    joinedLower.contains("no disponible") ||
      joinedLower.contains("ya no está disponible") ||
      joinedLower.contains("oferta tomada") ||
      joinedLower.contains("tomado por otro") ||
      joinedLower.contains("ya fue tomado")

  private fun hasDetailActionControls(root: AccessibilityNodeInfo): Boolean {
    if (findActionNodeByKeywords(root, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null) {
      return true
    }
    if (findEditableEditText(root) != null) return true
    if (findActionNodeByKeywords(root, EDIT_PRICE_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null) {
      return true
    }
    return findActionNodeByKeywords(root, COUNTER_SUBMIT_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null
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

  private suspend fun clickOrTapNode(node: AccessibilityNodeInfo): Boolean {
    var clickable: AccessibilityNodeInfo? = node
    while (clickable != null && !clickable.isClickable) {
      clickable = clickable.parent
    }
    if (clickable != null && clickable.isClickable) {
      if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
        return true
      }
    }
    val rect = Rect()
    node.getBoundsInScreen(rect)
    if (rect.isEmpty && clickable != null) {
      clickable.getBoundsInScreen(rect)
    }
    if (rect.isEmpty) return false
    return dispatchTapAndAwait(rect.centerX().toFloat(), rect.centerY().toFloat())
  }

  private suspend fun dispatchTapAndAwait(x: Float, y: Float): Boolean {
    if (x < 0f || y < 0f) return false
    val path = Path().apply { moveTo(x, y) }
    val gesture =
      GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0L, 25L))
        .build()
    return withTimeoutOrNull(450L) {
      suspendCancellableCoroutine { cont ->
        val dispatched =
          dispatchGesture(
            gesture,
            object : GestureResultCallback() {
              override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
              }

              override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
              }
            },
            null,
          )
        if (!dispatched && cont.isActive) {
          cont.resume(false)
        }
      }
    } ?: false
  }

  override fun onInterrupt() {
    Log.w(TAG, "Accessibility service interrupted")
  }

  override fun onDestroy() {
    super.onDestroy()
    pendingVerification = null
    isExecutingAction = false
    actionJob?.cancel()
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

  private fun nodeLabelCombined(node: AccessibilityNodeInfo): String {
    val t = node.text?.toString() ?: ""
    val cd = node.contentDescription?.toString() ?: ""
    val id = node.viewIdResourceName ?: ""
    return "$t $cd $id".lowercase()
  }

  private fun hasClickableAncestor(node: AccessibilityNodeInfo, maxDepth: Int = 4): Boolean {
    var curr: AccessibilityNodeInfo? = node
    var depth = 0
    while (curr != null && depth <= maxDepth) {
      if (curr.isClickable) return true
      curr = curr.parent
      depth++
    }
    return false
  }

  private fun findActionNodeByKeywords(
    root: AccessibilityNodeInfo,
    keywords: List<String>,
    excluded: List<String>,
  ): AccessibilityNodeInfo? {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val visibleLabel =
        "${node.text?.toString() ?: ""} ${node.contentDescription?.toString() ?: ""}".lowercase().trim()
      val idLower = (node.viewIdResourceName ?: "").lowercase()
      val combined = "$visibleLabel $idLower"
      if (
        combined.isNotBlank() &&
          keywords.any { visibleLabel.contains(it) || idLower.contains(it) } &&
          excluded.none { visibleLabel.contains(it) } &&
          hasClickableAncestor(node)
      ) {
        return node
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return null
  }

  private fun findPriceEditTrigger(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    // 1. Búsqueda por texto, descripción o resourceId (lápiz, flecha, editar tarifa, contraoferta)
    val byKeyword = findActionNodeByKeywords(root, EDIT_PRICE_KEYWORDS, EXCLUDED_ACTION_KEYWORDS)
    if (byKeyword != null) return byKeyword

    // 2. Respaldo geométrico: ícono clicable (ImageView/ImageButton) junto al texto del precio ($)
    val fareRect = findFareTextBounds(root) ?: return null
    var bestNode: AccessibilityNodeInfo? = null
    var bestScore = Int.MAX_VALUE
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      val label = nodeLabelCombined(node)
      val isIconOrSmallBtn =
        (cls.contains("ImageView") || cls.contains("ImageButton") || cls.contains("Button")) &&
          node.isClickable &&
          EXCLUDED_ACTION_KEYWORDS.none { label.contains(it) } &&
          ACCEPT_BUTTON_KEYWORDS.none { label.contains(it) }
      if (isIconOrSmallBtn) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.width() <= 280 && rect.height() <= 220) {
          val dy = abs(rect.centerY() - fareRect.centerY())
          if (dy <= 140) {
            val dx = abs(rect.centerX() - fareRect.centerX())
            val score = dy * 2 + dx
            if (score < bestScore) {
              bestScore = score
              bestNode = node
            }
          }
        }
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return bestNode
  }

  private fun findFareTextBounds(root: AccessibilityNodeInfo): Rect? {
    val fareRegex = Regex("""\$\s*[\d.,]{3,}""")
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val text = node.text?.toString() ?: ""
      if (fareRegex.containsMatchIn(text)) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty) return rect
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return null
  }

  private fun findEditableEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var firstEditable: AccessibilityNodeInfo? = null
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      if (node.isEditable || cls.contains("EditText")) {
        if (node.isFocused) return node
        if (firstEditable == null) firstEditable = node
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return firstEditable
  }

  private fun setTextOrPaste(editNode: AccessibilityNodeInfo, targetText: String): Boolean {
    val setArgs =
      Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, targetText)
      }
    val setOk = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
    if (setOk) return true

    // Fallback: copiar al portapapeles, seleccionar todo y pegar en el EditText enfocado
    return try {
      val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
      clipboard?.setPrimaryClip(ClipData.newPlainText("tarifa", targetText))
      val existingLen = editNode.text?.length ?: 0
      if (existingLen > 0) {
        val selArgs =
          Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existingLen)
          }
        editNode.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
      }
      editNode.performAction(AccessibilityNodeInfo.ACTION_PASTE)
    } catch (_: Exception) {
      false
    }
  }

  private fun clickActionNodeByTextSync(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
    val node = findActionNodeByKeywords(root, keywords, emptyList()) ?: return false
    var target: AccessibilityNodeInfo? = node
    while (target != null && !target.isClickable) {
      target = target.parent
    }
    if (target != null && target.isClickable && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
      return true
    }
    val rect = Rect()
    node.getBoundsInScreen(rect)
    if (rect.isEmpty) return false
    val path = Path().apply { moveTo(rect.centerX().toFloat(), rect.centerY().toFloat()) }
    val gesture =
      GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0L, 20L))
        .build()
    return dispatchGesture(gesture, null, null)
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
    private const val DETAIL_LOAD_DELAY_MS = 500L
    private const val COUNTER_INPUT_DELAY_MS = 500L
    private const val VERIFICATION_TIMEOUT_MS = 5500L
    private const val REJECTED_OFFER_COOLDOWN_MS = 10_000L
    private const val DISMISSED_OFFER_COOLDOWN_MS = 15_000L

    private val ACCEPT_BUTTON_KEYWORDS = listOf("aceptar", "tomar", "confirmar viaje", "confirmar")
    private val EDIT_PRICE_KEYWORDS =
      listOf(
        "editar",
        "edit",
        "lapiz",
        "lápiz",
        "pencil",
        "flecha",
        "arrow",
        "contraoferta",
        "modificar",
        "ajustar",
        "increase",
        "offer_edit",
        "price_edit",
      )
    private val COUNTER_SUBMIT_KEYWORDS =
      listOf("enviar oferta", "enviar contraoferta", "ofrecer", "confirmar", "enviar", "proponer")
    private val EXCLUDED_ACTION_KEYWORDS =
      listOf("cancelar", "rechazar", "omitir", "cerrar", "volver", "atrás", "atras")
    private val LIST_CARD_SKIP_KEYWORDS =
      listOf("rechazar", "omitir", "descartar", "saltar", "ignorar")
    private val DETAIL_DISMISS_KEYWORDS =
      listOf("rechazar", "omitir", "descartar", "cerrar", "cancelar", "volver")
    private val ACCEPTED_STATE_KEYWORDS =
      listOf(
        "en camino",
        "llegué",
        "llegue",
        "recoger",
        "iniciar viaje",
        "ir al punto",
        "solicitud aceptada",
        "viaje aceptado",
        "cancelar viaje",
        "contactar al pasajero",
      )
    private val COUNTER_SENT_KEYWORDS =
      listOf(
        "oferta enviada",
        "contraoferta enviada",
        "esperando respuesta",
        "retirar oferta",
        "tu oferta",
        "propuesta enviada",
      )
  }
}
