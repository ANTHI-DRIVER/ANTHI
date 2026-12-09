package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.UserProfile
import com.example.data.VehicleType

@Composable
fun FiltersScreen(
  profile: UserProfile,
  isSubmitting: Boolean,
  onSaveSettings: (UserProfile) -> Unit,
  onAutoSaveSettings: (UserProfile) -> Unit = onSaveSettings,
) {
  var vehicleType by remember { mutableStateOf(VehicleType.safeFrom(profile.vehicleType)) }
  var maxPickupMeters by remember { mutableStateOf(profile.maxPickupMeters.toString()) }
  var maxTripMeters by remember { mutableStateOf(profile.maxTripMeters.toString()) }
  var minPricePerKm by remember { mutableStateOf(profile.minPricePerKm.toString()) }
  var minFare by remember { mutableStateOf(profile.minFare.toString()) }
  var minRating by remember { mutableStateOf(profile.minPassengerRating.toString()) }
  var minTrips by remember { mutableStateOf(profile.minPassengerTrips.toString()) }
  var excludeStops by remember { mutableStateOf(profile.excludeStops) }
  var excludeNotes by remember { mutableStateOf(profile.excludeNotes) }
  var passengersOnly by remember { mutableStateOf(profile.passengersOnly) }
  var voiceEnabled by remember { mutableStateOf(profile.voiceEnabled) }
  var airportThreshold by remember { mutableStateOf(profile.airportHighValueThreshold.toString()) }
  var airportMinFare by remember { mutableStateOf(profile.airportMinFare.toString()) }
  var airportAutoAccept by remember { mutableStateOf(profile.airportAutoAccept) }
  var cooldownMs by remember { mutableStateOf(profile.cooldownNoDisponibleMs.toString()) }

  fun buildProfile(
    vType: VehicleType = vehicleType,
    pickupStr: String = maxPickupMeters,
    tripStr: String = maxTripMeters,
    perKmStr: String = minPricePerKm,
    fareStr: String = minFare,
    ratingStr: String = minRating,
    tripsStr: String = minTrips,
    stops: Boolean = excludeStops,
    notes: Boolean = excludeNotes,
    paxOnly: Boolean = passengersOnly,
    voice: Boolean = voiceEnabled,
    airThreshStr: String = airportThreshold,
    airMinStr: String = airportMinFare,
    airAuto: Boolean = airportAutoAccept,
    cdStr: String = cooldownMs,
  ): UserProfile =
    profile.copy(
      vehicleType = vType.name,
      maxPickupMeters = (pickupStr.toLongOrNull() ?: profile.maxPickupMeters).coerceIn(100L, 50000L),
      maxTripMeters = (tripStr.toLongOrNull() ?: profile.maxTripMeters).coerceIn(500L, 200000L),
      minPricePerKm = (perKmStr.toLongOrNull() ?: profile.minPricePerKm).coerceIn(100L, 100000L),
      minFare = (fareStr.toLongOrNull() ?: profile.minFare).coerceIn(500L, 2000000L),
      minPassengerRating =
        (ratingStr.replace(",", ".").toDoubleOrNull() ?: profile.minPassengerRating).coerceIn(1.0, 5.0),
      minPassengerTrips = (tripsStr.toLongOrNull() ?: profile.minPassengerTrips).coerceIn(0L, 50000L),
      excludeStops = stops,
      excludeNotes = notes,
      passengersOnly = paxOnly,
      voiceEnabled = voice,
      airportHighValueThreshold =
        (airThreshStr.toLongOrNull() ?: profile.airportHighValueThreshold).coerceIn(0L, 5000000L),
      airportMinFare = (airMinStr.toLongOrNull() ?: profile.airportMinFare).coerceIn(0L, 5000000L),
      airportAutoAccept = airAuto,
      cooldownNoDisponibleMs =
        (cdStr.toLongOrNull() ?: profile.cooldownNoDisponibleMs).coerceIn(1000L, 120000L),
    )

  LaunchedEffect(profile) {
    vehicleType = VehicleType.safeFrom(profile.vehicleType)
    if (maxPickupMeters.toLongOrNull() != profile.maxPickupMeters) maxPickupMeters = profile.maxPickupMeters.toString()
    if (maxTripMeters.toLongOrNull() != profile.maxTripMeters) maxTripMeters = profile.maxTripMeters.toString()
    if (minPricePerKm.toLongOrNull() != profile.minPricePerKm) minPricePerKm = profile.minPricePerKm.toString()
    if (minFare.toLongOrNull() != profile.minFare) minFare = profile.minFare.toString()
    if (minRating.replace(",", ".").toDoubleOrNull() != profile.minPassengerRating) {
      minRating = profile.minPassengerRating.toString()
    }
    if (minTrips.toLongOrNull() != profile.minPassengerTrips) minTrips = profile.minPassengerTrips.toString()
    excludeStops = profile.excludeStops
    excludeNotes = profile.excludeNotes
    passengersOnly = profile.passengersOnly
    voiceEnabled = profile.voiceEnabled
    if (airportThreshold.toLongOrNull() != profile.airportHighValueThreshold) {
      airportThreshold = profile.airportHighValueThreshold.toString()
    }
    if (airportMinFare.toLongOrNull() != profile.airportMinFare) {
      airportMinFare = profile.airportMinFare.toString()
    }
    airportAutoAccept = profile.airportAutoAccept
    if (cooldownMs.toLongOrNull() != profile.cooldownNoDisponibleMs) {
      cooldownMs = profile.cooldownNoDisponibleMs.toString()
    }
  }

  val latestProfile by rememberUpdatedState(profile)
  val latestAutoSave by rememberUpdatedState(onAutoSaveSettings)
  val latestDraft by rememberUpdatedState(buildProfile())
  DisposableEffect(Unit) {
    onDispose {
      if (latestDraft != latestProfile) {
        latestAutoSave(latestDraft)
      }
    }
  }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        Icon(
          imageVector = Icons.Filled.Tune,
          contentDescription = "Parámetros y filtros",
          tint = MaterialTheme.colorScheme.primary,
        )
        Text("Parámetros y filtros", style = MaterialTheme.typography.headlineMedium)
      }
    }

    // Modo vehículo
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text("Tipo de vehículo", style = MaterialTheme.typography.titleMedium)
          Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(
              selected = vehicleType == VehicleType.CARRO,
              onClick = {
                vehicleType = VehicleType.CARRO
                onAutoSaveSettings(buildProfile(vType = VehicleType.CARRO))
              },
              label = { Text("Carro") },
              leadingIcon = { Icon(Icons.Filled.DirectionsCar, contentDescription = "Carro") },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("vehicle_carro_chip"),
            )
            FilterChip(
              selected = vehicleType == VehicleType.MOTO,
              onClick = {
                vehicleType = VehicleType.MOTO
                onAutoSaveSettings(buildProfile(vType = VehicleType.MOTO))
              },
              label = { Text("Moto") },
              leadingIcon = { Icon(Icons.Filled.TwoWheeler, contentDescription = "Moto") },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("vehicle_moto_chip"),
            )
          }
        }
      }
    }

    // Distancias y tarifas
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Text("Distancias en metros y tarifas", style = MaterialTheme.typography.titleMedium)
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumericField(
              value = maxPickupMeters,
              onChange = {
                maxPickupMeters = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(pickupStr = it))
              },
              label = "Recogida máx (m)",
              tag = "filter_max_pickup",
              modifier = Modifier.weight(1f),
            )
            NumericField(
              value = maxTripMeters,
              onChange = {
                maxTripMeters = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(tripStr = it))
              },
              label = "Trayecto máx (m)",
              tag = "filter_max_trip",
              modifier = Modifier.weight(1f),
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumericField(
              value = minPricePerKm,
              onChange = {
                minPricePerKm = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(perKmStr = it))
              },
              label = "Mínimo $/km",
              tag = "filter_min_per_km",
              modifier = Modifier.weight(1f),
            )
            NumericField(
              value = minFare,
              onChange = {
                minFare = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(fareStr = it))
              },
              label = "Tarifa mínima",
              tag = "filter_min_fare",
              modifier = Modifier.weight(1f),
            )
          }
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
              value = minRating,
              onValueChange = {
                minRating = it
                if (it.replace(",", ".").toDoubleOrNull() != null) {
                  onAutoSaveSettings(buildProfile(ratingStr = it))
                }
              },
              label = { Text("Calificación mín.") },
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("filter_min_rating"),
            )
            NumericField(
              value = minTrips,
              onChange = {
                minTrips = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(tripsStr = it))
              },
              label = "Viajes mínimos",
              tag = "filter_min_trips",
              modifier = Modifier.weight(1f),
            )
          }
        }
      }
    }

    // Interruptores de exclusión y voz
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text("Filtros rápidos ON/OFF", style = MaterialTheme.typography.titleMedium)
          SwitchRow(
            title = "Excluir viajes con paradas",
            subtitle = "Omite servicios con múltiples paradas",
            checked = excludeStops,
            onCheckedChange = {
              excludeStops = it
              onAutoSaveSettings(buildProfile(stops = it))
            },
            tag = "switch_exclude_stops",
          )
          SwitchRow(
            title = "Excluir descripción / nota",
            subtitle = "Omite solicitudes con comentarios del pasajero",
            checked = excludeNotes,
            onCheckedChange = {
              excludeNotes = it
              onAutoSaveSettings(buildProfile(notes = it))
            },
            tag = "switch_exclude_notes",
          )
          SwitchRow(
            title = "Solo transporte de personas",
            subtitle = "Excluye paquetería, envíos y encomiendas",
            checked = passengersOnly,
            onCheckedChange = {
              passengersOnly = it
              onAutoSaveSettings(buildProfile(paxOnly = it))
            },
            tag = "switch_passengers_only",
          )
          SwitchRow(
            title = "Avisos de voz en español (TTS)",
            subtitle = "Anuncia eventos clave sin retrasar el escaneo",
            checked = voiceEnabled,
            onCheckedChange = {
              voiceEnabled = it
              onAutoSaveSettings(buildProfile(voice = it))
            },
            tag = "switch_voice_enabled",
          )
        }
      }
    }

    // Regla aeropuerto y estabilidad
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.FlightTakeoff,
              contentDescription = "Regla aeropuerto y alto valor",
              tint = MaterialTheme.colorScheme.secondary,
            )
            Text("Aeropuerto / Alto valor y estabilidad", style = MaterialTheme.typography.titleMedium)
          }
          Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            NumericField(
              value = airportThreshold,
              onChange = {
                airportThreshold = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(airThreshStr = it))
              },
              label = "Umbral alto valor",
              tag = "filter_airport_threshold",
              modifier = Modifier.weight(1f),
            )
            NumericField(
              value = airportMinFare,
              onChange = {
                airportMinFare = it
                if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(airMinStr = it))
              },
              label = "Tarifa esp. aeropuerto",
              tag = "filter_airport_min_fare",
              modifier = Modifier.weight(1f),
            )
          }
          SwitchRow(
            title = "Auto-aceptar aeropuerto / alto valor",
            subtitle = "Clic rápido si cumple tarifa especial y $/km",
            checked = airportAutoAccept,
            onCheckedChange = {
              airportAutoAccept = it
              onAutoSaveSettings(buildProfile(airAuto = it))
            },
            tag = "switch_airport_auto_accept",
          )
          NumericField(
            value = cooldownMs,
            onChange = {
              cooldownMs = it
              if (it.toLongOrNull() != null) onAutoSaveSettings(buildProfile(cdStr = it))
            },
            label = "Bloqueo NO DISPONIBLE (ms)",
            tag = "filter_cooldown_ms",
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
    }

    // Acciones Guardar / Restaurar valores iniciales
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        OutlinedButton(
          onClick = {
            vehicleType = VehicleType.CARRO
            maxPickupMeters = "1500"
            maxTripMeters = "20000"
            minPricePerKm = "2500"
            minFare = "10000"
            minRating = "4.0"
            minTrips = "10"
            excludeStops = true
            excludeNotes = true
            passengersOnly = true
            voiceEnabled = true
            airportThreshold = "120000"
            airportMinFare = "120000"
            airportAutoAccept = true
            cooldownMs = "30000"
            onSaveSettings(
              buildProfile(
                vType = VehicleType.CARRO,
                pickupStr = "1500",
                tripStr = "20000",
                perKmStr = "2500",
                fareStr = "10000",
                ratingStr = "4.0",
                tripsStr = "10",
                stops = true,
                notes = true,
                paxOnly = true,
                voice = true,
                airThreshStr = "120000",
                airMinStr = "120000",
                airAuto = true,
                cdStr = "30000",
              )
            )
          },
          modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("restore_defaults_btn"),
        ) {
          Icon(Icons.Filled.Restore, contentDescription = "Restaurar iniciales")
          Spacer(Modifier.size(6.dp))
          Text("Iniciales")
        }

        Button(
          onClick = { onSaveSettings(buildProfile()) },
          enabled = !isSubmitting,
          modifier = Modifier.weight(1.4f).minimumInteractiveComponentSize().testTag("save_filters_btn"),
        ) {
          Icon(Icons.Filled.Save, contentDescription = "Guardar")
          Spacer(Modifier.size(6.dp))
          Text("Guardar cambios")
        }
      }
    }
  }
}

@Composable
private fun NumericField(
  value: String,
  onChange: (String) -> Unit,
  label: String,
  tag: String,
  modifier: Modifier = Modifier,
) {
  OutlinedTextField(
    value = value,
    onValueChange = { onChange(it.filter(Char::isDigit)) },
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
    modifier = modifier.testTag(tag),
  )
}

@Composable
private fun SwitchRow(
  title: String,
  subtitle: String,
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  tag: String,
) {
  Row(
    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
      Text(text = title, style = MaterialTheme.typography.titleMedium)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    Switch(
      checked = checked,
      onCheckedChange = onCheckedChange,
      modifier = Modifier.testTag(tag),
    )
  }
}
