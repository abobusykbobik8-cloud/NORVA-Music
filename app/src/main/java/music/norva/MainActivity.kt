package music.norva

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<MusicModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Norva(model) }
    }
}

private data class Palette(val bg: Color, val surface: Color, val text: Color, val muted: Color,
    val accent: Color, val onAccent: Color)

private val themes = listOf(
    Palette(Color(0xff0a100e), Color(0xff19251e), Color(0xffeff7ef), Color(0xffa7b6ac), Color(0xffbeff82), Color(0xff14231a)),
    Palette(Color(0xfff3f6f1), Color(0xffdce7dd), Color(0xff112019), Color(0xff476055), Color(0xff246343), Color.White),
    Palette(Color(0xff081a12), Color(0xff143c2a), Color(0xffeffff3), Color(0xffa5c5b0), Color(0xff7af4ad), Color(0xff09321d))
)
private val LocalPalette = staticCompositionLocalOf { themes.first() }
private val LocalRgb = staticCompositionLocalOf { true }
private val panel = RoundedCornerShape(24.dp)
private val tabs = listOf("Музыка", "Поиск", "Коллекция", "Настройки", "Скачанное")
private val tabIcons = listOf(Icons.Default.Home, Icons.Default.Search, Icons.Default.Favorite, Icons.Default.Settings, Icons.Default.KeyboardArrowDown)
private val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun Norva(model: MusicModel) {
    val context = LocalContext.current
    val tracks by model.tracks.collectAsStateWithLifecycle()
    val favorites by model.favorites.collectAsStateWithLifecycle()
    val history by model.history.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val memberships by model.playlistTracks.collectAsStateWithLifecycle()
    val playback by model.playback.collectAsStateWithLifecycle()
    val busy by model.busy.collectAsStateWithLifecycle()
    val ready by model.ready.collectAsStateWithLifecycle()
    val current = remember(playback.id, tracks) { tracks.find { it.uri == playback.id } }
    val online by model.online.collectAsStateWithLifecycle()
    val downloading by model.downloading.collectAsStateWithLifecycle()
    val downloads = remember(tracks) { tracks.filter { it.folder == DOWNLOAD_FOLDER } }
    val savedIds = remember(downloads) { downloads.map { it.file.removeSuffix(".audio") }.toSet() }
    var rgb by rememberSaveable { mutableStateOf(model.prefs.getBoolean("rgb", true)) }
    val cover = rememberCover(playback.id, playback.artworkUri)
    var theme by rememberSaveable { mutableIntStateOf(model.prefs.getInt("theme", 0).coerceIn(0, 2)) }
    var motion by rememberSaveable { mutableStateOf(model.prefs.getBoolean("motion", true)) }
    var visualizer by rememberSaveable { mutableStateOf(model.prefs.getBoolean("visualizer", true)) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var openPlayer by rememberSaveable { mutableStateOf(false) }
    var collection by rememberSaveable { mutableLongStateOf(-1) }
    var onlineQuery by rememberSaveable { mutableStateOf("") }
    var granted by remember { mutableStateOf(context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    var selected by remember { mutableStateOf<Track?>(null) }
    var newPlaylist by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { it?.let(model::importFolder) }
    val permissionPicker = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(granted) { if (granted) model.scan() }
    LaunchedEffect(model) { model.messages.collect { snackbar.showSnackbar(it) } }
    BackHandler(openPlayer || collection != -1L || tab != 0) {
        when {
            openPlayer -> openPlayer = false
            collection != -1L -> collection = -1
            else -> tab = 0
        }
    }

    val p = themes[theme]
    val view = LocalView.current
    SideEffect {
        (context as? ComponentActivity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = theme == 1
                isAppearanceLightNavigationBars = theme == 1
            }
        }
    }
    val tint = cover?.color?.let { lerp(p.surface, Color(it), if (theme == 1) .18f else .38f) } ?: p.surface
    val animatedTint by animateColorAsState(tint, if (motion) tween(440) else snap(), label = "Цвет обложки")
    CompositionLocalProvider(LocalPalette provides p, LocalRgb provides rgb) {
        MaterialTheme(colorScheme = (if (theme == 1) lightColorScheme() else darkColorScheme()).copy(
            primary = p.accent, onPrimary = p.onAccent, onSurface = p.text, onSurfaceVariant = p.muted,
            background = p.bg, surface = p.surface, surfaceContainerHigh = p.surface,
            secondaryContainer = p.surface, onSecondaryContainer = p.text, outline = p.muted
        )) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(animatedTint, p.bg, p.bg)))) {
                val backdrop = Modifier.fillMaxSize().blur(52.dp)
                if (cover != null) {
                    Image(cover.bitmap.asImageBitmap(), null, backdrop,
                        alpha = if (theme == 1) .17f else .33f, contentScale = ContentScale.Crop)
                } else {
                    Image(androidx.compose.ui.res.painterResource(R.drawable.norva_cover), null, backdrop,
                        alpha = if (theme == 1) .12f else .23f, contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, p.bg.copy(alpha = .82f)))))
                if (rgb) Spacer(Modifier.matchParentSize().padding(1.dp).border(2.dp, rgbBrush(.90f), RoundedCornerShape(29.dp)))
                Scaffold(containerColor = Color.Transparent, snackbarHost = { SnackbarHost(snackbar) },
                    bottomBar = {
                        if (!openPlayer) Column(Modifier.navigationBarsPadding().padding(horizontal = 14.dp)) {
                            if (playback.id != null) MiniPlayer(playback, cover, model, { openPlayer = true })
                            Row(Modifier.fillMaxWidth().padding(vertical = 9.dp).glass().padding(vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly) {
                                tabs.forEachIndexed { index, label ->
                                    val color = if (tab == index) p.accent else p.muted
                                    Column(Modifier.clip(panel).clickable { tab = index; collection = -1 }
                                        .padding(horizontal = 3.dp, vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(tabIcons[index], null, tint = color, modifier = Modifier.size(20.dp))
                                        Text(label, color = color, fontSize = 10.sp, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }) { padding ->
                    AnimatedContent(if (openPlayer) 5 else tab, modifier = Modifier.padding(padding),
                        transitionSpec = {
                            if (motion) androidx.compose.animation.fadeIn(tween(190)) togetherWith androidx.compose.animation.fadeOut(tween(120))
                            else androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
                        }, label = "Экран") { screen ->
                        if (screen == 5) {
                            PlayerScreen(playback, current, cover, model, motion, visualizer, playback.id in favorites,
                                close = { openPlayer = false })
                        } else {
                            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(18.dp),
                                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                item { Brand(screen) }
                                if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                when (screen) {
                                    0 -> {
                                        item { CoverBanner { tab = 1 } }
                                        item {
                                            LibraryHero(tracks.size, granted, { folderPicker.launch(null) }) {
                                                if (granted) model.scan() else permissionPicker.launch(permission)
                                            }
                                        }
                                        item { Section("Все треки") }
                                        if (tracks.isEmpty() && !busy) item { Empty("Добавьте музыку", "Откройте доступ к аудио или выберите папку с треками.") }
                                        songRows(tracks, favorites, playback.id, ready, model, { selected = it })
                                    }
                                    1 -> onlineRows(onlineQuery, { onlineQuery = it }, online, playback.id, ready, model,
                                        downloading, savedIds)
                                    4 -> {
                                        item { Section("Скачанные треки") }
                                        if (downloads.isEmpty()) item {
                                            Empty("Здесь будут загрузки", "В поиске нажмите «Скачать» рядом с доступным треком Audius.")
                                        }
                                        songRows(downloads, favorites, playback.id, ready, model, { selected = it })
                                    }
                                    2 -> {
                                        if (collection == -1L) {
                                            item { CollectionRow("Избранное", "${favorites.size} треков", "♥") { collection = -2 } }
                                            item { CollectionRow("История", "${history.size} треков", "◷") { collection = -3 } }
                                            item {
                                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.SpaceBetween) {
                                                    Section("Плейлисты")
                                                    TextButton(onClick = { newPlaylist = true }) { Text("+ Создать") }
                                                }
                                            }
                                            items(playlists, key = { it.id }) { playlist ->
                                                CollectionRow(playlist.name, "${memberships.count { it.playlist == playlist.id }} треков", "≋") { collection = playlist.id }
                                            }
                                        } else {
                                            val playlist = playlists.find { it.id == collection }
                                            val songs = when (collection) {
                                                -2L -> tracks.filter { it.uri in favorites }
                                                -3L -> history
                                                else -> {
                                                    val byUri = tracks.associateBy { it.uri }
                                                    memberships.filter { it.playlist == collection }.mapNotNull { byUri[it.uri] }
                                                }
                                            }
                                            item {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    IconButton(onClick = { collection = -1 }) { Icon(Icons.Default.ArrowBack, "Назад") }
                                                    Text(playlist?.name ?: if (collection == -2L) "Избранное" else "История",
                                                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                                                    if (playlist != null) DeletePlaylist(playlist) { model.delete(playlist); collection = -1 }
                                                }
                                            }
                                            if (songs.isEmpty()) item { Empty("Здесь пока пусто",
                                                if (collection == -3L) "Включите трек, чтобы он появился в истории."
                                                else "Откройте меню трека, чтобы добавить его сюда.") }
                                            songRows(songs, favorites, playback.id, ready, model, { selected = it })
                                        }
                                    }
                                    3 -> item {
                                        Settings(model, theme, { theme = it; model.prefs.edit().putInt("theme", it).apply() },
                                            motion, { motion = it; model.prefs.edit().putBoolean("motion", it).apply() },
                                            visualizer, { visualizer = it; model.prefs.edit().putBoolean("visualizer", it).apply() },
                                            rgb, { rgb = it; model.prefs.edit().putBoolean("rgb", it).apply() })
                                    }
                                }
                            }
                        }
                    }
                }
            }

            selected?.let { track ->
                AlertDialog(onDismissRequest = { selected = null }, title = { Text(track.title) },
                    text = {
                        Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState())) {
                            val favorite = track.uri in favorites
                            TextButton(onClick = { model.favorite(track.uri, !favorite); selected = null }) {
                                Text(if (favorite) "Удалить из избранного" else "Добавить в избранное")
                            }
                            if (playlists.isEmpty()) Text("Создайте плейлист в разделе «Коллекция».", color = p.muted)
                            playlists.forEach { playlist ->
                                val included = memberships.any { it.playlist == playlist.id && it.uri == track.uri }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(included, { model.inPlaylist(playlist.id, track.uri, it) })
                                    Text(playlist.name)
                                }
                            }
                        }
                    }, confirmButton = { TextButton(onClick = { selected = null }) { Text("Готово") } })
            }
            if (newPlaylist) {
                var name by rememberSaveable { mutableStateOf("") }
                AlertDialog(onDismissRequest = { newPlaylist = false }, title = { Text("Новый плейлист") },
                    text = { OutlinedTextField(name, { name = it.take(80) }, singleLine = true, label = { Text("Название") }) },
                    confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { model.create(name); newPlaylist = false }) { Text("Создать") } },
                    dismissButton = { TextButton(onClick = { newPlaylist = false }) { Text("Отмена") } })
            }
        }
    }
}

