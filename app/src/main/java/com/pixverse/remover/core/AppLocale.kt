package com.pixverse.remover.core

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** In-app language: "" = follow system (English default, Vietnamese when the system is Vietnamese), "en", "vi". */
object AppLocale {
    private const val PREFS = "settings"
    private const val KEY = "lang"

    fun get(ctx: Context): String = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
    fun set(ctx: Context, lang: String) { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, lang).apply() }

    fun wrap(base: Context): Context {
        val lang = get(base)
        if (lang.isEmpty()) return base
        val loc = Locale(lang)
        Locale.setDefault(loc)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocale(loc)
        return base.createConfigurationContext(cfg)
    }
}
