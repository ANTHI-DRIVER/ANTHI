package com.example.domain

import com.example.data.BlockedZone
import com.example.data.ScanAction
import com.example.data.UserProfile
import com.example.data.VehicleType
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class RideOfferInput(
  val id: String,
  val pickupRaw: String,
  val tripRaw: String,
  val fare: Int,
  val passengerRating: Double,
  val passengerTrips: Int,
  val pickupAddress: String,
  val destinationAddress: String,
  val hasStops: Boolean = false,
  val noteText: String = "",
  val isPackageOrDelivery: Boolean = false,
  val vehicleHint: String = "",
  val hasPassengerTripsInfo: Boolean = true,
)

sealed interface OfferDecision {
  data class AcceptFast(
    val pickupMeters: Int,
    val tripMeters: Int,
    val totalMeters: Int,
    val fare: Int,
    val pricePerKm: Int,
    val isAirportHighValue: Boolean,
    val reason: String,
  ) : OfferDecision

  data class SendCounterOffer(
    val pickupMeters: Int,
    val tripMeters: Int,
    val totalMeters: Int,
    val currentFare: Int,
    val counterFare: Int,
    val currentPricePerKm: Int,
    val targetPricePerKm: Int,
    val isAirportHighValue: Boolean,
    val reason: String,
  ) : OfferDecision

  data class Reject(
    val action: ScanAction,
    val pickupMeters: Int,
    val tripMeters: Int,
    val totalMeters: Int,
    val fare: Int,
    val pricePerKm: Int,
    val matchedZoneName: String? = null,
    val reason: String,
  ) : OfferDecision
}

object RideCalculationEngine {

  private val DELIVERY_KEYWORDS =
    listOf(
      "envío",
      "envio",
      "paquete",
      "paquetería",
      "paqueteria",
      "encomienda",
      "mensajería",
      "mensajeria",
      "domicilio",
      "entrega",
      "recoger objeto",
      "moto envío",
      "delivery",
    )

  private val AIRPORT_KEYWORDS =
    listOf(
      "aeropuerto",
      "airport",
      "el dorado",
      "eldorado",
      "terminal aéreo",
      "terminal aereo",
      "jose maria cordova",
      "josé maría córdova",
      "alfonso bonilla",
      "matecaña",
      "ernesto cortissoz",
      "rafael nuñez",
      "rafael núñez",
      "palonegro",
      "alcaraván",
      "alcaravan",
    )

  private val STOP_KEYWORDS =
    listOf("parada", "paradas", "stop", "stops", "2 destinos", "3 destinos", "varias paradas")

  /**
   * Convierte cualquier distancia ("850 m", "1.4 km", "2,5km", "600 mts") a metros enteros.
   * Si viene en km, multiplica por 1000.
   */
  fun parseDistanceToMeters(rawText: String): Int? {
    val normalized = rawText.trim().lowercase().replace(",", ".")
    if (normalized.isEmpty()) return null
    val match = Regex("""(\d+(?:\.\d+)?)\s*(km|kil[oó]metros?|mts?|m\b)?""").find(normalized)
      ?: return null
    val numeric = match.groupValues[1].toDoubleOrNull() ?: return null
    val unit = match.groupValues[2]
    return when {
      unit.startsWith("km") || unit.startsWith("kil") -> (numeric * 1000.0).roundToInt()
      else -> numeric.roundToInt()
    }
  }

  /**
   * Cálculo unificado en metros:
   * metros_totales = metros_recogida + metros_trayecto
   * valor_por_km = (tarifa / metros_totales) * 1000
   */
  fun computeTotalMeters(pickupMeters: Int, tripMeters: Int): Int =
    max(0, pickupMeters) + max(0, tripMeters)

  fun computePricePerKm(fare: Int, totalMeters: Int): Int {
    if (totalMeters <= 0 || fare <= 0) return 0
    return ((fare.toDouble() / totalMeters.toDouble()) * 1000.0).roundToInt()
  }

  fun computeCounterOfferFare(
    totalMeters: Int,
    minPricePerKm: Int,
    minFare: Int,
    isAirportOrHighValue: Boolean,
    airportMinFare: Int,
  ): Int {
    val kmBased =
      if (totalMeters > 0) {
        ceil((totalMeters.toDouble() / 1000.0) * minPricePerKm.toDouble()).toInt()
      } else {
        minFare
      }
    val floorFare =
      if (isAirportOrHighValue && airportMinFare > 0) max(minFare, airportMinFare) else minFare
    val rawTarget = max(kmBased, floorFare)
    // Redondeo limpio hacia arriba a múltiplos de 100 para contraofertas rápidas en inDriver
    val remainder = rawTarget % 100
    return if (remainder == 0) rawTarget else rawTarget + (100 - remainder)
  }

  fun isPackageText(text: String): Boolean {
    val lower = text.lowercase()
    return DELIVERY_KEYWORDS.any { lower.contains(it) }
  }

