package com.vibevault.app.ui.components

import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vibevault.app.ui.viewmodel.PlayerViewModel

/**
 * The window's place for Spotify's page, and what it has to tell the user: one unseen pixel while
 * it plays, the whole screen while it asks for a sign-in, a card after an error. A song that is
 * still starting shows on the play button instead ([StartingSpinner]).
 * Nothing at all while Spotify is not connected.
 */
@Composable
fun SpotifyWebPlayer(viewModel: PlayerViewModel, modifier: Modifier = Modifier) {
    val connected by viewModel.isSpotifyConnected.collectAsStateWithLifecycle()
    if (!connected) return
    val web by viewModel.webState.collectAsStateWithLifecycle()
    val login = web.loginRequired

    Box(modifier.fillMaxSize()) {
        Column(if (login) Modifier.fillMaxSize().background(Color(0xFF121212)).safeDrawingPadding() else Modifier.size(1.dp)) {
            if (login) {
                BackHandler(onBack = viewModel::dismissSpotifyLogin)
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Log in to Spotify", Modifier.weight(1f), color = Color.White, style = MaterialTheme.typography.titleMedium)
                    IconButton(onClick = viewModel::dismissSpotifyLogin) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }
            }
            AndroidView(
                factory = { FrameLayout(it) },
                update = { viewModel.webHost.attach(it, visible = login) },
                onRelease = { viewModel.webHost.detach(it) },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }

        var closedError by remember(web.error) { mutableStateOf(false) }
        val error = web.error.takeUnless { closedError }
        if (!login && error != null) {
            FloatingFrostedSurface(
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = 480.dp),
            ) {
                Row(
                    Modifier.padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        error,
                        Modifier.weight(1f, fill = false).padding(vertical = 8.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    TextButton(onClick = viewModel::retrySpotify) { Text("Retry") }
                    IconButton(onClick = { closedError = true }) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }
            }
        }
    }
}

/** Takes the play button's icon while a Spotify song is starting; the button still pauses. */
@Composable
fun StartingSpinner(size: Dp, color: Color) {
    CircularProgressIndicator(
        modifier = Modifier.size(size).semantics { contentDescription = "Loading" },
        color = color,
        strokeWidth = size / 12,
        strokeCap = StrokeCap.Round,
    )
}
