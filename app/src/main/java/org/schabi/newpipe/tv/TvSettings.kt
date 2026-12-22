/*
 * SPDX-FileCopyrightText: 2026 NewPipe e.V. <https://newpipe-ev.de>
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.tv

import android.content.Context
import androidx.preference.PreferenceManager
import java.util.Locale
import org.schabi.newpipe.DownloaderImpl
import org.schabi.newpipe.R
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.player.helper.PlayerHelper
import org.schabi.newpipe.util.Localization

data class TvTrackOption(
    val id: String,
    val label: String,
    val languageTag: String? = null
)

data class TvSpeedOption(val speed: Float, val label: String) {
    val id: String get() = speed.toString()
}

/**
 * Persistent TV preferences, shared with the legacy NewPipe preferences for content settings.
 */
object TvSettings {
    const val QUALITY_AUTO = "auto"
    const val TRACK_AUTO = "auto"
    const val CAPTIONS_OFF = "off"
    const val FIT_FILL = "fill"
    const val FIT_STRETCH = "stretch"

    private const val PREFS_NAME = "tv_settings"
    private const val KEY_QUALITY = "default_quality"
    private const val KEY_SPEED = "default_speed"
    private const val KEY_CAPTIONS = "default_captions"
    private const val KEY_FIT = "default_fit"
    private const val KEY_SEEK = "seek_step_seconds"
    private const val KEY_AUTOPLAY = "autoplay_next"

    val qualityPresets = listOf(
        TvTrackOption(QUALITY_AUTO, "Auto (recommended)"),
        TvTrackOption("2160p", "2160p (4K)"),
        TvTrackOption("1440p", "1440p"),
        TvTrackOption("1080p", "1080p"),
        TvTrackOption("720p", "720p"),
        TvTrackOption("480p", "480p"),
        TvTrackOption("360p", "360p"),
        TvTrackOption("240p", "240p"),
        TvTrackOption("144p", "144p")
    )

    val speedPresets = listOf(
        TvSpeedOption(0.5f, "0.5x"),
        TvSpeedOption(0.75f, "0.75x"),
        TvSpeedOption(1f, "Normal"),
        TvSpeedOption(1.25f, "1.25x"),
        TvSpeedOption(1.5f, "1.5x"),
        TvSpeedOption(1.75f, "1.75x"),
        TvSpeedOption(2f, "2x")
    )

    val fitPresets = listOf(
        TvTrackOption("fit", "Fit to screen"),
        TvTrackOption(FIT_FILL, "Fill (crop)"),
        TvTrackOption(FIT_STRETCH, "Stretch")
    )

    val seekPresets = listOf(
        TvTrackOption("5", "5 seconds"),
        TvTrackOption("10", "10 seconds"),
        TvTrackOption("15", "15 seconds"),
        TvTrackOption("30", "30 seconds")
    )

