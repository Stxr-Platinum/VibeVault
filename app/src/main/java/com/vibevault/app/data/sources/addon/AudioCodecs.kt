/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.sources.addon

import java.util.Locale

private val LOSSLESS_TOKEN = Regex(
    """(?:^|[^a-z0-9])(flac|x-flac|alac|wav|x-wav|wave|aiff|x-aiff|aif|pcm|lpcm|ape|x-ape|monkeys?|wavpack|x-wavpack|wv|dsd|dsf|dff|mqa|lossless)(?:$|[^a-z0-9])""",
    RegexOption.IGNORE_CASE,
)
private val LOSSLESS_EXTENSION = Regex("""\.(flac|alac|wav|aiff|aif|ape|wv|dsf|dff)(?:[?#]|$)""", RegexOption.IGNORE_CASE)
private val LOSSY_NAMES = listOf("mp4a", "aac", "opus", "mpeg", "mp3", "vorbis", "m4a", "ogg")

internal fun isLosslessMime(mime: String?): Boolean = mime != null && LOSSLESS_TOKEN.containsMatchIn(mime)

internal fun isKnownLossyMime(mime: String): Boolean =
    !isLosslessMime(mime) && LOSSY_NAMES.any { it in mime.lowercase(Locale.ROOT) }

internal fun losslessCodecFromUri(uri: String): String? =
    LOSSLESS_EXTENSION.find(uri)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
