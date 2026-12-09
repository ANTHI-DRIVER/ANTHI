package com.example.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.OuroFirebase
import com.example.R
import com.example.data.ActivationCode
import com.example.data.LocalSessionStore
import com.example.data.RutaPilotRepository
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.launch

fun signOutUser(
  context: Context,
  onComplete: () -> Unit = {},
) {
  LocalSessionStore.clearActivation(context)
  runCatching { Firebase.auth.signOut() }
  onComplete()
}

@Composable
fun AuthScreen(onAuthSuccess: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var codeInput by remember { mutableStateOf("") }
  var isLoading by remember { mutableStateOf(false) }
  var errorMsg by remember { mutableStateOf<String?>(null) }

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding).statusBarsPadding(),
      contentAlignment = Alignment.Center,
    ) {
      Column(
        modifier =
          Modifier.widthIn(max = 520.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
      ) {
        Box(
          modifier = Modifier.fillMaxWidth().height(190.dp).clip(RoundedCornerShape(24.dp)),
        ) {
          Image(
            painter = painterResource(id = R.drawable.img_cockpit_banner_1796777605345),
            contentDescription = "Cabina RutaPilot",
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
          )
          Box(
            modifier =
              Modifier.fillMaxSize()
                .background(
                  Brush.verticalGradient(
                    listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = 0.92f))
                  )
                ),
          )
          Column(
            modifier = Modifier.align(Alignment.BottomStart).padding(16.dp),
          ) {
            Text(
              text = "RUTAPILOT",
              style = MaterialTheme.typography.headlineLarge,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text = "Escaneo, cálculo en metros y manos libres para inDriver",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onBackground,
            )
          }
        }

        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
          shape = RoundedCornerShape(20.dp),
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
              Icon(
                imageVector = Icons.Filled.VerifiedUser,
                contentDescription = "Acceso con código de activación",
                tint = MaterialTheme.colorScheme.primary,
              )
              Text(
                text = "Acceso con Código de Activación",
                style = MaterialTheme.typography.titleLarge,
              )
            }
            Text(
              text =
                "Ingresa el código generado en el Panel Ouro para validar tu licencia en Firebase y abrir el radar.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
              value = codeInput,
              onValueChange = { raw ->
                codeInput = raw.replace(Regex("\\s+"), "").uppercase().take(32)
                errorMsg = null
              },
              label = { Text("Código de activación (ej. RP-XXXX-XXXX)") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
              leadingIcon = {
                Icon(Icons.Filled.Key, contentDescription = "Código de activación")
              },
              modifier = Modifier.fillMaxWidth().testTag("activation_code_input"),
            )

            if (errorMsg != null) {
              Text(
                text = errorMsg!!,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
              )
            }

            Button(
              onClick = {
                val cleaned = codeInput.replace(Regex("\\s+"), "").uppercase()
                if (cleaned.isEmpty()) {
                  errorMsg = "Escribe el código de activación generado en el Panel Ouro."
                  return@Button
                }
                isLoading = true
                errorMsg = null
                scope.launch {
                  OuroFirebase.ensureInitialized(context)
                  val res = RutaPilotRepository(context).activateDirectWithCode(cleaned)
                  isLoading = false
                  res.fold(
                    onSuccess = { onAuthSuccess() },
                    onFailure = { err ->
                      errorMsg = err.message ?: "No se pudo validar el código de activación."
                    },
                  )
                }
              },
              enabled = !isLoading,
              modifier =
                Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("activate_code_button"),
              colors =
                ButtonDefaults.buttonColors(
                  containerColor = MaterialTheme.colorScheme.primary,
                  contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
              if (isLoading) {
                CircularProgressIndicator(
                  modifier = Modifier.size(22.dp),
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                )
              } else {
                Text("Activar Código", fontWeight = FontWeight.Bold)
              }
            }

            OutlinedButton(
              onClick = {
                val url = context.getString(R.string.web_portal_url)
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
              },
              modifier =
                Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("open_web_portal_button"),
            ) {
              Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = "Abrir portal web",
                modifier = Modifier.size(18.dp),
              )
              Spacer(Modifier.size(8.dp))
              Text("Abrir portal web")
            }
          }
        }
      }
    }
  }
}

