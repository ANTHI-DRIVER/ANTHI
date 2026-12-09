package com.example.ui

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.accessibility.RuntimeTelemetry
import com.example.accessibility.ScannerRuntimeBus
import com.example.data.ActivationCode
import com.example.data.BlockedZone
import com.example.data.RutaPilotRepository
import com.example.data.ScanAction
import com.example.data.ScanEvent
import com.example.data.UserProfile
import com.example.domain.OfferDecision
import com.example.domain.RideOfferInput
import com.example.voice.VoiceAnnouncer
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface UiState<out T> {
  data object Loading : UiState<Nothing>
  data class Success<T>(val data: T) : UiState<T>
  data class Error(val message: String) : UiState<Nothing>
}

class RutaPilotViewModel(
  private val repository: RutaPilotRepository,
  private val currentUserId: String,
  private val deviceId: String,
) : ViewModel() {

  val telemetry: StateFlow<RuntimeTelemetry> = ScannerRuntimeBus.telemetry
  val voiceEnabled: StateFlow<Boolean> = VoiceAnnouncer.voiceEnabled

  private val _isAdmin = MutableStateFlow(repository.isBootstrappedAdmin())
  val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

  private val _feedbackMessage = MutableStateFlow<String?>(null)
  val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

  private val _isSubmitting = MutableStateFlow(false)
  val isSubmitting: StateFlow<Boolean> = _isSubmitting.asStateFlow()

  val profileState: StateFlow<UiState<UserProfile?>> =
    repository
      .observeUserProfile()
      .map<UserProfile?, UiState<UserProfile?>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing profile", rootError)
        emit(UiState.Error(rootError.message ?: "Error cargando perfil"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  val blockedZonesState: StateFlow<UiState<List<BlockedZone>>> =
    repository
      .observeBlockedZones()
      .map<List<BlockedZone>, UiState<List<BlockedZone>>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing blocked zones", rootError)
        emit(UiState.Error(rootError.message ?: "Error cargando zonas bloqueadas"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  val scanEventsState: StateFlow<UiState<List<ScanEvent>>> =
    repository
      .observeScanEvents()
      .map<List<ScanEvent>, UiState<List<ScanEvent>>> { UiState.Success(it) }
      .catch { error ->
        val firestoreError =
          generateSequence(error) { it.cause }
            .filterIsInstance<FirebaseFirestoreException>()
            .firstOrNull()
        if (firestoreError == null && error is CancellationException) throw error
        val rootError = firestoreError ?: error
        Log.w(TAG, "Error observing scan events", rootError)
        emit(UiState.Error(rootError.message ?: "Error cargando historial"))
      }
      .stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
        initialValue = UiState.Loading,
      )

  val adminCodesState: StateFlow<UiState<List<ActivationCode>>> =
    if (repository.isBootstrappedAdmin()) {
      repository
        .observeAdminActivationCodes()
        .map<List<ActivationCode>, UiState<List<ActivationCode>>> { UiState.Success(it) }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val rootError = firestoreError ?: error
          Log.w(TAG, "Error observing admin codes", rootError)
          emit(UiState.Error(rootError.message ?: "Error cargando códigos"))
        }
        .stateIn(
          scope = viewModelScope,
          started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS),
          initialValue = UiState.Loading,
        )
    } else {
      MutableStateFlow(UiState.Success(emptyList()))
    }

  init {
    viewModelScope.launch {
      repository.ensureUserProfile()
      _isAdmin.value = repository.checkAdminStatus()
    }
    viewModelScope.launch {
      combine(profileState, blockedZonesState) { profState, zonesState ->
        val profile = (profState as? UiState.Success)?.data
        val zones = (zonesState as? UiState.Success)?.data ?: emptyList()
        profile to zones
      }.collect { (profile, zones) ->
        if (profile != null) {
          ScannerRuntimeBus.syncConfig(profile, zones)
        }
      }
    }
    ScannerRuntimeBus.onEventLogged = {
      action,
      summary,
      pickupM,
      tripM,
      totalM,
      fare,
      counterFare,
      pricePerKm ->
      viewModelScope.launch {
        repository.logScanEvent(
          action = action,
          summary = summary,
          pickupMeters = pickupM,
          tripMeters = tripM,
          totalMeters = totalM,
          fare = fare,
          counterFare = counterFare,
          pricePerKm = pricePerKm,
        )
      }
    }
    ScannerRuntimeBus.onVoiceToggledFromBubble = { updatedProfile ->
      viewModelScope.launch {
        repository.updateSettings(updatedProfile)
      }
    }
  }

  fun clearFeedback() {
    _feedbackMessage.value = null
  }

  fun redeemCode(code: String, driverName: String, phone: String, plate: String) {
    if (_isSubmitting.value) return
    viewModelScope.launch {
      _isSubmitting.value = true
      val res = repository.redeemActivationCode(code, deviceId, driverName, phone, plate)
      _isSubmitting.value = false
      res.fold(
        onSuccess = {
          _feedbackMessage.value = "Dispositivo activado y vinculado correctamente."
        },
        onFailure = { err ->
          _feedbackMessage.value = err.message ?: "No se pudo validar el código."
        },
      )
    }
  }

  fun saveProfileSettings(updated: UserProfile, showFeedback: Boolean = true) {
    ScannerRuntimeBus.syncConfig(updated, ScannerRuntimeBus.activeBlockedZones)
    viewModelScope.launch {
      if (showFeedback) _isSubmitting.value = true
      val res = repository.updateSettings(updated)
      if (showFeedback) _isSubmitting.value = false
      res.fold(
        onSuccess = {
          ScannerRuntimeBus.syncConfig(updated, ScannerRuntimeBus.activeBlockedZones)
          if (showFeedback) _feedbackMessage.value = "Parámetros guardados."
        },
        onFailure = { err ->
          if (showFeedback) _feedbackMessage.value = err.message ?: "Error al guardar parámetros."
        },
      )
    }
  }

  fun toggleVoiceQuick(currentProfile: UserProfile?) {
    val next = !VoiceAnnouncer.voiceEnabled.value
    VoiceAnnouncer.setVoiceEnabled(next)
    if (next) {
      VoiceAnnouncer.announce("Voz activada.", urgent = true)
    }
    if (currentProfile != null) {
      val updated = currentProfile.copy(voiceEnabled = next)
      ScannerRuntimeBus.syncConfig(updated, ScannerRuntimeBus.activeBlockedZones)
      viewModelScope.launch {
        repository.updateSettings(updated)
      }
    }
  }

  fun toggleScanner(enabled: Boolean) {
    ScannerRuntimeBus.setScannerEnabled(enabled)
    if (enabled) {
      VoiceAnnouncer.announceScanResumed()
    }
  }

  fun toggleBubble(visible: Boolean) {
    ScannerRuntimeBus.setBubbleVisible(visible)
  }

  fun simulateRideOffer(offer: RideOfferInput): OfferDecision? {
    return ScannerRuntimeBus.evaluateAndRecord(offer, fromAccessibility = false)
  }

  fun simulateNoDisponible() {
    ScannerRuntimeBus.onNotAvailableDetected()
  }

  fun simulateRideRatedAndResume() {
    ScannerRuntimeBus.markRideStarted()
    ScannerRuntimeBus.onRideCompletedAndRated()
  }

  fun addBlockedZone(
    name: String,
    keywordsRaw: String,
    lat: Double?,
    lng: Double?,
    radiusMeters: Long,
  ) {
    val keywords = keywordsRaw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    viewModelScope.launch {
      val res = repository.addBlockedZone(name, keywords, lat, lng, radiusMeters)
      res.fold(
        onSuccess = { _feedbackMessage.value = "Zona bloqueada agregada." },
        onFailure = { err -> _feedbackMessage.value = err.message ?: "Error agregando zona." },
      )
    }
  }

  fun toggleZone(zoneId: String, enabled: Boolean) {
    viewModelScope.launch { repository.toggleBlockedZone(zoneId, enabled) }
  }

  fun deleteZone(zoneId: String) {
    viewModelScope.launch { repository.deleteBlockedZone(zoneId) }
  }

  fun generateAdminCode(assignedEmail: String, note: String) {
    viewModelScope.launch {
      _isSubmitting.value = true
      val res = repository.generateAdminCode(assignedEmail, note)
      _isSubmitting.value = false
      res.fold(
        onSuccess = { code -> _feedbackMessage.value = "Código generado: $code" },
        onFailure = { err -> _feedbackMessage.value = err.message ?: "Error generando código." },
      )
    }
  }

  fun revokeAdminCode(code: String) {
    viewModelScope.launch {
      repository.revokeAdminCode(code).fold(
        onSuccess = { _feedbackMessage.value = "Código $code revocado." },
        onFailure = { err -> _feedbackMessage.value = err.message ?: "Error revocando código." },
      )
    }
  }

  override fun onCleared() {
    super.onCleared()
    if (ScannerRuntimeBus.onEventLogged != null) {
      ScannerRuntimeBus.onEventLogged = null
    }
    if (ScannerRuntimeBus.onVoiceToggledFromBubble != null) {
      ScannerRuntimeBus.onVoiceToggledFromBubble = null
    }
  }

  companion object {
    private const val TAG = "RutaPilotVM"
    private const val STOP_TIMEOUT_MILLIS = 5000L
  }
}
