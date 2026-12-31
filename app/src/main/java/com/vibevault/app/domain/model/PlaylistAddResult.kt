package com.vibevault.app.domain.model

/** What became of a song that was sent to a Spotify playlist. */
enum class PlaylistAddResult {
    ADDED,
    /** The song came from elsewhere; Spotify's own version of it was added. */
    ADDED_SPOTIFY_VERSION,
    /** Spotify does not have it: it is in the playlist inside VibeVault only. */
    ONLY_IN_VIBEVAULT,
    ALREADY_THERE,
    /** A file on this device that Spotify does not have; it cannot be kept in a synced playlist. */
    NOT_ON_SPOTIFY,
    FAILED,
}
