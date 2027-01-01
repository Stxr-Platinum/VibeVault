package com.vibevault.app.ui.components

import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.vibevault.app.ui.immersive.Immersive
import com.vibevault.app.ui.theme.VibeVaultColorScheme
import com.vibevault.app.ui.theme.rememberReduceMotion
import java.util.function.Consumer

val FloatingFrostedShape: Shape = RoundedCornerShape(28.dp)

private val FrostedFill = Color(0xFF16161B)
private const val FILL_ALPHA_OVER_BLUR = 0.62f
private const val FILL_ALPHA_WITHOUT_BLUR = 0.95f
private val BlurRadius = 40.dp
private val EdgeInset = 12.dp

/**
 * Dark frosted card. Inside a dialog, sheet or popup window it blurs everything behind that window.
 * It adds no padding around [content].
 */
@Composable
fun FloatingFrostedSurface(
    modifier: Modifier = Modifier,
    shape: Shape = FloatingFrostedShape,
    content: @Composable () -> Unit,
) {
    val blurred = rememberWindowBlur()
    Surface(
        modifier = modifier,
        shape = shape,
        color = FrostedFill.copy(alpha = if (blurred) FILL_ALPHA_OVER_BLUR else FILL_ALPHA_WITHOUT_BLUR),
        contentColor = Color.White,
        border = BorderStroke(1.dp, Immersive.GlassEdge),
    ) {
        FrostedContent(content)
    }
}

/** White text and dark-theme colours: the cards are dark in every theme, so a light scheme would put dark text on them. */
@Composable
internal fun FrostedContent(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        if (MaterialTheme.colorScheme.onSurface.luminance() < 0.5f) {
            MaterialTheme(colorScheme = VibeVaultColorScheme, content = content)
        } else {
            content()
        }
    }
}

/** Bottom sheet drawn as an inset card. [modifier] applies to the content column, which has no padding of its own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingFrostedBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = RectangleShape,
        containerColor = Color.Transparent,
        contentColor = Color.White,
        scrimColor = Color.Black.copy(alpha = 0.45f),
        dragHandle = null,
        contentWindowInsets = { WindowInsets.safeDrawing },
    ) {
        FloatingFrostedSurface(Modifier.fillMaxWidth().padding(EdgeInset)) {
            Column {
                Box(
                    Modifier
                        .align(Alignment.CenterHorizontally)
                        .semantics {
                            dismiss {
                                onDismissRequest()
                                true
                            }
                        }
                        .padding(vertical = 10.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .background(Color.White.copy(alpha = 0.25f), CircleShape),
                )
                Column(modifier.fillMaxWidth(), content = content)
            }
        }
    }
}

/**
 * Centred dialog card. [modifier] applies to the card; the content column has no padding of its own.
 * `usePlatformDefaultWidth = false` lifts the usual dialog width cap, so [modifier] can widen the card.
 */
@Composable
fun FloatingFrostedDialog(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: DialogProperties = DialogProperties(),
    shape: Shape = FloatingFrostedShape,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduceMotion = rememberReduceMotion()
    var shown by remember { mutableStateOf(reduceMotion) }
    LaunchedEffect(Unit) { shown = true }
    val fade by animateFloatAsState(if (shown) 1f else 0f, tween(280), label = "dialogFade")
    val grow by animateFloatAsState(
        if (shown) 1f else 0.9f,
        spring(dampingRatio = 0.8f, stiffness = Spring.StiffnessMediumLow),
        label = "dialogGrow",
    )
    // A full-size window receives the keyboard insets, which a wrap-content dialog window does not.
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            dismissOnBackPress = properties.dismissOnBackPress,
            dismissOnClickOutside = properties.dismissOnClickOutside,
            securePolicy = properties.securePolicy,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (properties.dismissOnClickOutside) {
                Box(
                    Modifier
                        .matchParentSize()
                        .pointerInput(onDismissRequest) { detectTapGestures { onDismissRequest() } },
                )
            }
            FloatingFrostedSurface(
                Modifier
                    .safeDrawingPadding()
                    .padding(EdgeInset)
                    .then(
                        if (properties.usePlatformDefaultWidth) {
                            Modifier.padding(horizontal = EdgeInset).widthIn(min = 280.dp, max = 420.dp)
                        } else {
                            Modifier
                        },
                    )
                    .graphicsLayer {
                        alpha = fade
                        scaleX = grow
                        scaleY = grow
                    }
                    .then(modifier),
                shape = shape,
            ) {
                Column(content = content)
            }
        }
    }
}

@Composable
fun FloatingFrostedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        shape = FloatingFrostedShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        FloatingFrostedSurface {
            Column(Modifier.padding(vertical = 8.dp), content = content)
        }
    }
}

/** Turns on the system blur behind the floating window this is composed in, and reports whether it is live. */
@Composable
private fun rememberWindowBlur(): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
    var live by remember { mutableStateOf(false) }
    val view = LocalView.current
    val radiusPx = with(LocalDensity.current) { BlurRadius.roundToPx() }
    DisposableEffect(view, radiusPx) {
        val windowManager = view.context.getSystemService(WindowManager::class.java)
        val listener = Consumer<Boolean> { enabled ->
            live = enabled && blurBehindFloatingWindow(windowManager, view, radiusPx)
        }
        // The window has layout params only once it is attached, which can be after this effect.
        val register = Runnable { windowManager.addCrossWindowBlurEnabledListener(listener) }
        view.post(register)
        onDispose {
            view.removeCallbacks(register)
            windowManager.removeCrossWindowBlurEnabledListener(listener)
        }
    }
    return live
}

@RequiresApi(Build.VERSION_CODES.S)
private fun blurBehindFloatingWindow(windowManager: WindowManager, view: View, radiusPx: Int): Boolean {
    val root = view.rootView
    val params = root.layoutParams as? WindowManager.LayoutParams
    if (params == null || !root.isAttachedToWindow || params.type == WindowManager.LayoutParams.TYPE_BASE_APPLICATION) {
        return false
    }
    params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
    params.blurBehindRadius = radiusPx
    windowManager.updateViewLayout(root, params)
    return true
}
