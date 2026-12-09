package com.example

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Tune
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.DeviceIdentifier
import com.example.data.LocalSessionStore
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
import com.google.firebase.FirebaseOptions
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

object OuroFirebase {
  fun ensureInitialized(context: Context) {
    val appCtx = context.applicationContext
    try {
      if (FirebaseApp.getApps(appCtx).isEmpty()) {
        val options =
          FirebaseOptions.Builder()
            .setProjectId("ouro-indriver")
            .setApplicationId("1:643395716295:web:8d314539a8d7f8fdd82ae2")
            .setApiKey("AIzaSyBOt6su9_sQXCu-YCdFei77_zlJkSsbho4")
            .setStorageBucket("ouro-indriver.firebasestorage.app")
            .setGcmSenderId("643395716295")
            .build()
        FirebaseApp.initializeApp(appCtx, options)
      }
      FirebaseFirestore.getInstance()
    } catch (_: Exception) {
      // Avoid startup crash if FirebaseApp was already initialized concurrently.
    }
  }
}

class MainActivity : ComponentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    VoiceAnnouncer.init(applicationContext)
    OuroFirebase.ensureInitialized(applicationContext)

    setContent {
      var darkTheme by remember { mutableStateOf(LocalSessionStore.isDarkTheme(applicationContext)) }
      RutaPilotTheme(darkTheme = darkTheme) {
        AppRoot(
          darkTheme = darkTheme,
          onToggleTheme = {
            darkTheme = it
            LocalSessionStore.setDarkTheme(applicationContext, it)
          },
        )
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
  val context = LocalContext.current
  val auth = remember(authOverride) { authOverride ?: Firebase.auth }
  val currentUser by
    auth.authStateFlow().collectAsStateWithLifecycle(initialValue = auth.currentUser)
  val localActivated by
    remember(context) { LocalSessionStore.observeActivated(context) }
      .collectAsStateWithLifecycle(initialValue = LocalSessionStore.isActivated(context))
  var manualUnlocked by remember { mutableStateOf(false) }

  val isUnlocked = localActivated || manualUnlocked || currentUser != null
  if (!isUnlocked) {
    AuthScreen(
      onAuthSuccess = {
        manualUnlocked = true
      }
    )
  } else {
    val sessionKey = currentUser?.uid ?: "local_code_session"
    key(sessionKey) {
      AuthenticatedApp(
        currentUser = currentUser,
        darkTheme = darkTheme,
        onToggleTheme = onToggleTheme,
        onSessionCleared = { manualUnlocked = false },
      )
    }
  }
}

@Composable
fun AuthenticatedApp(
  currentUser: FirebaseUser?,
  darkTheme: Boolean,
  onToggleTheme: (Boolean) -> Unit,
  onSessionCleared: () -> Unit = {},
) {
  val context = LocalContext.current
  val deviceId = remember(context) { DeviceIdentifier.getBoundDeviceId(context) }
  val sessionUid = currentUser?.uid ?: "local_$deviceId"

  val vm: RutaPilotViewModel =
    viewModel(
      key = sessionUid,
      factory =
        viewModelFactory {
          initializer {
            OuroFirebase.ensureInitialized(context)
            val db = FirebaseFirestore.getInstance()
            val repo =
              RutaPilotRepository(
                db = db,
                appContext = context.applicationContext,
                deviceId = deviceId,
              )
            RutaPilotViewModel(repo, sessionUid, deviceId)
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

  var gpsMonitoringEnabled by remember {
    mutableStateOf(LocalSessionStore.isGpsMonitoringEnabled(context))
  }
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
    signOutUser(context) {
      onSessionCleared()
    }
  }

  when (val prof = profileState) {
    is UiState.Loading -> {
      Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
      }
    }

    is UiState.Error -> {
      ActivationGateScreen(
        email = currentUser?.email ?: "",
        initialDriverName = currentUser?.displayName ?: "",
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
      val profile =
        prof.data ?: UserProfile(userId = sessionUid, email = currentUser?.email ?: "")
      val isDeviceBound =
        profile.activated &&
          (profile.boundDeviceId.isBlank() || profile.boundDeviceId == deviceId)

      if (!isDeviceBound) {
        ActivationGateScreen(
          email = currentUser?.email ?: "",
          initialDriverName = profile.driverName.ifBlank { currentUser?.displayName ?: "" },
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
                      onSaveSettings = { vm.saveProfileSettings(it, showFeedback = true) },
                      onAutoSaveSettings = { vm.saveProfileSettings(it, showFeedback = false) },
                    )

                  MainTab.ZONES ->
                    ZonesScreen(
                      zones = zones,
                      telemetry = telemetry,
                      gpsMonitoringEnabled = gpsMonitoringEnabled,
                      onToggleGpsMonitoring = {
                        gpsMonitoringEnabled = it
                        LocalSessionStore.setGpsMonitoringEnabled(context, it)
                      },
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
