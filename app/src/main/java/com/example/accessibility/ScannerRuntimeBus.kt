package com.example.accessibility

import com.example.data.BlockedZone
import com.example.data.ScanAction
import com.example.data.UserProfile
import com.example.domain.DebounceAndCooldownGuard
import com.example.domain.OfferDecision
import com.example.domain.RideCalculationEngine
import com.example.domain.RideOfferInput
import com.example.voice.VoiceAnnouncer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ZoneProximityAlert(
  val zoneName: String,
  val distanceMeters: Int,
  val isInside: Boolean,
)

data class RuntimeTelemetry(
  val scannerEnabled: Boolean = false,
  val accessibilityConnected: Boolean = false,
  val bubbleVisible: Boolean = true,
  val inActiveRide: Boolean = false,
  val lockoutRemainingMs: Long = 0L,
  val statusLabel: String = "En espera",
  val lastAction: ScanAction? = null,
  val lastSummary: String = "Listo para escanear solicitudes",
  val zoneAlert: ZoneProximityAlert? = null,
  val driverLat: Double? = null,
  val driverLng: Double? = null,
  val scansCount: Int = 0,
  val acceptedCount: Int = 0,
  val counterOffersCount: Int = 0,
)

object ScannerRuntimeBus {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val guard = DebounceAndCooldownGuard(antiBounceMs = 1800L)

  private val _telemetry = MutableStateFlow(RuntimeTelemetry())
  val telemetry: StateFlow<RuntimeTelemetry> = _telemetry.asStateFlow()

  @Volatile var activeProfile: UserProfile = UserProfile()
  @Volatile var activeBlockedZones: List<BlockedZone> = emptyList()
  @Volatile var onEventLogged:
    ((ScanAction, String, Int, Int, Int, Int, Int, Int) -> Unit)? = null
  @Volatile var onVoiceToggledFromBubble: ((UserProfile) -> Unit)? = null

  private var lockoutTickerJob: Job? = null
  private val announcedOffers = LinkedHashMap<String, Long>()
  private const val OFFER_ANNOUNCE_COOLDOWN_MS = 120_000L

  @Synchronized
  private fun tryMarkOfferAnnounced(offerKey: String, actionTag: String): Boolean {
    if (offerKey.isBlank()) return true
    val now = System.currentTimeMillis()
    val compositeKey = "$actionTag|$offerKey"
    val lastAt = announcedOffers[compositeKey]
    if (lastAt != null && (now - lastAt) < OFFER_ANNOUNCE_COOLDOWN_MS) {
      return false
    }
    announcedOffers[compositeKey] = now
    while (announcedOffers.size > 64) {
      val eldest = announcedOffers.entries.firstOrNull()?.key ?: break
      announcedOffers.remove(eldest)
    }
    return true
  }

  fun syncConfig(profile: UserProfile, zones: List<BlockedZone>) {
    activeProfile = profile
    activeBlockedZones = zones
    VoiceAnnouncer.setVoiceEnabled(profile.voiceEnabled)
  }

  fun toggleVoiceFromBubble(context: android.content.Context, enabled: Boolean) {
    VoiceAnnouncer.setVoiceEnabled(enabled)
    if (enabled) {
      VoiceAnnouncer.announce("Voz activada.", urgent = true)
    }
    val updated = activeProfile.copy(voiceEnabled = enabled)
    activeProfile = updated
    if (com.example.data.LocalSessionStore.isActivated(context)) {
      com.example.data.LocalSessionStore.saveLocalProfile(context, updated)
    } else {
      onVoiceToggledFromBubble?.invoke(updated)
    }
  }

  fun setAccessibilityConnected(connected: Boolean) {
    _telemetry.update { it.copy(accessibilityConnected = connected) }
  }

  fun setScannerEnabled(enabled: Boolean) {
    if (!enabled) {
      guard.resetDebounce()
      synchronized(this) { announcedOffers.clear() }
    }
    _telemetry.update {
      it.copy(
        scannerEnabled = enabled,
        statusLabel =
          when {
            !enabled -> "Pausado"
            guard.isLockedOut(System.currentTimeMillis()) -> "Bloqueo NO DISPONIBLE"
            it.inActiveRide -> "En viaje activo"
            else -> "Escaneando sábana"
          },
      )
    }
  }

  fun setBubbleVisible(visible: Boolean) {
    _telemetry.update { it.copy(bubbleVisible = visible) }
  }

