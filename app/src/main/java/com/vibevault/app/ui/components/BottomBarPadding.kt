package com.vibevault.app.ui.components

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Height covered by the floating bottom chrome, navigation bar included. */
val LocalBottomBarPadding = compositionLocalOf<Dp> { 0.dp }
