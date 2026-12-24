package me.rrmm.yinduo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.lifecycle.viewmodel.compose.viewModel

private data class Tab(val label: String, val icon: ImageVector)
private val tabs = listOf(
    Tab("今日", Icons.Filled.WbSunny), Tab("搜索", Icons.Filled.Search),
    Tab("歌单", Icons.Filled.QueueMusic), Tab("我的", Icons.Filled.Person),
)

@Composable
fun RootScreen(vm: AppViewModel = viewModel()) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var showPlayer by remember { mutableStateOf(false) }
    val ui by vm.player.ui.collectAsState()
    val snack = remember { SnackbarHostState() }

    LaunchedEffect(ui.message) {
        ui.message?.let { snack.showSnackbar(it); vm.player.consumeMessage() }
    }
    BackHandler(showPlayer) { showPlayer = false }

    Box(Modifier.fillMaxSize().background(Pond.deep)) {
        Scaffold(
            containerColor = Pond.deep,
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                Column {
                    if (ui.current != null) MiniPlayer(ui, onOpen = { showPlayer = true }, onToggle = vm.player::toggle, onNext = vm.player::next)
                    NavigationBar(containerColor = Pond.water) {
                        tabs.forEachIndexed { i, t ->
                            NavigationBarItem(
                                selected = tab == i, onClick = { tab = i },
                                icon = { Icon(t.icon, t.label) }, label = { Text(t.label) },
                                colors = NavigationBarItemDefaults.colors(indicatorColor = Pond.surface,
                                    selectedIconColor = Pond.koi, selectedTextColor = Pond.koi),
                            )
                        }
                    }
                }
            },
        ) { pad ->
            Box(Modifier.padding(pad).fillMaxSize()) {
                when (tab) {
                    0 -> TodayScreen(vm)
                    1 -> SearchScreen(vm)
                    2 -> PlaylistsScreen(vm)
                    else -> MeScreen(vm)
                }
            }
        }
        AnimatedVisibility(showPlayer, enter = slideInVertically { it }, exit = slideOutVertically { it }) {
            NowPlayingScreen(vm, onClose = { showPlayer = false })
        }
    }
}
