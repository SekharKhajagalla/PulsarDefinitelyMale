package com.pulsar.definitelymale.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class UserProfile(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val emergencyPhone: String = ""
)

data class BikeProfile(
    val id: String = UUID.randomUUID().toString(),
    val userId: String,
    val nickname: String,          // e.g. "My NS200"
    val model: String,             // e.g. "Pulsar NS200"
    val bleName: String,           // e.g. "PULSAR9779"
    val bleAddress: String = "",   // Optional MAC address for exact auto-reconnect
    val tankCapacityLiters: Float = 12f,
    val lastOdometerKm: Float = 0f,
    val lastMileageKmpl: Float = 40f,
    val nextServiceOdoKm: Float = 3000f,
    val lastParkedLat: Double? = null,
    val lastParkedLng: Double? = null
)

data class FuelLog(
    val id: String = UUID.randomUUID().toString(),
    val bikeId: String,
    val timestampMs: Long = System.currentTimeMillis(),
    val odometerKm: Float,
    val liters: Float,
    val pricePerLiter: Float = 0f,
    val mileageKmpl: Float = 0f
)

class LocalGarageStore(context: Context) {

    private val prefs = context.getSharedPreferences("pulsar_local_db", Context.MODE_PRIVATE)

    // --- Active Selection ---
    var activeUserId: String?
        get() = prefs.getString("active_user_id", null)
        set(value) = prefs.edit().putString("active_user_id", value).apply()

    var activeBikeId: String?
        get() = prefs.getString("active_bike_id", null)
        set(value) = prefs.edit().putString("active_bike_id", value).apply()

