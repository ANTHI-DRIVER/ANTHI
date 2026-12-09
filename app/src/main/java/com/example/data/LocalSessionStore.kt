package com.example.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import org.json.JSONArray
import org.json.JSONObject

object LocalSessionStore {
  private const val PREFS_NAME = "rutapilot_activation_prefs"
  private const val KEY_ACTIVATED = "activated"
  private const val KEY_ACTIVATION_CODE = "activation_code"
  private const val KEY_BOUND_DEVICE_ID = "bound_device_id"
  private const val KEY_EMAIL = "email"
  private const val KEY_DRIVER_NAME = "driver_name"
  private const val KEY_PHONE = "phone"
  private const val KEY_PLATE = "plate"
  private const val KEY_VEHICLE_TYPE = "vehicle_type"
  private const val KEY_MAX_PICKUP_METERS = "max_pickup_meters"
  private const val KEY_MAX_TRIP_METERS = "max_trip_meters"
  private const val KEY_MIN_PRICE_PER_KM = "min_price_per_km"
  private const val KEY_MIN_FARE = "min_fare"
  private const val KEY_MIN_PASSENGER_RATING = "min_passenger_rating"
  private const val KEY_MIN_PASSENGER_TRIPS = "min_passenger_trips"
  private const val KEY_EXCLUDE_STOPS = "exclude_stops"
  private const val KEY_EXCLUDE_NOTES = "exclude_notes"
  private const val KEY_PASSENGERS_ONLY = "passengers_only"
  private const val KEY_VOICE_ENABLED = "voice_enabled"
  private const val KEY_AIRPORT_THRESHOLD = "airport_threshold"
  private const val KEY_AIRPORT_MIN_FARE = "airport_min_fare"
  private const val KEY_AIRPORT_AUTO_ACCEPT = "airport_auto_accept"
  private const val KEY_COOLDOWN_MS = "cooldown_ms"
  private const val KEY_ZONES_JSON = "blocked_zones_json"
  private const val KEY_EVENTS_JSON = "scan_events_json"
  private const val KEY_DARK_THEME = "dark_theme"
  private const val KEY_GPS_MONITORING = "gps_monitoring_enabled"
  private const val KEY_SIM_PICKUP = "sim_pickup"
  private const val KEY_SIM_TRIP = "sim_trip"
  private const val KEY_SIM_FARE = "sim_fare"
  private const val KEY_SIM_RATING = "sim_rating"
  private const val KEY_SIM_TRIPS = "sim_trips"
  private const val KEY_SIM_DESTINATION = "sim_destination"

  data class CockpitDraft(
    val pickupInput: String = "0.8 km",
    val tripInput: String = "6.2 km",
    val fareInput: String = "14000",
    val ratingInput: String = "4.8",
    val tripsInput: String = "24",
    val destinationInput: String = "Centro Empresarial",
  )

  private val localProfileFlow = MutableStateFlow<UserProfile?>(null)
  private val zonesFlow = MutableStateFlow<List<BlockedZone>?>(null)
  private val eventsFlow = MutableStateFlow<List<ScanEvent>?>(null)

  private fun prefs(context: Context): SharedPreferences =
    context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

  fun isActivated(context: Context): Boolean = prefs(context).getBoolean(KEY_ACTIVATED, false)

