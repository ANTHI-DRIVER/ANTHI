package com.example.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import com.example.domain.OfferDecision
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ejecutor de Decisiones (Aceptar, Contraoferta, Rechazo seguro):
 * - Protege toda ejecución con try / finally para no congelar escaneo ni voz.
 * - En contraoferta verifica que el valor ingresado sea visible y coincida antes de enviar.
 * - Rechaza sin enviar GLOBAL_ACTION_BACK en la sábana principal y aplica anti-rebote por oferta.
 */
class OfferActionExecutor(
  private val service: AccessibilityService,
  private val serviceScope: CoroutineScope,
) {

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

  private val skippedOfferUntilMs = ConcurrentHashMap<String, Long>()
  private var actionJob: Job? = null

  @Volatile private var isExecutingAction = false
  @Volatile private var pendingVerification: PendingActionVerification? = null

  fun isBusy(): Boolean = isExecutingAction || actionJob?.isActive == true

  fun hasPendingVerification(): Boolean = pendingVerification != null

  fun resetAll() {
    pendingVerification = null
    isExecutingAction = false
    actionJob?.cancel()
    actionJob = null
  }

  fun isOfferTemporarilySkipped(offerKey: String): Boolean {
    val now = System.currentTimeMillis()
    val until = skippedOfferUntilMs[offerKey] ?: return false
    if (now >= until) {
      skippedOfferUntilMs.remove(offerKey)
      return false
    }
    return true
  }

  fun markOfferSkipped(offerKey: String, cooldownMs: Long) {
    val now = System.currentTimeMillis()
    skippedOfferUntilMs[offerKey] = now + cooldownMs
    if (skippedOfferUntilMs.size > 64) {
      skippedOfferUntilMs.entries.removeIf { it.value <= now }
    }
  }

  fun handlePendingVerification(root: AccessibilityNodeInfo, joinedLower: String): Boolean {
    val pending = pendingVerification ?: return false
    return verifyPendingActionOnScreen(root, joinedLower, pending)
  }

  fun clickActionNodeByTextSync(root: AccessibilityNodeInfo, keywords: List<String>): Boolean {
    val node = OfferScreenParser.findActionNodeByKeywords(root, keywords, emptyList()) ?: return false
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
    return service.dispatchGesture(gesture, null, null)
  }

  fun launchDecisionSequence(
    decision: OfferDecision,
    offerKey: String,
    alreadyOnDetail: Boolean,
    safeCardTarget: AccessibilityNodeInfo?,
    scopedCardNode: AccessibilityNodeInfo? = null,
  ) {
    actionJob?.cancel()
    isExecutingAction = true
    actionJob =
      serviceScope.launch {
        var openedDetailFromList = false
        try {
          if (!alreadyOnDetail) {
            val opened =
              if (safeCardTarget != null) clickOrTapNode(safeCardTarget) else false
            if (opened) {
              openedDetailFromList = true
              delay(OfferScreenParser.DETAIL_LOAD_DELAY_MS)
            } else {
              val latestRoot = service.rootInActiveWindow
              if (latestRoot == null || !checkAndHandleNotAvailable(latestRoot)) {
                markOfferSkipped(offerKey, OfferScreenParser.DISMISSED_OFFER_COOLDOWN_MS)
              }
              return@launch
            }
          }

          val currentRoot = service.rootInActiveWindow ?: return@launch
          if (checkAndHandleNotAvailable(currentRoot)) return@launch

          when (decision) {
            is OfferDecision.AcceptFast ->
              executeAcceptFlow(
                detailRoot = currentRoot,
                decision = decision,
                offerKey = offerKey,
                openedDetailFromList = openedDetailFromList,
                scopedCardNode = if (openedDetailFromList) null else scopedCardNode,
              )
            is OfferDecision.SendCounterOffer ->
              executeCounterOfferFlow(
                initialRoot = currentRoot,
                decision = decision,
                offerKey = offerKey,
                openedDetailFromList = openedDetailFromList,
                scopedCardNode = if (openedDetailFromList) null else scopedCardNode,
              )
            is OfferDecision.Reject -> Unit
          }
        } finally {
          isExecutingAction = false
          actionJob = null
        }
      }
  }

  fun dismissRejectedCardOnList(cardNode: AccessibilityNodeInfo, offerKey: String): Boolean {
    markOfferSkipped(offerKey, OfferScreenParser.REJECTED_OFFER_COOLDOWN_MS)
    val dismissNode = OfferScreenParser.findCardDismissButton(cardNode) ?: return false
    return clickNodeSync(dismissNode)
  }

  fun dismissRejectedDetail(root: AccessibilityNodeInfo, offerKey: String) {
    markOfferSkipped(offerKey, OfferScreenParser.REJECTED_OFFER_COOLDOWN_MS)
    if (checkAndHandleNotAvailable(root)) return
    if (OfferScreenParser.isMainRequestListScreen(root)) return
    val dismissNode =
      OfferScreenParser.findActionNodeByKeywords(
        root,
        OfferScreenParser.DETAIL_DISMISS_KEYWORDS,
        OfferScreenParser.ACCEPT_BUTTON_KEYWORDS,
      )
    val clicked = if (dismissNode != null) clickNodeSync(dismissNode) else false
    if (!clicked) {
      service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }
  }

  private fun clickNodeSync(node: AccessibilityNodeInfo): Boolean {
    if (OfferScreenParser.isAvatarOrProfileNode(node)) return false
    var target: AccessibilityNodeInfo? = node
    while (target != null && !target.isClickable) {
      target = target.parent
    }
    if (
      target != null &&
        target.isClickable &&
        !OfferScreenParser.isAvatarOrProfileNode(target) &&
        target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    ) {
      return true
    }
    val rect = Rect()
    node.getBoundsInScreen(rect)
    if (rect.isEmpty) return false
    val x = rect.centerX()
    val y = rect.centerY()
    val activeRoot = service.rootInActiveWindow
    if (activeRoot != null && isInsideAnyAvatarBounds(activeRoot, x, y)) {
      return false
    }
    val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
    val gesture =
      GestureDescription.Builder()
        .addStroke(GestureDescription.StrokeDescription(path, 0L, 25L))
        .build()
    return service.dispatchGesture(gesture, null, null)
  }

  private suspend fun executeAcceptFlow(
    detailRoot: AccessibilityNodeInfo,
    decision: OfferDecision.AcceptFast,
    offerKey: String,
    openedDetailFromList: Boolean,
    scopedCardNode: AccessibilityNodeInfo? = null,
  ) {
    var workingRoot = detailRoot
    val initialSearchRoot = scopedCardNode ?: workingRoot
    var acceptNode =
      OfferScreenParser.findActionNodeByKeywords(
        initialSearchRoot,
        OfferScreenParser.ACCEPT_BUTTON_KEYWORDS,
        OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
      )
    if (acceptNode == null && scopedCardNode != null) {
      acceptNode =
        OfferScreenParser.findActionNodeByKeywords(
          workingRoot,
          OfferScreenParser.ACCEPT_BUTTON_KEYWORDS,
          OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
        )
    }
    if (acceptNode == null) {
      delay(240L)
      workingRoot = service.rootInActiveWindow ?: return
      if (checkAndHandleNotAvailable(workingRoot)) return
      acceptNode =
        OfferScreenParser.findActionNodeByKeywords(
          workingRoot,
          OfferScreenParser.ACCEPT_BUTTON_KEYWORDS,
          OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
        )
    }
    if (acceptNode == null || !clickOrTapNode(acceptNode)) {
      val latestRoot = service.rootInActiveWindow ?: workingRoot
      if (!checkAndHandleNotAvailable(latestRoot)) {
        dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
      }
      return
    }

    delay(250L)
    val postTapRoot = service.rootInActiveWindow
    if (postTapRoot != null && !checkAndHandleNotAvailable(postTapRoot)) {
      val retryTexts = mutableListOf<String>()
      OfferScreenParser.collectVisibleTexts(postTapRoot, retryTexts)
      val retryJoined = retryTexts.joinToString(" | ").lowercase()
      if (!OfferScreenParser.hasAcceptedRideConfirmation(retryJoined)) {
        val retryAccept =
          OfferScreenParser.findActionNodeByKeywords(
            postTapRoot,
            OfferScreenParser.ACCEPT_BUTTON_KEYWORDS,
            OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
          )
        if (retryAccept != null) {
          clickOrTapNode(retryAccept)
        }
      }
    }

    val pending =
      PendingActionVerification.Accept(
        decision = decision,
        offerKey = offerKey,
        openedDetailFromList = openedDetailFromList,
        createdAtMs = System.currentTimeMillis(),
      )
    pendingVerification = pending
    scheduleVerificationSafetyCheck(pending)
  }

  private suspend fun executeCounterOfferFlow(
    initialRoot: AccessibilityNodeInfo,
    decision: OfferDecision.SendCounterOffer,
    offerKey: String,
    openedDetailFromList: Boolean,
    scopedCardNode: AccessibilityNodeInfo? = null,
  ) {
    var workingRoot = initialRoot
    val searchRoot = scopedCardNode ?: workingRoot
    var editField = OfferScreenParser.findEditableEditText(searchRoot)

    // 1. Abrir control de contraoferta si el campo aún no está visible
    if (editField == null) {
      val editTrigger =
        OfferScreenParser.findPriceEditTrigger(searchRoot)
          ?: if (scopedCardNode != null) OfferScreenParser.findPriceEditTrigger(workingRoot) else null
      if (editTrigger == null || !clickOrTapNode(editTrigger)) {
        val latestRoot = service.rootInActiveWindow ?: workingRoot
        if (!checkAndHandleNotAvailable(latestRoot)) {
          dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
        }
        return
      }
      delay(OfferScreenParser.COUNTER_INPUT_DELAY_MS)
      workingRoot = service.rootInActiveWindow ?: return
      if (checkAndHandleNotAvailable(workingRoot)) return
      editField = OfferScreenParser.findEditableEditText(workingRoot)
    }

    if (editField == null) {
      dismissOrRejectOffer(workingRoot, offerKey, openedDetailFromList)
      return
    }

    // 2. Ingresar el monto calculado y verificar visibilidad + coincidencia antes de enviar
    clickOrTapNode(editField)
    editField.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    delay(80L)

    workingRoot = service.rootInActiveWindow ?: workingRoot
    if (checkAndHandleNotAvailable(workingRoot)) return
    val activeEdit = OfferScreenParser.findEditableEditText(workingRoot) ?: editField
    val targetFareText = decision.counterFare.toString()
    val injected = setTextOrPaste(activeEdit, targetFareText)
    delay(120L)

    val verifyRoot = service.rootInActiveWindow ?: workingRoot
    if (checkAndHandleNotAvailable(verifyRoot)) return
    if (!injected || !OfferScreenParser.verifyCounterAmountVisible(verifyRoot, targetFareText)) {
      dismissOrRejectOffer(verifyRoot, offerKey, openedDetailFromList)
      return
    }

    // 3. Enviar oferta y confirmar cambio de estado
    val submitNode =
      OfferScreenParser.findActionNodeByKeywords(
        verifyRoot,
        OfferScreenParser.COUNTER_SUBMIT_KEYWORDS,
        OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
      )
        ?: OfferScreenParser.findActionNodeByKeywords(
          verifyRoot,
          listOf(targetFareText, "ofrecer"),
          OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
        )
    if (submitNode == null || !clickOrTapNode(submitNode)) {
      val latestRoot = service.rootInActiveWindow ?: verifyRoot
      if (!checkAndHandleNotAvailable(latestRoot)) {
        dismissOrRejectOffer(latestRoot, offerKey, openedDetailFromList)
      }
      return
    }

    delay(250L)
    val postSubmitRoot = service.rootInActiveWindow
    if (postSubmitRoot != null && !checkAndHandleNotAvailable(postSubmitRoot)) {
      val postTexts = mutableListOf<String>()
      OfferScreenParser.collectVisibleTexts(postSubmitRoot, postTexts)
      val postJoined = postTexts.joinToString(" | ").lowercase()
      if (!OfferScreenParser.hasCounterOfferConfirmation(postJoined, decision.counterFare)) {
        val retrySubmit =
          OfferScreenParser.findActionNodeByKeywords(
            postSubmitRoot,
            OfferScreenParser.COUNTER_SUBMIT_KEYWORDS,
            OfferScreenParser.EXCLUDED_ACTION_KEYWORDS,
          )
        if (retrySubmit != null && OfferScreenParser.findEditableEditText(postSubmitRoot) != null) {
          clickOrTapNode(retrySubmit)
        }
      }
    }

    val pending =
      PendingActionVerification.CounterOffer(
        decision = decision,
        offerKey = offerKey,
        openedDetailFromList = openedDetailFromList,
        createdAtMs = System.currentTimeMillis(),
      )
    pendingVerification = pending
    scheduleVerificationSafetyCheck(pending)
  }

  private fun scheduleVerificationSafetyCheck(expectedPending: PendingActionVerification) {
    serviceScope.launch {
      try {
        val checkDelays = longArrayOf(450L, 850L, 1400L)
        for (waitMs in checkDelays) {
          delay(waitMs)
          if (pendingVerification !== expectedPending) return@launch
          val root = service.rootInActiveWindow ?: return@launch
          if (checkAndHandleNotAvailable(root)) return@launch
          val allTexts = mutableListOf<String>()
          OfferScreenParser.collectVisibleTexts(root, allTexts)
          if (verifyPendingActionOnScreen(root, allTexts.joinToString(" | ").lowercase(), expectedPending)) {
            return@launch
          }
        }

        if (pendingVerification !== expectedPending) return@launch
        val latestRoot = service.rootInActiveWindow ?: return@launch
        if (!checkAndHandleNotAvailable(latestRoot)) {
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
    pending: PendingActionVerification,
  ): Boolean {
    if (OfferScreenParser.containsNotAvailable(joinedLower)) {
      pendingVerification = null
      ScannerRuntimeBus.onNotAvailableDetected()
      return false
    }
    val elapsed = System.currentTimeMillis() - pending.createdAtMs
    if (elapsed > OfferScreenParser.VERIFICATION_TIMEOUT_MS) {
      pendingVerification = null
      return false
    }

    return when (pending) {
      is PendingActionVerification.Accept -> {
        val confirmedOnScreen =
          !OfferScreenParser.isMainRequestListScreen(root) &&
            OfferScreenParser.hasAcceptedRideConfirmation(joinedLower)
        if (confirmedOnScreen) {
          pendingVerification = null
          ScannerRuntimeBus.confirmServiceTaken(pending.decision, pending.offerKey)
          true
        } else {
          false
        }
      }

      is PendingActionVerification.CounterOffer -> {
        val counterSentVisible =
          OfferScreenParser.hasCounterOfferConfirmation(joinedLower, pending.decision.counterFare)
        if (counterSentVisible) {
          pendingVerification = null
          ScannerRuntimeBus.confirmCounterOfferSent(pending.decision, pending.offerKey)
          true
        } else {
          false
        }
      }
    }
  }

  private fun checkAndHandleNotAvailable(root: AccessibilityNodeInfo): Boolean {
    val texts = mutableListOf<String>()
    OfferScreenParser.collectVisibleTexts(root, texts)
    if (OfferScreenParser.containsNotAvailable(texts.joinToString(" | ").lowercase())) {
      pendingVerification = null
      ScannerRuntimeBus.onNotAvailableDetected()
      return true
    }
    return false
  }

  private suspend fun dismissOrRejectOffer(
    root: AccessibilityNodeInfo,
    offerKey: String,
    allowNavigateBackFromDetail: Boolean,
  ) {
    markOfferSkipped(offerKey, OfferScreenParser.DISMISSED_OFFER_COOLDOWN_MS)
    pendingVerification = null
    if (checkAndHandleNotAvailable(root)) return

    val onMainList = OfferScreenParser.isMainRequestListScreen(root)
    val keywords =
      if (onMainList) OfferScreenParser.LIST_CARD_SKIP_KEYWORDS
      else OfferScreenParser.DETAIL_DISMISS_KEYWORDS
    val rejectNode = OfferScreenParser.findActionNodeByKeywords(root, keywords, emptyList())
    val dismissed = if (rejectNode != null) clickOrTapNode(rejectNode) else false

    // Nunca enviar GLOBAL_ACTION_BACK en la pantalla principal de solicitudes (evita aviso de salida)
    if (!dismissed && allowNavigateBackFromDetail && !onMainList) {
      service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
    }
  }

  private suspend fun clickOrTapNode(node: AccessibilityNodeInfo): Boolean {
    if (OfferScreenParser.isAvatarOrProfileNode(node)) return false

    var clickable: AccessibilityNodeInfo? = node
    while (clickable != null && !clickable.isClickable) {
      clickable = clickable.parent
    }
    if (
      clickable != null &&
        clickable.isClickable &&
        !OfferScreenParser.isAvatarOrProfileNode(clickable)
    ) {
      if (clickable.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
        return true
      }
    }
    val rect = Rect()
    node.getBoundsInScreen(rect)
    if (rect.isEmpty) return false
    val x = rect.centerX()
    val y = rect.centerY()
    val activeRoot = service.rootInActiveWindow
    if (activeRoot != null && isInsideAnyAvatarBounds(activeRoot, x, y)) {
      return false
    }
    return dispatchTapAndAwait(x.toFloat(), y.toFloat())
  }

  private fun isInsideAnyAvatarBounds(root: AccessibilityNodeInfo, x: Int, y: Int): Boolean {
    val margin = 8
    return OfferScreenParser.collectAvatarBounds(root).any { r ->
      x in (r.left - margin)..(r.right + margin) &&
        y in (r.top - margin)..(r.bottom + margin)
    }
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
          service.dispatchGesture(
            gesture,
            object : AccessibilityService.GestureResultCallback() {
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

  private fun setTextOrPaste(editNode: AccessibilityNodeInfo, targetText: String): Boolean {
    val setArgs =
      Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, targetText)
      }
    val setOk = editNode.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, setArgs)
    val digitsAfterSet = editNode.text?.toString()?.filter { it.isDigit() } ?: ""
    if (setOk && digitsAfterSet == targetText) {
      return true
    }

    return try {
      val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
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
}
