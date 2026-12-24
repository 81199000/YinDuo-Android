package me.rrmm.yinduo.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rrmm.yinduo.model.Platform
import java.time.LocalDate

@Composable
fun TodayScreen(vm: AppViewModel) {
    val st by vm.daily.collectAsState()
    val p by vm.platform.collectAsState()
    val logged = vm.repo.isLoggedIn(p)
    val d = LocalDate.now()
    SongList(st, vm, empty = "今天池子里还没鱼，下拉换个平台试试") {
        Column {
            Header("${d.monthValue}月${d.dayOfMonth}日", if (p == Platform.NETEASE && logged) "网易云每日推荐" else "${p.label} · 今日热听（登录后换成你的日推）")
            PlatformChips(vm)
            if (st.songs.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp)) {
                Button(onClick = { vm.player.playQueue(st.songs, 0) },
                    colors = ButtonDefaults.buttonColors(containerColor = Pond.koi, contentColor = Color.Black)) { Text("全部播放") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { vm.player.playQueue(st.songs.shuffled(), 0) }) { Text("随机", color = Pond.ink) }
            }
        }
    }
}

@Composable
fun SearchScreen(vm: AppViewModel) {
    val st by vm.search.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    val focus = LocalFocusManager.current
    SongList(st, vm, empty = "搜歌名、歌手或者一句歌词") {
        Column {
            Header("搜索")
            PlatformChips(vm)
            OutlinedTextField(q, { q = it }, singleLine = true, placeholder = { Text("想听什么") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); vm.doSearch(q) }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
        }
    }
}

@Composable
fun PlaylistsScreen(vm: AppViewModel) {
    val opened by vm.openedPlaylist.collectAsState()
    val lists by vm.playlists.collectAsState()
    val p by vm.platform.collectAsState()
    val o = opened
    if (o != null) {
        androidx.activity.compose.BackHandler { vm.openPlaylist(null) }
        SongList(o.second, vm, empty = "歌单是空的") {
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.openPlaylist(null) }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", tint = Pond.ink) }
                Cover(o.first.cover, 56)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(o.first.name, color = Pond.ink, fontSize = 18.sp, maxLines = 2)
                    Text("${o.second.songs.size} 首", color = Pond.mist, fontSize = 12.sp)
                }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
        item { Header("歌单", "${p.label} · 我创建和收藏的"); PlatformChips(vm) }
        if (lists.isEmpty()) item {
            Text(if (vm.repo.isLoggedIn(p)) "这个账号还没有歌单" else "去「我的」登录 ${p.label} 后，这里会出现你的歌单",
                color = Pond.mist, modifier = Modifier.padding(20.dp))
        }
        items(lists, key = { it.platform.tag + it.id }) { pl ->
            Row(Modifier.fillMaxWidth().clickable { vm.openPlaylist(pl) }.padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(pl.cover, 52)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(pl.name, color = Pond.ink, maxLines = 1)
                    if (pl.trackCount > 0) Text("${pl.trackCount} 首", color = Pond.mist, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
fun MeScreen(vm: AppViewModel) {
    val accounts by vm.accounts.collectAsState()
    var login by remember { mutableStateOf<Platform?>(null) }
    val l = login
    if (l != null) {
        androidx.activity.compose.BackHandler { login = null }
        LoginScreen(vm, l, onDone = { login = null; vm.refreshAll() })
        return
    }
    Column(Modifier.fillMaxSize()) {
        Header("我的", "账号只存在这台手机上")
        for (p in listOf(Platform.NETEASE, Platform.QQ)) {
            val a = accounts[p]
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(a?.avatar, 44, 22)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.label, color = Pond.ink)
                    Text(a?.nickname ?: "未登录", color = Pond.mist, fontSize = 12.sp)
                }
                if (a == null) Button(onClick = { login = p },
                    colors = ButtonDefaults.buttonColors(containerColor = Pond.koi, contentColor = Color.Black)) { Text("登录") }
                else OutlinedButton(onClick = { vm.logout(p) }) { Text("退出", color = Pond.ink) }
            }
        }
        Text("汽水音乐、酷狗、波点：下一批接入", color = Pond.mist, fontSize = 12.sp, modifier = Modifier.padding(20.dp))
        Text("音多只播放平台官方接口给出的普通音频，不破解任何加密格式。", color = Pond.mist.copy(alpha = .6f),
            fontSize = 11.sp, modifier = Modifier.padding(horizontal = 20.dp))
    }
}
