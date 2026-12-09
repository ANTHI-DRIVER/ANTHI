package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FlightTakeoff
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TwoWheeler
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.accessibility.RuntimeTelemetry
import com.example.accessibility.ScannerRuntimeBus
import com.example.data.LocalSessionStore
import com.example.data.ScanAction
import com.example.data.ScanEvent
import com.example.data.UserProfile
import com.example.data.VehicleType
import com.example.domain.OfferDecision
import com.example.domain.RideCalculationEngine
import com.example.domain.RideOfferInput
import com.example.permissions.DevicePermissionsChecker
import com.example.permissions.DevicePermissionsStatus

@Composable
fun CockpitScreen(
  profile: UserProfile,
  telemetry: RuntimeTelemetry,
  voiceEnabled: Boolean,
  events: List<ScanEvent>,
  onToggleScanner: (Boolean) -> Unit,
  onToggleVoice: () -> Unit,
  onToggleBubble: (Boolean) -> Unit,
  onSimulateOffer: (RideOfferInput) -> OfferDecision?,
  onSimulateNoDisponible: () -> Unit,
  onSimulateRideRated: () -> Unit,
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val vehicle = VehicleType.safeFrom(profile.vehicleType)

  var permStatus by remember { mutableStateOf(DevicePermissionsChecker.inspect(context)) }
  DisposableEffect(lifecycleOwner, context) {
    val refreshPermissions = {
      val inspected = DevicePermissionsChecker.inspect(context)
      permStatus = inspected
      ScannerRuntimeBus.setAccessibilityConnected(inspected.accessibilityEnabled)
    }
    refreshPermissions()
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        refreshPermissions()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  val initialDraft = remember(context) { LocalSessionStore.getCockpitDraft(context) }
  var pickupInput by remember { mutableStateOf(initialDraft.pickupInput) }
  var tripInput by remember { mutableStateOf(initialDraft.tripInput) }
  var fareInput by remember { mutableStateOf(initialDraft.fareInput) }
  var ratingInput by remember { mutableStateOf(initialDraft.ratingInput) }
  var tripsInput by remember { mutableStateOf(initialDraft.tripsInput) }
  var destinationInput by remember { mutableStateOf(initialDraft.destinationInput) }
  var lastSimDecision by remember { mutableStateOf<OfferDecision?>(null) }

  fun saveDraft(
    pickup: String = pickupInput,
    trip: String = tripInput,
    fare: String = fareInput,
    rating: String = ratingInput,
    trips: String = tripsInput,
    dest: String = destinationInput,
  ) {
    LocalSessionStore.saveCockpitDraft(
      context,
      LocalSessionStore.CockpitDraft(pickup, trip, fare, rating, trips, dest),
    )
  }

  val parsedPickupM = RideCalculationEngine.parseDistanceToMeters(pickupInput) ?: 0
  val parsedTripM = RideCalculationEngine.parseDistanceToMeters(tripInput) ?: 0
  val totalMetersPreview = RideCalculationEngine.computeTotalMeters(parsedPickupM, parsedTripM)
  val fareIntPreview = fareInput.toIntOrNull() ?: 0
  val ratePerKmPreview = RideCalculationEngine.computePricePerKm(fareIntPreview, totalMetersPreview)

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    // 1. Alerta de Zona Bloqueada (GPS o detección)
    item {
      AnimatedVisibility(visible = telemetry.zoneAlert != null) {
        val alert = telemetry.zoneAlert
        if (alert != null) {
          Card(
            colors =
              CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
            shape = RoundedCornerShape(16.dp),
          ) {
            Row(
              modifier = Modifier.fillMaxWidth().padding(14.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = "Alerta de zona bloqueada",
                tint = MaterialTheme.colorScheme.error,
              )
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text =
                    if (alert.isInside) "DENTRO DE ZONA BLOQUEADA"
                    else "CERCA DE ZONA BLOQUEADA",
                  style = MaterialTheme.typography.labelLarge,
                  color = MaterialTheme.colorScheme.error,
                )
                Text(
                  text = "${alert.zoneName} (${alert.distanceMeters} m)",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onErrorContainer,
                )
              }
            }
          }
        }
      }
    }

    // 2. Banner de bloqueo de 30000 ms tras NO DISPONIBLE
    item {
      AnimatedVisibility(visible = telemetry.lockoutRemainingMs > 0L) {
        val secondsLeft = (telemetry.lockoutRemainingMs + 999L) / 1000L
        Card(
          colors =
            CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
          shape = RoundedCornerShape(16.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column {
              Text(
                text = "BLOQUEO NO DISPONIBLE",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.secondary,
              )
              Text(
                text = "Reanudación automática en ${secondsLeft}s (${telemetry.lockoutRemainingMs} ms)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
              )
            }
          }
        }
      }
    }

    // 3. Tarjeta Hero de Control Manos Libres
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(22.dp),
      ) {
        Column(
          modifier = Modifier.padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Box(
                modifier =
                  Modifier.size(44.dp)
                    .clip(CircleShape)
                    .background(
                      if (telemetry.scannerEnabled) MaterialTheme.colorScheme.primaryContainer
                      else MaterialTheme.colorScheme.surfaceVariant
                    ),
                contentAlignment = Alignment.Center,
              ) {
                Icon(
                  imageVector = Icons.Filled.Radar,
                  contentDescription = "Estado del escáner",
                  tint =
                    if (telemetry.scannerEnabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              Column {
                Text(
                  text = telemetry.statusLabel,
                  style = MaterialTheme.typography.titleLarge,
                  color =
                    if (telemetry.scannerEnabled) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                )
                Text(
                  text = telemetry.lastSummary,
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            AssistChip(
              onClick = {},
              label = { Text(vehicle.label) },
              leadingIcon = {
                Icon(
                  imageVector =
                    if (vehicle == VehicleType.MOTO) Icons.Filled.TwoWheeler
                    else Icons.Filled.DirectionsCar,
                  contentDescription = vehicle.label,
                  modifier = Modifier.size(16.dp),
                )
              },
            )
            AssistChip(
              onClick = onToggleVoice,
              label = { Text(if (voiceEnabled) "Voz TTS ON" else "Voz TTS OFF") },
              leadingIcon = {
                Icon(
                  imageVector =
                    if (voiceEnabled) Icons.AutoMirrored.Filled.VolumeUp
                    else Icons.AutoMirrored.Filled.VolumeOff,
                  contentDescription = "Voz TTS",
                  modifier = Modifier.size(16.dp),
                )
              },
              modifier = Modifier.testTag("cockpit_voice_quick_chip"),
            )
          }

          Button(
            onClick = { onToggleScanner(!telemetry.scannerEnabled) },
            modifier =
              Modifier.fillMaxWidth().height(54.dp).testTag("master_scanner_toggle_button"),
            colors =
              ButtonDefaults.buttonColors(
                containerColor =
                  if (telemetry.scannerEnabled) MaterialTheme.colorScheme.error
                  else MaterialTheme.colorScheme.primary,
                contentColor =
                  if (telemetry.scannerEnabled) MaterialTheme.colorScheme.onError
                  else MaterialTheme.colorScheme.onPrimary,
              ),
          ) {
            Icon(
              imageVector =
                if (telemetry.scannerEnabled) Icons.Filled.Stop else Icons.Filled.PlayArrow,
              contentDescription = "Interruptor inicio escaneo",
            )
            Spacer(Modifier.size(8.dp))
            Text(
              text =
                if (telemetry.scannerEnabled) "DETENER ESCANEO MANOS LIBRES"
                else "INICIAR ESCANEO MANOS LIBRES",
              fontWeight = FontWeight.Bold,
            )
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text("Burbuja flotante con ícono", style = MaterialTheme.typography.titleMedium)
              Text(
                text =
                  if (permStatus.accessibilityEnabled) "Servicio de accesibilidad conectado"
                  else "Activa Accesibilidad para escanear la sábana",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = telemetry.bubbleVisible,
              onCheckedChange = onToggleBubble,
              modifier = Modifier.testTag("bubble_visibility_switch"),
            )
          }
        }
      }
    }

    // 3B. Checklist guiado de permisos en un solo APK (reevaluado en onResume) + Guía rápida OEM/Pantalla
    item {
      GuidedPermissionsChecklistCard(
        status = permStatus,
        onOpenBattery = { DevicePermissionsChecker.openBatteryOptimizationSettings(context) },
        onOpenOverlay = { DevicePermissionsChecker.openOverlaySettings(context) },
        onOpenAccessibility = { DevicePermissionsChecker.openAccessibilitySettings(context) },
        onOpenAppDetails = { DevicePermissionsChecker.openAppDetailsSettings(context) },
        onOpenDisplay = { DevicePermissionsChecker.openDisplaySettings(context) },
      )
    }

    // 4. Métricas rápidas de sesión
    item {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
      ) {
        StatMiniCard(
          label = "Escaneos",
          value = telemetry.scansCount.toString(),
          modifier = Modifier.weight(1f),
        )
        StatMiniCard(
          label = "Tomados",
          value = telemetry.acceptedCount.toString(),
          modifier = Modifier.weight(1f),
        )
        StatMiniCard(
          label = "Contraofertas",
          value = telemetry.counterOffersCount.toString(),
          modifier = Modifier.weight(1f),
        )
      }
    }

    // 5. Calculadora unificada en metros y prueba en vivo
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(20.dp),
      ) {
        Column(
          modifier = Modifier.padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.Speed,
              contentDescription = "Cálculo unificado en metros",
              tint = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Cálculo en metros y prueba de sábana",
              style = MaterialTheme.typography.titleLarge,
            )
          }

          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = pickupInput,
              onValueChange = {
                pickupInput = it
                saveDraft(pickup = it)
              },
              label = { Text("Recogida (m/km)") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("sim_pickup_input"),
            )
            OutlinedTextField(
              value = tripInput,
              onValueChange = {
                tripInput = it
                saveDraft(trip = it)
              },
              label = { Text("Trayecto (m/km)") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("sim_trip_input"),
            )
          }

          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = fareInput,
              onValueChange = {
                val filtered = it.filter(Char::isDigit)
                fareInput = filtered
                saveDraft(fare = filtered)
              },
              label = { Text("Tarifa ($)") },
              singleLine = true,
              modifier = Modifier.weight(1f).testTag("sim_fare_input"),
            )
            OutlinedTextField(
              value = ratingInput,
              onValueChange = {
                ratingInput = it
                saveDraft(rating = it)
              },
              label = { Text("Calif.") },
              singleLine = true,
              modifier = Modifier.weight(0.6f).testTag("sim_rating_input"),
            )
            OutlinedTextField(
              value = tripsInput,
              onValueChange = {
                val filtered = it.filter(Char::isDigit)
                tripsInput = filtered
                saveDraft(trips = filtered)
              },
              label = { Text("Viajes") },
              singleLine = true,
              modifier = Modifier.weight(0.6f).testTag("sim_trips_input"),
            )
          }

          OutlinedTextField(
            value = destinationInput,
            onValueChange = {
              destinationInput = it
              saveDraft(dest = it)
            },
            label = { Text("Destino / Zona (ej. Aeropuerto El Dorado)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("sim_dest_input"),
          )

          Row(
            modifier =
              Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column {
              Text("metros_totales", style = MaterialTheme.typography.labelSmall)
              Text(
                text = "$parsedPickupM + $parsedTripM = $totalMetersPreview m",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
              )
            }
            Column(horizontalAlignment = Alignment.End) {
              Text("valor_por_km", style = MaterialTheme.typography.labelSmall)
              Text(
                text = "$$ratePerKmPreview / km",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.secondary,
              )
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Button(
              onClick = {
                lastSimDecision =
                  onSimulateOffer(
                    RideOfferInput(
                      id = "sim_${System.currentTimeMillis()}",
                      pickupRaw = pickupInput,
                      tripRaw = tripInput,
                      fare = fareIntPreview,
                      passengerRating = ratingInput.replace(",", ".").toDoubleOrNull() ?: 4.8,
                      passengerTrips = tripsInput.toIntOrNull() ?: 20,
                      pickupAddress = "Ubicación actual",
                      destinationAddress = destinationInput,
                    )
                  )
              },
              modifier =
                Modifier.weight(1f).minimumInteractiveComponentSize().testTag("sim_evaluate_btn"),
            ) {
              Text("Evaluar / Voz")
            }
            OutlinedButton(
              onClick = onSimulateNoDisponible,
              modifier =
                Modifier.minimumInteractiveComponentSize().testTag("sim_nodisponible_btn"),
            ) {
              Text("Sim. 30s")
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            TextButton(
              onClick = {
                destinationInput = "Aeropuerto Internacional"
                tripInput = "18 km"
                fareInput = "120000"
                saveDraft(
                  trip = "18 km",
                  fare = "120000",
                  dest = "Aeropuerto Internacional",
                )
              },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Filled.FlightTakeoff, contentDescription = "Aeropuerto")
              Spacer(Modifier.size(4.dp))
              Text("Preset Aeropuerto")
            }
            TextButton(
              onClick = onSimulateRideRated,
              modifier = Modifier.minimumInteractiveComponentSize().testTag("sim_resume_rated_btn"),
            ) {
              Icon(Icons.Filled.CheckCircle, contentDescription = "Calificado")
              Spacer(Modifier.size(4.dp))
              Text("Calificar y reanudar")
            }
          }

          lastSimDecision?.let { decision ->
            val msg =
              when (decision) {
                is OfferDecision.AcceptFast ->
                  "ACEPTAR RÁPIDO: ${decision.reason} (${decision.totalMeters} m, ${decision.pricePerKm} $/km)"
                is OfferDecision.SendCounterOffer ->
                  "CONTRAOFERTA $${decision.counterFare}: ${decision.reason}"
                is OfferDecision.Reject -> "OMITIDO: ${decision.reason}"
              }
            Text(
              text = msg,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.primary,
              fontWeight = FontWeight.SemiBold,
            )
          }
        }
      }
    }

    // 6. Historial reciente de eventos
    item {
      Text(
        text = "Actividad reciente del escáner",
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(top = 4.dp),
      )
    }

    if (events.isEmpty()) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.LocationOn,
              contentDescription = "Sin actividad",
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              text = "Aún no hay eventos registrados. Inicia el escáner o evalúa una oferta.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }
    } else {
      items(events, key = { it.id.ifEmpty { "${it.summary}_${it.fare}" } }) { event ->
        val action = ScanAction.safeFrom(event.action)
        val badgeColor =
          when (action) {
            ScanAction.ACEPTADO, ScanAction.AEROPUERTO, ScanAction.REANUDADO ->
              MaterialTheme.colorScheme.primary
            ScanAction.CONTRAOFERTA -> MaterialTheme.colorScheme.secondary
            ScanAction.ZONA_BLOQUEADA, ScanAction.NO_DISPONIBLE -> MaterialTheme.colorScheme.error
            ScanAction.RECHAZADO -> MaterialTheme.colorScheme.onSurfaceVariant
          }
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          shape = RoundedCornerShape(14.dp),
        ) {
          Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
            ) {
              Text(
                text = action.label.uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = badgeColor,
              )
              if (event.totalMeters > 0) {
                Text(
                  text = "${event.totalMeters} m • ${event.pricePerKm} $/km",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            Spacer(Modifier.height(4.dp))
            Text(text = event.summary, style = MaterialTheme.typography.bodyMedium)
          }
        }
      }
    }
  }
}

