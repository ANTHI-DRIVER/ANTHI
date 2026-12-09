package com.example

import com.example.data.BlockedZone
import com.example.data.ScanAction
import com.example.data.UserProfile
import com.example.data.VehicleType
import com.example.domain.DebounceAndCooldownGuard
import com.example.domain.OfferDecision
import com.example.domain.RideCalculationEngine
import com.example.domain.RideOfferInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RideCalculationEngineTest {

  @Test
  fun `parseDistanceToMeters converts km and meters accurately`() {
    assertEquals(850, RideCalculationEngine.parseDistanceToMeters("850 m"))
    assertEquals(1500, RideCalculationEngine.parseDistanceToMeters("1.5 km"))
    assertEquals(2400, RideCalculationEngine.parseDistanceToMeters("2,4km"))
    assertEquals(300, RideCalculationEngine.parseDistanceToMeters("300 mts"))
  }

  @Test
  fun `unified meter math sums pickup and trip and computes valor_por_km`() {
    val total = RideCalculationEngine.computeTotalMeters(1000, 4000)
    assertEquals(5000, total)
    assertEquals(3000, RideCalculationEngine.computePricePerKm(15000, total))
  }

  @Test
  fun `evaluateRideOffer sends counteroffer when fare below target per km`() {
    val profile = UserProfile()
    val offer =
      RideOfferInput(
        id = "1",
        pickupRaw = "1 km",
        tripRaw = "5 km",
        fare = 12000, // 2000 $/km < 2500 $/km -> target = 15000
        passengerRating = 4.9,
        passengerTrips = 30,
        pickupAddress = "Calle 45",
        destinationAddress = "Parque 93",
      )
    val decision = RideCalculationEngine.evaluateRideOffer(offer, profile, emptyList())
    assertTrue(decision is OfferDecision.SendCounterOffer)
    val counter = decision as OfferDecision.SendCounterOffer
    assertEquals(6000, counter.totalMeters)
    assertEquals(15000, counter.counterFare)
  }

  @Test
  fun `evaluateRideOffer accepts fast when fare meets rate and minimum`() {
    val profile = UserProfile()
    val offer =
      RideOfferInput(
        id = "2",
        pickupRaw = "800 m",
        tripRaw = "4.2 km",
        fare = 14000, // 5000m -> 2800 $/km >= 2500 and >= 10000
        passengerRating = 4.5,
        passengerTrips = 15,
        pickupAddress = "Norte",
        destinationAddress = "Chapinero",
      )
    val decision = RideCalculationEngine.evaluateRideOffer(offer, profile, emptyList())
    assertTrue(decision is OfferDecision.AcceptFast)
  }

  @Test
  fun `evaluateRideOffer excludes packages stops notes and blocked zones`() {
    val profile = UserProfile(vehicleType = VehicleType.CARRO.name)
    val zones = listOf(BlockedZone(id = "z1", name = "Zona Roja", keywords = listOf("patio"), enabled = true))

    val pkgOffer =
      RideOfferInput("3", "500 m", "2 km", 12000, 4.9, 20, "A", "Envío paquete")
    assertTrue(RideCalculationEngine.evaluateRideOffer(pkgOffer, profile, zones) is OfferDecision.Reject)

    val stopOffer =
      RideOfferInput("4", "500 m", "2 km", 12000, 4.9, 20, "A", "B", hasStops = true)
    assertTrue(RideCalculationEngine.evaluateRideOffer(stopOffer, profile, zones) is OfferDecision.Reject)

    val noteOffer =
      RideOfferInput("5", "500 m", "2 km", 12000, 4.9, 20, "A", "B", noteText = "Llevo maleta")
    assertTrue(RideCalculationEngine.evaluateRideOffer(noteOffer, profile, zones) is OfferDecision.Reject)

    val zoneOffer =
      RideOfferInput("6", "500 m", "2 km", 15000, 4.9, 20, "A", "Barrio Patio Bonito")
    val zoneDecision = RideCalculationEngine.evaluateRideOffer(zoneOffer, profile, zones) as OfferDecision.Reject
    assertEquals(ScanAction.ZONA_BLOQUEADA, zoneDecision.action)
  }

  @Test
  fun `airport high value rule approves 120000 airport ride`() {
    val profile = UserProfile()
    val offer =
      RideOfferInput(
        id = "7",
        pickupRaw = "1 km",
        tripRaw = "25 km",
        fare = 120000,
        passengerRating = 4.8,
        passengerTrips = 25,
        pickupAddress = "Centro",
        destinationAddress = "Aeropuerto El Dorado",
      )
    val decision = RideCalculationEngine.evaluateRideOffer(offer, profile, emptyList())
    assertTrue(decision is OfferDecision.AcceptFast)
    assertTrue((decision as OfferDecision.AcceptFast).isAirportHighValue)
  }

  @Test
  fun `debounce and 30000ms NO DISPONIBLE lockout guard behaves accurately`() {
    val guard = DebounceAndCooldownGuard(antiBounceMs = 1500L)
    assertTrue(guard.shouldProcessOffer("svc_A", 1000L))
    assertFalse(guard.shouldProcessOffer("svc_A", 1800L))
    assertTrue(guard.shouldProcessOffer("svc_B", 1800L))
    assertTrue(guard.shouldProcessOffer("svc_A", 2600L))

    guard.triggerNoDisponibleLockout(3000L, 30_000L)
    assertTrue(guard.isLockedOut(10_000L))
    assertFalse(guard.shouldProcessOffer("svc_C", 15_000L))
    assertFalse(guard.isLockedOut(33_000L))
    assertTrue(guard.shouldProcessOffer("svc_C", 33_000L))
  }
}