    // --- Users ---
    fun getUsers(): List<UserProfile> {
        val raw = prefs.getString("users_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                UserProfile(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    emergencyPhone = o.optString("emergencyPhone", "")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveUser(user: UserProfile) {
        val list = getUsers().toMutableList()
        val idx = list.indexOfFirst { it.id == user.id }
        if (idx >= 0) list[idx] = user else list.add(user)
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("emergencyPhone", it.emergencyPhone)
            )
        }
        prefs.edit().putString("users_json", arr.toString()).apply()
        if (activeUserId == null) activeUserId = user.id
    }

    fun deleteUser(userId: String) {
        val remaining = getUsers().filterNot { it.id == userId }
        val arr = JSONArray()
        remaining.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("emergencyPhone", it.emergencyPhone)
            )
        }
        prefs.edit().putString("users_json", arr.toString()).apply()
        if (activeUserId == userId) {
            activeUserId = remaining.firstOrNull()?.id
        }
    }

    // --- Bikes ---
    fun getBikes(userId: String? = null): List<BikeProfile> {
        val raw = prefs.getString("bikes_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val all = List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                BikeProfile(
                    id = o.getString("id"),
                    userId = o.getString("userId"),
                    nickname = o.getString("nickname"),
                    model = o.optString("model", "Pulsar"),
                    bleName = o.optString("bleName", ""),
                    bleAddress = o.optString("bleAddress", ""),
                    tankCapacityLiters = o.optDouble("tankCapacityLiters", 12.0).toFloat(),
                    lastOdometerKm = o.optDouble("lastOdometerKm", 0.0).toFloat(),
                    lastMileageKmpl = o.optDouble("lastMileageKmpl", 40.0).toFloat(),
                    nextServiceOdoKm = o.optDouble("nextServiceOdoKm", 3000.0).toFloat(),
                    lastParkedLat = if (o.has("lastParkedLat") && !o.isNull("lastParkedLat")) o.getDouble("lastParkedLat") else null,
                    lastParkedLng = if (o.has("lastParkedLng") && !o.isNull("lastParkedLng")) o.getDouble("lastParkedLng") else null
                )
            }
            if (userId == null) all else all.filter { it.userId == userId }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getActiveBike(): BikeProfile? {
        val bikes = getBikes()
        return bikes.firstOrNull { it.id == activeBikeId } ?: bikes.firstOrNull()
    }

    fun saveBike(bike: BikeProfile) {
        val list = getBikes().toMutableList()
        val idx = list.indexOfFirst { it.id == bike.id }
        if (idx >= 0) list[idx] = bike else list.add(bike)
        val arr = JSONArray()
        list.forEach {
            val obj = JSONObject()
                .put("id", it.id)
                .put("userId", it.userId)
                .put("nickname", it.nickname)
                .put("model", it.model)
                .put("bleName", it.bleName)
                .put("bleAddress", it.bleAddress)
                .put("tankCapacityLiters", it.tankCapacityLiters.toDouble())
                .put("lastOdometerKm", it.lastOdometerKm.toDouble())
                .put("lastMileageKmpl", it.lastMileageKmpl.toDouble())
                .put("nextServiceOdoKm", it.nextServiceOdoKm.toDouble())
            if (it.lastParkedLat != null) obj.put("lastParkedLat", it.lastParkedLat)
            if (it.lastParkedLng != null) obj.put("lastParkedLng", it.lastParkedLng)
            arr.put(obj)
        }
        prefs.edit().putString("bikes_json", arr.toString()).apply()
        if (activeBikeId == null) activeBikeId = bike.id
    }

    fun updateBikeParkedLocation(bikeId: String, lat: Double, lng: Double) {
        val bike = getBikes().firstOrNull { it.id == bikeId } ?: return
        saveBike(bike.copy(lastParkedLat = lat, lastParkedLng = lng))
    }

    // --- Fuel Logs ---
    fun getFuelLogs(bikeId: String? = null): List<FuelLog> {
        val raw = prefs.getString("fuel_logs_json", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val all = List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                FuelLog(
                    id = o.getString("id"),
                    bikeId = o.getString("bikeId"),
                    timestampMs = o.optLong("timestampMs", 0L),
                    odometerKm = o.optDouble("odometerKm", 0.0).toFloat(),
                    liters = o.optDouble("liters", 0.0).toFloat(),
                    pricePerLiter = o.optDouble("pricePerLiter", 0.0).toFloat(),
                    mileageKmpl = o.optDouble("mileageKmpl", 0.0).toFloat()
                )
            }
            val filtered = if (bikeId == null) all else all.filter { it.bikeId == bikeId }
            filtered.sortedByDescending { it.timestampMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun addFuelLog(
        bikeId: String,
        newOdometerKm: Float,
        liters: Float,
        pricePerLiter: Float
    ): FuelLog? {
        val bike = getBikes().firstOrNull { it.id == bikeId } ?: return null
        if (liters <= 0f || newOdometerKm <= 0f) return null

        val mileage = if (bike.lastOdometerKm > 0f && newOdometerKm > bike.lastOdometerKm) {
            (newOdometerKm - bike.lastOdometerKm) / liters
        } else {
            bike.lastMileageKmpl
        }

        val entry = FuelLog(
            bikeId = bikeId,
            odometerKm = newOdometerKm,
            liters = liters,
            pricePerLiter = pricePerLiter,
            mileageKmpl = mileage
        )

        val list = getFuelLogs().toMutableList()
        list.add(0, entry)
        val arr = JSONArray()
        list.forEach {
            arr.put(
                JSONObject()
                    .put("id", it.id)
                    .put("bikeId", it.bikeId)
                    .put("timestampMs", it.timestampMs)
                    .put("odometerKm", it.odometerKm.toDouble())
                    .put("liters", it.liters.toDouble())
                    .put("pricePerLiter", it.pricePerLiter.toDouble())
                    .put("mileageKmpl", it.mileageKmpl.toDouble())
            )
        }
        prefs.edit().putString("fuel_logs_json", arr.toString()).apply()

        saveBike(
            bike.copy(
                lastOdometerKm = newOdometerKm,
                lastMileageKmpl = mileage
            )
        )
        return entry
    }

    // --- Default First-Time Seed ---
    fun ensureDefaultProfile() {
        if (getUsers().isEmpty()) {
            val defaultUser = UserProfile(name = "Sekhar")
            saveUser(defaultUser)
            val defaultBike = BikeProfile(
                userId = defaultUser.id,
                nickname = "My NS200",
                model = "Pulsar NS200",
                bleName = "PULSAR9779",
                tankCapacityLiters = 12f
            )
            saveBike(defaultBike)
            activeUserId = defaultUser.id
            activeBikeId = defaultBike.id
        }
    }
}
