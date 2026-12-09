package com.example.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.accessibility.ScannerRuntimeBus
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

class ZoneProximityMonitor(private val context: Context) {
  private val fusedClient: FusedLocationProviderClient =
    LocationServices.getFusedLocationProviderClient(context.applicationContext)

  private var callback: LocationCallback? = null

  fun hasLocationPermission(): Boolean {
    val fine =
      ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    val coarse =
      ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    return fine || coarse
  }

  @SuppressLint("MissingPermission")
  fun start() {
    if (!hasLocationPermission() || callback != null) return
    val request =
      LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 8000L)
        .setMinUpdateIntervalMillis(4000L)
        .build()
    val cb =
      object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
          val loc = result.lastLocation ?: return
          ScannerRuntimeBus.updateDriverLocation(loc.latitude, loc.longitude)
        }
      }
    callback = cb
    fusedClient.requestLocationUpdates(request, cb, Looper.getMainLooper())
  }

  @SuppressLint("MissingPermission")
  fun fetchCurrentLocationOnce(onResult: (Double, Double) -> Unit, onError: (String) -> Unit) {
    if (!hasLocationPermission()) {
      onError("Permiso de ubicación requerido")
      return
    }
    fusedClient.lastLocation
      .addOnSuccessListener { loc ->
        if (loc != null) {
          ScannerRuntimeBus.updateDriverLocation(loc.latitude, loc.longitude)
          onResult(loc.latitude, loc.longitude)
        } else {
          onError("Ubicación GPS aún no disponible")
        }
      }
      .addOnFailureListener { err ->
        onError(err.localizedMessage ?: "Error leyendo ubicación")
      }
  }

  fun stop() {
    callback?.let { fusedClient.removeLocationUpdates(it) }
    callback = null
  }
}
