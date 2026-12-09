package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp

enum class VehicleType(val label: String) {
  CARRO("Carro"),
  MOTO("Moto"),
  ;

  companion object {
    fun safeFrom(raw: String?): VehicleType =
      entries.firstOrNull { it.name == raw } ?: CARRO
  }
}

enum class ScanAction(val label: String) {
  ACEPTADO("Aceptado"),
  CONTRAOFERTA("Contraoferta"),
  RECHAZADO("Omitido"),
  ZONA_BLOQUEADA("Zona bloqueada"),
  AEROPUERTO("Aeropuerto / Alto valor"),
  NO_DISPONIBLE("No disponible (30s)"),
  REANUDADO("Escaneo reanudado"),
  ;

  companion object {
    fun safeFrom(raw: String?): ScanAction =
      entries.firstOrNull { it.name == raw } ?: RECHAZADO
  }
}

@Keep
@IgnoreExtraProperties
data class UserProfile(
  @DocumentId val id: String = "",
  val userId: String = "",
  val email: String = "",
  val displayName: String = "",
  val driverName: String = "",
  val phone: String = "",
  val plate: String = "",
  val activated: Boolean = false,
  val activationCode: String = "",
  val boundDeviceId: String = "",
  val vehicleType: String = VehicleType.CARRO.name,
  val maxPickupMeters: Long = 1500L,
  val maxTripMeters: Long = 20000L,
  val minPricePerKm: Long = 2500L,
  val minFare: Long = 10000L,
  val minPassengerRating: Double = 4.0,
  val minPassengerTrips: Long = 10L,
  val excludeStops: Boolean = true,
  val excludeNotes: Boolean = true,
  val passengersOnly: Boolean = true,
  val voiceEnabled: Boolean = true,
  val airportHighValueThreshold: Long = 120000L,
  val airportMinFare: Long = 120000L,
  val airportAutoAccept: Boolean = true,
  val cooldownNoDisponibleMs: Long = 30000L,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class ActivationCode(
  @DocumentId val id: String = "",
  val code: String = "",
  val status: String = "ACTIVE",
  val createdByUid: String = "",
  val assignedEmail: String = "",
  val redeemedByUid: String = "",
  val redeemedDeviceId: String = "",
  @ServerTimestamp val redeemedAt: Timestamp? = null,
  val note: String = "",
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class BlockedZone(
  @DocumentId val id: String = "",
  val userId: String = "",
  val name: String = "",
  val keywords: List<String> = emptyList(),
  val latitude: Double? = null,
  val longitude: Double? = null,
  val radiusMeters: Long = 800L,
  val enabled: Boolean = true,
  @ServerTimestamp val createdAt: Timestamp? = null,
  @ServerTimestamp val updatedAt: Timestamp? = null,
)

@Keep
@IgnoreExtraProperties
data class ScanEvent(
  @DocumentId val id: String = "",
  val userId: String = "",
  val action: String = ScanAction.RECHAZADO.name,
  val summary: String = "",
  val pickupMeters: Long = 0L,
  val tripMeters: Long = 0L,
  val totalMeters: Long = 0L,
  val fare: Long = 0L,
  val counterFare: Long = 0L,
  val pricePerKm: Long = 0L,
  @ServerTimestamp val createdAt: Timestamp? = null,
)
