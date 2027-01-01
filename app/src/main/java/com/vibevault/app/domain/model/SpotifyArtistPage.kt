package com.vibevault.app.domain.model

/** Everything the Spotify artist screen shows, from Spotify's own artist page. */
data class SpotifyArtistPage(
    val id: String,
    val name: String,
    val verified: Boolean,
    val monthlyListeners: Long?,
    val biography: String,
    val headerImage: String,
    val avatarImage: String,
    val topTracks: List<Track>,
    val playCounts: Map<String, Long>,
    val latest: ArtistRelease?,
    val releases: List<ArtistRelease>,
    val appearsOn: List<ArtistRelease>,
    val playlists: List<ArtistPlaylist>,
    val relatedArtists: List<Artist>,
)

data class ArtistRelease(val album: Album, val type: String)

data class ArtistPlaylist(val id: String, val title: String, val owner: String, val coverUrl: String)
