package com.android.casipong.chesstify.core.preferences

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.android.casipong.chesstify.core.model.PlayStyle
import com.android.casipong.chesstify.engine.SharedChessState
import com.android.casipong.chesstify.service.ChessAppMonitor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.assistantDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "chesstify_preferences"
)

/**
 * Normalized `[0f..1f]` full-display chessboard Region of Interest lock.
 */
@Immutable
data class ManualBoardRoi(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val isManual: Boolean = true
) {
    fun isValid(): Boolean =
        left in 0f..1f &&
            top in 0f..1f &&
            right in 0f..1f &&
            bottom in 0f..1f &&
            (right - left) > 0.2f &&
            (bottom - top) > 0.1f
}

/**
 * Jetpack DataStore wrapper persisting locked chessboard ROI and auto-popup preferences.
 */
class AssistantPreferences(context: Context) {

    private val selfPackageName = context.applicationContext.packageName
    private val dataStore = context.applicationContext.assistantDataStore

    val manualRoiFlow: Flow<ManualBoardRoi?> = dataStore.data.map { prefs ->
        readGlobalRoi(prefs)
    }

    fun manualRoiForPackageFlow(packageName: String?): Flow<ManualBoardRoi?> =
        dataStore.data.map { prefs ->
            val pkg = sanitizeExternalPackage(packageName)
            if (pkg != null) {
                when (val raw = prefs[packageRoiKey(pkg)]) {
                    CLEARED_SENTINEL -> return@map null
                    null -> Unit
                    else -> decodeRoi(raw)?.let { return@map it }
                }
            }
            readGlobalRoi(prefs)
        }

