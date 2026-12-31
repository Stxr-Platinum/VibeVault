package com.vibevault.app.di

import com.vibevault.app.core.session.SessionManager
import com.vibevault.app.data.sources.SourceRegistry
import com.vibevault.app.data.spotify.MyspotiRuntime
import com.vibevault.app.data.spotify.WebPlaybackEngine
import com.vibevault.app.player.QueueManager
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object SpotifyModule {

    /** One engine for the service and the screens. It asks for the web player only when Spotify plays. */
    @Provides
    @Singleton
    fun provideWebPlaybackEngine(
        runtime: MyspotiRuntime,
        queueManager: QueueManager,
        sessionManager: SessionManager,
        sources: SourceRegistry,
    ): WebPlaybackEngine = WebPlaybackEngine(
        webProvider = { runtime.host },
        queue = queueManager,
        isConnected = sources.spotifyPlays,
        spDc = { sessionManager.spotifySpDc },
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )
}
