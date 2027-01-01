package com.vibevault.app.ui.navigation

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.navigation.NavHostController
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.vibevault.app.constants.HomeLayoutMode
import com.vibevault.app.constants.HomeLayoutModeKey
import com.vibevault.app.ui.components.AddToPlaylistHost
import com.vibevault.app.ui.components.FloatingFrostedBottomSheet
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.immersive.motion.ImmersiveMotion
import com.vibevault.app.ui.immersive.shell.backdrop.backdrops.LocalBackdropSourceAlpha
import com.vibevault.app.ui.theme.rememberReduceMotion
import com.vibevault.app.ui.replay.ReplayScreen
import com.vibevault.app.ui.replay.ReplayShareSheet
import com.vibevault.app.ui.replay.ReplayStories
import com.vibevault.app.ui.replay.ReplayStoryPage
import com.vibevault.app.ui.replay.rememberReplayState
import com.vibevault.app.ui.screens.artist.ArtistScreen
import com.vibevault.app.ui.screens.home.SpotifyHomeScreen
import com.vibevault.app.ui.screens.home.ViviHomeScreen
import com.vibevault.app.ui.screens.library.LibraryScreen
import com.vibevault.app.ui.screens.liked.LikedSongsScreen
import com.vibevault.app.ui.screens.login.LoginScreen
import com.vibevault.app.ui.screens.player.PlayerScreen
import com.vibevault.app.ui.screens.search.RowPlayback
import com.vibevault.app.ui.screens.search.SearchRequest
import com.vibevault.app.ui.screens.search.SearchScreen
import com.vibevault.app.ui.viewmodel.PlayerViewModel
import com.vibevault.app.utils.rememberPreference

