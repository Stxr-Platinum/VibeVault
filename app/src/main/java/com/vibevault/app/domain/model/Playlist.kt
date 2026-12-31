package com.vibevault.app.domain.model

/**
 * Playlist — Pure domain model for user-created playlists.
 */
data class Playlist(
    val id: String,
    val title: String,
    val description: String? = null,
    val coverUrl: String? = null,
    val ownerName: String? = null,
    /** The Spotify account that made it; null when not known. */
    val ownerId: String? = null,
    val trackCount: Int = 0
)
