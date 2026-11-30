package com.kinetix.controller.v2

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * Controller profile data class and persistence.
 */
data class ControllerProfile(
    val name: String = "Default",
    val gyroEnabled: Boolean = false,
    val gyroSensitivity: Float = 3.0f,
    val vibrationEnabled: Boolean = true,
    val vibrationIntensity: Float = 1.0f,
    val sendRateHz: Int = 240,
    val layoutJson: String = ""
) {
    companion object {
        private const val PREFS_NAME = "kinetix_profiles"
        private const val KEY_PROFILES = "profiles"
        private const val KEY_ACTIVE = "active_profile"

        private val gson = Gson()

        val DEFAULTS = listOf(
            ControllerProfile(name = "Default", sendRateHz = 240),
            ControllerProfile(
                name = "FPS Mode",
                gyroEnabled = true,
                gyroSensitivity = 4.0f,
                sendRateHz = 240
            ),
            ControllerProfile(
                name = "Driving Mode",
                gyroEnabled = false,
                vibrationIntensity = 0.7f,
                sendRateHz = 120
            )
        )

        fun loadAll(ctx: Context): MutableList<ControllerProfile> {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val json = prefs.getString(KEY_PROFILES, null)
            if (json != null) {
                try {
                    val type = object : TypeToken<MutableList<ControllerProfile>>() {}.type
                    val parsed: MutableList<ControllerProfile>? = gson.fromJson(json, type)
                    if (!parsed.isNullOrEmpty()) return parsed
                } catch (_: Exception) {}
            }
            return DEFAULTS.toMutableList()
        }

        fun saveAll(ctx: Context, profiles: List<ControllerProfile>) {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_PROFILES, gson.toJson(profiles)).apply()
        }

        fun getActive(ctx: Context): ControllerProfile {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val name = prefs.getString(KEY_ACTIVE, "Default") ?: "Default"
            val profiles = loadAll(ctx)
            return profiles.find { it.name == name } ?: profiles.firstOrNull() ?: DEFAULTS[0]
        }

        fun setActive(ctx: Context, name: String) {
            val prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().putString(KEY_ACTIVE, name).apply()
        }

        fun updateActive(ctx: Context, updater: (ControllerProfile) -> ControllerProfile): ControllerProfile {
            val profiles = loadAll(ctx)
            val activeName = getActive(ctx).name
            val idx = profiles.indexOfFirst { it.name == activeName }.coerceAtLeast(0)
            val updated = updater(profiles[idx])
            profiles[idx] = updated
            saveAll(ctx, profiles)
            setActive(ctx, updated.name)
            return updated
        }
    }
}
