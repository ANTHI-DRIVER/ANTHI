package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.example.data.DeviceIdentifier
import com.example.data.LocalSessionStore
import com.example.domain.OfferDecision
import com.example.voice.VoiceAnnouncer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Orquestador del Servicio de Accesibilidad para inDriver:
 * - Aislado del login/activación (solo opera cuando activeProfile.activated == true).
 * - Coordina escaneo de tarjetas (OfferScreenParser), reglas y TTS (ScannerRuntimeBus),
 *   burbuja flotante (FloatingScannerBubble) y ejecución protegida (OfferActionExecutor).
 */
class InDriverAccessibilityService : AccessibilityService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private lateinit var bubble: FloatingScannerBubble
  private lateinit var executor: OfferActionExecutor
  private var uiJob: Job? = null

  override fun onServiceConnected() {
    super.onServiceConnected()
    VoiceAnnouncer.init(applicationContext)
    if (!ScannerRuntimeBus.activeProfile.activated && LocalSessionStore.isActivated(applicationContext)) {
      val boundId = DeviceIdentifier.getBoundDeviceId(applicationContext)
      val profile = LocalSessionStore.getLocalProfile(applicationContext, boundId)
      val zones = LocalSessionStore.getBlockedZones(applicationContext)
      ScannerRuntimeBus.syncConfig(profile, zones)
    }
    ScannerRuntimeBus.setAccessibilityConnected(true)

    bubble = FloatingScannerBubble(this).also { it.attach() }
    executor = OfferActionExecutor(this, serviceScope)

    uiJob =
      serviceScope.launch {
        launch {
          ScannerRuntimeBus.telemetry.collectLatest { state ->
            if (!state.scannerEnabled) {
              executor.resetAll()
            }
            bubble.updateUi(state)
          }
        }
        launch {
          VoiceAnnouncer.voiceEnabled.collectLatest { enabled ->
            bubble.updateVoiceEnabled(enabled)
          }
        }
      }
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null) return
    val root = rootInActiveWindow ?: return
    if (!ScannerRuntimeBus.activeProfile.activated) return

    val allTexts = mutableListOf<String>()
    OfferScreenParser.collectVisibleTexts(root, allTexts)
    val joinedLower = allTexts.joinToString(" | ").lowercase()

    // 1. Fin y calificación de viaje para reanudar automáticamente el escaneo
    if (
      ScannerRuntimeBus.telemetry.value.inActiveRide &&
        OfferScreenParser.isRideCompletionOrRatingScreen(joinedLower)
    ) {
      executor.resetAll()
      executor.clickActionNodeByTextSync(root, OfferScreenParser.RATING_COMPLETE_KEYWORDS)
      ScannerRuntimeBus.onRideCompletedAndRated()
      return
    }

    if (!ScannerRuntimeBus.telemetry.value.scannerEnabled) {
      executor.resetAll()
      return
    }

    // 2. Prioridad a "NO DISPONIBLE" -> cancelar confirmaciones pendientes y activar bloqueo 30000 ms
    if (OfferScreenParser.containsNotAvailable(joinedLower)) {
      executor.resetAll()
      ScannerRuntimeBus.onNotAvailableDetected()
      return
    }

    // 3. Verificar en ventana si la acción previa se confirmó antes de anunciar TTS
    if (executor.hasPendingVerification()) {
      if (executor.handlePendingVerification(root, joinedLower)) return
      if (executor.hasPendingVerification()) return
    }

    if (executor.isBusy()) return

    // 3B. Si una contraoferta previa fue aceptada por el pasajero, marcar viaje activo para auto-reanudar al calificar
    if (
      !ScannerRuntimeBus.telemetry.value.inActiveRide &&
        !OfferScreenParser.isMainRequestListScreen(root) &&
        OfferScreenParser.hasAcceptedRideConfirmation(joinedLower)
    ) {
      ScannerRuntimeBus.markRideStarted()
      return
    }

    // 4. Escanear tarjetas de la sábana aplicando anti-rebote, descarte rápido y evaluación
    val candidateNodes = OfferScreenParser.findCandidateCardNodes(root)
    if (candidateNodes.isNotEmpty()) {
      for (cardNode in candidateNodes) {
        val cardTexts = mutableListOf<String>()
        OfferScreenParser.collectVisibleTexts(cardNode, cardTexts)
        val parsedCard = OfferScreenParser.parseOfferFromTexts(cardTexts) ?: continue
        val offerKey = OfferScreenParser.buildOfferKey(parsedCard)
        if (executor.isOfferTemporarilySkipped(offerKey)) continue

        val decision =
          ScannerRuntimeBus.evaluateAndRecord(parsedCard, fromAccessibility = true) ?: continue
        when (decision) {
          is OfferDecision.AcceptFast,
          is OfferDecision.SendCounterOffer -> {
            val cardHasControls = OfferScreenParser.hasDetailActionControls(cardNode)
            val alreadyOnDetail =
              cardHasControls ||
                (candidateNodes.size <= 1 && OfferScreenParser.hasDetailActionControls(root))
            val safeTarget =
              if (alreadyOnDetail) null else OfferScreenParser.findSafeCardOpenTarget(cardNode)
            if (!alreadyOnDetail && safeTarget == null) {
              executor.markOfferSkipped(offerKey, OfferScreenParser.REJECTED_OFFER_COOLDOWN_MS)
              continue
            }
            executor.launchDecisionSequence(
              decision = decision,
              offerKey = offerKey,
              alreadyOnDetail = alreadyOnDetail,
              safeCardTarget = safeTarget,
              scopedCardNode = if (cardHasControls) cardNode else null,
            )
            return
          }
          is OfferDecision.Reject -> {
            if (executor.dismissRejectedCardOnList(cardNode, offerKey)) {
              return
            }
          }
        }
      }
      return
    }

    // 5. Vista de detalle abierta directamente (sin lista de tarjetas)
    val parsedOffer = OfferScreenParser.parseOfferFromTexts(allTexts) ?: return
    val offerKey = OfferScreenParser.buildOfferKey(parsedOffer)
    if (executor.isOfferTemporarilySkipped(offerKey)) return

    val decision =
      ScannerRuntimeBus.evaluateAndRecord(parsedOffer, fromAccessibility = true) ?: return
    when (decision) {
      is OfferDecision.AcceptFast,
      is OfferDecision.SendCounterOffer -> {
        val alreadyOnDetail = OfferScreenParser.hasDetailActionControls(root)
        if (!alreadyOnDetail) {
          executor.markOfferSkipped(offerKey, OfferScreenParser.REJECTED_OFFER_COOLDOWN_MS)
          return
        }
        executor.launchDecisionSequence(
          decision = decision,
          offerKey = offerKey,
          alreadyOnDetail = true,
          safeCardTarget = null,
        )
      }
      is OfferDecision.Reject -> executor.dismissRejectedDetail(root, offerKey)
    }
  }

  override fun onInterrupt() {
    Log.w(TAG, "Accessibility service interrupted")
  }

  override fun onDestroy() {
    super.onDestroy()
    if (::executor.isInitialized) executor.resetAll()
    if (::bubble.isInitialized) bubble.detach()
    ScannerRuntimeBus.setAccessibilityConnected(false)
    uiJob?.cancel()
    serviceScope.cancel()
  }

  companion object {
    private const val TAG = "InDriverAccService"
  }
}