  fun isAirportOrHighValue(
    pickupAddress: String,
    destinationAddress: String,
    noteText: String,
    fare: Int,
    highValueThreshold: Int,
  ): Boolean {
    if (highValueThreshold > 0 && fare >= highValueThreshold) return true
    val combined = "$pickupAddress $destinationAddress $noteText".lowercase()
    return AIRPORT_KEYWORDS.any { combined.contains(it) }
  }

  fun findMatchingBlockedZone(
    pickupAddress: String,
    destinationAddress: String,
    zones: List<BlockedZone>,
  ): BlockedZone? {
    val combined = "$pickupAddress $destinationAddress".lowercase()
    return zones.firstOrNull { zone ->
      zone.enabled &&
        (zone.keywords.any { kw -> kw.isNotBlank() && combined.contains(kw.trim().lowercase()) } ||
          (zone.name.isNotBlank() && combined.contains(zone.name.trim().lowercase())))
    }
  }

  fun distanceMetersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Int {
    val earthRadiusM = 6_371_000.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a =
      sin(dLat / 2) * sin(dLat / 2) +
        cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
    val c = 2 * atan2(sqrt(a), sqrt(1 - a))
    return (earthRadiusM * c).roundToInt()
  }

  fun evaluateRideOffer(
    offer: RideOfferInput,
    profile: UserProfile,
    blockedZones: List<BlockedZone>,
  ): OfferDecision {
    val pickupMeters = parseDistanceToMeters(offer.pickupRaw) ?: 0
    val tripMeters = parseDistanceToMeters(offer.tripRaw) ?: 0
    val totalMeters = computeTotalMeters(pickupMeters, tripMeters)
    val pricePerKm = computePricePerKm(offer.fare, totalMeters)

    // 1. Modo vehículo (Carro / Moto)
    val selectedVehicle = VehicleType.safeFrom(profile.vehicleType)
    if (offer.vehicleHint.isNotBlank()) {
      val hintLower = offer.vehicleHint.lowercase()
      val isMotoOffer = hintLower.contains("moto")
      val isCarOffer = hintLower.contains("carro") || hintLower.contains("auto")
      if (selectedVehicle == VehicleType.CARRO && isMotoOffer) {
        return OfferDecision.Reject(
          action = ScanAction.RECHAZADO,
          pickupMeters = pickupMeters,
          tripMeters = tripMeters,
          totalMeters = totalMeters,
          fare = offer.fare,
          pricePerKm = pricePerKm,
          reason = "Servicio de moto omitido (modo Carro activo)",
        )
      }
      if (selectedVehicle == VehicleType.MOTO && isCarOffer) {
        return OfferDecision.Reject(
          action = ScanAction.RECHAZADO,
          pickupMeters = pickupMeters,
          tripMeters = tripMeters,
          totalMeters = totalMeters,
          fare = offer.fare,
          pricePerKm = pricePerKm,
          reason = "Servicio de carro omitido (modo Moto activo)",
        )
      }
    }

    // 2. Solo transporte de personas (excluye paquetería/envíos)
    val packageDetected =
      offer.isPackageOrDelivery ||
        isPackageText("${offer.pickupAddress} ${offer.destinationAddress} ${offer.noteText}")
    if (profile.passengersOnly && packageDetected) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Paquetería / envío excluido (solo personas)",
      )
    }

    // 3. Excluir paradas
    val stopsDetected =
      offer.hasStops ||
        STOP_KEYWORDS.any {
          "${offer.destinationAddress} ${offer.noteText}".lowercase().contains(it)
        }
    if (profile.excludeStops && stopsDetected) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Viaje con paradas excluido",
      )
    }

    // 4. Excluir descripción / nota
    if (profile.excludeNotes && offer.noteText.isNotBlank()) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Viaje con nota del pasajero excluido",
      )
    }

    // 5. Zonas bloqueadas
    val blockedMatch =
      findMatchingBlockedZone(offer.pickupAddress, offer.destinationAddress, blockedZones)
    if (blockedMatch != null) {
      return OfferDecision.Reject(
        action = ScanAction.ZONA_BLOQUEADA,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        matchedZoneName = blockedMatch.name,
        reason = "Zona bloqueada detectada: ${blockedMatch.name}",
      )
    }

    // 6. Calificación y viajes del pasajero
    if (offer.passengerRating < profile.minPassengerRating) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason =
          "Calificación ${offer.passengerRating} menor al mínimo ${profile.minPassengerRating}",
      )
    }
    if (offer.hasPassengerTripsInfo && offer.passengerTrips < profile.minPassengerTrips.toInt()) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Viajes ${offer.passengerTrips} menor al mínimo ${profile.minPassengerTrips}",
      )
    }

    // 7. Regla Aeropuerto / Alto Valor
    val airportOrHighValue =
      isAirportOrHighValue(
        offer.pickupAddress,
        offer.destinationAddress,
        offer.noteText,
        offer.fare,
        profile.airportHighValueThreshold.toInt(),
      )

    // 8. Distancia máxima en metros (para servicios estándar; aeropuerto permite trayectos largos si cumple tarifa especial)
    if (pickupMeters > profile.maxPickupMeters.toInt()) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Recogida ${pickupMeters} m supera máximo ${profile.maxPickupMeters} m",
      )
    }
    if (!airportOrHighValue && tripMeters > profile.maxTripMeters.toInt()) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Trayecto ${tripMeters} m supera máximo ${profile.maxTripMeters} m",
      )
    }

    if (totalMeters <= 0) {
      return OfferDecision.Reject(
        action = ScanAction.RECHAZADO,
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        reason = "Distancia total inválida (0 m)",
      )
    }

    val minPricePerKm = profile.minPricePerKm.toInt()
    val minFare = profile.minFare.toInt()
    val airportMinFare = profile.airportMinFare.toInt()

    if (airportOrHighValue) {
      val requiredAirportFare =
        computeCounterOfferFare(
          totalMeters = totalMeters,
          minPricePerKm = minPricePerKm,
          minFare = minFare,
          isAirportOrHighValue = true,
          airportMinFare = airportMinFare,
        )
      return if (offer.fare >= airportMinFare && pricePerKm >= minPricePerKm && profile.airportAutoAccept) {
        OfferDecision.AcceptFast(
          pickupMeters = pickupMeters,
          tripMeters = tripMeters,
          totalMeters = totalMeters,
          fare = offer.fare,
          pricePerKm = pricePerKm,
          isAirportHighValue = true,
          reason = "Aeropuerto / Alto valor aceptado ($pricePerKm $/km)",
        )
      } else if (offer.fare < requiredAirportFare) {
        OfferDecision.SendCounterOffer(
          pickupMeters = pickupMeters,
          tripMeters = tripMeters,
          totalMeters = totalMeters,
          currentFare = offer.fare,
          counterFare = requiredAirportFare,
          currentPricePerKm = pricePerKm,
          targetPricePerKm = computePricePerKm(requiredAirportFare, totalMeters),
          isAirportHighValue = true,
          reason = "Contraoferta aeropuerto/alto valor a $$requiredAirportFare",
        )
      } else {
        OfferDecision.AcceptFast(
          pickupMeters = pickupMeters,
          tripMeters = tripMeters,
          totalMeters = totalMeters,
          fare = offer.fare,
          pricePerKm = pricePerKm,
          isAirportHighValue = true,
          reason = "Servicio alto valor aprobado ($${offer.fare})",
        )
      }
    }

    // 9. Evaluación estándar $/km y tarifa mínima
    val meetsKmRate = pricePerKm >= minPricePerKm
    val meetsMinFare = offer.fare >= minFare

    return if (meetsKmRate && meetsMinFare) {
      OfferDecision.AcceptFast(
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        fare = offer.fare,
        pricePerKm = pricePerKm,
        isAirportHighValue = false,
        reason = "Cumple filtros ($pricePerKm $/km, ${totalMeters} m) -> Clic rápido",
      )
    } else {
      val targetFare =
        computeCounterOfferFare(
          totalMeters = totalMeters,
          minPricePerKm = minPricePerKm,
          minFare = minFare,
          isAirportOrHighValue = false,
          airportMinFare = airportMinFare,
        )
      OfferDecision.SendCounterOffer(
        pickupMeters = pickupMeters,
        tripMeters = tripMeters,
        totalMeters = totalMeters,
        currentFare = offer.fare,
        counterFare = targetFare,
        currentPricePerKm = pricePerKm,
        targetPricePerKm = computePricePerKm(targetFare, totalMeters),
        isAirportHighValue = false,
        reason =
          "Tarifa $${offer.fare} ($pricePerKm $/km) por debajo de meta -> Contraoferta $$targetFare",
      )
    }
  }
}

