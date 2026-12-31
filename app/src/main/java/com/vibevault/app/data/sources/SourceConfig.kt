/**
 * Adapted from Obsidian-Music
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.vibevault.app.data.sources

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.UUID

enum class SourceKind { ADDON, JIOSAAVN, YOUTUBE }

@Serializable
data class SourceConfig(
    val id: String = UUID.randomUUID().toString(),
    val kind: SourceKind = SourceKind.ADDON,
    val label: String = "",
    val baseUrl: String = "",
    val enabled: Boolean = true,
    val allowDownloads: Boolean = true,
    val supportsLossless: Boolean = false,
    val supportsHiRes: Boolean = false,
    val supportsDolbyAtmos: Boolean = false,
) {
    val displayName: String
        get() = label.ifBlank { baseUrl.toHttpUrlOrNull()?.host?.removePrefix("www.") ?: "Add-on" }
}

/** What a source can do, as far as its server has said or shown. */
data class SourceCapabilities(
    val lossless: Boolean = false,
    val hiRes: Boolean = false,
    val dolbyAtmos: Boolean = false,
    val downloads: Boolean = true,
)

sealed interface SourceHealth {
    data class Ok(val detail: String? = null) : SourceHealth
    /** The server did not answer; it may work later. */
    data class Unreachable(val reason: String) : SourceHealth
    /** The server answered with something that can not work. */
    data class Rejected(val reason: String) : SourceHealth
}