  fun updateDriverLocation(lat: Double, lng: Double) {
    val zones = activeBlockedZones.filter { it.enabled && it.latitude != null && it.longitude != null }
    var closestAlert: ZoneProximityAlert? = null
    for (zone in zones) {
      val zLat = zone.latitude ?: continue
      val zLng = zone.longitude ?: continue
      val dist = RideCalculationEngine.distanceMetersBetween(lat, lng, zLat, zLng)
      val radius = zone.radiusMeters.toInt()
      val nearThreshold = radius + 450
      if (dist <= nearThreshold) {
        val inside = dist <= radius
        if (closestAlert == null || dist < closestAlert.distanceMeters) {
          closestAlert = ZoneProximityAlert(zone.name, dist, inside)
        }
      }
    }
    if (closestAlert != null) {
      VoiceAnnouncer.announceBlockedZone(closestAlert.zoneName, isNearOnly = !closestAlert.isInside)
    }
    _telemetry.update {
      it.copy(driverLat = lat, driverLng = lng, zoneAlert = closestAlert)
    }
  }

  fun onNotAvailableDetected() {
    val now = System.currentTimeMillis()
    if (guard.isLockedOut(now)) return
    val duration = activeProfile.cooldownNoDisponibleMs.coerceIn(1000L, 120_000L)
    guard.triggerNoDisponibleLockout(now, duration)
    VoiceAnnouncer.announceNotAvailable()
    emitEvent(
      action = ScanAction.NO_DISPONIBLE,
      summary = "NO DISPONIBLE detectado — bloqueo ${duration / 1000} s",
      pickupMeters = 0,
      tripMeters = 0,
      totalMeters = 0,
      fare = 0,
      counterFare = 0,
      pricePerKm = 0,
    )
    _telemetry.update {
      it.copy(
        lockoutRemainingMs = duration,
        statusLabel = "Bloqueo NO DISPONIBLE (${duration / 1000}s)",
        lastAction = ScanAction.NO_DISPONIBLE,
        lastSummary = "Bloqueo automático de ${duration / 1000} s activo",
      )
    }
    startLockoutTicker()
  }

  fun onRideCompletedAndRated() {
    val wasInRide = _telemetry.value.inActiveRide
    guard.resetDebounce()
    _telemetry.update {
      it.copy(
        inActiveRide = false,
        scannerEnabled = true,
        statusLabel = "Escaneando sábana",
        lastAction = ScanAction.REANUDADO,
        lastSummary = "Viaje calificado — escaneo reanudado automáticamente",
      )
    }
    if (wasInRide) {
      VoiceAnnouncer.announceScanResumed()
      emitEvent(
        action = ScanAction.REANUDADO,
        summary = "Viaje calificado — escaneo reanudado",
        pickupMeters = 0,
        tripMeters = 0,
        totalMeters = 0,
        fare = 0,
        counterFare = 0,
        pricePerKm = 0,
      )
    }
  }

  fun markRideStarted() {
    _telemetry.update {
      it.copy(inActiveRide = true, statusLabel = "En viaje activo")
    }
  }

  fun evaluateAndRecord(offer: RideOfferInput, fromAccessibility: Boolean): OfferDecision? {
    if (fromAccessibility && !activeProfile.activated) return null
    val now = System.currentTimeMillis()
    if (guard.isLockedOut(now)) {
      _telemetry.update { it.copy(lockoutRemainingMs = guard.remainingLockoutMs(now)) }
      return null
    }
    val serviceKey =
      "${offer.pickupAddress.trim().lowercase()}|${offer.destinationAddress.trim().lowercase()}|${offer.pickupRaw}|${offer.tripRaw}|${offer.fare}"
    if (fromAccessibility && !guard.shouldProcessOffer(serviceKey, now)) {
      return null
    }

    val decision =
      RideCalculationEngine.evaluateRideOffer(offer, activeProfile, activeBlockedZones)

    when (decision) {
      is OfferDecision.AcceptFast -> {
        if (fromAccessibility) {
          _telemetry.update {
            it.copy(
              scansCount = it.scansCount + 1,
              lastSummary = "Ejecutando aceptación ($${decision.fare})...",
            )
          }
        } else {
          if (decision.isAirportHighValue) {
            VoiceAnnouncer.announceAirportHighValue(decision.fare)
          } else {
            VoiceAnnouncer.announceServiceTaken(decision.fare)
          }
          val action =
            if (decision.isAirportHighValue) ScanAction.AEROPUERTO else ScanAction.ACEPTADO
          emitEvent(
            action = action,
            summary = decision.reason,
            pickupMeters = decision.pickupMeters,
            tripMeters = decision.tripMeters,
            totalMeters = decision.totalMeters,
            fare = decision.fare,
            counterFare = 0,
            pricePerKm = decision.pricePerKm,
          )
          _telemetry.update {
            it.copy(
              scansCount = it.scansCount + 1,
              acceptedCount = it.acceptedCount + 1,
              lastAction = action,
              lastSummary = decision.reason,
            )
          }
        }
      }

      is OfferDecision.SendCounterOffer -> {
        if (fromAccessibility) {
          _telemetry.update {
            it.copy(
              scansCount = it.scansCount + 1,
              lastSummary = "Ejecutando contraoferta ($${decision.counterFare})...",
            )
          }
        } else {
          if (decision.isAirportHighValue) {
            VoiceAnnouncer.announceAirportHighValue(decision.counterFare, isCounterOffer = true)
          } else {
            VoiceAnnouncer.announceCounterOfferSent(decision.counterFare)
          }
          emitEvent(
            action = ScanAction.CONTRAOFERTA,
            summary = decision.reason,
            pickupMeters = decision.pickupMeters,
            tripMeters = decision.tripMeters,
            totalMeters = decision.totalMeters,
            fare = decision.currentFare,
            counterFare = decision.counterFare,
            pricePerKm = decision.currentPricePerKm,
          )
          _telemetry.update {
            it.copy(
              scansCount = it.scansCount + 1,
              counterOffersCount = it.counterOffersCount + 1,
              lastAction = ScanAction.CONTRAOFERTA,
              lastSummary = decision.reason,
            )
          }
        }
      }

      is OfferDecision.Reject -> {
        emitEvent(
          action = decision.action,
          summary = decision.reason,
          pickupMeters = decision.pickupMeters,
          tripMeters = decision.tripMeters,
          totalMeters = decision.totalMeters,
          fare = decision.fare,
          counterFare = 0,
          pricePerKm = decision.pricePerKm,
        )
        _telemetry.update {
          it.copy(
            scansCount = it.scansCount + 1,
            lastAction = decision.action,
            lastSummary = decision.reason,
          )
        }
      }
    }
    return decision
  }