@Composable
fun ActivationGateScreen(
  email: String,
  initialDriverName: String,
  initialPhone: String,
  initialPlate: String,
  deviceId: String,
  isAdmin: Boolean,
  isSubmitting: Boolean,
  feedbackMessage: String?,
  adminCodes: List<ActivationCode>,
  onRedeemCode: (code: String, driverName: String, phone: String, plate: String) -> Unit,
  onGenerateAdminCode: (String, String) -> Unit,
  onSignOut: () -> Unit,
  onClearFeedback: () -> Unit,
) {
  var driverNameInput by remember(initialDriverName) { mutableStateOf(initialDriverName) }
  var phoneInput by remember(initialPhone) { mutableStateOf(initialPhone) }
  var plateInput by remember(initialPlate) { mutableStateOf(initialPlate) }
  var codeInput by remember { mutableStateOf("") }
  var showAdminGenerator by remember { mutableStateOf(false) }
  var assignEmail by remember { mutableStateOf(email) }
  var note by remember { mutableStateOf("Activación inicial") }

  val isFormValid =
    driverNameInput.trim().length >= 2 &&
      phoneInput.trim().length >= 7 &&
      plateInput.trim().length >= 4 &&
      codeInput.trim().length >= 4

  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding).statusBarsPadding(),
      contentAlignment = Alignment.Center,
    ) {
      Column(
        modifier =
          Modifier.widthIn(max = 560.dp)
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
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
            Icon(
              imageVector = Icons.Filled.Lock,
              contentDescription = "Activación requerida",
              tint = MaterialTheme.colorScheme.secondary,
              modifier = Modifier.size(28.dp),
            )
            Text(
              text = "Activación requerida",
              style = MaterialTheme.typography.headlineMedium,
            )
          }
          TextButton(
            onClick = onSignOut,
            modifier = Modifier.minimumInteractiveComponentSize().testTag("activation_signout_btn"),
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ExitToApp,
              contentDescription = "Cerrar sesión",
              modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.size(6.dp))
            Text("Salir")
          }
        }

        Card(
          colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        ) {
          Column(
            modifier = Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
          ) {
            Text(
              text = "Cuenta: ${email.ifBlank { "Usuario autenticado" }}",
              style = MaterialTheme.typography.titleMedium,
            )
            Text(
              text = "Dispositivo vinculado: $deviceId",
              style = MaterialTheme.typography.labelSmall,
              color = MaterialTheme.colorScheme.primary,
            )
            Text(
              text =
                "Completa tus 3 datos básicos e ingresa el código de administrador para desbloquear y vincular el equipo.",
              style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            OutlinedTextField(
              value = driverNameInput,
              onValueChange = {
                driverNameInput = it
                onClearFeedback()
              },
              label = { Text("Nombre del conductor") },
              singleLine = true,
              keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
              leadingIcon = { Icon(Icons.Filled.Person, contentDescription = "Nombre") },
              modifier = Modifier.fillMaxWidth().testTag("activation_driver_name_input"),
            )

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
              OutlinedTextField(
                value = phoneInput,
                onValueChange = {
                  phoneInput = it.filter { ch -> ch.isDigit() || ch == '+' }.take(20)
                  onClearFeedback()
                },
                label = { Text("Celular") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                leadingIcon = { Icon(Icons.Filled.Phone, contentDescription = "Celular") },
                modifier = Modifier.weight(1.2f).testTag("activation_phone_input"),
              )
              OutlinedTextField(
                value = plateInput,
                onValueChange = {
                  plateInput = it.uppercase().filter { ch -> ch.isLetterOrDigit() || ch == '-' }.take(12)
                  onClearFeedback()
                },
                label = { Text("Placa") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
                leadingIcon = { Icon(Icons.Filled.DirectionsCar, contentDescription = "Placa") },
                modifier = Modifier.weight(0.9f).testTag("activation_plate_input"),
              )
            }

            OutlinedTextField(
              value = codeInput,
              onValueChange = {
                codeInput = it.uppercase()
                onClearFeedback()
              },
              label = { Text("Código de administrador (ej. RP-XXXX-XXXX)") },
              singleLine = true,
              leadingIcon = {
                Icon(Icons.Filled.Key, contentDescription = "Código")
              },
              modifier = Modifier.fillMaxWidth().testTag("activation_code_input"),
            )

            if (feedbackMessage != null) {
              Text(
                text = feedbackMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.secondary,
              )
            }

            Button(
              onClick = {
                onRedeemCode(codeInput, driverNameInput, phoneInput, plateInput)
              },
              enabled = !isSubmitting && isFormValid,
              modifier =
                Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("activate_device_button"),
            ) {
              if (isSubmitting) {
                CircularProgressIndicator(
                  modifier = Modifier.size(20.dp),
                  color = MaterialTheme.colorScheme.onPrimary,
                  strokeWidth = 2.dp,
                )
              } else {
                Text("Validar y desbloquear panel")
              }
            }
          }
        }

        if (isAdmin) {
          OutlinedButton(
            onClick = { showAdminGenerator = !showAdminGenerator },
            modifier =
              Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("toggle_admin_generator"),
          ) {
            Icon(
              imageVector = Icons.Filled.AdminPanelSettings,
              contentDescription = "Administrador",
            )
            Spacer(Modifier.size(8.dp))
            Text(if (showAdminGenerator) "Ocultar generador admin" else "Generar código (Modo Admin)")
          }

          if (showAdminGenerator) {
            Card(
              colors =
                CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
              Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
              ) {
                Text(
                  text = "Generador de códigos de administrador",
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                )
                OutlinedTextField(
                  value = assignEmail,
                  onValueChange = { assignEmail = it },
                  label = { Text("Correo asignado (opcional)") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("admin_assign_email_input"),
                )
                OutlinedTextField(
                  value = note,
                  onValueChange = { note = it },
                  label = { Text("Nota") },
                  singleLine = true,
                  modifier = Modifier.fillMaxWidth().testTag("admin_note_input"),
                )
                Button(
                  onClick = { onGenerateAdminCode(assignEmail, note) },
                  enabled = !isSubmitting,
                  modifier =
                    Modifier.fillMaxWidth().minimumInteractiveComponentSize().testTag("admin_generate_code_btn"),
                ) {
                  Text("Generar código nuevo")
                }

                adminCodes.take(5).forEach { item ->
                  Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                  ) {
                    Column(modifier = Modifier.weight(1f)) {
                      Text(
                        text = item.code,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                      )
                      Text(
                        text = "${item.status} ${item.note}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                      )
                    }
                    if (item.status == "ACTIVE") {
                      TextButton(
                        onClick = { codeInput = item.code },
                        modifier = Modifier.minimumInteractiveComponentSize(),
                      ) {
                        Text("Usar")
                      }
                    }
                  }
                }
              }
            }
          }
        }
      }
    }
  }
}
