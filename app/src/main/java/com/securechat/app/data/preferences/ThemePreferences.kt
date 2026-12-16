package com.securechat.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.securechat.app.ui.theme.ThemeSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.secureChatDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "securechat_settings"
)

class ThemePreferencesRepository(private val context: Context) {
    private val themeKey = stringPreferencesKey("theme_selection")

    val themeSelection: Flow<ThemeSelection> = context.secureChatDataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(androidx.datastore.preferences.core.emptyPreferences())
            } else {
                throw exception
            }
        }
        .map { preferences ->
            when (preferences[themeKey]) {
                ThemeSelection.LIGHT.name -> ThemeSelection.LIGHT
                ThemeSelection.DARK.name -> ThemeSelection.DARK
                else -> ThemeSelection.AUTO
            }
        }

    suspend fun setThemeSelection(selection: ThemeSelection) {
        context.secureChatDataStore.edit { preferences ->
            preferences[themeKey] = selection.name
        }
    }
}