private fun rgbBrush(alpha: Float) = Brush.sweepGradient(listOf(
    Color(0xffff4f93), Color(0xffa87dff), Color(0xff60dfff), Color(0xff6affaf), Color(0xffffcd68), Color(0xffff4f93)
).map { it.copy(alpha = alpha) })

@Composable
private fun Modifier.glass(shape: RoundedCornerShape = panel): Modifier {
    val p = LocalPalette.current
    val border = if (LocalRgb.current) rgbBrush(.58f)
        else Brush.linearGradient(listOf(p.text.copy(alpha = .30f), p.text.copy(alpha = .08f)))
    return clip(shape).background(Brush.linearGradient(listOf(
        Color.White.copy(alpha = .19f), p.surface.copy(alpha = .49f), p.surface.copy(alpha = .29f)
    ))).border(1.dp, border, shape)
}

@Composable
private fun Brand(screen: Int) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(androidx.compose.ui.res.painterResource(music.norva.R.drawable.norva), "Логотип NORVA", Modifier.size(45.dp).clip(RoundedCornerShape(13.dp)))
        Spacer(Modifier.width(11.dp))
        Column {
            Text("NORVA MUSIC", color = p.text, fontSize = 19.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Black)
            Text(tabs[screen], color = p.muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun CoverBanner(openSearch: () -> Unit) {
    Box(Modifier.fillMaxWidth().aspectRatio(1.48f).glass()) {
        Image(androidx.compose.ui.res.painterResource(R.drawable.norva_cover), "Обложка NORVA Music с Фудзи и сакурой",
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        Button(onClick = openSearch, modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp)) {
            Text("Слушать онлайн")
        }
    }
}

@Composable
private fun LibraryHero(count: Int, granted: Boolean, folder: () -> Unit, scan: () -> Unit) {
    val p = LocalPalette.current
    Box(Modifier.fillMaxWidth().glass()) {
        Canvas(Modifier.matchParentSize()) {
            repeat(8) { i ->
                drawCircle(p.accent.copy(alpha = .10f), radius = size.height * (.36f + i * .105f),
                    center = androidx.compose.ui.geometry.Offset(size.width * .94f, size.height * .25f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
        }
        Column(Modifier.padding(19.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text("Локальная фонотека", color = p.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Text("Моя музыка", color = p.text, fontSize = 34.sp, lineHeight = 38.sp, fontWeight = FontWeight.Black)
            Text("Треков в библиотеке: $count", color = p.muted, fontSize = 13.sp)
            Row(Modifier.padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Button(onClick = folder, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("Импорт папки") }
                OutlinedButton(onClick = scan, contentPadding = PaddingValues(horizontal = 10.dp)) {
                    Text(if (granted) "Обновить" else "Дать доступ", color = p.text)
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, color = LocalPalette.current.text, style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 5.dp))
}

@Composable
private fun Empty(title: String, subtitle: String) {
    val p = LocalPalette.current
    Column(Modifier.fillMaxWidth().glass().padding(20.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, color = p.text, fontWeight = FontWeight.SemiBold)
        Text(subtitle, color = p.muted, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CollectionRow(title: String, subtitle: String, symbol: String, action: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().glass().clickable(onClick = action).padding(13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(p.accent), contentAlignment = Alignment.Center) {
            Text(symbol, color = p.onAccent, fontSize = 23.sp)
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = p.text, fontWeight = FontWeight.SemiBold)
            Text(subtitle, color = p.muted, fontSize = 12.sp)
        }
        Text("›", color = p.muted, fontSize = 23.sp)
    }
}

@Composable
private fun DeletePlaylist(playlist: Playlist, delete: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = { confirm = true }) { Text("Удалить") }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Удалить «${playlist.name}»?") },
        confirmButton = { TextButton(onClick = { confirm = false; delete() }) { Text("Удалить") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Отмена") } })
}

private fun androidx.compose.foundation.lazy.LazyListScope.songRows(songs: List<Track>, favorites: List<String>,
    active: String?, ready: Boolean, model: MusicModel, menu: (Track) -> Unit) {
    items(songs, key = { it.uri }) { song ->
        val p = LocalPalette.current
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable(enabled = ready) { model.play(song, songs) }
            .padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(rememberCover(song.uri), Modifier.size(49.dp), small = true)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                    color = if (active == song.uri) p.accent else p.text)
                Text(song.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = p.muted, fontSize = 12.sp)
            }
            if (song.uri in favorites) Icon(Icons.Default.Favorite, "В избранном", tint = p.accent,
                modifier = Modifier.size(15.dp))
            IconButton(onClick = { menu(song) }) { Icon(Icons.Default.MoreVert, "Действия с треком", tint = p.muted) }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.onlineRows(
    query: String, setQuery: (String) -> Unit, results: OnlineResults, active: String?,
    ready: Boolean, model: MusicModel, downloading: Map<String, Int>, savedIds: Set<String>
) {
    item {
        val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
        val submit: () -> Unit = {
            model.searchOnline(query)
            keyboard?.hide()
        }
        OutlinedTextField(query, { setQuery(it.take(120)) }, Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(Icons.Default.Search, null) }, label = { Text("Трек или исполнитель") }, shape = panel,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Text("Audius · Apple Music", color = LocalPalette.current.muted, fontSize = 12.sp)
            Button(onClick = submit, enabled = query.isNotBlank()) { Text("Найти") }
        }
    }
    when {
        results.loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        results.failed -> item {
            Empty("Не удалось загрузить результаты", "Проверьте интернет и повторите поиск.")
        }
        results.query.isBlank() -> item {
            Empty("Поиск музыки онлайн", "Введите название и имя исполнителя. Audius воспроизводится в NORVA, Apple Music открывается по ссылке.")
        }
        results.tracks.isEmpty() -> item {
            Empty("Запись не найдена в каталогах", "Попробуйте название вместе с именем исполнителя.")
        }
    }
    if (results.partial && !results.failed) item {
        Text("Один из каталогов временно недоступен", color = LocalPalette.current.muted, fontSize = 12.sp)
    }
    items(results.tracks, key = { it.key }) { track ->
        val p = LocalPalette.current
        val context = LocalContext.current
        Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp))
            .clickable(enabled = ready || track.external != null) {
                val link = track.external
                if (link == null) model.stream(track, results.tracks)
                else runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(link))) }
            }.padding(7.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Art(rememberCover(track.key, track.artwork), Modifier.size(49.dp), small = true)
            Column(Modifier.weight(1f).padding(horizontal = 11.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                    color = if (track.key == active) p.accent else p.text)
                Text("${track.artist} · ${if (track.external == null) "Audius" else "Apple Music ↗"}", maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = p.muted, fontSize = 12.sp)
            }
            val progress = downloading[track.key]
            when {
                track.id in savedIds && track.external == null -> Text("✓", color = p.accent, modifier = Modifier.padding(8.dp))
                progress != null -> Text(if (progress < 0) "…" else "$progress%", color = p.accent, fontSize = 12.sp)
                track.downloadable -> IconButton(onClick = { model.download(track) },
                    modifier = Modifier.semanticsLabel("Скачать ${track.title}")) { Text("↓", color = p.accent, fontSize = 24.sp) }
                track.external == null -> Text(clock(track.duration), color = p.muted, fontSize = 12.sp, modifier = Modifier.padding(end = 4.dp))
            }
        }
    }
}

@Composable
private fun rememberCover(id: String?, onlineArtwork: String? = null): Cover? {
    val context = LocalContext.current
    return key(id, onlineArtwork) {
        val cover by produceState<Cover?>(null) {
            value = when {
                id == null -> null
                onlineArtwork != null -> Artwork.loadOnline(id, onlineArtwork)
                id.startsWith("audius:") || id.startsWith("apple:") -> null
                else -> Artwork.load(context, id)
            }
        }
        cover
    }
}

@Composable
private fun Art(cover: Cover?, modifier: Modifier, small: Boolean = false) {
    val p = LocalPalette.current
    Box(modifier.clip(RoundedCornerShape(if (small) 11.dp else 30.dp))
        .background(Brush.linearGradient(listOf(p.surface, lerp(p.surface, p.accent, .30f)))),
        contentAlignment = Alignment.Center) {
        if (cover != null) Image(cover.bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else if (small) Image(androidx.compose.ui.res.painterResource(R.drawable.norva), null,
            Modifier.fillMaxSize(.80f).clip(RoundedCornerShape(8.dp)))
        else Image(androidx.compose.ui.res.painterResource(R.drawable.norva_cover), null,
            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
private fun MiniPlayer(playback: Playback, cover: Cover?, model: MusicModel, open: () -> Unit) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().glass().clickable(onClick = open).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Art(cover, Modifier.size(43.dp), small = true)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(playback.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = p.text, fontWeight = FontWeight.Bold)
            Text(playback.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, color = p.muted, fontSize = 12.sp)
        }
        IconButton(onClick = model::toggle, modifier = Modifier.semanticsLabel(playbackAction(playback))) {
            if (playback.buffering) CircularProgressIndicator(Modifier.size(21.dp), strokeWidth = 2.dp)
            else Text(if (playback.playing) "Ⅱ" else "▶", fontSize = 23.sp, color = p.accent)
        }
        IconButton(onClick = model::next, enabled = playback.queueSize > 1, modifier = Modifier.semanticsLabel("Следующий трек")) { Text("▸▸", color = p.text, fontSize = 19.sp) }
    }
}

@Composable
private fun PlayerScreen(playback: Playback, track: Track?, cover: Cover?, model: MusicModel,
    motion: Boolean, visualizer: Boolean, favorite: Boolean, close: () -> Unit) {
    val p = LocalPalette.current
    val context = LocalContext.current
    var showSound by rememberSaveable { mutableStateOf(false) }
    if (showSound) AlertDialog(onDismissRequest = { showSound = false },
        title = { Text("Эквалайзер и басы") },
        text = { Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) { SoundControls(model) } },
        confirmButton = { TextButton(onClick = { showSound = false }) { Text("Готово") } })
    val online = playback.id?.startsWith("audius:") == true
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val foreground by lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val position by produceState(model.position(), playback.id, playback.playing, foreground) {
        while (foreground.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
            value = model.position()
            delay(if (playback.playing) 160 else 300)
        }
    }
    var seek by remember(playback.id) { mutableStateOf<Float?>(null) }
    var showLyrics by rememberSaveable { mutableStateOf(false) }
    var manualLrc by remember(playback.id) { mutableStateOf<Uri?>(null) }
    val lrcPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { manualLrc = it }
    val lrcUri = manualLrc ?: track?.lyrics?.let(Uri::parse)
    val lyrics by produceState(emptyList<Lyric>(), lrcUri) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val content = lrcUri?.let { context.contentResolver.openInputStream(it) }?.bufferedReader()?.use { reader ->
                    val buffer = CharArray(262144)
                    val length = reader.read(buffer)
                    if (length > 0) String(buffer, 0, length) else ""
                }.orEmpty()
                Lrc.parse(content)
            }.getOrDefault(emptyList())
        }
    }
    val scale by animateFloatAsState(if (motion && playback.playing) 1f else .965f,
        if (motion) tween(440) else snap(), label = "Обложка")
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 22.dp, top = 8.dp, end = 22.dp, bottom = 22.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = close) { Icon(Icons.Default.ArrowBack, "Свернуть плеер", tint = p.text) }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text("СЕЙЧАС ИГРАЕТ", color = p.accent, fontSize = 11.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                    Text(if (online) "Audius · Онлайн" else track?.album ?: "NORVA Music", color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (!online) TextButton(onClick = { showLyrics = !showLyrics }) { Text(if (showLyrics) "Обложка" else "Текст") }
            }
        }
        item {
            if (showLyrics && !online) {
                Column(Modifier.fillMaxWidth().height(315.dp).glass().padding(15.dp)) {
                    if (lyrics.isEmpty()) {
                        Section("Текст песни")
                        Text("Выберите LRC-файл или импортируйте папку с одноимённым файлом .lrc.", color = p.muted)
                    } else {
                        val active = lyrics.indexOfLast { it.time <= position }
                        val listState = rememberLazyListState()
                        LaunchedEffect(active, lyrics, motion) {
                            if (active >= 0) {
                                if (motion) listState.animateScrollToItem((active - 1).coerceAtLeast(0))
                                else listState.scrollToItem((active - 1).coerceAtLeast(0))
                            }
                        }
                        LazyColumn(Modifier.weight(1f), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(lyrics.size) { i ->
                                Text(lyrics[i].text, Modifier.fillMaxWidth().clickable { model.seek(lyrics[i].time) },
                                    color = if (i == active) p.accent else p.muted,
                                    fontSize = if (i == active) 22.sp else 17.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    TextButton(onClick = { lrcPicker.launch(arrayOf("*/*")) }) { Text("Выбрать LRC") }
                }
            } else {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Art(cover, Modifier.widthIn(max = 410.dp).fillMaxWidth().aspectRatio(1f)
                        .graphicsLayer { scaleX = scale; scaleY = scale })
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(playback.title, color = p.text, fontSize = 27.sp, lineHeight = 32.sp,
                        fontWeight = FontWeight.Black, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(playback.artist, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                playback.id?.takeUnless { online }?.let { id ->
                    IconButton(onClick = { model.favorite(id, !favorite) }) {
                        Icon(if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                            if (favorite) "Удалить из избранного" else "Добавить в избранное", tint = if (favorite) p.accent else p.text)
                    }
                }
            }
        }
        if (visualizer) item { Visualizer(motion && playback.playing && foreground.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
        item {
            val end = playback.duration.coerceAtLeast(1L).toFloat()
            Slider((seek ?: position.toFloat()).coerceIn(0f, end), { seek = it }, Modifier.fillMaxWidth(),
                enabled = playback.duration > 0, valueRange = 0f..end,
                onValueChangeFinished = { seek?.let { model.seek(it.toLong()) }; seek = null })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(clock(seek?.toLong() ?: position), color = p.muted, fontSize = 12.sp)
                Text(clock(playback.duration), color = p.muted, fontSize = 12.sp)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().glass().padding(horizontal = 4.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Control("⤨", if (playback.shuffle) "Выключить перемешивание" else "Перемешать", playback.shuffle, model::shuffle)
                Control("◂◂", "Предыдущий трек", false, model::previous)
                FilledIconButton(onClick = model::toggle, modifier = Modifier.size(60.dp)) {
                    Box(Modifier.semanticsLabel(playbackAction(playback)), contentAlignment = Alignment.Center) {
                        if (playback.buffering) CircularProgressIndicator(Modifier.size(24.dp), color = p.onAccent, strokeWidth = 2.dp)
                        else Text(if (playback.playing) "Ⅱ" else "▶", fontSize = 24.sp)
                    }
                }
                Control("▸▸", "Следующий трек", false, model::next)
                Control(if (playback.repeat == PlayerRepeatOne) "↻¹" else "↻",
                    when (playback.repeat) { 1 -> "Повтор трека"; 2 -> "Повтор очереди"; else -> "Повтор выключен" },
                    playback.repeat != 0, model::repeat)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().glass().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(playback.format.ifBlank { "Аудио" }, Modifier.weight(1f), color = p.muted, fontSize = 12.sp)
                TextButton(onClick = { showSound = true }) { Text("Эквалайзер") }
            }
        }
        item { SleepTimer(model) }
    }
}

private fun playbackAction(playback: Playback) = when {
    playback.buffering -> "Остановить загрузку"
    playback.playing -> "Пауза"
    else -> "Воспроизвести"
}

private const val PlayerRepeatOne = androidx.media3.common.Player.REPEAT_MODE_ONE

private fun Modifier.semanticsLabel(label: String) = semantics { contentDescription = label }

@Composable
private fun Control(symbol: String, description: String, active: Boolean, action: () -> Unit) {
    val p = LocalPalette.current
    IconButton(onClick = action, modifier = Modifier.semanticsLabel(description)) {
        Text(symbol, fontSize = 23.sp, color = if (active) p.accent else p.text)
    }
}

@Composable
private fun Visualizer(active: Boolean) {
    val p = LocalPalette.current
    DisposableEffect(active) {
        Waveform.visible = active
        onDispose { Waveform.visible = false }
    }
    val levels = produceState(FloatArray(Waveform.BARS), active) {
        if (active) while (true) {
            value = Waveform.levels
            delay(40)
        } else value = FloatArray(Waveform.BARS)
    }
    Canvas(Modifier.fillMaxWidth().height(31.dp).semanticsLabel("Визуализатор звука")) {
        val count = Waveform.BARS
        val step = size.width / count
        repeat(count) { i ->
            val h = size.height * (.13f + levels.value[i] * .87f)
            drawLine(p.accent.copy(alpha = .46f + (i % 5) * .11f),
                androidx.compose.ui.geometry.Offset(step * (i + .5f), (size.height - h) / 2),
                androidx.compose.ui.geometry.Offset(step * (i + .5f), (size.height + h) / 2),
                strokeWidth = step * .39f, cap = androidx.compose.ui.graphics.StrokeCap.Round)
        }
    }
}

private fun clock(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}

@Composable
private fun SleepTimer(model: MusicModel) {
    val p = LocalPalette.current
    val deadline by model.deadline.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }
    val remaining by produceState((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0), deadline) {
        while (deadline > SystemClock.elapsedRealtime()) {
            value = deadline - SystemClock.elapsedRealtime()
            delay(1000)
        }
        value = 0
    }
    Box {
        OutlinedButton(onClick = { expanded = true }) {
            Text(if (remaining > 0) "Сон через ${clock(remaining)}" else "Таймер сна", color = p.text)
        }
        DropdownMenu(expanded, { expanded = false }) {
            listOf(15, 30, 45, 60, 90, 0).forEach { minutes ->
                DropdownMenuItem(text = { Text(if (minutes == 0) "Выключить" else "$minutes мин") },
                    onClick = { model.sleep(minutes); expanded = false })
            }
        }
    }
}

@Composable
private fun Settings(model: MusicModel, theme: Int, setTheme: (Int) -> Unit, motion: Boolean,
    setMotion: (Boolean) -> Unit, visualizer: Boolean, setVisualizer: (Boolean) -> Unit,
    rgb: Boolean, setRgb: (Boolean) -> Unit) {
    val p = LocalPalette.current
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Section("Оформление")
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf("Чёрная", "Белая", "Зелёная").forEachIndexed { index, name ->
                    FilterChip(theme == index, { setTheme(index) }, { Text(name) })
                }
            }
            SwitchRow("Плавные анимации", motion, setMotion)
            SwitchRow("Визуализатор", visualizer, setVisualizer)
            SwitchRow("RGB-обводка", rgb, setRgb)
        }
        Section("Звук")
        SoundControls(model)
        SleepTimer(model)
    }
}

@Composable
private fun SoundControls(model: MusicModel) {
    val p = LocalPalette.current
    var enabled by rememberSaveable { mutableStateOf(model.prefs.getBoolean("eqEnabled", false)) }
    var bass by rememberSaveable { mutableFloatStateOf(model.prefs.getInt("bass", 0).toFloat()) }
    val levels = remember { mutableStateListOf(*Array(5) { model.prefs.getInt("eq$it", 0).toFloat() }) }
    LaunchedEffect(Unit) { model.updateEffects() }
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            SwitchRow("Эквалайзер", enabled) {
                enabled = it
                model.prefs.edit().putBoolean("eqEnabled", it).apply()
                model.updateEffects()
            }
            listOf("60 Гц", "230 Гц", "910 Гц", "3,6 кГц", "14 кГц").forEachIndexed { index, hz ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(hz, Modifier.width(66.dp), color = p.muted, fontSize = 12.sp)
                    Slider(levels[index], { levels[index] = it }, Modifier.weight(1f), enabled = enabled,
                        valueRange = -10f..10f, steps = 19, onValueChangeFinished = {
                            model.prefs.edit().putInt("eq$index", levels[index].roundToInt()).apply()
                            model.updateEffects()
                        })
                    Text("${levels[index].roundToInt()} дБ", Modifier.width(53.dp).padding(start = 8.dp), color = p.muted, fontSize = 12.sp)
                }
            }
            Text("Усиление басов · ${bass.roundToInt()}%", color = p.text, fontWeight = FontWeight.SemiBold)
            Slider(bass, { bass = it }, valueRange = 0f..100f, onValueChangeFinished = {
                model.prefs.edit().putInt("bass", bass.roundToInt()).apply()
                model.updateEffects()
            })
        }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalPalette.current.text)
        Switch(value, set)
    }
}