@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
fun AppNavHost(
    navController: NavHostController,
    playerViewModel: PlayerViewModel,
    startDestination: String,
    searchRequest: MutableState<SearchRequest?>,
    onReplayStoryOpenChange: (Boolean) -> Unit = {}
) {
    val reduceState = rememberUpdatedState(rememberReduceMotion())
    AddToPlaylistHost { NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = Modifier.fillMaxSize(),
        enterTransition = { ImmersiveMotion.Pages.enter(reduceState.value)(this) },
        exitTransition = { ImmersiveMotion.Pages.exit(reduceState.value)(this) },
        popEnterTransition = { ImmersiveMotion.Pages.popEnter(reduceState.value)(this) },
        popExitTransition = { ImmersiveMotion.Pages.popExit(reduceState.value)(this) },
    ) {
        composable(Screen.Login.route) {
            WithoutBottomBar {
                LoginScreen(
                    onLoginSuccess = {
                        navController.navigate(Screen.Home.route) {
                            popUpTo(Screen.Login.route) { inclusive = true }
                        }
                    }
                )
            }
        }
        composable(Screen.Home.route) {
            val (homeLayoutValue) = rememberPreference(HomeLayoutModeKey, HomeLayoutMode.REFINED.value)
            val homeLayout = HomeLayoutMode.fromValue(homeLayoutValue)
            val fade = transition.animateFloat(
                transitionSpec = {
                    val ms = if (targetState == EnterExitState.Visible) {
                        ImmersiveMotion.PageFade.enterMs
                    } else {
                        ImmersiveMotion.PageFade.exitMs
                    }
                    tween(ms)
                },
                label = "homePageFade"
            ) { if (it == EnterExitState.Visible) 1f else 0f }
            val alphaProvider = remember(fade) { { fade.value } }

            val onTrackClick: (com.vibevault.app.domain.model.Track) -> Unit = { track ->
                playerViewModel.playTrack(track.id, listOf(track))
                navController.navigate(Screen.Player.createRoute(track.id))
            }
            val onPlaylistClick: (String) -> Unit = { id ->
                if (id.startsWith("album:") || id.startsWith("MPREb_") || id.startsWith("OLAK5uy_")) {
                    val albumId = id.removePrefix("album:")
                    navController.navigate(Screen.Album.createRoute(albumId))
                } else {
                    navController.navigate(Screen.PlaylistDetail.createRoute(id))
                }
            }
            val onSwipeToQueue: (com.vibevault.app.domain.model.Track) -> Unit = { track ->
                playerViewModel.addToQueue(track)
            }
            val onProfileClick: () -> Unit = {
                navController.navigate(Screen.Profile.route)
            }
            val onListenTogetherClick: () -> Unit = {
                navController.navigate(Screen.ListenTogether.route)
            }
            val onSettingsClick: () -> Unit = {
                navController.navigate(Screen.Settings.route)
            }

            CompositionLocalProvider(LocalBackdropSourceAlpha provides alphaProvider) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { this.alpha = fade.value }
                ) {
                    Crossfade(targetState = homeLayout, label = "home_layout_switch") { layout ->
                        when (layout) {
                            HomeLayoutMode.REFINED -> {
                                ViviHomeScreen(
                                    onTrackClick = onTrackClick,
                                    onPlaylistClick = onPlaylistClick,
                                    onSwipeToQueue = onSwipeToQueue,
                                    onProfileClick = onProfileClick,
                                    onListenTogetherClick = onListenTogetherClick,
                                    onSettingsClick = onSettingsClick
                                )
                            }
                            HomeLayoutMode.SPOTIFY -> {
                                SpotifyHomeScreen(
                                    onTrackClick = onTrackClick,
                                    onPlaylistClick = onPlaylistClick,
                                    onArtistClick = { artistName ->
                                        navController.navigate(Screen.Artist.createRoute(artistName))
                                    },
                                    onLikedSongsClick = {
                                        navController.navigate("likedSongs")
                                    },
                                    onProfileClick = onProfileClick,
                                    onSettingsClick = onSettingsClick,
                                    onListenTogetherClick = onListenTogetherClick
                                )
                            }
                        }
                    }
                }
            }
        }
        composable(Screen.Profile.route) {
            com.vibevault.app.ui.screens.profile.ProfileScreen(
                onBack = { navController.popBackStack() },
                onPremiumClick = { navController.navigate(Screen.Premium.route) },
                onLogout = { 
                    navController.navigate(Screen.Login.route) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onEditProfileClick = { navController.navigate(Screen.EditProfile.route) }
            )
        }
        composable(Screen.Premium.route) {
            com.vibevault.app.ui.screens.premium.PremiumScreen(
                onBack = { navController.popBackStack() }
            )
        }

        composable(Screen.EditProfile.route) {
            com.vibevault.app.ui.screens.profile.EditProfileScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable(Screen.Search.route) {
            val playback = rowPlayback(playerViewModel)
            SearchScreen(
                request = searchRequest,
                playback = playback,
                onTrackClick = { trackId, context ->
                    playerViewModel.playTrack(trackId, context)
                    navController.navigate(Screen.Player.createRoute(trackId))
                },
                onSwipeToQueue = { track ->
                    playerViewModel.addToQueue(track)
                },
                onNavigateToOnlineSearch = { query ->
                    navController.navigate(Screen.OnlineSearch.createRoute(query))
                },
                onPlaylistClick = { id ->
                    if (id.startsWith("album:") || id.startsWith("MPREb_") || id.startsWith("OLAK5uy_")) {
                        val albumId = id.removePrefix("album:")
                        navController.navigate(Screen.Album.createRoute(albumId))
                    } else {
                        navController.navigate(Screen.PlaylistDetail.createRoute(id))
                    }
                },
                onArtistClick = { artistName ->
                    navController.navigate(Screen.Artist.createRoute(artistName))
                }
            )
        }
        
        composable(
            route = Screen.OnlineSearch.route,
            arguments = listOf(
                androidx.navigation.navArgument("query") {
                    type = androidx.navigation.NavType.StringType
                }
            )
        ) { backStackEntry ->
            val rawQuery = backStackEntry.arguments?.getString("query") ?: ""
            val query = try {
                java.net.URLDecoder.decode(rawQuery, "UTF-8")
            } catch (e: Exception) {
                rawQuery
            }
            com.vibevault.app.ui.screens.search.OnlineSearchScreen(
                query = query,
                playback = rowPlayback(playerViewModel),
                onBack = { navController.popBackStack() },
                onEditQuery = {
                    searchRequest.value = SearchRequest.TYPE
                    navController.popBackStack(Screen.Search.route, inclusive = false)
                },
                onNewQuery = {
                    searchRequest.value = SearchRequest.TYPE_NEW
                    navController.popBackStack(Screen.Search.route, inclusive = false)
                },
                onTrackClick = { trackId, tracks ->
                    playerViewModel.playTrack(trackId, tracks)
                    navController.navigate(Screen.Player.createRoute(trackId))
                },
                onSwipeToQueue = { track ->
                    playerViewModel.addToQueue(track)
                },
                onPlaylistClick = { id ->
                    if (id.startsWith("album:") || id.startsWith("MPREb_") || id.startsWith("OLAK5uy_")) {
                        val albumId = id.removePrefix("album:")
                        navController.navigate(Screen.Album.createRoute(albumId))
                    } else {
                        navController.navigate(Screen.PlaylistDetail.createRoute(id))
                    }
                },
                onArtistClick = { artistName ->
                    navController.navigate(Screen.Artist.createRoute(artistName))
                }
            )
        }
        composable(Screen.Explore.route) {
            com.vibevault.app.ui.screens.explore.ExploreScreen(
                onCategoryClick = { title, browseId, params ->
                    if (title.equals("Chill", ignoreCase = true)) {
                        navController.navigate(Screen.Chill.route)
                    } else {
                        navController.navigate(Screen.ExploreCategory.createRoute(title, browseId, params))
                    }
                },
                onSettingsClick = {
                    navController.navigate(Screen.Settings.route)
                },
                onDownloadsClick = {
                    navController.openTab(Screen.Library.route)
                }
            )
        }
        composable(Screen.Chill.route) {
            com.vibevault.app.ui.screens.explore.ChillScreen(
                onBack = { navController.popBackStack() },
                onPlaylistClick = { playlistId ->
                    navController.navigate(Screen.PlaylistDetail.createRoute(playlistId))
                },
                onAlbumClick = { albumId ->
                    navController.navigate(Screen.Album.createRoute(albumId))
                },
                onTrackClick = { track, context ->
                    playerViewModel.playTrack(track.id, context)
                }
            )
        }
        composable(
            route = Screen.ExploreCategory.route,
            arguments = listOf(
                androidx.navigation.navArgument("title") {
                    type = androidx.navigation.NavType.StringType
                    defaultValue = ""
                },
                androidx.navigation.navArgument("browseId") {
                    type = androidx.navigation.NavType.StringType
                    defaultValue = ""
                },
                androidx.navigation.navArgument("params") {
                    type = androidx.navigation.NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val rawTitle = backStackEntry.arguments?.getString("title").orEmpty()
            val title = try { java.net.URLDecoder.decode(rawTitle, "UTF-8") } catch (e: Exception) { rawTitle }
            val rawBrowseId = backStackEntry.arguments?.getString("browseId").orEmpty()
            val browseId = try { java.net.URLDecoder.decode(rawBrowseId, "UTF-8") } catch (e: Exception) { rawBrowseId }
            val rawParams = backStackEntry.arguments?.getString("params")
            val params = if (!rawParams.isNullOrBlank()) {
                try { java.net.URLDecoder.decode(rawParams, "UTF-8") } catch (e: Exception) { rawParams }
            } else null

            com.vibevault.app.ui.screens.explore.ExploreCategoryScreen(
                title = title,
                browseId = browseId,
                params = params,
                onBack = { navController.popBackStack() },
                onPlaylistClick = { playlistId ->
                    navController.navigate(Screen.PlaylistDetail.createRoute(playlistId))
                },
                onAlbumClick = { albumId ->
                    navController.navigate(Screen.Album.createRoute(albumId))
                },
                onTrackClick = { track, context ->
                    playerViewModel.playTrack(track.id, context)
                }
            )
        }
        composable(Screen.Library.route) {
            LibraryScreen(
                onLikedSongsClick = {
                    navController.navigate("likedSongs")
                },
                onPlaylistClick = { playlistId ->
                    navController.navigate(Screen.PlaylistDetail.createRoute(playlistId))
                },
                onSettingsClick = {
                    navController.navigate(Screen.Settings.route)
                },
                onReplayClick = {
                    navController.navigate(Screen.Replay.route)
                }
            )
        }
        composable(Screen.Replay.route) {
            val (state, onPeriodChange) = rememberReplayState(active = true)
            var storyPage by remember { mutableStateOf<ReplayStoryPage?>(null) }
            var sharePage by remember { mutableStateOf<ReplayStoryPage?>(null) }
            var showShareSheet by remember { mutableStateOf(false) }

            androidx.compose.runtime.LaunchedEffect(storyPage) {
                onReplayStoryOpenChange(storyPage != null)
            }
            androidx.compose.runtime.DisposableEffect(Unit) {
                onDispose { onReplayStoryOpenChange(false) }
            }

            ReplayScreen(
                state = state,
                holder = "VIBEVAULT LISTENER",
                onPeriodChange = onPeriodChange,
                onOpenStory = { page -> storyPage = page },
                onPlaySong = { track ->
                    playerViewModel.playTrack(track.id, listOf(track))
                    navController.navigate(Screen.Player.createRoute(track.id))
                },
                onOpenArtist = { _, artistName ->
                    navController.navigate(Screen.Artist.createRoute(artistName))
                },
                onOpenAlbum = { albumId, _, _, _ ->
                    if (!albumId.isNullOrBlank()) {
                        navController.navigate(Screen.Album.createRoute(albumId))
                    }
                },
                onShare = {
                    sharePage = null
                    showShareSheet = true
                },
                contentPadding = PaddingValues(
                    bottom = LocalBottomBarPadding.current + 16.dp
                ),
                onBack = { navController.popBackStack() },
            )

            storyPage?.let { page ->
                state.summary?.let { summary ->
                    ReplayStories(
                        summary = summary,
                        start = page,
                        onClose = { storyPage = null },
                        onShare = { pageToShare ->
                            sharePage = pageToShare
                            showShareSheet = true
                        },
                        paused = showShareSheet,
                    )
                }
            }

            if (showShareSheet) {
                state.summary?.let { summary ->
                    FloatingFrostedBottomSheet(
                        onDismissRequest = { showShareSheet = false },
                    ) {
                        ReplayShareSheet(
                            summary = summary,
                            holder = "VIBEVAULT LISTENER",
                            memberSince = state.memberSince,
                            page = sharePage,
                            onDismiss = { showShareSheet = false },
                        )
                    }
                }
            }
        }
        composable("likedSongs") {
            LikedSongsScreen(
                onBack = { navController.popBackStack() },
                onTrackClick = { trackId, context ->
                    playerViewModel.playTrack(trackId, context, isAlbumOrPlaylist = true)
                    navController.navigate(Screen.Player.createRoute(trackId))
                }
            )
        }
        composable(Screen.Album.route) { backStackEntry ->
            val albumId = backStackEntry.arguments?.getString("albumId") ?: ""
            com.vibevault.app.ui.screens.album.AlbumScreen(
                albumId = albumId,
                onBackClick = { navController.popBackStack() },
                onTrackClick = { track ->
                    playerViewModel.playTrack(track.id, listOf(track))
                    navController.navigate(Screen.Player.createRoute(track.id))
                },
                onAlbumClick = { nextAlbumId ->
                    navController.navigate(Screen.Album.createRoute(nextAlbumId))
                },
                onArtistClick = { artistName ->
                    navController.navigate(Screen.Artist.createRoute(artistName))
                },
                onSwipeToQueue = { track ->
                    playerViewModel.addToQueue(track)
                }
            )
        }
        composable(Screen.PlaylistDetail.route) { backStackEntry ->
            val playlistId = backStackEntry.arguments?.getString("playlistId") ?: return@composable
            // Will implement PlaylistScreen here
            com.vibevault.app.ui.screens.playlist.PlaylistScreen(
                playlistId = playlistId,
                onBackClick = { navController.popBackStack() },
                onTrackClick = { trackId, context ->
                    playerViewModel.playTrack(trackId, context, isAlbumOrPlaylist = true)
                    navController.navigate(Screen.Player.createRoute(trackId))
                }
            )
        }
        composable(
            route = Screen.Player.route,
            enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, animationSpec = tween(400)) },
            exitTransition = { fadeOut(animationSpec = tween(400)) },
            popEnterTransition = { fadeIn(animationSpec = tween(400)) },
            popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Down, animationSpec = tween(400)) }
        ) { backStackEntry ->
            val trackId = backStackEntry.arguments?.getString("trackId")
            WithoutBottomBar {
                PlayerScreen(
                    trackId = trackId,
                    onBackClick = { navController.popBackStack() },
                    onListenTogetherClick = { navController.navigate(Screen.ListenTogether.route) },
                    onArtistClick = { artistName ->
                        navController.navigate(Screen.Artist.createRoute(artistName))
                    },
                    onAlbumClick = { albumTarget ->
                        navController.navigate(Screen.Album.createRoute(albumTarget))
                    },
                    viewModel = playerViewModel
                )
            }
        }
        composable(Screen.Artist.route) { backStackEntry ->
            val artistName = backStackEntry.arguments?.getString("artistName") ?: ""
            val currentTrack by playerViewModel.currentTrack.collectAsStateWithLifecycle()
            val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
            ArtistScreen(
                artistName = artistName,
                currentTrackId = currentTrack?.id,
                isPlaying = isPlaying,
                onTogglePlay = playerViewModel::togglePlayPause,
                onAddToQueue = playerViewModel::addToQueue,
                onBack = { navController.popBackStack() },
                onTrackClick = { trackId, context ->
                    playerViewModel.playTrack(trackId, context)
                    navController.navigate(Screen.Player.createRoute(trackId))
                },
                onPlaylistClick = { id ->
                    if (id.startsWith("album:") || id.startsWith("MPREb_") || id.startsWith("OLAK5uy_")) {
                        val albumId = id.removePrefix("album:")
                        navController.navigate(Screen.Album.createRoute(albumId))
                    } else {
                        navController.navigate(Screen.PlaylistDetail.createRoute(id))
                    }
                },
                onArtistClick = { nextArtistName ->
                    navController.navigate(Screen.Artist.createRoute(nextArtistName))
                },
                onProfileClick = { navController.navigate(Screen.Profile.route) }
            )
        }
        composable(Screen.ListenTogether.route) {
            com.vibevault.app.ui.screens.listentogether.ListenTogetherScreen(
                navController = navController,
                showTopBar = true,
                bottomPadding = LocalBottomBarPadding.current
            )
        }
        composable("listen_together/chat") {
            // The message field sits at the bottom of this page, so the whole page ends above the bars.
            val clearance = PaddingValues(bottom = LocalBottomBarPadding.current)
            Box(
                Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(clearance)
                    .consumeWindowInsets(clearance)
            ) {
                com.vibevault.app.ui.screens.listentogether.CommentTogetherScreen(
                    navController = navController
                )
            }
        }
        
        composable(Screen.Settings.route) {
            com.vibevault.app.ui.screens.settings.SettingsScreen(navController = navController)
        }
        composable(Screen.ContentSettings.route) {
            com.vibevault.app.ui.screens.settings.ContentSettings(
                navController = navController
            )
        }
        composable(Screen.AppearanceSettings.route) {
            val context = androidx.compose.ui.platform.LocalContext.current
            val activity = context.findActivity()
            val snackbarHostState = androidx.compose.runtime.remember { androidx.compose.material3.SnackbarHostState() }
            if (activity != null) {
                com.vibevault.app.ui.screens.settings.AppearanceSettings(
                    navController = navController,
                    activity = activity,
                    snackbarHostState = snackbarHostState
                )
            }
        }
        composable(Screen.PlayerSettings.route) {
            com.vibevault.app.ui.screens.settings.PlayerSettings(
                navController = navController
            )
        }
        composable(Screen.SponsorBlockSettings.route) {
            com.vibevault.app.ui.screens.settings.SponsorBlockSettings(
                navController = navController
            )
        }
        composable(Screen.CheckUpdate.route) {
            com.vibevault.app.ui.screens.settings.CheckUpdateScreen(
                navController = navController
            )
        }
        composable(Screen.Sources.route) {
            com.vibevault.app.ui.screens.settings.SourcesScreen(
                navController = navController
            )
        }
        composable(Screen.ThemeSettings.route) {
            com.vibevault.app.ui.screens.settings.ThemeScreen(
                navController = navController
            )
        }
        composable(Screen.ListenTogetherSettings.route) {
            com.vibevault.app.ui.screens.settings.ListenTogetherSettings(
                navController = navController
            )
        }
    } }
}

/** Shows a tab's own page: whatever is open above it, or in another tab, is closed rather than kept for later. */
fun NavHostController.openTab(route: String) {
    if (currentDestination?.route == route || popBackStack(route, inclusive = false)) return
    navigate(route) {
        popUpTo(Screen.Home.route)
        launchSingleTop = true
    }
}

/** For pages without the floating bars: only the system navigation bar is left to clear. */
@Composable
private fun WithoutBottomBar(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalBottomBarPadding provides WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(),
        content = content
    )
}

tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
private fun rowPlayback(playerViewModel: PlayerViewModel): RowPlayback {
    val track by playerViewModel.currentTrack.collectAsStateWithLifecycle()
    val isPlaying by playerViewModel.isPlaying.collectAsStateWithLifecycle()
    return RowPlayback(track?.id, isPlaying, playerViewModel::togglePlayPause)
}
