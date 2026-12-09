package com.example.data

import android.annotation.SuppressLint
import android.content.Context
import android.provider.Settings
import com.google.android.gms.tasks.Task
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.suspendCancellableCoroutine

suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
  addOnSuccessListener { result ->
    if (cont.isActive) cont.resume(result)
  }
  addOnFailureListener { exception ->
    if (cont.isActive) cont.resumeWithException(exception)
  }
  addOnCanceledListener {
    if (cont.isActive) cont.cancel()
  }
}

object DeviceIdentifier {
  @SuppressLint("HardwareIds")
  fun getBoundDeviceId(context: Context): String {
    val androidId =
      Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        ?.takeIf { it.isNotBlank() } ?: "EMULATOR"
    return "RP-$androidId".take(48).replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
  }
}

class RutaPilotRepository(
  private val db: FirebaseFirestore,
  private val auth: FirebaseAuth = Firebase.auth,
  private val appContext: Context? = null,
  private val deviceId: String = "",
) {
  constructor(context: Context) :
    this(
      db = FirebaseFirestore.getInstance(),
      appContext = context.applicationContext,
      deviceId = DeviceIdentifier.getBoundDeviceId(context),
    )

  private fun isLocalActivatedSession(): Boolean =
    auth.currentUser == null && appContext != null && LocalSessionStore.isActivated(appContext)

  private fun requireUserId(): String =
    auth.currentUser?.uid
      ?: if (isLocalActivatedSession()) "local_${deviceId.ifBlank { "device" }}"
      else throw IllegalStateException("Debes activar la aplicación con un código válido.")

  fun isBootstrappedAdmin(): Boolean {
    val user = auth.currentUser ?: return false
    return user.isEmailVerified && user.email == BOOTSTRAPPED_ADMIN_EMAIL
  }

  suspend fun activateDirectWithCode(rawCode: String): Result<Unit> {
    val ctx =
      appContext ?: return Result.failure(IllegalStateException("Contexto de aplicación no disponible."))
    val normalizedCode = rawCode.replace(Regex("\\s+"), "").uppercase()
    if (!normalizedCode.matches(Regex("^[A-Z0-9_\\-]{4,32}$"))) {
      return Result.failure(
        IllegalArgumentException("Ingresa un código de activación válido (mínimo 4 caracteres).")
      )
    }
    val boundId = deviceId.ifBlank { DeviceIdentifier.getBoundDeviceId(ctx) }
    val codePath = "activation_codes/$normalizedCode"
    return try {
      val codeRef = db.collection("activation_codes").document(normalizedCode)
      val codeSnap = codeRef.get().awaitTask()
      if (!codeSnap.exists()) {
        return Result.failure(
          IllegalStateException("El código $normalizedCode no existe en Firebase.")
        )
      }
      val status = codeSnap.getString("status")?.trim()?.uppercase() ?: ""
      val assignedEmail = codeSnap.getString("assignedEmail")?.trim() ?: ""
      val note = codeSnap.getString("note")?.trim() ?: ""
      val redeemedDeviceId = codeSnap.getString("redeemedDeviceId")?.trim() ?: ""

      when {
        status == "REVOKED" ->
          return Result.failure(
            IllegalStateException("El código $normalizedCode fue revocado por el administrador.")
          )
        status == "REDEEMED" && redeemedDeviceId.isNotBlank() && redeemedDeviceId != boundId ->
          return Result.failure(
            IllegalStateException("El código $normalizedCode ya fue utilizado en otro dispositivo.")
          )
        status != "ACTIVE" && !(status == "REDEEMED" && redeemedDeviceId == boundId) ->
          return Result.failure(
            IllegalStateException(
              "El código $normalizedCode está inactivo (estado: ${status.ifBlank { "DESCONOCIDO" }})."
            )
          )
      }

      if (status == "ACTIVE") {
        runCatching {
          codeRef
            .update(
              mapOf(
                "status" to "REDEEMED",
                "redeemedDeviceId" to boundId,
                "redeemedAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .awaitTask()
        }
      }

      LocalSessionStore.markActivated(
        context = ctx,
        code = normalizedCode,
        deviceId = boundId,
        assignedEmail = assignedEmail,
        note = note,
      )
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: FirebaseFirestoreException) {
      handleFirestoreError(e, OperationType.GET, codePath)
      val readable =
        when (e.code) {
          FirebaseFirestoreException.Code.PERMISSION_DENIED ->
            "Permiso denegado en Firestore al consultar activation_codes. Verifica las reglas de lectura en ouro-indriver."
          FirebaseFirestoreException.Code.UNAVAILABLE,
          FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
            "No se pudo conectar con Firestore (ouro-indriver). Verifica tu conexión a internet."
          else -> e.localizedMessage ?: "Error consultando Firestore (${e.code})."
        }
      Result.failure(IllegalStateException(readable, e))
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.GET, codePath)
      Result.failure(IllegalStateException(e.localizedMessage ?: "No se pudo validar el código.", e))
    }
  }

  suspend fun checkAdminStatus(): Boolean {
    val uid = auth.currentUser?.uid ?: return false
    if (isBootstrappedAdmin()) return true
    return try {
      val doc = db.collection("admins").document(uid).get().awaitTask()
      doc.exists()
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      false
    }
  }

  suspend fun ensureUserProfile(): Result<Unit> {
    if (isLocalActivatedSession()) return Result.success(Unit)
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val path = "users/$uid"
    return try {
      val docRef = db.collection("users").document(uid)
      val snap = docRef.get().awaitTask()
      if (!snap.exists()) {
        val currentUser = auth.currentUser
        val payload =
          mapOf(
            "userId" to uid,
            "email" to (currentUser?.email ?: ""),
            "displayName" to (currentUser?.displayName ?: "Conductor"),
            "activated" to false,
            "vehicleType" to VehicleType.CARRO.name,
            "maxPickupMeters" to 1500L,
            "maxTripMeters" to 20000L,
            "minPricePerKm" to 2500L,
            "minFare" to 10000L,
            "minPassengerRating" to 4.0,
            "minPassengerTrips" to 10L,
            "excludeStops" to true,
            "excludeNotes" to true,
            "passengersOnly" to true,
            "voiceEnabled" to true,
            "airportHighValueThreshold" to 120000L,
            "airportMinFare" to 120000L,
            "airportAutoAccept" to true,
            "cooldownNoDisponibleMs" to 30000L,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp(),
          )
        docRef.set(payload).awaitTask()
      }
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  fun observeUserProfile(): Flow<UserProfile?> = flow {
    if (isLocalActivatedSession()) {
      val ctx = appContext!!
      val boundId = deviceId.ifBlank { DeviceIdentifier.getBoundDeviceId(ctx) }
      emitAll(LocalSessionStore.observeLocalProfile(ctx, boundId))
      return@flow
    }
    val uid = requireUserId()
    val path = "users/$uid"
    emitAll(
      db.collection("users")
        .document(uid)
        .snapshots()
        .map { snapshot ->
          snapshot.toObject(UserProfile::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.GET, path)
          }
          throw error
        }
    )
  }

  suspend fun redeemActivationCode(
    rawCode: String,
    deviceId: String,
    driverName: String,
    phone: String,
    plate: String,
  ): Result<Unit> {
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val normalizedCode = rawCode.trim().uppercase()
    val cleanName = driverName.trim().take(80)
    val cleanPhone = phone.trim().take(30)
    val cleanPlate = plate.trim().uppercase().take(16)
    if (!normalizedCode.matches(Regex("^[A-Z0-9_\\-]{4,32}$"))) {
      return Result.failure(IllegalArgumentException("Formato de código inválido."))
    }
    if (cleanName.length < 2 || cleanPhone.length < 7 || cleanPlate.length < 4) {
      return Result.failure(
        IllegalArgumentException("Completa nombre del conductor, celular y placa.")
      )
    }
    if (deviceId.length < 4) {
      return Result.failure(IllegalArgumentException("ID de dispositivo inválido."))
    }
    val codePath = "activation_codes/$normalizedCode"
    return try {
      ensureUserProfile().getOrThrow()
      val codeRef = db.collection("activation_codes").document(normalizedCode)
      val codeSnap = codeRef.get().awaitTask()
      if (!codeSnap.exists()) {
        return Result.failure(IllegalStateException("Código de administrador no encontrado."))
      }
      val status = codeSnap.getString("status") ?: ""
      val assignedEmail = codeSnap.getString("assignedEmail") ?: ""
      val currentEmail = auth.currentUser?.email ?: ""
      if (assignedEmail.isNotBlank() && !assignedEmail.equals(currentEmail, ignoreCase = true)) {
        return Result.failure(
          IllegalStateException("Este código está asignado a otra cuenta ($assignedEmail).")
        )
      }

      if (status == "REVOKED") {
        return Result.failure(IllegalStateException("Este código fue revocado por el administrador."))
      }

      val userRef = db.collection("users").document(uid)
      if (status == "REDEEMED") {
        val redeemedByUid = codeSnap.getString("redeemedByUid") ?: ""
        val redeemedDeviceId = codeSnap.getString("redeemedDeviceId") ?: ""
        if (redeemedByUid == uid && redeemedDeviceId == deviceId) {
          userRef
            .update(
              mapOf(
                "activated" to true,
                "activationCode" to normalizedCode,
                "boundDeviceId" to deviceId,
                "driverName" to cleanName,
                "phone" to cleanPhone,
                "plate" to cleanPlate,
                "updatedAt" to FieldValue.serverTimestamp(),
              )
            )
            .awaitTask()
          return Result.success(Unit)
        }
        return Result.failure(
          IllegalStateException("Código ya utilizado en otra cuenta o dispositivo.")
        )
      }

      if (status != "ACTIVE") {
        return Result.failure(IllegalStateException("Estado de código no válido: $status"))
      }

      val batch = db.batch()
      batch.update(
        codeRef,
        mapOf(
          "status" to "REDEEMED",
          "redeemedByUid" to uid,
          "redeemedDeviceId" to deviceId,
          "redeemedAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
      batch.update(
        userRef,
        mapOf(
          "activated" to true,
          "activationCode" to normalizedCode,
          "boundDeviceId" to deviceId,
          "driverName" to cleanName,
          "phone" to cleanPhone,
          "plate" to cleanPlate,
          "updatedAt" to FieldValue.serverTimestamp(),
        ),
      )
      batch.commit().awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.WRITE, codePath)
      Result.failure(e)
    }
  }

  suspend fun updateSettings(profile: UserProfile): Result<Unit> {
    if (isLocalActivatedSession()) {
      LocalSessionStore.saveLocalProfile(appContext!!, profile)
      return Result.success(Unit)
    }
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val path = "users/$uid"
    return try {
      val payload =
        mapOf(
          "driverName" to profile.driverName.trim().take(80),
          "phone" to profile.phone.trim().take(30),
          "plate" to profile.plate.trim().uppercase().take(16),
          "vehicleType" to VehicleType.safeFrom(profile.vehicleType).name,
          "maxPickupMeters" to profile.maxPickupMeters.coerceIn(100L, 50000L),
          "maxTripMeters" to profile.maxTripMeters.coerceIn(500L, 200000L),
          "minPricePerKm" to profile.minPricePerKm.coerceIn(100L, 100000L),
          "minFare" to profile.minFare.coerceIn(500L, 2000000L),
          "minPassengerRating" to profile.minPassengerRating.coerceIn(1.0, 5.0),
          "minPassengerTrips" to profile.minPassengerTrips.coerceIn(0L, 50000L),
          "excludeStops" to profile.excludeStops,
          "excludeNotes" to profile.excludeNotes,
          "passengersOnly" to profile.passengersOnly,
          "voiceEnabled" to profile.voiceEnabled,
          "airportHighValueThreshold" to profile.airportHighValueThreshold.coerceIn(0L, 5000000L),
          "airportMinFare" to profile.airportMinFare.coerceIn(0L, 5000000L),
          "airportAutoAccept" to profile.airportAutoAccept,
          "cooldownNoDisponibleMs" to profile.cooldownNoDisponibleMs.coerceIn(1000L, 120000L),
          "updatedAt" to FieldValue.serverTimestamp(),
        )
      db.collection("users").document(uid).update(payload).awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  fun observeBlockedZones(): Flow<List<BlockedZone>> = flow {
    if (isLocalActivatedSession()) {
      emitAll(LocalSessionStore.observeBlockedZones(appContext!!))
      return@flow
    }
    val uid = requireUserId()
    val path = "users/$uid/blocked_zones"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("blocked_zones")
        .snapshots()
        .map { snapshot ->
          snapshot
            .toObjects(BlockedZone::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
            .sortedBy { it.name.lowercase() }
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  suspend fun addBlockedZone(
    name: String,
    keywords: List<String>,
    latitude: Double?,
    longitude: Double?,
    radiusMeters: Long,
  ): Result<Unit> {
    val cleanName = name.trim().take(80)
    if (cleanName.isEmpty()) return Result.failure(IllegalArgumentException("Nombre requerido"))
    val cleanKeywords = keywords.map { it.trim().take(60) }.filter { it.isNotEmpty() }.take(10)
    if (isLocalActivatedSession()) {
      val ctx = appContext!!
      val current = LocalSessionStore.getBlockedZones(ctx)
      val zone =
        BlockedZone(
          id = "zone_${System.currentTimeMillis()}",
          userId = requireUserId(),
          name = cleanName,
          keywords = cleanKeywords,
          latitude = latitude?.coerceIn(-90.0, 90.0),
          longitude = longitude?.coerceIn(-180.0, 180.0),
          radiusMeters = radiusMeters.coerceIn(100L, 50000L),
          enabled = true,
        )
      LocalSessionStore.saveBlockedZones(ctx, current + zone)
      return Result.success(Unit)
    }
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val docRef = db.collection("users").document(uid).collection("blocked_zones").document()
    return try {
      val payload =
        mapOf<String, Any?>(
          "userId" to uid,
          "name" to cleanName,
          "keywords" to cleanKeywords,
          "latitude" to latitude?.coerceIn(-90.0, 90.0),
          "longitude" to longitude?.coerceIn(-180.0, 180.0),
          "radiusMeters" to radiusMeters.coerceIn(100L, 50000L),
          "enabled" to true,
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ).filterValues { it != null }
      docRef.set(payload).awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      Result.failure(e)
    }
  }

  suspend fun toggleBlockedZone(zoneId: String, enabled: Boolean): Result<Unit> {
    if (isLocalActivatedSession()) {
      val ctx = appContext!!
      val updated =
        LocalSessionStore.getBlockedZones(ctx).map {
          if (it.id == zoneId) it.copy(enabled = enabled) else it
        }
      LocalSessionStore.saveBlockedZones(ctx, updated)
      return Result.success(Unit)
    }
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val path = "users/$uid/blocked_zones/$zoneId"
    return try {
      db.collection("users")
        .document(uid)
        .collection("blocked_zones")
        .document(zoneId)
        .update(mapOf("enabled" to enabled, "updatedAt" to FieldValue.serverTimestamp()))
        .awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  suspend fun deleteBlockedZone(zoneId: String): Result<Unit> {
    if (isLocalActivatedSession()) {
      val ctx = appContext!!
      val updated = LocalSessionStore.getBlockedZones(ctx).filterNot { it.id == zoneId }
      LocalSessionStore.saveBlockedZones(ctx, updated)
      return Result.success(Unit)
    }
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val path = "users/$uid/blocked_zones/$zoneId"
    return try {
      db.collection("users")
        .document(uid)
        .collection("blocked_zones")
        .document(zoneId)
        .delete()
        .awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.DELETE, path)
      Result.failure(e)
    }
  }

  fun observeScanEvents(): Flow<List<ScanEvent>> = flow {
    if (isLocalActivatedSession()) {
      emitAll(LocalSessionStore.observeScanEvents(appContext!!))
      return@flow
    }
    val uid = requireUserId()
    val path = "users/$uid/scan_events"
    emitAll(
      db.collection("users")
        .document(uid)
        .collection("scan_events")
        .orderBy("createdAt", Query.Direction.DESCENDING)
        .limit(40)
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(ScanEvent::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null && auth.currentUser?.uid == uid) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  suspend fun logScanEvent(
    action: ScanAction,
    summary: String,
    pickupMeters: Int,
    tripMeters: Int,
    totalMeters: Int,
    fare: Int,
    counterFare: Int,
    pricePerKm: Int,
  ): Result<Unit> {
    if (isLocalActivatedSession()) {
      val ctx = appContext!!
      LocalSessionStore.addScanEvent(
        ctx,
        ScanEvent(
          id = "evt_${System.currentTimeMillis()}",
          userId = requireUserId(),
          action = action.name,
          summary = summary.trim().take(240).ifEmpty { action.label },
          pickupMeters = pickupMeters.coerceIn(0, 500000).toLong(),
          tripMeters = tripMeters.coerceIn(0, 500000).toLong(),
          totalMeters = totalMeters.coerceIn(0, 1000000).toLong(),
          fare = fare.coerceIn(0, 50000000).toLong(),
          counterFare = counterFare.coerceIn(0, 50000000).toLong(),
          pricePerKm = pricePerKm.coerceIn(0, 5000000).toLong(),
        ),
      )
      return Result.success(Unit)
    }
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val docRef = db.collection("users").document(uid).collection("scan_events").document()
    return try {
      val payload =
        mapOf(
          "userId" to uid,
          "action" to action.name,
          "summary" to summary.trim().take(240).ifEmpty { action.label },
          "pickupMeters" to pickupMeters.coerceIn(0, 500000).toLong(),
          "tripMeters" to tripMeters.coerceIn(0, 500000).toLong(),
          "totalMeters" to totalMeters.coerceIn(0, 1000000).toLong(),
          "fare" to fare.coerceIn(0, 50000000).toLong(),
          "counterFare" to counterFare.coerceIn(0, 50000000).toLong(),
          "pricePerKm" to pricePerKm.coerceIn(0, 5000000).toLong(),
          "createdAt" to FieldValue.serverTimestamp(),
        )
      docRef.set(payload).awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, docRef.path)
      Result.failure(e)
    }
  }

  fun observeAdminActivationCodes(): Flow<List<ActivationCode>> = flow {
    requireUserId()
    val path = "activation_codes"
    emitAll(
      db.collection("activation_codes")
        .orderBy("createdAt", Query.Direction.DESCENDING)
        .limit(50)
        .snapshots()
        .map { snapshot ->
          snapshot.toObjects(
            ActivationCode::class.java,
            DocumentSnapshot.ServerTimestampBehavior.ESTIMATE,
          )
        }
        .catch { error ->
          val firestoreError =
            generateSequence(error) { it.cause }
              .filterIsInstance<FirebaseFirestoreException>()
              .firstOrNull()
          if (firestoreError == null && error is CancellationException) throw error
          val exceptionToLog = firestoreError ?: (error as? Exception)
          if (exceptionToLog != null) {
            handleFirestoreError(exceptionToLog, OperationType.LIST, path)
          }
          throw error
        }
    )
  }

  suspend fun generateAdminCode(assignedEmail: String, note: String): Result<String> {
    val uid = auth.currentUser?.uid ?: return Result.failure(IllegalStateException("No autenticado"))
    val generated = buildRandomAdminCode()
    val path = "activation_codes/$generated"
    return try {
      val payload =
        mapOf<String, Any?>(
          "code" to generated,
          "status" to "ACTIVE",
          "createdByUid" to uid,
          "assignedEmail" to assignedEmail.trim().take(200).ifEmpty { null },
          "note" to note.trim().take(120).ifEmpty { null },
          "createdAt" to FieldValue.serverTimestamp(),
          "updatedAt" to FieldValue.serverTimestamp(),
        ).filterValues { it != null }
      db.collection("activation_codes").document(generated).set(payload).awaitTask()
      Result.success(generated)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.CREATE, path)
      Result.failure(e)
    }
  }

  suspend fun revokeAdminCode(code: String): Result<Unit> {
    val path = "activation_codes/$code"
    return try {
      db.collection("activation_codes")
        .document(code)
        .update(mapOf("status" to "REVOKED", "updatedAt" to FieldValue.serverTimestamp()))
        .awaitTask()
      Result.success(Unit)
    } catch (e: CancellationException) {
      throw e
    } catch (e: Exception) {
      handleFirestoreError(e, OperationType.UPDATE, path)
      Result.failure(e)
    }
  }

  private fun buildRandomAdminCode(): String {
    val alphabet = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    val rng = SecureRandom()
    val part1 = (1..4).map { alphabet[rng.nextInt(alphabet.length)] }.joinToString("")
    val part2 = (1..4).map { alphabet[rng.nextInt(alphabet.length)] }.joinToString("")
    return "RP-$part1-$part2"
  }

  companion object {
    const val BOOTSTRAPPED_ADMIN_EMAIL = "appcasanare2027@gmail.com"
  }
}
