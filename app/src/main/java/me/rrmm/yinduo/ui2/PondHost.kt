package me.rrmm.yinduo.ui2

import android.opengl.GLSurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat as RC
import me.rrmm.yinduo.R
import me.rrmm.yinduo.pond.PondController
import me.rrmm.yinduo.pond.PondSurfaceView

@Composable
fun PondHost(controller: PondController, modifier: Modifier = Modifier, tvDensity: Float? = null, frozen: Boolean = false) {
    val ctx = LocalContext.current
    val view = remember(controller) {
        PondSurfaceView(ctx, controller, RC.getFont(ctx, R.font.mashanzheng), tvDensity)
    }
    LaunchedEffect(view, frozen) { view.renderMode = if (frozen) GLSurfaceView.RENDERMODE_WHEN_DIRTY else GLSurfaceView.RENDERMODE_CONTINUOUSLY }
    DisposableEffect(view) {
        view.onResume()
        onDispose { view.onPause() }
    }
    AndroidView(factory = { view }, modifier = modifier)
}