  fun confirmServiceTaken(decision: OfferDecision.AcceptFast, offerKey: String = "") {
    if (!tryMarkOfferAnnounced(offerKey, "ACCEPT")) return
    if (decision.isAirportHighValue) {
      VoiceAnnouncer.announceAirportHighValue(decision.fare, isCounterOffer = false)
    } else {
      VoiceAnnouncer.announceServiceTaken(decision.fare)
    }
    val action =
      if (decision.isAirportHighValue) ScanAction.AEROPUERTO else ScanAction.ACEPTADO
    emitEvent(
      action = action,
      summary = decision.reason,
      pickupMeters = decision.pickupMeters,
      tripMeters = decision.tripMeters,
      totalMeters = decision.totalMeters,
      fare = decision.fare,
      counterFare = 0,
      pricePerKm = decision.pricePerKm,
    )
    _telemetry.update {
      it.copy(
        acceptedCount = it.acceptedCount + 1,
        inActiveRide = true,
        statusLabel = "Servicio tomado",
        lastAction = action,
        lastSummary = decision.reason,
      )
    }
  }

  fun confirmCounterOfferSent(decision: OfferDecision.SendCounterOffer, offerKey: String = "") {
    if (!tryMarkOfferAnnounced(offerKey, "COUNTER")) return
    if (decision.isAirportHighValue) {
      VoiceAnnouncer.announceAirportHighValue(decision.counterFare, isCounterOffer = true)
    } else {
      VoiceAnnouncer.announceCounterOfferSent(decision.counterFare)
    }
    emitEvent(
      action = ScanAction.CONTRAOFERTA,
      summary = decision.reason,
      pickupMeters = decision.pickupMeters,
      tripMeters = decision.tripMeters,
      totalMeters = decision.totalMeters,
      fare = decision.currentFare,
      counterFare = decision.counterFare,
      pricePerKm = decision.currentPricePerKm,
    )
    _telemetry.update {
      it.copy(
        counterOffersCount = it.counterOffersCount + 1,
        lastAction = ScanAction.CONTRAOFERTA,
        lastSummary = decision.reason,
      )
    }
  }

  private fun emitEvent(
    action: ScanAction,
    summary: String,
    pickupMeters: Int,
    tripMeters: Int,
    totalMeters: Int,
    fare: Int,
    counterFare: Int,
    pricePerKm: Int,
  ) {
    onEventLogged?.invoke(
      action,
      summary,
      pickupMeters,
      tripMeters,
      totalMeters,
      fare,
      counterFare,
      pricePerKm,
    )
  }

  private fun startLockoutTicker() {
    lockoutTickerJob?.cancel()
    lockoutTickerJob =
      scope.launch {
        while (true) {
          val remaining = guard.remainingLockoutMs(System.currentTimeMillis())
          if (remaining <= 0L) {
            _telemetry.update {
              it.copy(
                lockoutRemainingMs = 0L,
                statusLabel = if (it.scannerEnabled) "Escaneando sábana" else "Pausado",
                lastAction = ScanAction.REANUDADO,
                lastSummary = "Fin de bloqueo — escaneo listo",
              )
            }
            if (_telemetry.value.scannerEnabled) {
              VoiceAnnouncer.announceScanResumed()
            }
            break
          }
          _telemetry.update {
            it.copy(
              lockoutRemainingMs = remaining,
              statusLabel = "Bloqueo NO DISPONIBLE (${(remaining + 999) / 1000}s)",
            )
          }
          delay(500L)
        }
      }
  }
}