/**
 * Control de anti-rebote por servicio y bloqueo automático de 30000 ms tras NO DISPONIBLE.
 */
class DebounceAndCooldownGuard(
  private val antiBounceMs: Long = 3500L,
  private val maxTrackedServices: Int = 64,
) {
  private val handledServices = LinkedHashMap<String, Long>()
  private var lockoutUntilMs: Long = 0L

  @Synchronized
  fun isLockedOut(nowMs: Long): Boolean = nowMs < lockoutUntilMs

  @Synchronized
  fun remainingLockoutMs(nowMs: Long): Long = max(0L, lockoutUntilMs - nowMs)

  @Synchronized
  fun triggerNoDisponibleLockout(nowMs: Long, durationMs: Long = 30_000L): Long {
    lockoutUntilMs = nowMs + durationMs
    return lockoutUntilMs
  }

  @Synchronized
  fun clearLockout() {
    lockoutUntilMs = 0L
  }

  @Synchronized
  fun shouldProcessOffer(serviceKey: String, nowMs: Long): Boolean {
    if (isLockedOut(nowMs)) return false
    val lastAt = handledServices[serviceKey]
    if (lastAt != null && (nowMs - lastAt) < antiBounceMs) {
      return false
    }
    handledServices[serviceKey] = nowMs
    while (handledServices.size > maxTrackedServices) {
      val eldestKey = handledServices.entries.firstOrNull()?.key ?: break
      handledServices.remove(eldestKey)
    }
    return true
  }

  @Synchronized
  fun resetDebounce() {
    handledServices.clear()
  }
}