    private val captionLanguageCodes = listOf(
        "en", "hi", "es", "fr", "de", "ja", "ko", "pt", "ru", "ar", "zh", "id",
        "tr", "it", "vi", "th", "pl", "nl", "bn", "ta", "te", "mr", "ur"
    )

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun legacyPrefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)

    /**
     * TV screens are typically 1080p or 4K, so expose 1440p/2160p streams by default unless the
     * user already made a choice in the legacy app.
     */
    fun init(context: Context) {
        val prefs = legacyPrefs(context)
        val key = context.getString(R.string.show_higher_resolutions_key)
        if (!prefs.contains(key)) {
            prefs.edit().putBoolean(key, true).apply()
        }
    }

    fun defaultQuality(context: Context): String = prefs(context).getString(KEY_QUALITY, QUALITY_AUTO) ?: QUALITY_AUTO

    fun setDefaultQuality(context: Context, quality: String) {
        prefs(context).edit().putString(KEY_QUALITY, quality).apply()
    }

    fun defaultSpeed(context: Context): Float = prefs(context).getFloat(KEY_SPEED, 1f).coerceIn(0.25f, 2f)

    fun setDefaultSpeed(context: Context, speed: Float) {
        prefs(context).edit().putFloat(KEY_SPEED, speed).apply()
    }

    fun defaultCaptions(context: Context): String = prefs(context).getString(KEY_CAPTIONS, CAPTIONS_OFF) ?: CAPTIONS_OFF

    fun setDefaultCaptions(context: Context, languageCode: String) {
        prefs(context).edit().putString(KEY_CAPTIONS, languageCode).apply()
    }

    fun defaultFit(context: Context): String = prefs(context).getString(KEY_FIT, "fit") ?: "fit"

    fun setDefaultFit(context: Context, fit: String) {
        prefs(context).edit().putString(KEY_FIT, fit).apply()
    }

    fun seekStepSeconds(context: Context): Int = prefs(context).getInt(KEY_SEEK, 10).coerceIn(5, 30)

    fun setSeekStepSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_SEEK, seconds).apply()
    }

    fun autoplayNext(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTOPLAY, true)

    fun setAutoplayNext(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTOPLAY, enabled).apply()
    }

    private val captionPresets: List<TvTrackOption> by lazy {
        listOf(TvTrackOption(CAPTIONS_OFF, "Off")) + captionLanguageCodes.map { code ->
            val name = Locale.forLanguageTag(code).getDisplayLanguage(Locale.ENGLISH)
                .replaceFirstChar { it.uppercase(Locale.ENGLISH) }
            TvTrackOption(code, name.ifBlank { code.uppercase(Locale.ENGLISH) }, code)
        }
    }

    fun captionLanguagePresets(): List<TvTrackOption> = captionPresets

    fun speedLabel(speed: Float): String = speedPresets.firstOrNull { kotlin.math.abs(it.speed - speed) < 0.001f }?.label
        ?: "${speed}x"

    fun optionLabel(options: List<TvTrackOption>, id: String): String = options.firstOrNull { it.id == id }?.label ?: id

    fun fitLabel(mode: String): String = fitPresets.firstOrNull { it.id == mode }?.label ?: mode

    /**
     * Map a preferred resolution (e.g. "720p") to a concrete stream resolution available for
     * the current video (e.g. "720p60"). Returns null to use the extractor's default.
     */
    private val heightRegex = Regex("(\\d+)p")

    fun matchQuality(qualities: List<TvTrackOption>, requested: String): String? {
        if (requested == QUALITY_AUTO) return null
        qualities.firstOrNull { it.id.equals(requested, ignoreCase = true) }?.let { return it.id }
        qualities.firstOrNull { it.id.startsWith(requested, ignoreCase = true) }?.let { return it.id }
        val wantedHeight = heightRegex.find(requested)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: return null
        return qualities.firstOrNull { option ->
            val height = heightRegex.find(option.id)?.groupValues?.getOrNull(1)?.toIntOrNull()
            height != null && height <= wantedHeight
        }?.id
    }

    fun captionTrackFor(subtitles: List<TvTrackOption>, preferredLanguage: String): TvTrackOption? {
        if (preferredLanguage == CAPTIONS_OFF) return null
        return subtitles.firstOrNull { option ->
            val tag = option.languageTag ?: return@firstOrNull false
            tag.equals(preferredLanguage, ignoreCase = true) ||
                tag.startsWith("$preferredLanguage-", ignoreCase = true)
        }
    }

    fun languageOptions(context: Context): List<TvTrackOption> {
        val codes = context.resources.getStringArray(R.array.language_codes)
        val names = context.resources.getStringArray(R.array.language_names)
        return codes.mapIndexed { index, code ->
            TvTrackOption(code, names.getOrElse(index) { code })
        }
    }

    fun countryOptions(context: Context): List<TvTrackOption> {
        val codes = context.resources.getStringArray(R.array.country_codes)
        val names = context.resources.getStringArray(R.array.country_names)
        return codes.mapIndexed { index, code ->
            TvTrackOption(code, names.getOrElse(index) { code })
        }
    }

    fun contentLanguage(context: Context): String = legacyPrefs(context).getString(
        context.getString(R.string.content_language_key),
        context.getString(R.string.default_localization_key)
    ) ?: context.getString(R.string.default_localization_key)

    fun contentCountry(context: Context): String = legacyPrefs(context).getString(
        context.getString(R.string.content_country_key),
        context.getString(R.string.default_localization_key)
    ) ?: context.getString(R.string.default_localization_key)

    fun setContentLanguage(context: Context, languageCode: String) {
        legacyPrefs(context).edit()
            .putString(context.getString(R.string.content_language_key), languageCode)
            .apply()
    }

    fun setContentCountry(context: Context, countryCode: String) {
        legacyPrefs(context).edit()
            .putString(context.getString(R.string.content_country_key), countryCode)
            .apply()
    }

    fun restrictedMode(context: Context): Boolean = legacyPrefs(context).getBoolean(
        context.getString(R.string.youtube_restricted_mode_enabled),
        false
    )

    fun setRestrictedMode(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        legacyPrefs(appContext).edit()
            .putBoolean(appContext.getString(R.string.youtube_restricted_mode_enabled), enabled)
            .apply()
        runCatching {
            DownloaderImpl.getInstance().updateYoutubeRestrictedModeCookies(appContext)
        }
    }

    fun highResolutions(context: Context): Boolean = legacyPrefs(context).getBoolean(
        context.getString(R.string.show_higher_resolutions_key),
        false
    )

    fun setHighResolutions(context: Context, enabled: Boolean) {
        legacyPrefs(context).edit()
            .putBoolean(context.getString(R.string.show_higher_resolutions_key), enabled)
            .apply()
    }

    fun applyContentSettings(context: Context) {
        val appContext = context.applicationContext
        NewPipe.setupLocalization(
            Localization.getPreferredLocalization(appContext),
            Localization.getPreferredContentCountry(appContext)
        )
        PlayerHelper.resetFormat()
    }
}
