package com.example.core.locale

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

class LocaleManager(private val context: Context) {

    companion object {
        const val PREF_NAME = "deepdupe_prefs"
        const val KEY_LANGUAGE = "selected_language"
        const val LANG_ENGLISH = "en"
        const val LANG_ARABIC = "ar"
    }

    private val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getLanguage(): String {
        return prefs.getString(KEY_LANGUAGE, LANG_ENGLISH) ?: LANG_ENGLISH
    }

    fun setLanguage(lang: String) {
        prefs.edit().putString(KEY_LANGUAGE, lang).apply()
    }

    fun applyLocale(base: Context, lang: String): Context {
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        config.setLayoutDirection(locale)
        return base.createConfigurationContext(config)
    }
}
