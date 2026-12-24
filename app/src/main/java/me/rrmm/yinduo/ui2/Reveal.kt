package me.rrmm.yinduo.ui2

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 面板不贴屏幕底，键盘只盖住列表的一截：只让出真被盖住的高度，正在填的输入框由列表自己滚到可见处。 */
fun Modifier.avoidKeyboard(): Modifier = composed {
    val density = LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density)
    var below by remember { mutableIntStateOf(0) }   // 列表下沿到屏幕底的距离
    onGloballyPositioned { below = (it.findRootCoordinates().size.height - it.positionInRoot().y - it.size.height).roundToInt() }
        .padding(bottom = with(density) { (ime - below).coerceAtLeast(0).toDp() })
}

/** 展开或明显变高时滚到整块可见（登录块在列表靠下的平台里展开，输入框会落在底栏后面）。 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.revealOnGrow(): Modifier = composed {
    val requester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    val step = with(LocalDensity.current) { 40.dp.roundToPx() }
    var last by remember { mutableIntStateOf(0) }
    bringIntoViewRequester(requester).onSizeChanged {
        if (it.height > last + step) scope.launch { requester.bringIntoView() }
        last = it.height
    }
}
