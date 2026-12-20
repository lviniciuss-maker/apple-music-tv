package com.applemusicktv.lyrics.spicy.models

/** Non-timed attribution displayed after the vocal timeline. */
data class LyricsFooter(
    val songwriters: List<String> = emptyList(),
    val provenance: LyricsProvenance? = null,
    /** Sync credits: who made the timing and who uploaded/submitted it. */
    val maker: LyricsCredit? = null,
    val uploader: LyricsCredit? = null,
) {
    /**
     * The lines shown after the lyrics: writers, then the Spicy Lyrics community block, or for other sources
     * the lyric source followed by its own credits.
     */
    fun lines(): List<FooterLine> = buildList {
        // Reference order (Syllable/Line/Static applyers): Credits, LyricsProvider, SongInfo.
        if (songwriters.isNotEmpty()) {
            val wText = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_written_by_fmt, songwriters.joinToString(", ")).ifBlank { "Written by: ${songwriters.joinToString(", ")}" }
            add(FooterLine(wText, FooterLine.Kind.WRITERS))
        }
        provenance?.let { p ->
            val origin = p.contributor?.takeIf(String::isNotBlank)
                ?.let { if (it == "Spicy Lyrics Community") "Spicy Lyrics" else it } ?: p.provider
            val pText = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_provided_by_fmt, origin).ifBlank { "Provided by: $origin" }
            add(FooterLine(pText, FooterLine.Kind.PROVIDER))
        }
        val spicyCommunity = provenance?.provider == "Spicy Lyrics" && (maker != null || uploader != null)
        if (spicyCommunity) {
            val nText = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_community_note).ifBlank { "These lyrics have been provided by our community" }
            add(FooterLine(nText, FooterLine.Kind.NOTE))
        }
        val sMade = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_made_by).ifBlank { "Made by" }
        val sUploaded = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_uploaded_by).ifBlank { "Uploaded by" }
        val sSubmitted = com.applemusicktv.util.AppLocale.getString(com.applemusicktv.R.string.lyrics_submitted_by).ifBlank { "Submitted by" }
        maker?.let { add(it.line(sMade)) }
        uploader?.let { add(it.line(if (maker != null) sUploaded else if (spicyCommunity) sMade else sSubmitted)) }
    }
}

/** A person credited for a sync, with the links the source gave for them. */
data class LyricsCredit(val name: String, val profileUrl: String? = null, val avatarUrl: String? = null) {
    internal fun line(role: String) = FooterLine(
        "$role @$name",
        FooterLine.Kind.CONTRIBUTOR,
        label = role,
        name = name,
        profileUrl = profileUrl?.takeIf(::isTrustedProfile),
        avatarUrl = avatarUrl?.takeIf { it.startsWith("https://") },
    )

    private companion object {
        val TRUSTED_HOSTS = setOf("spicylyrics.org", "www.spicylyrics.org", "github.com", "unison.boidu.dev")

        /** Only https profiles on hosts we know are opened from a tap. */
        fun isTrustedProfile(url: String): Boolean =
            url.startsWith("https://") && url.removePrefix("https://").substringBefore('/').lowercase() in TRUSTED_HOSTS
    }
}

data class FooterLine(
    val text: String,
    val kind: Kind,
    val profileUrl: String? = null,
    val avatarUrl: String? = null,
    /** For [Kind.CONTRIBUTOR]: drawn as "label " then a bold, underlined "@name". */
    val label: String? = null,
    val name: String? = null,
) {
    enum class Kind { WRITERS, PROVIDER, NOTE, CONTRIBUTOR }
}

data class LyricsProvenance(
    val provider: String,
    val contributor: String? = null,
)

/** Normalized lyric input shared by static, line-synced, and syllable-synced renderers. */
data class LyricsDocument(
    val lines: List<Line>,
    val footer: LyricsFooter = LyricsFooter(),
    /** Synchronization granularity; drives which render path is used. */
    val type: LyricsType = LyricsType.Syllable,
    /** Song URI + source + SHA-256 of the raw lyric payload. */
    val documentId: String = "",
) {
    val songwriters: List<String> get() = footer.songwriters

    /** True if any word carries romanized text (from TTML/API metadata or on-device romanization). */
    val hasTransliteration: Boolean
        get() = lines.any { line -> line.words.any { it.romanizedText != null } }
}

typealias ParsedLyrics = LyricsDocument
