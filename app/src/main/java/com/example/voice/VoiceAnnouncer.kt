package com.example.voice

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Gestor de avisos cortos por voz en español (Text-to-Speech) 100% no bloqueante.
 * Usa un canal dedicado para no retrasar nunca el escaneo, cálculo ni clic rápido.
 */
object VoiceAnnouncer {
  private const val TAG = "VoiceAnnouncer"
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val speechQueue = Channel<Pair<String, Boolean>>(capacity = 16)

  @Volatile private var tts: TextToSpeech? = null
  @Volatile private var initialized = false
  @Volatile private var appContext: Context? = null

  private val _voiceEnabled = MutableStateFlow(true)
  val voiceEnabled: StateFlow<Boolean> = _voiceEnabled.asStateFlow()

  private var lastZoneAlertAtMs: Long = 0L
  private var lastSpokenText: String = ""
  private var lastSpokenAtMs: Long = 0L

  init {
    scope.launch {
      for ((text, urgent) in speechQueue) {
        val engine = tts
        if (initialized && engine != null && _voiceEnabled.value) {
          val mode = if (urgent) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
          try {
            engine.speak(text, mode, null, "rp_${System.nanoTime()}")
          } catch (e: Exception) {
            Log.w(TAG, "TTS speak error: ${e.message}")
          }
        }
      }
    }
  }

  fun init(context: Context) {
    if (tts != null) return
    appContext = context.applicationContext
    try {
      tts =
        TextToSpeech(context.applicationContext) { status ->
          if (status == TextToSpeech.SUCCESS) {
            val engine = tts
            val esCo = Locale.forLanguageTag("es-CO")
            val result = engine?.setLanguage(esCo)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
              engine.setLanguage(Locale.forLanguageTag("es-ES"))
            }
            engine?.setSpeechRate(1.12f)
            initialized = true
          } else {
            Log.w(TAG, "TextToSpeech init failed with status $status")
          }
        }
    } catch (e: Exception) {
      Log.w(TAG, "Failed to initialize TTS: ${e.message}")
    }
  }

  fun setVoiceEnabled(enabled: Boolean) {
    _voiceEnabled.value = enabled
    if (!enabled) {
      try {
        tts?.stop()
      } catch (_: Exception) {}
    }
  }

  fun announce(text: String, urgent: Boolean = true) {
    if (!_voiceEnabled.value) return
    val now = System.currentTimeMillis()
    if (text == lastSpokenText && (now - lastSpokenAtMs) < 2500L) return
    lastSpokenText = text
    lastSpokenAtMs = now
    speechQueue.trySend(text to urgent)
  }

  fun announceServiceTaken(fare: Int) = announce("Servicio tomado por $fare pesos.", urgent = true)

  fun announceCounterOfferSent(targetFare: Int) =
    announce("Contraoferta enviada a $targetFare pesos.", urgent = true)

  fun announceNotAvailable() =
    announce("Servicio no disponible. Pausa de treinta segundos.", urgent = true)

  fun announceBlockedZone(zoneName: String, isNearOnly: Boolean = false) {
    val now = System.currentTimeMillis()
    if (now - lastZoneAlertAtMs < 15_000L) return
    lastZoneAlertAtMs = now
    if (isNearOnly) {
      announce("Atención, cerca de zona bloqueada $zoneName.", urgent = true)
    } else {
      announce("Alerta, dentro de zona bloqueada $zoneName.", urgent = true)
    }
  }

  fun announceAirportHighValue(fare: Int) =
    announce("Servicio aeropuerto o alto valor por $fare pesos.", urgent = true)

  fun announceScanResumed() = announce("Escaneo reanudado.", urgent = false)

  fun shutdown() {
    try {
      tts?.stop()
      tts?.shutdown()
    } catch (_: Exception) {}
    tts = null
    initialized = false
  }
}
