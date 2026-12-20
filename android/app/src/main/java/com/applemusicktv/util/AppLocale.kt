package com.applemusicktv.util

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.LocaleList
import androidx.annotation.StringRes
import com.applemusicktv.R
import java.util.Locale

object AppLocale {
    private const val PREFS = "app_locale_prefs"
    private const val KEY_LANG = "lang"

    const val LANG_AUTO = "auto"
    const val LANG_PT = "pt"
    const val LANG_EN = "en"

    private val ORDER = listOf(LANG_AUTO, LANG_PT, LANG_EN)

    @Volatile private var appContext: Context? = null
    @Volatile private var cachedLangKey: String? = null
    @Volatile private var cachedLocalizedContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        refreshCache(context.applicationContext)
    }

    fun getLanguage(context: Context? = appContext): String {
        val ctx = context ?: return LANG_AUTO
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LANG, LANG_AUTO)
            ?.takeIf { it in ORDER } ?: LANG_AUTO
    }

    fun setLanguage(context: Context, lang: String) {
        val normalized = if (lang in ORDER) lang else LANG_AUTO
        val app = context.applicationContext
        appContext = app
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LANG, normalized).commit()
        app.getSharedPreferences("home_cache", Context.MODE_PRIVATE)
            .edit().remove("sections").apply()
        refreshCache(app)
    }

    fun stepLanguage(context: Context, dir: Int): String {
        val cur = getLanguage(context)
        val idx = ORDER.indexOf(cur).coerceAtLeast(0)
        val next = ORDER[(idx + dir + ORDER.size) % ORDER.size]
        setLanguage(context, next)
        return next
    }

    fun systemLocale(): Locale {
        val cfg = Resources.getSystem().configuration
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            cfg.locales[0]
        } else {
            @Suppress("DEPRECATION")
            cfg.locale
        } ?: Locale.getDefault()
    }

    fun effectiveLocale(context: Context? = appContext): Locale = when (getLanguage(context)) {
        LANG_PT -> Locale("pt", "BR")
        LANG_EN -> Locale.US
        else -> systemLocale()
    }

    fun isPortuguese(context: Context? = appContext): Boolean =
        effectiveLocale(context).language.equals("pt", ignoreCase = true)

    fun appleApiLang(): String = if (isPortuguese()) "pt-BR" else "en-US"

    fun wrapContext(base: Context): Context {
        val locale = effectiveLocale(base)
        Locale.setDefault(locale)
        val config = Configuration(base.resources.configuration)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            config.setLocales(LocaleList(locale))
        } else {
            @Suppress("DEPRECATION")
            config.setLocale(locale)
        }
        return base.createConfigurationContext(config)
    }

    private fun refreshCache(app: Context) {
        val locale = effectiveLocale(app)
        val key = "${getLanguage(app)}|${locale.toLanguageTag()}"
        cachedLocalizedContext = wrapContext(app)
        cachedLangKey = key
    }

    fun localizedContext(context: Context? = appContext): Context? {
        val base = (context ?: appContext)?.applicationContext ?: return null
        val locale = effectiveLocale(base)
        val key = "${getLanguage(base)}|${locale.toLanguageTag()}"
        if (cachedLocalizedContext == null || cachedLangKey != key) {
            cachedLocalizedContext = wrapContext(base)
            cachedLangKey = key
        }
        return cachedLocalizedContext
    }

    fun getString(@StringRes resId: Int, vararg args: Any): String {
        val ctx = localizedContext() ?: return ""
        return if (args.isEmpty()) ctx.getString(resId) else ctx.getString(resId, *args)
    }

    fun languageLabel(code: String): String = when (code) {
        LANG_PT -> getString(R.string.lang_pt)
        LANG_EN -> getString(R.string.lang_en)
        else -> getString(R.string.lang_auto)
    }

    fun translateLangName(code: String): String = when (code) {
        "en" -> getString(R.string.tlang_en)
        "es" -> getString(R.string.tlang_es)
        "fr" -> getString(R.string.tlang_fr)
        "de" -> getString(R.string.tlang_de)
        "it" -> getString(R.string.tlang_it)
        "pt" -> getString(R.string.tlang_pt)
        "nl" -> getString(R.string.tlang_nl)
        "ru" -> getString(R.string.tlang_ru)
        "ja" -> getString(R.string.tlang_ja)
        "ko" -> getString(R.string.tlang_ko)
        "zh" -> getString(R.string.tlang_zh)
        "hi" -> getString(R.string.tlang_hi)
        "ar" -> getString(R.string.tlang_ar)
        "tr" -> getString(R.string.tlang_tr)
        "pl" -> getString(R.string.tlang_pl)
        "sv" -> getString(R.string.tlang_sv)
        else -> code
    }
}