  fun observeActivated(context: Context): Flow<Boolean> = callbackFlow {
    val sp = prefs(context)
    trySend(sp.getBoolean(KEY_ACTIVATED, false))
    val listener =
      SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
        if (key == KEY_ACTIVATED || key == null) {
          trySend(shared.getBoolean(KEY_ACTIVATED, false))
        }
      }
    sp.registerOnSharedPreferenceChangeListener(listener)
    awaitClose { sp.unregisterOnSharedPreferenceChangeListener(listener) }
  }

  fun markActivated(
    context: Context,
    code: String,
    deviceId: String,
    assignedEmail: String = "",
    note: String = "",
  ) {
    val sp = prefs(context)
    val parsedPlate =
      Regex("Placa\\s+([A-Z0-9-]+)", RegexOption.IGNORE_CASE)
        .find(note)
        ?.groupValues
        ?.getOrNull(1)
        ?.uppercase()
        ?: ""
    val parsedPhone =
      Regex("Cel\\s+([+0-9]+)", RegexOption.IGNORE_CASE)
        .find(note)
        ?.groupValues
        ?.getOrNull(1)
        ?: ""
    sp.edit()
      .putBoolean(KEY_ACTIVATED, true)
      .putString(KEY_ACTIVATION_CODE, code)
      .putString(KEY_BOUND_DEVICE_ID, deviceId)
      .apply {
        if (assignedEmail.isNotBlank()) putString(KEY_EMAIL, assignedEmail)
        if (parsedPlate.isNotBlank() && sp.getString(KEY_PLATE, "").isNullOrBlank()) {
          putString(KEY_PLATE, parsedPlate)
        }
        if (parsedPhone.isNotBlank() && sp.getString(KEY_PHONE, "").isNullOrBlank()) {
          putString(KEY_PHONE, parsedPhone)
        }
      }
      .apply()
    localProfileFlow.value = readLocalProfileFromPrefs(sp, deviceId)
  }

  fun clearActivation(context: Context) {
    prefs(context)
      .edit()
      .putBoolean(KEY_ACTIVATED, false)
      .remove(KEY_ACTIVATION_CODE)
      .apply()
    localProfileFlow.value = null
  }

  private fun readLocalProfileFromPrefs(sp: SharedPreferences, deviceId: String): UserProfile {
    val code = sp.getString(KEY_ACTIVATION_CODE, "") ?: ""
    return UserProfile(
      id = "local_driver",
      userId = "local_${deviceId}",
      email = sp.getString(KEY_EMAIL, "") ?: "",
      displayName = sp.getString(KEY_DRIVER_NAME, "Conductor")?.ifBlank { "Conductor" } ?: "Conductor",
      driverName = sp.getString(KEY_DRIVER_NAME, "") ?: "",
      phone = sp.getString(KEY_PHONE, "") ?: "",
      plate = sp.getString(KEY_PLATE, "") ?: "",
      activated = sp.getBoolean(KEY_ACTIVATED, false),
      activationCode = code,
      boundDeviceId = sp.getString(KEY_BOUND_DEVICE_ID, deviceId) ?: deviceId,
      vehicleType = sp.getString(KEY_VEHICLE_TYPE, VehicleType.CARRO.name) ?: VehicleType.CARRO.name,
      maxPickupMeters = sp.getLong(KEY_MAX_PICKUP_METERS, 1500L),
      maxTripMeters = sp.getLong(KEY_MAX_TRIP_METERS, 20000L),
      minPricePerKm = sp.getLong(KEY_MIN_PRICE_PER_KM, 2500L),
      minFare = sp.getLong(KEY_MIN_FARE, 10000L),
      minPassengerRating =
        java.lang.Double.longBitsToDouble(
          sp.getLong(KEY_MIN_PASSENGER_RATING, java.lang.Double.doubleToRawLongBits(4.0))
        ),
      minPassengerTrips = sp.getLong(KEY_MIN_PASSENGER_TRIPS, 10L),
      excludeStops = sp.getBoolean(KEY_EXCLUDE_STOPS, true),
      excludeNotes = sp.getBoolean(KEY_EXCLUDE_NOTES, true),
      passengersOnly = sp.getBoolean(KEY_PASSENGERS_ONLY, true),
      voiceEnabled = sp.getBoolean(KEY_VOICE_ENABLED, true),
      airportHighValueThreshold = sp.getLong(KEY_AIRPORT_THRESHOLD, 120000L),
      airportMinFare = sp.getLong(KEY_AIRPORT_MIN_FARE, 120000L),
      airportAutoAccept = sp.getBoolean(KEY_AIRPORT_AUTO_ACCEPT, true),
      cooldownNoDisponibleMs = sp.getLong(KEY_COOLDOWN_MS, 30000L),
    )
  }

  fun getLocalProfile(context: Context, deviceId: String): UserProfile {
    return localProfileFlow.value ?: readLocalProfileFromPrefs(prefs(context), deviceId).also {
      localProfileFlow.value = it
    }
  }

  fun observeLocalProfile(context: Context, deviceId: String): Flow<UserProfile> {
    if (localProfileFlow.value == null) getLocalProfile(context, deviceId)
    return kotlinx.coroutines.flow.flow {
      localProfileFlow.asStateFlow().collect { profile ->
        emit(profile ?: readLocalProfileFromPrefs(prefs(context), deviceId))
      }
    }
  }

  fun saveLocalProfile(context: Context, profile: UserProfile) {
    val sp = prefs(context)
    sp.edit()
      .putString(KEY_DRIVER_NAME, profile.driverName.trim().take(80))
      .putString(KEY_PHONE, profile.phone.trim().take(30))
      .putString(KEY_PLATE, profile.plate.trim().uppercase().take(16))
      .putString(KEY_VEHICLE_TYPE, VehicleType.safeFrom(profile.vehicleType).name)
      .putLong(KEY_MAX_PICKUP_METERS, profile.maxPickupMeters.coerceIn(100L, 50000L))
      .putLong(KEY_MAX_TRIP_METERS, profile.maxTripMeters.coerceIn(500L, 200000L))
      .putLong(KEY_MIN_PRICE_PER_KM, profile.minPricePerKm.coerceIn(100L, 100000L))
      .putLong(KEY_MIN_FARE, profile.minFare.coerceIn(500L, 2000000L))
      .putLong(
        KEY_MIN_PASSENGER_RATING,
        java.lang.Double.doubleToRawLongBits(profile.minPassengerRating.coerceIn(1.0, 5.0)),
      )
      .putLong(KEY_MIN_PASSENGER_TRIPS, profile.minPassengerTrips.coerceIn(0L, 50000L))
      .putBoolean(KEY_EXCLUDE_STOPS, profile.excludeStops)
      .putBoolean(KEY_EXCLUDE_NOTES, profile.excludeNotes)
      .putBoolean(KEY_PASSENGERS_ONLY, profile.passengersOnly)
      .putBoolean(KEY_VOICE_ENABLED, profile.voiceEnabled)
      .putLong(KEY_AIRPORT_THRESHOLD, profile.airportHighValueThreshold.coerceIn(0L, 5000000L))
      .putLong(KEY_AIRPORT_MIN_FARE, profile.airportMinFare.coerceIn(0L, 5000000L))
      .putBoolean(KEY_AIRPORT_AUTO_ACCEPT, profile.airportAutoAccept)
      .putLong(KEY_COOLDOWN_MS, profile.cooldownNoDisponibleMs.coerceIn(1000L, 120000L))
      .apply()
    val boundId = sp.getString(KEY_BOUND_DEVICE_ID, profile.boundDeviceId) ?: profile.boundDeviceId
    localProfileFlow.value = readLocalProfileFromPrefs(sp, boundId)
  }

  fun isDarkTheme(context: Context): Boolean = prefs(context).getBoolean(KEY_DARK_THEME, true)

  fun setDarkTheme(context: Context, dark: Boolean) {
    prefs(context).edit().putBoolean(KEY_DARK_THEME, dark).apply()
  }

  fun isGpsMonitoringEnabled(context: Context): Boolean =
    prefs(context).getBoolean(KEY_GPS_MONITORING, false)

  fun setGpsMonitoringEnabled(context: Context, enabled: Boolean) {
    prefs(context).edit().putBoolean(KEY_GPS_MONITORING, enabled).apply()
  }

  fun getCockpitDraft(context: Context): CockpitDraft {
    val sp = prefs(context)
    return CockpitDraft(
      pickupInput = sp.getString(KEY_SIM_PICKUP, "0.8 km") ?: "0.8 km",
      tripInput = sp.getString(KEY_SIM_TRIP, "6.2 km") ?: "6.2 km",
      fareInput = sp.getString(KEY_SIM_FARE, "14000") ?: "14000",
      ratingInput = sp.getString(KEY_SIM_RATING, "4.8") ?: "4.8",
      tripsInput = sp.getString(KEY_SIM_TRIPS, "24") ?: "24",
      destinationInput = sp.getString(KEY_SIM_DESTINATION, "Centro Empresarial") ?: "Centro Empresarial",
    )
  }

  fun saveCockpitDraft(context: Context, draft: CockpitDraft) {
    prefs(context)
      .edit()
      .putString(KEY_SIM_PICKUP, draft.pickupInput)
      .putString(KEY_SIM_TRIP, draft.tripInput)
      .putString(KEY_SIM_FARE, draft.fareInput)
      .putString(KEY_SIM_RATING, draft.ratingInput)
      .putString(KEY_SIM_TRIPS, draft.tripsInput)
      .putString(KEY_SIM_DESTINATION, draft.destinationInput)
      .apply()
  }

  fun getBlockedZones(context: Context): List<BlockedZone> {
    zonesFlow.value?.let { return it }
    val raw = prefs(context).getString(KEY_ZONES_JSON, "[]") ?: "[]"
    val parsed =
      runCatching {
        val arr = JSONArray(raw)
        buildList {
          for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val kwArr = obj.optJSONArray("keywords") ?: JSONArray()
            val keywords = buildList {
              for (j in 0 until kwArr.length()) {
                val kw = kwArr.optString(j, "")
                if (kw.isNotBlank()) add(kw)
              }
            }
            add(
              BlockedZone(
                id = obj.optString("id", ""),
                userId = obj.optString("userId", "local"),
                name = obj.optString("name", ""),
                keywords = keywords,
                latitude = if (obj.has("latitude") && !obj.isNull("latitude")) obj.optDouble("latitude") else null,
                longitude = if (obj.has("longitude") && !obj.isNull("longitude")) obj.optDouble("longitude") else null,
                radiusMeters = obj.optLong("radiusMeters", 800L),
                enabled = obj.optBoolean("enabled", true),
              )
            )
          }
        }
      }.getOrDefault(emptyList())
    zonesFlow.value = parsed
    return parsed
  }

  fun observeBlockedZones(context: Context): Flow<List<BlockedZone>> {
    if (zonesFlow.value == null) getBlockedZones(context)
    return kotlinx.coroutines.flow.flow {
      zonesFlow.asStateFlow().collect { list -> emit(list ?: emptyList()) }
    }
  }

  fun saveBlockedZones(context: Context, zones: List<BlockedZone>) {
    val sorted = zones.sortedBy { it.name.lowercase() }
    val arr = JSONArray()
    sorted.forEach { z ->
      val obj = JSONObject()
      obj.put("id", z.id)
      obj.put("userId", z.userId)
      obj.put("name", z.name)
      obj.put("keywords", JSONArray(z.keywords))
      if (z.latitude != null) obj.put("latitude", z.latitude)
      if (z.longitude != null) obj.put("longitude", z.longitude)
      obj.put("radiusMeters", z.radiusMeters)
      obj.put("enabled", z.enabled)
      arr.put(obj)
    }
    prefs(context).edit().putString(KEY_ZONES_JSON, arr.toString()).apply()
    zonesFlow.value = sorted
  }

  fun getScanEvents(context: Context): List<ScanEvent> {
    eventsFlow.value?.let { return it }
    val raw = prefs(context).getString(KEY_EVENTS_JSON, "[]") ?: "[]"
    val parsed =
      runCatching {
        val arr = JSONArray(raw)
        buildList {
          for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            add(
              ScanEvent(
                id = obj.optString("id", ""),
                userId = obj.optString("userId", "local"),
                action = obj.optString("action", ScanAction.RECHAZADO.name),
                summary = obj.optString("summary", ""),
                pickupMeters = obj.optLong("pickupMeters", 0L),
                tripMeters = obj.optLong("tripMeters", 0L),
                totalMeters = obj.optLong("totalMeters", 0L),
                fare = obj.optLong("fare", 0L),
                counterFare = obj.optLong("counterFare", 0L),
                pricePerKm = obj.optLong("pricePerKm", 0L),
              )
            )
          }
        }
      }.getOrDefault(emptyList())
    eventsFlow.value = parsed
    return parsed
  }

  fun observeScanEvents(context: Context): Flow<List<ScanEvent>> {
    if (eventsFlow.value == null) getScanEvents(context)
    return kotlinx.coroutines.flow.flow {
      eventsFlow.asStateFlow().collect { list -> emit(list ?: emptyList()) }
    }
  }

  fun addScanEvent(context: Context, event: ScanEvent) {
    val current = getScanEvents(context)
    val updated = (listOf(event) + current).take(40)
    val arr = JSONArray()
    updated.forEach { e ->
      val obj = JSONObject()
      obj.put("id", e.id)
      obj.put("userId", e.userId)
      obj.put("action", e.action)
      obj.put("summary", e.summary)
      obj.put("pickupMeters", e.pickupMeters)
      obj.put("tripMeters", e.tripMeters)
      obj.put("totalMeters", e.totalMeters)
      obj.put("fare", e.fare)
      obj.put("counterFare", e.counterFare)
      obj.put("pricePerKm", e.pricePerKm)
      arr.put(obj)
    }
    prefs(context).edit().putString(KEY_EVENTS_JSON, arr.toString()).apply()
    eventsFlow.value = updated
  }
}