    val autoPopupEnabledFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_AUTO_POPUP_ENABLED] ?: false
    }

    val includeBrowserPopupFlow: Flow<Boolean> = dataStore.data.map { prefs ->
        prefs[KEY_INCLUDE_BROWSER_POPUP] ?: false
    }

    val overlayWidthDpFlow: Flow<Float> = dataStore.data.map { prefs ->
        (prefs[KEY_OVERLAY_WIDTH_DP] ?: DEFAULT_OVERLAY_WIDTH_DP)
            .coerceIn(MIN_OVERLAY_WIDTH_DP, MAX_OVERLAY_WIDTH_DP)
    }

    val moveTimeMsFlow: Flow<Int> = dataStore.data.map { prefs ->
        (prefs[KEY_MOVETIME_MS] ?: SharedChessState.DEFAULT_MOVETIME_MS)
            .coerceIn(SharedChessState.MIN_MOVETIME_MS, SharedChessState.MAX_MOVETIME_MS)
    }

    val playStyleFlow: Flow<PlayStyle> = dataStore.data.map { prefs ->
        PlayStyle.fromStorage(prefs[KEY_PLAY_STYLE])
    }

    suspend fun saveLockedRoi(roi: ManualBoardRoi, packageName: String? = null) {
        if (!roi.isValid()) return
        val pkg = sanitizeExternalPackage(packageName)
        dataStore.edit { prefs ->
            // Remove any accidental legacy keys saved under Chesstify's own package or SystemUI.
            prefs.remove(packageRoiKey(selfPackageName))
            for (ignored in ChessAppMonitor.IGNORED_SYSTEM_PACKAGES) {
                prefs.remove(packageRoiKey(ignored))
            }
            if (pkg != null) {
                prefs[packageRoiKey(pkg)] = encodeRoi(roi)
            }
            // Always update global fallback ROI so calibrating before switching to the chess app
            // (or without Usage Access permission) seamlessly applies in the target app.
            prefs[KEY_ROI_ENABLED] = true
            prefs[KEY_ROI_LEFT] = roi.left
            prefs[KEY_ROI_TOP] = roi.top
            prefs[KEY_ROI_RIGHT] = roi.right
            prefs[KEY_ROI_BOTTOM] = roi.bottom
            prefs[KEY_ROI_IS_MANUAL] = roi.isManual
        }
    }

    suspend fun clearLockedRoi(packageName: String? = null) {
        val pkg = sanitizeExternalPackage(packageName)
        dataStore.edit { prefs ->
            prefs.remove(packageRoiKey(selfPackageName))
            for (ignored in ChessAppMonitor.IGNORED_SYSTEM_PACKAGES) {
                prefs.remove(packageRoiKey(ignored))
            }
            if (pkg != null) {
                prefs[packageRoiKey(pkg)] = CLEARED_SENTINEL
            } else {
                val packageKeys = prefs.asMap().keys.filter { it.name.startsWith(KEY_PACKAGE_ROI_PREFIX) }
                for (key in packageKeys) {
                    prefs.remove(key)
                }
            }
            prefs[KEY_ROI_ENABLED] = false
            prefs[KEY_ROI_IS_MANUAL] = false
        }
    }

    suspend fun setAutoPopupEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_POPUP_ENABLED] = enabled
        }
    }

    suspend fun setIncludeBrowserPopup(include: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_INCLUDE_BROWSER_POPUP] = include
        }
    }

    suspend fun saveOverlayWidthDp(widthDp: Float) {
        val clamped = widthDp.coerceIn(MIN_OVERLAY_WIDTH_DP, MAX_OVERLAY_WIDTH_DP)
        dataStore.edit { prefs ->
            prefs[KEY_OVERLAY_WIDTH_DP] = clamped
        }
    }

    suspend fun saveMoveTimeMs(moveTimeMs: Int) {
        val clamped = moveTimeMs.coerceIn(SharedChessState.MIN_MOVETIME_MS, SharedChessState.MAX_MOVETIME_MS)
        dataStore.edit { prefs ->
            prefs[KEY_MOVETIME_MS] = clamped
        }
    }

    suspend fun savePlayStyle(playStyle: PlayStyle) {
        dataStore.edit { prefs ->
            prefs[KEY_PLAY_STYLE] = playStyle.name
        }
    }

    private fun sanitizeExternalPackage(packageName: String?): String? =
        packageName?.trim()?.takeIf {
            it.isNotEmpty() &&
                it != selfPackageName &&
                it !in ChessAppMonitor.IGNORED_SYSTEM_PACKAGES
        }

    private fun readGlobalRoi(prefs: Preferences): ManualBoardRoi? {
        val enabled = prefs[KEY_ROI_ENABLED] ?: false
        if (!enabled) return null
        return ManualBoardRoi(
            left = prefs[KEY_ROI_LEFT] ?: 0f,
            top = prefs[KEY_ROI_TOP] ?: 0f,
            right = prefs[KEY_ROI_RIGHT] ?: 0f,
            bottom = prefs[KEY_ROI_BOTTOM] ?: 0f,
            isManual = prefs[KEY_ROI_IS_MANUAL] ?: false
        ).takeIf { it.isValid() }
    }

    private fun packageRoiKey(packageName: String) =
        stringPreferencesKey("$KEY_PACKAGE_ROI_PREFIX$packageName")

    private fun encodeRoi(roi: ManualBoardRoi): String =
        "${roi.left},${roi.top},${roi.right},${roi.bottom},${roi.isManual}"

    private fun decodeRoi(encoded: String): ManualBoardRoi? {
        val parts = encoded.split(',')
        if (parts.size < 4) return null
        val l = parts[0].toFloatOrNull() ?: return null
        val t = parts[1].toFloatOrNull() ?: return null
        val r = parts[2].toFloatOrNull() ?: return null
        val b = parts[3].toFloatOrNull() ?: return null
        val isManual = parts.getOrNull(4)?.toBooleanStrictOrNull() ?: false
        return ManualBoardRoi(l, t, r, b, isManual).takeIf { it.isValid() }
    }

    companion object {
        const val MIN_OVERLAY_WIDTH_DP = 130f
        const val MAX_OVERLAY_WIDTH_DP = 280f
        const val DEFAULT_OVERLAY_WIDTH_DP = 180f
        const val OVERLAY_ASPECT_RATIO = 1.38f

        private const val KEY_PACKAGE_ROI_PREFIX = "manual_roi_"
        private const val CLEARED_SENTINEL = "NONE"
        private val KEY_ROI_ENABLED = booleanPreferencesKey("manual_roi_enabled")
        private val KEY_ROI_IS_MANUAL = booleanPreferencesKey("manual_roi_is_manual")
        private val KEY_ROI_LEFT = floatPreferencesKey("manual_roi_left")
        private val KEY_ROI_TOP = floatPreferencesKey("manual_roi_top")
        private val KEY_ROI_RIGHT = floatPreferencesKey("manual_roi_right")
        private val KEY_ROI_BOTTOM = floatPreferencesKey("manual_roi_bottom")
        private val KEY_AUTO_POPUP_ENABLED = booleanPreferencesKey("auto_popup_enabled")
        private val KEY_INCLUDE_BROWSER_POPUP = booleanPreferencesKey("include_browser_popup")
        private val KEY_OVERLAY_WIDTH_DP = floatPreferencesKey("overlay_width_dp")
        private val KEY_MOVETIME_MS = intPreferencesKey("engine_movetime_ms")
        private val KEY_PLAY_STYLE = stringPreferencesKey("engine_play_style")
    }
}
