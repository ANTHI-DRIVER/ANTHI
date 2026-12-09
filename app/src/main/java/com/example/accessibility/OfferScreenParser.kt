package com.example.accessibility

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.example.domain.RideOfferInput
import kotlin.math.abs

/**
 * Escáner y analizador de nodos de pantalla de inDriver:
 * - Extrae ofertas desde tarjetas de la sábana o vista de detalle.
 * - Identifica pantallas de "NO DISPONIBLE", calificación de viaje y sábana principal.
 * - Ubica botones de acción, disparadores de contraoferta (lápiz/flecha) y campos de tarifa.
 */
object OfferScreenParser {

  const val DETAIL_LOAD_DELAY_MS = 500L
  const val COUNTER_INPUT_DELAY_MS = 500L
  const val VERIFICATION_TIMEOUT_MS = 5500L
  const val REJECTED_OFFER_COOLDOWN_MS = 45_000L
  const val DISMISSED_OFFER_COOLDOWN_MS = 30_000L

  val ACCEPT_BUTTON_KEYWORDS = listOf("aceptar", "tomar", "confirmar viaje", "confirmar")
  val EDIT_PRICE_KEYWORDS =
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
  val COUNTER_SUBMIT_KEYWORDS =
    listOf("enviar oferta", "enviar contraoferta", "ofrecer", "confirmar", "enviar", "proponer")
  val EXCLUDED_ACTION_KEYWORDS =
    listOf("cancelar", "rechazar", "omitir", "cerrar", "volver", "atrás", "atras")
  val LIST_CARD_SKIP_KEYWORDS =
    listOf("rechazar", "omitir", "descartar", "saltar", "ignorar", "ocultar", "no me interesa", "dismiss", "hide")
  val DETAIL_DISMISS_KEYWORDS =
    listOf("rechazar", "omitir", "descartar", "cerrar", "cancelar", "volver")
  val RATING_COMPLETE_KEYWORDS =
    listOf("listo", "enviar", "calificar", "omitir", "volver")
  val ACCEPTED_STATE_KEYWORDS =
    listOf(
      "en camino",
      "llegué",
      "llegue",
      "llegué al punto",
      "he llegado",
      "estoy aquí",
      "estoy aqui",
      "recoger",
      "ir a recoger",
      "iniciar viaje",
      "ir al punto",
      "solicitud aceptada",
      "viaje aceptado",
      "cancelar viaje",
      "contactar al pasajero",
      "llamar al pasajero",
      "mensaje al pasajero",
      "pasajero esperando",
      "ver ruta",
    )
  val COUNTER_SENT_KEYWORDS =
    listOf(
      "oferta enviada",
      "contraoferta enviada",
      "esperando respuesta",
      "retirar oferta",
      "cancelar oferta",
      "tu oferta",
      "tu tarifa",
      "propuesta enviada",
      "ofreciste",
    )
  private val AVATAR_PROFILE_KEYWORDS =
    listOf(
      "avatar",
      "photo",
      "foto",
      "profile",
      "perfil",
      "user_image",
      "passenger",
      "pasajero",
      "portrait",
      "headshot",
      "rating",
      "estrella",
      "star",
      "calificacion",
      "calificación",
      "viajes",
      "trips",
      "user_name",
      "driver_name",
      "passenger_name",
    )

  private val DIST_REGEX = Regex("""\b\d+(?:[.,]\d+)?\s*(?:km|mts?|m)\b""", RegexOption.IGNORE_CASE)
  private val FARE_REGEX = Regex("""\$\s*([\d.,]{3,})""")
  private val RATING_REGEX = Regex("""\b([1-5][.,]\d{1,2})\b""")
  private val PURE_RATING_REGEX = Regex("""^[★⭐\s]*[1-5][.,]\d{1,2}[★⭐\s]*$""")
  private val PURE_TRIPS_REGEX = Regex("""^\(\d{1,5}\)$|^\d{1,5}\s*viajes?$""", RegexOption.IGNORE_CASE)
  private val TRIPS_REGEX = Regex("""\((\d{1,5})\)|\b(\d{1,5})\s*viajes?\b""", RegexOption.IGNORE_CASE)

  fun collectVisibleTexts(node: AccessibilityNodeInfo?, out: MutableList<String>) {
    if (node == null || out.size > 120) return
    node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
    node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { out.add(it) }
    for (i in 0 until node.childCount) {
      collectVisibleTexts(node.getChild(i), out)
    }
  }

  fun buildOfferKey(offer: RideOfferInput): String =
    "${offer.pickupAddress.trim().lowercase()}|${offer.destinationAddress.trim().lowercase()}|${offer.pickupRaw}|${offer.tripRaw}|${offer.fare}"

  fun containsNotAvailable(joinedLower: String): Boolean =
    joinedLower.contains("no disponible") ||
      joinedLower.contains("ya no está disponible") ||
      joinedLower.contains("oferta tomada") ||
      joinedLower.contains("tomado por otro") ||
      joinedLower.contains("ya fue tomado")

