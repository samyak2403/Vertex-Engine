package com.example.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.ThemeMode
import com.vertex.providerengine.VertexProviderEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.themeDataStore by preferencesDataStore(name = "vertex_engine_prefs")

class ThemePreferencesRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme_mode")

    val themeMode: Flow<ThemeMode> = context.themeDataStore.data.map { prefs ->
        val raw = prefs[themeKey]
        runCatching { if (raw != null) ThemeMode.valueOf(raw) else ThemeMode.DARK }
            .getOrDefault(ThemeMode.DARK)
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.themeDataStore.edit { prefs ->
            prefs[themeKey] = mode.name
        }
    }
}

class AppContainer(context: Context) {
    val engine: VertexProviderEngine = VertexProviderEngine.create(context.applicationContext)
    val providerRepository: ProviderRepository = ProviderRepository(engine)
    val themePreferences: ThemePreferencesRepository = ThemePreferencesRepository(context.applicationContext)
}
