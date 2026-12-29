package com.tvpulte.app.data

import android.content.Context
import com.tvpulte.app.model.TvProfile
import org.json.JSONArray

/**
 * Хранилище профилей ТВ в SharedPreferences (JSON).
 *
 * Отдельная база данных тут не нужна: профилей единицы, а простота
 * надёжнее. Внимание: секреты (токены сопряжения) лежат в обычном
 * хранилище приложения — это стандартно для домашних пультов,
 * но не подходит для недоверенных устройств.
 */
class TvRepository(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("tv_profiles", Context.MODE_PRIVATE)

    fun loadAll(): MutableList<TvProfile> {
        val raw = prefs.getString(KEY_PROFILES, null) ?: return mutableListOf()
        return runCatching {
            val arr = JSONArray(raw)
            MutableList(arr.length()) { i -> TvProfile.fromJson(arr.getJSONObject(i)) }
        }.getOrDefault(mutableListOf())
    }

    fun saveAll(profiles: List<TvProfile>) {
        val arr = JSONArray()
        profiles.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_PROFILES, arr.toString()).apply()
    }

    fun upsert(profile: TvProfile, profiles: MutableList<TvProfile>): MutableList<TvProfile> {
        val idx = profiles.indexOfFirst { it.id == profile.id }
        if (idx >= 0) profiles[idx] = profile else profiles.add(0, profile)
        saveAll(profiles)
        return profiles
    }

    fun delete(profile: TvProfile, profiles: MutableList<TvProfile>): MutableList<TvProfile> {
        profiles.removeAll { it.id == profile.id }
        saveAll(profiles)
        return profiles
    }

    companion object {
        private const val KEY_PROFILES = "profiles_v1"
        private const val KEY_SELECTED = "selected_id_v1"

        fun saveSelectedId(context: Context, id: String?) {
            context.applicationContext.getSharedPreferences("tv_profiles", Context.MODE_PRIVATE)
                .edit().putString(KEY_SELECTED, id ?: "").apply()
        }

        fun loadSelectedId(context: Context): String? {
            val v = context.applicationContext
                .getSharedPreferences("tv_profiles", Context.MODE_PRIVATE)
                .getString(KEY_SELECTED, "")
            return v?.takeIf { it.isNotBlank() }
        }
    }
}
