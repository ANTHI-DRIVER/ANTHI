package com.example.ui.screens

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AddLocationAlt
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.accessibility.RuntimeTelemetry
import com.example.data.ActivationCode
import com.example.data.BlockedZone
import com.example.data.UserProfile
import com.example.location.ZoneProximityMonitor

@Composable
fun ZonesScreen(
  zones: List<BlockedZone>,
  telemetry: RuntimeTelemetry,
  gpsMonitoringEnabled: Boolean,
  onToggleGpsMonitoring: (Boolean) -> Unit,
  onAddZone: (String, String, Double?, Double?, Long) -> Unit,
  onToggleZone: (String, Boolean) -> Unit,
  onDeleteZone: (String) -> Unit,
) {
  val context = LocalContext.current
  val locationMonitor = remember(context) { ZoneProximityMonitor(context) }

  var name by remember { mutableStateOf("") }
  var keywords by remember { mutableStateOf("") }
  var radiusText by remember { mutableStateOf("800") }
  var latText by remember { mutableStateOf("") }
  var lngText by remember { mutableStateOf("") }
  var gpsStatusMsg by remember { mutableStateOf<String?>(null) }

  val permissionLauncher =
    rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
      val granted =
        result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
          result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
      if (granted) {
        onToggleGpsMonitoring(true)
        locationMonitor.fetchCurrentLocationOnce(
          onResult = { lat, lng ->
            latText = "%.5f".format(lat)
            lngText = "%.5f".format(lng)
            gpsStatusMsg = "Ubicación GPS obtenida."
          },
          onError = { err -> gpsStatusMsg = err },
        )
      } else {
        gpsStatusMsg = "Permiso de ubicación denegado; el bloqueo por texto sigue activo."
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
          imageVector = Icons.Filled.LocationOff,
          contentDescription = "Zonas bloqueadas",
          tint = MaterialTheme.colorScheme.error,
        )
        Text("Gestor de zonas bloqueadas", style = MaterialTheme.typography.headlineMedium)
      }
    }

    // Monitor GPS de cercanía
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
              Text("Aviso por cercanía o entrada GPS", style = MaterialTheme.typography.titleMedium)
              Text(
                text =
                  if (telemetry.driverLat != null)
                    "GPS activo (${"%.4f".format(telemetry.driverLat)}, ${"%.4f".format(telemetry.driverLng)})"
                  else "Emite alerta visual y de voz al acercarte a una zona bloqueada",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
              )
            }
            Switch(
              checked = gpsMonitoringEnabled,
              onCheckedChange = { enable ->
                if (enable && !locationMonitor.hasLocationPermission()) {
                  permissionLauncher.launch(
                    arrayOf(
                      Manifest.permission.ACCESS_COARSE_LOCATION,
                      Manifest.permission.ACCESS_FINE_LOCATION,
                    )
                  )
                } else {
                  onToggleGpsMonitoring(enable)
                }
              },
              modifier = Modifier.testTag("gps_zone_monitoring_switch"),
            )
          }
          if (gpsStatusMsg != null) {
            Text(
              text = gpsStatusMsg!!,
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.secondary,
            )
          }
        }
      }
    }

    // Formulario nueva zona
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(16.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Text("Agregar zona bloqueada", style = MaterialTheme.typography.titleMedium)
          OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("Nombre de zona (ej. Patio Bonito)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("zone_name_input"),
          )
          OutlinedTextField(
            value = keywords,
            onValueChange = { keywords = it },
            label = { Text("Palabras clave separadas por coma") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("zone_keywords_input"),
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = latText,
              onValueChange = { latText = it },
              label = { Text("Latitud (opc.)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              modifier = Modifier.weight(1f).testTag("zone_lat_input"),
            )
            OutlinedTextField(
              value = lngText,
              onValueChange = { lngText = it },
              label = { Text("Longitud (opc.)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              modifier = Modifier.weight(1f).testTag("zone_lng_input"),
            )
          }
          Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            OutlinedTextField(
              value = radiusText,
              onValueChange = { radiusText = it.filter(Char::isDigit) },
              label = { Text("Radio (m)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
              modifier = Modifier.weight(1f).testTag("zone_radius_input"),
            )
            OutlinedButton(
              onClick = {
                if (locationMonitor.hasLocationPermission()) {
                  locationMonitor.fetchCurrentLocationOnce(
                    onResult = { lat, lng ->
                      latText = "%.5f".format(lat)
                      lngText = "%.5f".format(lng)
                      gpsStatusMsg = "Coordenadas actuales cargadas."
                    },
                    onError = { err -> gpsStatusMsg = err },
                  )
                } else {
                  permissionLauncher.launch(
                    arrayOf(
                      Manifest.permission.ACCESS_COARSE_LOCATION,
                      Manifest.permission.ACCESS_FINE_LOCATION,
                    )
                  )
                }
              },
              modifier = Modifier.minimumInteractiveComponentSize().testTag("zone_use_gps_btn"),
            ) {
              Icon(Icons.Filled.GpsFixed, contentDescription = "Usar GPS actual")
              Spacer(Modifier.size(6.dp))
              Text("Mi GPS")
            }
          }
          Button(
            onClick = {
              val lat = latText.replace(",", ".").toDoubleOrNull()
              val lng = lngText.replace(",", ".").toDoubleOrNull()
              val radius = (radiusText.toLongOrNull() ?: 800L).coerceIn(100L, 50000L)
              onAddZone(name, keywords, lat, lng, radius)
              name = ""
              keywords = ""
            },
            enabled = name.isNotBlank(),
            modifier =
              Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("add_zone_btn"),
          ) {
            Icon(Icons.Filled.AddLocationAlt, contentDescription = "Agregar zona")
            Spacer(Modifier.size(8.dp))
            Text("Guardar zona bloqueada")
          }
        }
      }
    }

    // Lista de zonas guardadas
    if (zones.isEmpty()) {
      item {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
          Text(
            text = "Sin zonas bloqueadas configuradas.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
          )
        }
      }
    } else {
      items(zones, key = { it.id.ifEmpty { it.name } }) { zone ->
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          shape = RoundedCornerShape(16.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(zone.name, style = MaterialTheme.typography.titleMedium)
              if (zone.keywords.isNotEmpty()) {
                Text(
                  text = "Claves: ${zone.keywords.joinToString(", ")}",
                  style = MaterialTheme.typography.bodyMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
              val gpsLabel =
                if (zone.latitude != null && zone.longitude != null)
                  " • GPS ${"%.4f".format(zone.latitude)}, ${"%.4f".format(zone.longitude)}"
                else ""
              Text(
                text = "Radio ${zone.radiusMeters} m$gpsLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.secondary,
              )
            }
            Switch(
              checked = zone.enabled,
              onCheckedChange = { onToggleZone(zone.id, it) },
            )
            IconButton(
              onClick = { onDeleteZone(zone.id) },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(
                imageVector = Icons.Filled.Delete,
                contentDescription = "Eliminar zona",
                tint = MaterialTheme.colorScheme.error,
              )
            }
          }
        }
      }
    }
  }
}

