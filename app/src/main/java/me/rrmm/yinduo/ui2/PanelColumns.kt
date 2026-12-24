package me.rrmm.yinduo.ui2

import androidx.compose.runtime.compositionLocalOf

/** 面板页的列数（iOS panelColumns）：面板所在区域够宽 2，其余 1。各页自己决定怎么分两列。 */
val LocalPanelColumns = compositionLocalOf { 1 }

/** iOS PanelPose：区域宽 ≥ 560 算内屏。 */
fun panelColumns(areaWidth: Float) = if (areaWidth >= 560f) 2 else 1

/** 两列之间的间距（iOS PanelColumns spacing 18）。 */
const val PANEL_GAP = 18