@Composable
private fun GuidedPermissionsChecklistCard(
  status: DevicePermissionsStatus,
  onOpenBattery: () -> Unit,
  onOpenOverlay: () -> Unit,
  onOpenAccessibility: () -> Unit,
  onOpenAppDetails: () -> Unit,
  onOpenDisplay: () -> Unit,
) {
  var showGuide by remember(status.isChineseOemNeedingAutoStart) {
    mutableStateOf(status.isChineseOemNeedingAutoStart || !status.allCoreReady)
  }

  Card(
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(20.dp),
    modifier = Modifier.testTag("guided_permissions_card"),
  ) {
    Column(
      modifier = Modifier.padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Column(modifier = Modifier.weight(1f)) {
          Text(
            text = "Permisos guiados (1 APK)",
            style = MaterialTheme.typography.titleLarge,
          )
          Text(
            text =
              if (status.allCoreReady) "Todo listo. Puedes usar la app sin bloqueos."
              else "Toca cada pendiente; se valida automáticamente al volver.",
            style = MaterialTheme.typography.bodyMedium,
            color =
              if (status.allCoreReady) MaterialTheme.colorScheme.primary
              else MaterialTheme.colorScheme.onSurfaceVariant,
          )
        }
        TextButton(
          onClick = { showGuide = !showGuide },
          modifier = Modifier.minimumInteractiveComponentSize().testTag("toggle_oem_guide_btn"),
        ) {
          Text(if (showGuide) "Ocultar guía" else "Guía OEM")
          Spacer(Modifier.size(4.dp))
          Icon(
            imageVector = if (showGuide) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            contentDescription = "Guía rápida",
          )
        }
      }

      PermissionChecklistRow(
        icon = Icons.Filled.BatteryChargingFull,
        title = "Optimización de batería",
        subtitle =
          if (status.batteryOptimizationIgnored) "Sin restricciones (activo)"
          else "Configura Sin restricciones para evitar cierres",
        granted = status.batteryOptimizationIgnored,
        actionLabel = if (status.batteryOptimizationIgnored) "Listo" else "Configurar",
        tag = "perm_battery_row",
        onClick = onOpenBattery,
      )

      PermissionChecklistRow(
        icon = Icons.Filled.Layers,
        title = "Superposición en pantalla",
        subtitle =
          if (status.overlayAllowed) "Permitido (burbuja flotante habilitada)"
          else "Permite mostrar el ícono flotante sobre inDriver",
        granted = status.overlayAllowed,
        actionLabel = if (status.overlayAllowed) "Listo" else "Permitir",
        tag = "perm_overlay_row",
        onClick = onOpenOverlay,
      )

      PermissionChecklistRow(
        icon = Icons.Filled.AccessibilityNew,
        title = "Servicio de accesibilidad",
        subtitle =
          if (status.accessibilityEnabled) "Conectado y listo para escanear"
          else "Activa RutaPilot en Servicios instalados",
        granted = status.accessibilityEnabled,
        actionLabel = if (status.accessibilityEnabled) "Activo" else "Activar",
        tag = "perm_accessibility_row",
        onClick = onOpenAccessibility,
      )

      AnimatedVisibility(visible = showGuide) {
        Column(
          modifier =
            Modifier.fillMaxWidth()
              .clip(RoundedCornerShape(14.dp))
              .background(MaterialTheme.colorScheme.surfaceVariant)
              .padding(12.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.PhoneAndroid,
              contentDescription = "Guía Honor Huawei Xiaomi",
              tint = MaterialTheme.colorScheme.secondary,
            )
            Text(
              text = "Guía Honor / Huawei / Xiaomi (${status.manufacturer})",
              style = MaterialTheme.typography.titleMedium,
            )
          }
          Text(
            text =
              "1. En Ajustes > Aplicaciones > Inicio de aplicaciones: activa Gestión manual (Inicio automático, Inicio secundario y Ejecutar en segundo plano) para que no caiga la Accesibilidad.\n" +
                "2. Recomendación de pantalla: ajusta Tamaño de visualización en \"Pequeño\" para leer más ofertas en la sábana (opcional, no bloquea el uso).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
          ) {
            OutlinedButton(
              onClick = onOpenAppDetails,
              modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("oem_app_settings_btn"),
            ) {
              Text("Ajustes de app")
            }
            OutlinedButton(
              onClick = onOpenDisplay,
              modifier = Modifier.weight(1f).minimumInteractiveComponentSize().testTag("display_size_settings_btn"),
            ) {
              Text(
                if (status.isCompactDisplayRecommended) "Tamaño: Pequeño"
                else "Pantalla OK"
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PermissionChecklistRow(
  icon: ImageVector,
  title: String,
  subtitle: String,
  granted: Boolean,
  actionLabel: String,
  tag: String,
  onClick: () -> Unit,
) {
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .clip(RoundedCornerShape(14.dp))
        .background(MaterialTheme.colorScheme.surfaceVariant)
        .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(10.dp),
  ) {
    Icon(
      imageVector = if (granted) Icons.Filled.CheckCircle else icon,
      contentDescription = title,
      tint =
        if (granted) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.secondary,
    )
    Column(modifier = Modifier.weight(1f)) {
      Text(text = title, style = MaterialTheme.typography.titleMedium)
      Text(
        text = subtitle,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
    OutlinedButton(
      onClick = onClick,
      modifier = Modifier.minimumInteractiveComponentSize().testTag(tag),
    ) {
      Text(actionLabel)
    }
  }
}

@Composable
private fun StatMiniCard(label: String, value: String, modifier: Modifier = Modifier) {
  Card(
    modifier = modifier,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    shape = RoundedCornerShape(16.dp),
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      horizontalAlignment = Alignment.Start,
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.headlineMedium,
        color = MaterialTheme.colorScheme.primary,
      )
      Text(
        text = label,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}
