package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.DeviceIdentifier
import com.example.data.RutaPilotRepository
import com.example.data.UserProfile
import com.example.location.ZoneProximityMonitor
import com.example.ui.RutaPilotViewModel
import com.example.ui.UiState
import com.example.ui.screens.AccountAndAdminScreen
import com.example.ui.screens.ActivationGateScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CockpitScreen
import com.example.ui.screens.FiltersScreen
import com.example.ui.screens.ZonesScreen
import com.example.ui.screens.signOutUser
import com.example.ui.theme.RutaPilotTheme
import com.example.voice.VoiceAnnouncer
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class MainTab(val label: String, val icon: ImageVector, val tag: String) {
  COCKPIT("Cabina", Icons.Filled.Radar, "nav_cockpit"),
  FILTERS("Filtros", Icons.Filled.Tune, "nav_filters"),
  ZONES("Zonas", Icons.Filled.LocationOff, "nav_zones"),
  ACCOUNT("Cuenta", Icons.Filled.Person, "nav_account"),
}

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
  val listener = FirebaseAuth.AuthStateListener { auth -> trySend(auth.currentUser) }
  addAuthStateListener(listener)
  awaitClose { removeAuthStateListener(listener) }
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    VoiceAnnouncer.init(applicationContext)

    var firebaseInitError: String? = null
    try {
      val initialized = FirebaseApp.initializeApp(this)
      if (initialized == null && FirebaseApp.getApps(this).isEmpty()) {
        firebaseInitError =
          "Falta configurar app/google-services.json para el proyecto ouro-indriver."
      } else {
        FirebaseFirestore.getInstance()
      }
    } catch (e: Exception) {
      firebaseInitError = e.localizedMessage ?: "Error inicializando Firebase."
    }

    setContent {
      var darkTheme by remember { mutableStateOf(true) }
      RutaPilotTheme(darkTheme = darkTheme) {
        if (firebaseInitError != null) {
          FirebaseConfigErrorScreen(errorMessage = firebaseInitError)
        } else {
          AppRoot(
            darkTheme = darkTheme,
            onToggleTheme = { darkTheme = it },
          )
        }
      }
    }
  }
}

