package com.laurent.acousticreference.platform

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.laurent.acousticreference.audio.DspManaged
import kotlinx.coroutines.flow.first

/** 本機自校準結果（規格書 §6.2：回存本機，標 source=自校準）。 */
data class StoredCalibration(
    val deviceKey: String,
    val latencyOffsetMs: Double?,
    val dspManaged: DspManaged?,
    val calibratedAtEpochMs: Long,
)

/** 自校準存儲接口（實作可換：DataStore 正式版／記憶體版供測試）。 */
interface CalibrationStore {
    suspend fun load(deviceKey: String): StoredCalibration?
    suspend fun save(calibration: StoredCalibration)
}

private val Context.calibrationDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "device_calibration",
)

/** DataStore 實作：以 deviceKey 為前綴存延遲偏移、DSP 結論與校準時間。 */
class DataStoreCalibrationStore(context: Context) : CalibrationStore {

    private val appContext = context.applicationContext

    override suspend fun load(deviceKey: String): StoredCalibration? {
        val prefs = appContext.calibrationDataStore.data.first()
        val at = prefs[longKey(deviceKey)] ?: return null
        return StoredCalibration(
            deviceKey = deviceKey,
            latencyOffsetMs = prefs[doubleKey(deviceKey)],
            dspManaged = prefs[stringKey(deviceKey)]?.let { name ->
                runCatching { DspManaged.valueOf(name) }.getOrNull()
            },
            calibratedAtEpochMs = at,
        )
    }

    override suspend fun save(calibration: StoredCalibration) {
        appContext.calibrationDataStore.edit { prefs ->
            val key = calibration.deviceKey
            // null 欄位刪舊鍵，防舊校準值冒充新校準。
            if (calibration.latencyOffsetMs != null) {
                prefs[doubleKey(key)] = calibration.latencyOffsetMs
            } else {
                prefs.remove(doubleKey(key))
            }
            if (calibration.dspManaged != null) {
                prefs[stringKey(key)] = calibration.dspManaged.name
            } else {
                prefs.remove(stringKey(key))
            }
            prefs[longKey(key)] = calibration.calibratedAtEpochMs
        }
    }

    private fun doubleKey(deviceKey: String) =
        doublePreferencesKey("latency_offset_ms::$deviceKey")

    private fun stringKey(deviceKey: String) =
        stringPreferencesKey("dsp_managed::$deviceKey")

    private fun longKey(deviceKey: String) =
        longPreferencesKey("calibrated_at::$deviceKey")
}

/** 記憶體實作：單元測試與預覽用，不落盤。 */
class InMemoryCalibrationStore : CalibrationStore {

    private val values = java.util.concurrent.ConcurrentHashMap<String, StoredCalibration>()

    override suspend fun load(deviceKey: String): StoredCalibration? = values[deviceKey]

    override suspend fun save(calibration: StoredCalibration) {
        values[calibration.deviceKey] = calibration
    }
}
