package com.vibevault.app.ui.screens.settings

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import com.vibevault.app.data.spotify.MyspotiRuntime
import com.vibevault.app.ui.components.LocalBottomBarPadding
import com.vibevault.app.ui.components.Material3SettingsGroup
import com.vibevault.app.ui.components.Material3SettingsItem
import com.vibevault.app.ui.navigation.Screen
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val spotifyRuntime: MyspotiRuntime,
) : ViewModel() {
    fun clearCache() {
        viewModelScope.launch {
            spotifyRuntime.clearAllCaches()
            Toast.makeText(context, "Cache cleared", Toast.LENGTH_SHORT).show()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = { navController.navigateUp() }) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            Modifier
                .padding(top = innerPadding.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = LocalBottomBarPadding.current + 16.dp)
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            // All Settings Items combined
            Material3SettingsGroup(
                items = buildList {
                    add(
                        Material3SettingsItem(
                            icon = rememberVectorPainter(Icons.Filled.Palette),
                            title = { Text("Appearance") },
                            onClick = { navController.navigate(Screen.AppearanceSettings.route) },
                            isExpressive = true
                        )
                    )
                    add(
                        Material3SettingsItem(
                            icon = rememberVectorPainter(Icons.Filled.PlayArrow),
                            title = { Text("Player and audio") },
                            onClick = { navController.navigate(Screen.PlayerSettings.route) },
                            isExpressive = true
                        )
                    )
                    add(
                        Material3SettingsItem(
                            icon = rememberVectorPainter(Icons.Filled.Group),
                            title = { Text("Listen Together") },
                            onClick = { navController.navigate(Screen.ListenTogetherSettings.route) },
                            isExpressive = true
                        )
                    )
                    add(
                        Material3SettingsItem(
                            icon = rememberVectorPainter(Icons.Filled.Language),
                            title = { Text("Content") },
                            onClick = { navController.navigate(Screen.ContentSettings.route) },
                            isExpressive = true
                        )
                    )
                    add(
                        Material3SettingsItem(
                            icon = rememberVectorPainter(Icons.Filled.CleaningServices),
                            title = { Text("Clear Cache") },
                            description = { Text("Saved Spotify search, song and player data") },
                            onClick = viewModel::clearCache,
                            isExpressive = true
                        )
                    )
                }
            )
        }
    }
}