@Composable
fun FirebaseConfigErrorScreen(errorMessage: String) {
  val context = LocalContext.current
  Scaffold(
    modifier = Modifier.fillMaxSize(),
    containerColor = MaterialTheme.colorScheme.background,
  ) { innerPadding ->
    Box(
      modifier = Modifier.fillMaxSize().padding(innerPadding).padding(24.dp),
      contentAlignment = Alignment.Center,
    ) {
      Card(
        modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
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
              imageVector = Icons.Filled.Warning,
              contentDescription = "Error de configuración Firebase",
              tint = MaterialTheme.colorScheme.error,
            )
            Text(
              text = "Configuración Firebase pendiente",
              style = MaterialTheme.typography.titleLarge,
            )
          }
          Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          Button(
            onClick = {
              val url = context.getString(R.string.web_portal_url)
              context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            },
            modifier = Modifier.fillMaxWidth().minimumInteractiveComponentSize(),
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

@Composable
fun AppRoot(
  darkTheme: Boolean,
  onToggleTheme: (Boolean) -> Unit,
  authOverride: FirebaseAuth? = null,
) {
  val authResult = remember(authOverride) {
    runCatching { authOverride ?: Firebase.auth }
  }
  val auth = authResult.getOrNull()
  if (auth == null) {
    FirebaseConfigErrorScreen(
      errorMessage = authResult.exceptionOrNull()?.localizedMessage
        ?: "No se pudo inicializar FirebaseAuth."
    )
    return
  }

  val currentUser by
    auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
  val user = currentUser

  if (user == null) {
    AuthScreen(onAuthSuccess = {})
  } else {
    key(user.uid) {
      AuthenticatedApp(
        currentUser = user,
        darkTheme = darkTheme,
        onToggleTheme = onToggleTheme,
      )
    }
  }
}

@Composable
fun AuthenticatedApp(
  currentUser: FirebaseUser,
  darkTheme: Boolean,
  onToggleTheme: (Boolean) -> Unit,
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val credentialManager = remember(context) { CredentialManager.create(context) }
  val deviceId = remember(context) { DeviceIdentifier.getBoundDeviceId(context) }

  val vm: RutaPilotViewModel =
    viewModel(
      key = currentUser.uid,
      factory =
        viewModelFactory {
          initializer {
            val db = FirebaseFirestore.getInstance()
            val repo = RutaPilotRepository(db)
            RutaPilotViewModel(repo, currentUser.uid, deviceId)
          }
        },
    )

  val profileState by vm.profileState.collectAsStateWithLifecycle()
  val zonesState by vm.blockedZonesState.collectAsStateWithLifecycle()
  val eventsState by vm.scanEventsState.collectAsStateWithLifecycle()
  val adminCodesState by vm.adminCodesState.collectAsStateWithLifecycle()
  val telemetry by vm.telemetry.collectAsStateWithLifecycle()
  val voiceEnabled by vm.voiceEnabled.collectAsStateWithLifecycle()
  val isAdmin by vm.isAdmin.collectAsStateWithLifecycle()
  val isSubmitting by vm.isSubmitting.collectAsStateWithLifecycle()
  val feedbackMessage by vm.feedbackMessage.collectAsStateWithLifecycle()

  var gpsMonitoringEnabled by remember { mutableStateOf(false) }
  val locationMonitor = remember(context) { ZoneProximityMonitor(context) }

  DisposableEffect(gpsMonitoringEnabled) {
    if (gpsMonitoringEnabled) {
      locationMonitor.start()
    } else {
      locationMonitor.stop()
    }
    onDispose { locationMonitor.stop() }
  }

  val onSignOut: () -> Unit = {
    locationMonitor.stop()
    vm.toggleScanner(false)
    signOutUser(credentialManager, scope)
  }

  when (val prof = profileState) {
    is UiState.Loading -> {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
      }
    }

    is UiState.Error -> {
      ActivationGateScreen(
        email = currentUser.email ?: "",
        initialDriverName = currentUser.displayName ?: "",
        initialPhone = "",
        initialPlate = "",
        deviceId = deviceId,
        isAdmin = isAdmin,
        isSubmitting = isSubmitting,
        feedbackMessage = prof.message,
        adminCodes = (adminCodesState as? UiState.Success)?.data ?: emptyList(),
        onRedeemCode = vm::redeemCode,
        onGenerateAdminCode = vm::generateAdminCode,
        onSignOut = onSignOut,
        onClearFeedback = vm::clearFeedback,
      )
    }

    is UiState.Success -> {
      val profile = prof.data ?: UserProfile(userId = currentUser.uid, email = currentUser.email ?: "")
      val isDeviceBound =
        profile.activated &&
          (profile.boundDeviceId.isBlank() || profile.boundDeviceId == deviceId)

      if (!isDeviceBound) {
        ActivationGateScreen(
          email = currentUser.email ?: "",
          initialDriverName = profile.driverName.ifBlank { currentUser.displayName ?: "" },
          initialPhone = profile.phone,
          initialPlate = profile.plate,
          deviceId = deviceId,
          isAdmin = isAdmin,
          isSubmitting = isSubmitting,
          feedbackMessage = feedbackMessage,
          adminCodes = (adminCodesState as? UiState.Success)?.data ?: emptyList(),
          onRedeemCode = vm::redeemCode,
          onGenerateAdminCode = vm::generateAdminCode,
          onSignOut = onSignOut,
          onClearFeedback = vm::clearFeedback,
        )
      } else {
        var currentTab by remember { mutableStateOf(MainTab.COCKPIT) }
        val snackbarHostState = remember { SnackbarHostState() }

        LaunchedEffect(feedbackMessage) {
          val msg = feedbackMessage ?: return@LaunchedEffect
          snackbarHostState.showSnackbar(msg)
          vm.clearFeedback()
        }

        BackHandler(enabled = currentTab != MainTab.COCKPIT) {
          currentTab = MainTab.COCKPIT
        }

        val zones = (zonesState as? UiState.Success)?.data ?: emptyList()
        val events = (eventsState as? UiState.Success)?.data ?: emptyList()
        val adminCodes = (adminCodesState as? UiState.Success)?.data ?: emptyList()

        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
          val useRail = maxWidth >= 680.dp
          Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
              if (!useRail) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                  MainTab.entries.forEach { tab ->
                    NavigationBarItem(
                      selected = currentTab == tab,
                      onClick = { currentTab = tab },
                      icon = { Icon(tab.icon, contentDescription = tab.label) },
                      label = { Text(tab.label) },
                      modifier = Modifier.testTag(tab.tag),
                    )
                  }
                }
              }
            },
          ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
              if (useRail) {
                NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                  MainTab.entries.forEach { tab ->
                    NavigationRailItem(
                      selected = currentTab == tab,
                      onClick = { currentTab = tab },
                      icon = { Icon(tab.icon, contentDescription = tab.label) },
                      label = { Text(tab.label) },
                      modifier = Modifier.testTag(tab.tag),
                    )
                  }
                }
              }

              Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                when (currentTab) {
                  MainTab.COCKPIT ->
                    CockpitScreen(
                      profile = profile,
                      telemetry = telemetry,
                      voiceEnabled = voiceEnabled,
                      events = events,
                      onToggleScanner = vm::toggleScanner,
                      onToggleVoice = { vm.toggleVoiceQuick(profile) },
                      onToggleBubble = vm::toggleBubble,
                      onSimulateOffer = vm::simulateRideOffer,
                      onSimulateNoDisponible = vm::simulateNoDisponible,
                      onSimulateRideRated = vm::simulateRideRatedAndResume,
                    )

                  MainTab.FILTERS ->
                    FiltersScreen(
                      profile = profile,
                      isSubmitting = isSubmitting,
                      onSaveSettings = vm::saveProfileSettings,
                    )

                  MainTab.ZONES ->
                    ZonesScreen(
                      zones = zones,
                      telemetry = telemetry,
                      gpsMonitoringEnabled = gpsMonitoringEnabled,
                      onToggleGpsMonitoring = { gpsMonitoringEnabled = it },
                      onAddZone = vm::addBlockedZone,
                      onToggleZone = vm::toggleZone,
                      onDeleteZone = vm::deleteZone,
                    )

                  MainTab.ACCOUNT ->
                    AccountAndAdminScreen(
                      profile = profile,
                      deviceId = deviceId,
                      isAdmin = isAdmin,
                      darkTheme = darkTheme,
                      adminCodes = adminCodes,
                      isSubmitting = isSubmitting,
                      onToggleTheme = onToggleTheme,
                      onSaveProfile = vm::saveProfileSettings,
                      onGenerateAdminCode = vm::generateAdminCode,
                      onRevokeAdminCode = vm::revokeAdminCode,
                      onSignOut = onSignOut,
                    )
                }
              }
            }
          }
        }
      }
    }
  }
}