@Composable
fun AccountAndAdminScreen(
  profile: UserProfile,
  deviceId: String,
  isAdmin: Boolean,
  darkTheme: Boolean,
  adminCodes: List<ActivationCode>,
  isSubmitting: Boolean,
  onToggleTheme: (Boolean) -> Unit,
  onSaveProfile: (UserProfile) -> Unit,
  onGenerateAdminCode: (String, String) -> Unit,
  onRevokeAdminCode: (String) -> Unit,
  onSignOut: () -> Unit,
) {
  val context = LocalContext.current
  var assignEmail by remember { mutableStateOf("") }
  var note by remember { mutableStateOf("") }
  var driverName by remember(profile.driverName) { mutableStateOf(profile.driverName) }
  var phone by remember(profile.phone) { mutableStateOf(profile.phone) }
  var plate by remember(profile.plate) { mutableStateOf(profile.plate) }

  LazyColumn(
    modifier = Modifier.fillMaxSize(),
    contentPadding = PaddingValues(16.dp),
    verticalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    item {
      Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
      ) {
        Column(
          modifier = Modifier.padding(18.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
          ) {
            Icon(
              imageVector = Icons.Filled.VerifiedUser,
              contentDescription = "Cuenta activada",
              tint = MaterialTheme.colorScheme.primary,
            )
            Text("Cuenta y licencia activa", style = MaterialTheme.typography.titleLarge)
          }
          Text("Correo: ${profile.email.ifBlank { "Activado por código" }}")
          Text(
            text = "Código vinculado: ${profile.activationCode.ifBlank { "Activo" }}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
          )
          Text(
            text = "ID dispositivo: $deviceId",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )

          OutlinedTextField(
            value = driverName,
            onValueChange = { driverName = it },
            label = { Text("Nombre del conductor") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("account_driver_name_input"),
          )
          Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
              value = phone,
              onValueChange = { phone = it.filter { ch -> ch.isDigit() || ch == '+' }.take(20) },
              label = { Text("Celular") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
              modifier = Modifier.weight(1.2f).testTag("account_phone_input"),
            )
            OutlinedTextField(
              value = plate,
              onValueChange = { plate = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(12) },
              label = { Text("Placa") },
              singleLine = true,
              modifier = Modifier.weight(0.9f).testTag("account_plate_input"),
            )
          }
          OutlinedButton(
            onClick = {
              onSaveProfile(
                profile.copy(
                  driverName = driverName.trim(),
                  phone = phone.trim(),
                  plate = plate.trim().uppercase(),
                )
              )
            },
            enabled = !isSubmitting && driverName.trim().length >= 2 && phone.trim().length >= 7 && plate.trim().length >= 4,
            modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("save_driver_data_btn"),
          ) {
            Text("Actualizar datos vinculados")
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
              Icon(Icons.Filled.DarkMode, contentDescription = "Tema oscuro")
              Text("Modo nocturno cabina", style = MaterialTheme.typography.titleMedium)
            }
            Switch(
              checked = darkTheme,
              onCheckedChange = onToggleTheme,
              modifier = Modifier.testTag("theme_toggle_switch"),
            )
          }

          OutlinedButton(
            onClick = {
              val url = context.getString(R.string.web_portal_url)
              context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            },
            modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize(),
          ) {
            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "Portal web")
            Spacer(Modifier.size(8.dp))
            Text("Portal web y descarga APK")
          }

          Button(
            onClick = onSignOut,
            modifier =
              Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("account_signout_btn"),
          ) {
            Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = "Cerrar sesión")
            Spacer(Modifier.size(8.dp))
            Text("Cerrar sesión")
          }
        }
      }
    }

    if (isAdmin) {
      item {
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          shape = RoundedCornerShape(18.dp),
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
                imageVector = Icons.Filled.AdminPanelSettings,
                contentDescription = "Administrador",
                tint = MaterialTheme.colorScheme.secondary,
              )
              Text("Códigos de administrador", style = MaterialTheme.typography.titleLarge)
            }
            OutlinedTextField(
              value = assignEmail,
              onValueChange = { assignEmail = it },
              label = { Text("Correo del conductor (opcional)") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("admin_tab_email_input"),
            )
            OutlinedTextField(
              value = note,
              onValueChange = { note = it },
              label = { Text("Nota o referencia") },
              singleLine = true,
              modifier = Modifier.fillMaxWidth().testTag("admin_tab_note_input"),
            )
            Button(
              onClick = {
                onGenerateAdminCode(assignEmail, note)
                assignEmail = ""
                note = ""
              },
              enabled = !isSubmitting,
              modifier =
                Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("admin_tab_generate_btn"),
            ) {
              Text("Generar nuevo código de activación")
            }
          }
        }
      }

      items(adminCodes, key = { it.code.ifEmpty { it.id } }) { codeItem ->
        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          shape = RoundedCornerShape(14.dp),
        ) {
          Row(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = codeItem.code,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
              )
              Text(
                text =
                  "${codeItem.status} • ${codeItem.assignedEmail.ifBlank { "Cualquier cuenta" }}",
                style = MaterialTheme.typography.bodyMedium,
              )
              if (codeItem.redeemedDeviceId.isNotBlank()) {
                Text(
                  text = "Dispositivo: ${codeItem.redeemedDeviceId}",
                  style = MaterialTheme.typography.labelSmall,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }
            }
            IconButton(
              onClick = {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("Código RutaPilot", codeItem.code))
              },
              modifier = Modifier.minimumInteractiveComponentSize(),
            ) {
              Icon(Icons.Filled.ContentCopy, contentDescription = "Copiar código")
            }
            if (codeItem.status == "ACTIVE") {
              TextButton(
                onClick = { onRevokeAdminCode(codeItem.code) },
                modifier = Modifier.minimumInteractiveComponentSize(),
              ) {
                Text("Revocar", color = MaterialTheme.colorScheme.error)
              }
            }
          }
        }
      }
    }
  }
}