  fun isRideCompletionOrRatingScreen(joinedLower: String): Boolean =
    joinedLower.contains("calificar") ||
      joinedLower.contains("califica al pasajero") ||
      joinedLower.contains("viaje finalizado") ||
      joinedLower.contains("volver a solicitudes")

  fun isMainRequestListScreen(root: AccessibilityNodeInfo): Boolean {
    if (findCandidateCardNodes(root).isNotEmpty()) return true
    val texts = mutableListOf<String>()
    collectVisibleTexts(root, texts)
    val joined = texts.joinToString(" | ").lowercase()
    return joined.contains("pulse nuevamente") || joined.contains("presiona de nuevo")
  }

  fun hasDetailActionControls(root: AccessibilityNodeInfo): Boolean {
    if (findActionNodeByKeywords(root, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null) {
      return true
    }
    if (findEditableEditText(root) != null) return true
    if (findActionNodeByKeywords(root, EDIT_PRICE_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null) {
      return true
    }
    return findActionNodeByKeywords(root, COUNTER_SUBMIT_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null
  }

  fun hasAcceptedRideConfirmation(joinedLower: String): Boolean =
    !containsNotAvailable(joinedLower) &&
      ACCEPTED_STATE_KEYWORDS.any { joinedLower.contains(it) }

  fun hasCounterOfferConfirmation(joinedLower: String, counterFare: Int): Boolean {
    if (containsNotAvailable(joinedLower)) return false
    if (COUNTER_SENT_KEYWORDS.any { joinedLower.contains(it) }) return true
    val digits = counterFare.toString()
    val hasWaitCue =
      joinedLower.contains("esperando") ||
        joinedLower.contains("retirar") ||
        joinedLower.contains("oferta")
    if (hasWaitCue) {
      val digitsOnly = joinedLower.filter { it.isDigit() }
      if (digitsOnly.contains(digits)) return true
    }
    return false
  }

  fun hasOfferSheetControls(root: AccessibilityNodeInfo): Boolean =
    findActionNodeByKeywords(root, ACCEPT_BUTTON_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null ||
      findEditableEditText(root) != null ||
      findActionNodeByKeywords(root, COUNTER_SUBMIT_KEYWORDS, EXCLUDED_ACTION_KEYWORDS) != null

  fun findCardDismissButton(cardNode: AccessibilityNodeInfo): AccessibilityNodeInfo? =
    findActionNodeByKeywords(cardNode, LIST_CARD_SKIP_KEYWORDS, ACCEPT_BUTTON_KEYWORDS)

  fun findCandidateCardNodes(root: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
    val cards = mutableListOf<AccessibilityNodeInfo>()
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty() && cards.size < 12) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      val isScrollContainer =
        cls.contains("RecyclerView") || cls.contains("ListView") || cls.contains("ScrollView")
      if (isScrollContainer) {
        var container: AccessibilityNodeInfo = node
        if (cls.contains("ScrollView") && container.childCount == 1) {
          val onlyChild = container.getChild(0)
          if (onlyChild != null && onlyChild.childCount > 1) {
            container = onlyChild
          }
        }
        for (i in 0 until container.childCount) {
          container.getChild(i)?.let { child ->
            if (child.childCount > 0 && cards.size < 12) {
              cards.add(child)
            }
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

  fun parseOfferFromTexts(texts: List<String>): RideOfferInput? {
    val distances = mutableListOf<String>()
    var fare = 0
    var rating = 5.0
    var trips = 0
    var tripsDetected = false
    val addresses = mutableListOf<String>()
    var hasStops = false
    var note = ""
    var vehicleHint = ""

    for (line in texts) {
      val trimmed = line.trim()
      val lower = trimmed.lowercase()
      DIST_REGEX.findAll(trimmed).forEach { m -> distances.add(m.value) }
      FARE_REGEX.find(trimmed)?.let { m ->
        val digits = m.groupValues[1].replace(".", "").replace(",", "").toIntOrNull()
        if (digits != null && digits >= 1000) fare = maxOf(fare, digits)
      }
      if (
        PURE_RATING_REGEX.matches(trimmed) ||
          lower.contains("★") ||
          lower.contains("⭐") ||
          lower.contains("estrella") ||
          lower.contains("(")
      ) {
        RATING_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.replace(",", ".")?.toDoubleOrNull()?.let {
          rating = it
        }
      }
      TRIPS_REGEX.find(trimmed)?.let { m ->
        val count = (m.groupValues[1].ifEmpty { m.groupValues[2] }).toIntOrNull()
        if (count != null) {
          trips = count
          tripsDetected = true
        }
      }
      if (lower.contains("parada") || lower.contains("stop")) hasStops = true
      if (lower.contains("nota:") || lower.contains("comentario:") || lower.contains("llevo ")) {
        note = trimmed
      }
      if (lower.contains("moto")) vehicleHint = "moto"
      if (trimmed.length in 6..80 && !trimmed.startsWith("$") && DIST_REGEX.find(trimmed) == null) {
        if (
          !lower.contains("aceptar") &&
            !lower.contains("ofrecer") &&
            !lower.contains("cancelar") &&
            !lower.contains("rechazar") &&
            !lower.contains("omitir") &&
            !lower.contains("ocultar") &&
            !lower.contains("descartar")
        ) {
          addresses.add(trimmed)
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
      passengerTrips = if (tripsDetected) trips else 20,
      pickupAddress = addresses.getOrNull(0) ?: "",
      destinationAddress = addresses.getOrNull(1) ?: "",
      hasStops = hasStops,
      noteText = note,
      vehicleHint = vehicleHint,
      hasPassengerTripsInfo = tripsDetected,
    )
  }

  fun findActionNodeByKeywords(
    root: AccessibilityNodeInfo,
    keywords: List<String>,
    excluded: List<String>,
  ): AccessibilityNodeInfo? {
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      val isTextInput = node.isEditable || cls.contains("EditText")
      val visibleLabel =
        "${node.text?.toString() ?: ""} ${node.contentDescription?.toString() ?: ""}".lowercase().trim()
      val idLower = (node.viewIdResourceName ?: "").lowercase()
      val combined = "$visibleLabel $idLower"
      if (
        !isTextInput &&
          combined.isNotBlank() &&
          !isAvatarOrProfileNode(node) &&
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

  fun findPriceEditTrigger(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    val byKeyword = findActionNodeByKeywords(root, EDIT_PRICE_KEYWORDS, EXCLUDED_ACTION_KEYWORDS)
    if (byKeyword != null) return byKeyword

    val fareRect = findFareTextBounds(root) ?: return null
    var bestNode: AccessibilityNodeInfo? = null
    var bestScore = Int.MAX_VALUE
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      val cls = node.className?.toString() ?: ""
      val label = nodeLabelCombined(node)
      val isControlButton =
        (cls.contains("ImageButton") || cls.contains("Button")) &&
          node.isClickable &&
          !isAvatarOrProfileNode(node) &&
          EXCLUDED_ACTION_KEYWORDS.none { label.contains(it) } &&
          ACCEPT_BUTTON_KEYWORDS.none { label.contains(it) }
      if (isControlButton) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (
          !rect.isEmpty &&
            rect.width() <= 280 &&
            rect.height() <= 220 &&
            rect.centerX() >= fareRect.left
        ) {
          val dy = abs(rect.centerY() - fareRect.centerY())
          if (dy <= 110) {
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

  fun findSafeCardOpenTarget(cardNode: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    var fallbackAddressNode: AccessibilityNodeInfo? = null
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(cardNode)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      if (!isAvatarOrProfileNode(node)) {
        val text = node.text?.toString()?.trim() ?: ""
        val rect = Rect().also { node.getBoundsInScreen(it) }
        if (!rect.isEmpty && text.isNotEmpty()) {
          if (FARE_REGEX.containsMatchIn(text)) return node
          if (fallbackAddressNode == null && text.length >= 10 && DIST_REGEX.containsMatchIn(text)) {
            fallbackAddressNode = node
          }
        }
      }
      for (i in 0 until node.childCount) {
        node.getChild(i)?.let { queue.addLast(it) }
      }
    }
    return fallbackAddressNode
  }

  fun collectAvatarBounds(root: AccessibilityNodeInfo): List<Rect> {
    val rects = mutableListOf<Rect>()
    val queue = ArrayDeque<AccessibilityNodeInfo>()
    queue.add(root)
    while (queue.isNotEmpty()) {
      val node = queue.removeFirst()
      if (isAvatarOrProfileNode(node)) {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (!rect.isEmpty && rect.width() < 700 && rect.height() < 700) {
          rects.add(rect)
        }
      } else {
        for (i in 0 until node.childCount) {
          node.getChild(i)?.let { queue.addLast(it) }
        }
      }
    }
    return rects
  }

  fun isAvatarOrProfileNode(node: AccessibilityNodeInfo): Boolean {
    var curr: AccessibilityNodeInfo? = node
    var depth = 0
    while (curr != null && depth <= 2) {
      val text = curr.text?.toString()?.trim() ?: ""
      val cd = curr.contentDescription?.toString()?.trim() ?: ""
      val id = curr.viewIdResourceName ?: ""
      val combined = "$text $cd $id".lowercase()
      if (AVATAR_PROFILE_KEYWORDS.any { combined.contains(it) }) return true
      if (depth == 0) {
        val cls = curr.className?.toString() ?: ""
        if (PURE_RATING_REGEX.matches(text) || PURE_TRIPS_REGEX.matches(text)) return true
        if (
          cls.contains("ImageView") &&
            EDIT_PRICE_KEYWORDS.none { combined.contains(it) } &&
            COUNTER_SUBMIT_KEYWORDS.none { combined.contains(it) } &&
            ACCEPT_BUTTON_KEYWORDS.none { combined.contains(it) }
        ) {
          return true
        }
      }
      curr = curr.parent
      depth++
    }
    return false
  }

  fun findEditableEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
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

  fun verifyCounterAmountVisible(root: AccessibilityNodeInfo, expectedDigits: String): Boolean {
    val editNode = findEditableEditText(root) ?: return false
    if (!editNode.isVisibleToUser) return false
    val currentDigits = editNode.text?.toString()?.filter { it.isDigit() } ?: ""
    return currentDigits == expectedDigits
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
}
