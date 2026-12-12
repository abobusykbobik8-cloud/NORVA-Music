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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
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
        val query = if (intent.action == android.content.Intent.ACTION_SEARCH)
            intent.getStringExtra(android.app.SearchManager.QUERY)?.trim()?.take(120).orEmpty() else ""
        setContent { Norva(model, query) }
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
private val panel = RoundedCornerShape(24.dp)
private val tabs = listOf("Для тебя", "Поиск", "Избранное", "Скачанное", "Настройки")
private val tabIcons = listOf(Icons.Default.Home, Icons.Default.Search, Icons.Default.Favorite, Icons.Default.KeyboardArrowDown, Icons.Default.Settings)
private val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE

@Composable
private fun Norva(model: MusicModel, initialQuery: String) {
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
    val recommendations by model.recommendations.collectAsStateWithLifecycle()
    val favoriteStreams by model.favoriteStreams.collectAsStateWithLifecycle()
    val graphics by model.graphics.collectAsStateWithLifecycle()
    val downloading by model.downloading.collectAsStateWithLifecycle()
    val downloads = remember(tracks) { tracks.filter { it.folder == DOWNLOAD_FOLDER } }
    val savedIds = remember(downloads) { downloads.map { it.file.removeSuffix(".audio") }.toSet() }
    var rgb by rememberSaveable { mutableStateOf(model.prefs.getBoolean("rgb", true)) }
    val cover = rememberCover(playback.id, playback.artworkUri)
    var theme by rememberSaveable { mutableIntStateOf(model.prefs.getInt("theme", 0).coerceIn(0, 2)) }
    var season by rememberSaveable { mutableStateOf(Season.entries.getOrElse(model.prefs.getInt("season", 0)) { Season.Default }) }
    var motion by rememberSaveable { mutableStateOf(model.prefs.getBoolean("motion", true)) }
    var visualizer by rememberSaveable { mutableStateOf(model.prefs.getBoolean("visualizer", true)) }
    var tab by rememberSaveable { mutableIntStateOf(if (initialQuery.isBlank()) 0 else 1) }
    var openPlayer by rememberSaveable { mutableStateOf(false) }
    var collection by rememberSaveable { mutableLongStateOf(-1) }
    var onlineQuery by rememberSaveable { mutableStateOf(initialQuery) }
    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank() && onlineQuery == initialQuery && model.online.value.query.isEmpty())
            model.searchOnline(initialQuery)
    }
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

    LaunchedEffect(tab) {
        if (tab == 0 && recommendations.tracks.isEmpty() && !recommendations.loading && !recommendations.failed)
            model.moreRecommendations()
    }
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    val currentLifecycle by lifecycle.currentStateFlow.collectAsStateWithLifecycle(
        minActiveState = androidx.lifecycle.Lifecycle.State.CREATED)
    val foreground = currentLifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
    val effective = adaptiveOptions(graphics, foreground)
    val lens = lensTexture(cover?.bitmap, effective.graphics)
    val glassScene = rememberGlassScene(effective, rgb, motion, playback.playing, visualizer, foreground)

    val base = themes[theme]
    val p = if (season == Season.Default) base else {
        val tone = if (theme == 1) season.light else season.dark
        base.copy(bg = lerp(base.bg, tone, .085f), surface = lerp(base.surface, tone, .13f),
            accent = tone, onAccent = if (theme == 1) Color.White else Color(0xff081319))
    }
    val view = LocalView.current
    SideEffect {
        (context as? ComponentActivity)?.window?.let { window ->
            if (Build.VERSION.SDK_INT >= 30) {
                val display = context.display
                val mode = display?.mode
                val target = when (effective.graphics) {
                    GraphicsMode.Eco, GraphicsMode.Balanced -> 60f
                    GraphicsMode.Ultra, GraphicsMode.Extreme -> 120f
                }
                val choice = if (foreground && mode != null)
                    display?.supportedModes.orEmpty().filter {
                        it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight
                    }.minByOrNull { abs(it.refreshRate - target) }?.modeId ?: 0 else 0
                val attributes = window.attributes
                if (attributes.preferredDisplayModeId != choice) {
                    attributes.preferredDisplayModeId = choice
                    window.attributes = attributes
                }
            }
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = theme == 1
                isAppearanceLightNavigationBars = theme == 1
            }
        }
    }
    val tint = cover?.color?.let { lerp(p.surface, Color(it), if (theme == 1) .18f else .38f) } ?: p.surface
    val animatedTint by animateColorAsState(tint, if (motion) tween(440) else snap(), label = "Цвет обложки")
    CompositionLocalProvider(LocalPalette provides p, LocalGlass provides glassScene, LocalLens provides lens) {
        MaterialTheme(colorScheme = (if (theme == 1) lightColorScheme() else darkColorScheme()).copy(
            primary = p.accent, onPrimary = p.onAccent, onSurface = p.text, onSurfaceVariant = p.muted,
            background = p.bg, surface = p.surface, surfaceContainerHigh = p.surface,
            secondaryContainer = p.surface, onSecondaryContainer = p.text, outline = p.muted
        )) {
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(animatedTint, p.bg, p.bg)))) {
                val backdrop = Modifier.fillMaxSize()
                    .then(if (effective.graphics.blur > 0) Modifier.blur(effective.graphics.blur.dp) else Modifier)
                if (lens != null) {
                    // Bilinear sampling a prefiltered cover avoids a full-resolution blur pass.
                    Image(lens.asImageBitmap(), null, Modifier.fillMaxSize().reactiveBackdrop(),
                        alpha = if (theme == 1) .14f else .29f, contentScale = ContentScale.Crop)
                } else if (cover != null) {
                    Image(cover.bitmap.asImageBitmap(), null, backdrop,
                        alpha = if (theme == 1) .17f else .33f, contentScale = ContentScale.Crop)
                } else {
                    Image(androidx.compose.ui.res.painterResource(R.drawable.norva_cover), null, backdrop,
                        alpha = if (theme == 1) .12f else .23f, contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, p.bg.copy(alpha = .82f)))))
                SeasonalLight(season, theme == 1)
                Spacer(Modifier.matchParentSize().lightParticles())
                if (rgb) Spacer(Modifier.matchParentSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(5.dp).lightFrame(26, strong = true))
                Scaffold(containerColor = Color.Transparent, contentColor = p.text, snackbarHost = { SnackbarHost(snackbar) },
                    bottomBar = {
                        if (!openPlayer) Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = 12.dp).padding(bottom = 4.dp)) {
                            if (playback.id != null) MiniPlayer(playback, cover, model, { openPlayer = true })
                            Row(Modifier.fillMaxWidth().padding(vertical = 9.dp).glass().padding(vertical = 5.dp),
                                horizontalArrangement = Arrangement.SpaceEvenly) {
                                tabs.forEachIndexed { index, label ->
                                    val color = if (tab == index) p.accent else p.muted
                                    Column(Modifier.weight(1f).heightIn(min = 52.dp).clip(panel).glassTouch(haptic = true)
                                        .then(if (tab == index) Modifier.lightFrame(24) else Modifier)
                                        .clickable { tab = index; collection = -1 }
                                        .padding(vertical = 7.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                        Icon(tabIcons[index], null, tint = color, modifier = Modifier.size(20.dp))
                                        Text(label, color = color, fontSize = 9.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }) { padding ->
                    AnimatedContent(if (openPlayer) 5 else tab, modifier = Modifier.padding(padding),
                        transitionSpec = {
                            if (motion && effective.graphics != GraphicsMode.Eco)
                                (androidx.compose.animation.fadeIn(tween(210)) + androidx.compose.animation.scaleIn(tween(310), .965f)) togetherWith
                                    (androidx.compose.animation.fadeOut(tween(150)) + androidx.compose.animation.scaleOut(tween(200), 1.025f))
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
                                        val mix = recommendations.tracks.take(25)
                                        if (mix.isNotEmpty()) item {
                                            CollectionRow("Твой микс", "${mix.size} треков · по истории и жанрам", "♫") {
                                                model.stream(mix.first(), mix)
                                            }
                                        }
                                        item { Section("Рекомендации") }
                                        if (recommendations.tracks.isEmpty() && !recommendations.loading) item {
                                            Empty("Подбираем музыку по вкусу", "Запускайте треки и добавляйте любимые в избранное.")
                                        }
                                        streamRows(recommendations.tracks, playback.id, ready, model, downloading, savedIds)
                                        if (recommendations.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                                        if (recommendations.failed) item {
                                            OutlinedButton(onClick = model::moreRecommendations) { Text("Загрузить ещё") }
                                        } else if (recommendations.tracks.isNotEmpty() && !recommendations.loading) {
                                            item("feed-next-${recommendations.tracks.last().key}") {
                                                LaunchedEffect(recommendations.tracks.last().key) { model.moreRecommendations() }
                                            }
                                        }
                                        if (tracks.isNotEmpty()) {
                                            item { Section("Фонотека") }
                                            songRows(tracks, favorites, playback.id, ready, model, { selected = it })
                                        }
                                    }
                                    1 -> onlineRows(onlineQuery, { onlineQuery = it }, online, playback.id, ready, model,
                                        downloading, savedIds)
                                    3 -> {
                                        item { Section("Скачанные треки") }
                                        if (downloads.isEmpty()) item {
                                            Empty("Здесь будут загрузки", "В поиске нажмите «Скачать» рядом с треком, доступным для загрузки.")
                                        }
                                        songRows(downloads, favorites, playback.id, ready, model, { selected = it })
                                    }
                                    2 -> {
                                        if (collection == -1L) {
                                            if (favorites.isEmpty()) item {
                                                Empty("Избранное пока пусто", "Нажмите сердце рядом с треком или в плеере.")
                                            }
                                            streamRows(favoriteStreams, playback.id, ready, model, downloading, savedIds)
                                            songRows(tracks.filter { it.uri in favorites }, favorites, playback.id, ready, model, { selected = it })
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
                                    4 -> item {
                                        Settings(model, season, { season = it; model.prefs.edit().putInt("season", it.ordinal).apply() }, theme, { theme = it; model.prefs.edit().putInt("theme", it).apply() },
                                            motion, { motion = it; model.prefs.edit().putBoolean("motion", it).apply() },
                                            visualizer, { visualizer = it; model.prefs.edit().putBoolean("visualizer", it).apply() },
                                            rgb, { rgb = it; model.prefs.edit().putBoolean("rgb", it).apply() }, graphics, model::graphics,
                                            importFolder = { folderPicker.launch(null) },
                                            mediaAccess = { if (granted) model.scan() else permissionPicker.launch(permission) },
                                            granted = granted)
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

@Composable
private fun Modifier.glass(shape: RoundedCornerShape = panel): Modifier {
    val p = LocalPalette.current
    return clip(shape).liquidPanel(if (shape == panel) 24 else 14).clip(shape).glassTouch().background(Brush.linearGradient(listOf(
        Color.White.copy(alpha = .21f), p.surface.copy(alpha = .56f), p.surface.copy(alpha = .30f)
    ))).border(1.dp, p.text.copy(alpha = .16f), shape).lightFrame(if (shape == panel) 24 else 14)
}

@Composable
private fun Brand(screen: Int) {
    val p = LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(androidx.compose.ui.res.painterResource(music.norva.R.drawable.norva), "Логотип NORVA", Modifier.size(45.dp).clip(RoundedCornerShape(13.dp)))
        Spacer(Modifier.width(11.dp))
        Column {
            Text("NØRVA MUSIC", color = p.text, fontSize = 19.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Black)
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
            Text("Audius · Commons · Internet Archive", Modifier.weight(1f), color = LocalPalette.current.muted, fontSize = 11.sp)
            Button(onClick = submit, enabled = query.isNotBlank(),
                modifier = Modifier.glassTouch(haptic = true).lightFrame(24)) { Text("Найти") }
        }
    }
    when {
        results.loading -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        results.failed -> item {
            Empty("Не удалось загрузить результаты", "Проверьте интернет и повторите поиск.")
        }
        results.query.isBlank() -> item {
            Empty("Поиск музыки онлайн", "Введите название композиции или имя исполнителя.")
        }
        results.tracks.isEmpty() -> item {
            Empty("Запись не найдена в каталогах", "Попробуйте название вместе с именем исполнителя.")
        }
    }
    if (results.partial && !results.failed) item {
        Text("Часть запросов не выполнена", color = LocalPalette.current.muted, fontSize = 12.sp)
    }
    streamRows(results.tracks, active, ready, model, downloading, savedIds)
    if (!results.loading && results.remaining.isNotEmpty()) item {
        OutlinedButton(onClick = model::moreSearch) { Text("Проверить ещё записи") }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.streamRows(
    tracks: List<OnlineTrack>, active: String?, ready: Boolean, model: MusicModel,
    downloading: Map<String, Int>, savedIds: Set<String>
) {
    items(tracks, key = { it.key }) { track ->
        val p = LocalPalette.current
        val favorites by model.favorites.collectAsStateWithLifecycle()
        val liked = track.key in favorites
        Row(Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp))
            .clickable(enabled = ready) { val index = tracks.indexOfFirst { it.key == track.key }
                if (index >= 0) model.stream(track, tracks.drop((index - 20).coerceAtLeast(0)).take(100)) }.padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
            Art(rememberCover(track.key, track.artwork), Modifier.size(49.dp), small = true)
            Column(Modifier.weight(1f).padding(horizontal = 9.dp)) {
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                    color = if (track.key == active) p.accent else p.text)
                Text("${track.artist} · ${track.provider}", maxLines = 1,
                    overflow = TextOverflow.Ellipsis, color = p.muted, fontSize = 12.sp)
                SearchTerms.variant(track.title)?.let { Text(it.uppercase(), color = p.accent, fontSize = 10.sp) }
                if (track.attribution.isNotBlank()) Text(track.attribution.substringBefore(" · "),
                    color = p.muted, fontSize = 10.sp, maxLines = 1)
            }
            IconButton(enabled = ready, onClick = { model.enqueue(track) },
                modifier = Modifier.size(48.dp).semanticsLabel("В очередь ${track.title}")) {
                Icon(Icons.Default.Add, null, tint = p.accent, modifier = Modifier.size(19.dp))
            }
            IconButton(onClick = { model.favorite(track.key, !liked) },
                modifier = Modifier.size(48.dp).semanticsLabel(if (liked) "Убрать из избранного" else "В избранное")) {
                Icon(if (liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null,
                    tint = if (liked) p.accent else p.muted, modifier = Modifier.size(18.dp))
            }
            val progress = downloading[track.key]
            when {
                track.storedId in savedIds -> Text("✓", color = p.accent, modifier = Modifier.padding(8.dp))
                progress != null -> Text(if (progress < 0) "…" else "$progress%", color = p.accent, fontSize = 12.sp)
                track.downloadable -> IconButton(onClick = { model.download(track) },
                    modifier = Modifier.size(48.dp).semanticsLabel("Скачать ${track.title}")) {
                    Text("↓", color = p.accent, fontSize = 22.sp)
                }
                track.duration > 0 -> Text(clock(track.duration), color = p.muted, fontSize = 11.sp)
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
                id.startsWith("audius:") || id.startsWith("commons:") || id.startsWith("archive:") -> null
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
    val online = playback.id?.let { it.startsWith("audius:") || it.startsWith("commons:") || it.startsWith("archive:") } == true
    val scene = LocalGlass.current
    var showQueue by rememberSaveable { mutableStateOf(false) }
    if (showQueue) {
        val entries by model.queueEntries.collectAsStateWithLifecycle()
        val scroll = rememberLazyListState(initialFirstVisibleItemIndex = playback.index.coerceAtLeast(0))
        AlertDialog(onDismissRequest = { showQueue = false },
            title = { Text("Очередь · ${entries.size}") },
            text = {
                LazyColumn(Modifier.heightIn(max = 430.dp), state = scroll) {
                    items(entries.size) { index ->
                        val entry = entries[index]
                        val current = index == playback.index
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f).clickable {
                                model.choose(index, entry.id)
                                showQueue = false
                            }.padding(vertical = 10.dp)) {
                                Text("${index + 1}  ${entry.title}", color = if (current) p.accent else p.text,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(entry.artist, color = p.muted, fontSize = 12.sp, maxLines = 1)
                            }
                            if (!current) IconButton(onClick = { model.removeQueued(index, entry.id) }) {
                                Icon(Icons.Default.Close, "Удалить из очереди ${entry.title}")
                            }
                        }
                    }
                }
            }, confirmButton = { TextButton(onClick = { showQueue = false }) { Text("Готово") } })
    }
    var showCredits by rememberSaveable { mutableStateOf(false) }
    if (showCredits) AlertDialog(onDismissRequest = { showCredits = false },
        title = { Text("Об источнике") }, text = { Text(playback.source) },
        confirmButton = { TextButton(onClick = { showCredits = false }) { Text("Готово") } })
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
                    Text(playback.source.substringBefore(" · ").ifBlank { "NØRVA Music" }, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { showQueue = true }) { Text("Очередь") }
                if (playback.source.contains("https://")) TextButton(onClick = { showCredits = true }) { Text("Лицензия") }
                else if (!online) TextButton(onClick = { showLyrics = !showLyrics }) { Text(if (showLyrics) "Обложка" else "Текст") }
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
                        .graphicsLayer {
                            val pulse = if (scene.motion && playback.playing)
                                scene.spectrum.value.bass * scene.options.intensity / 100f * .045f else 0f
                            scaleX = scale + pulse
                            scaleY = scale + pulse
                        }.lightFrame(30, strong = true))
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
                playback.id?.let { id ->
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
                FilledIconButton(onClick = model::toggle, modifier = Modifier.size(60.dp)
                    .glassTouch(haptic = true).lightFrame(40, strong = true)) {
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
    val scene = LocalGlass.current
    Canvas(Modifier.fillMaxWidth().height(40.dp).semanticsLabel("Аудиоспектр FFT")) {
        val bins = if (active) scene.spectrum.value.bins else Waveform.silence.bins
        val step = size.width / bins.size
        for (i in bins.indices) {
            val value = bins[i].coerceIn(0f, 1f)
            val height = size.height * (.10f + value * .90f)
            val color = when { i < 10 -> Color(0xffff6d92); i < 22 -> p.accent; else -> Color(0xff70deff) }
            drawLine(color.copy(alpha = .55f + value * .4f),
                Offset(step * (i + .5f), size.height),
                Offset(step * (i + .5f), size.height - height),
                strokeWidth = step * .40f, cap = StrokeCap.Round)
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
@kotlin.OptIn(ExperimentalLayoutApi::class)
private fun Settings(model: MusicModel, season: Season, setSeason: (Season) -> Unit, theme: Int, setTheme: (Int) -> Unit, motion: Boolean,
    setMotion: (Boolean) -> Unit, visualizer: Boolean, setVisualizer: (Boolean) -> Unit,
    rgb: Boolean, setRgb: (Boolean) -> Unit, graphics: GlassOptions, setGraphics: (GlassOptions) -> Unit,
    importFolder: () -> Unit, mediaAccess: () -> Unit, granted: Boolean) {
    var reset by rememberSaveable { mutableStateOf(false) }
    if (reset) AlertDialog(onDismissRequest = { reset = false },
        title = { Text("Сбросить память рекомендаций?") },
        text = { Text("NØRVA начнёт заново изучать прослушивания. Сохранённые композиции и плейлисты останутся в фонотеке.") },
        confirmButton = { TextButton(onClick = { model.resetTaste(); reset = false }) { Text("Сбросить") } },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Отмена") } })
    Column(verticalArrangement = Arrangement.spacedBy(13.dp)) {
        Section("Оформление")
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                listOf("Чёрная", "Белая", "Зелёная").forEachIndexed { index, name ->
                    FilterChip(theme == index, { setTheme(index) }, { Text(name) })
                }
            }
            Text("Сезон", fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Season.entries.forEach { option ->
                    FilterChip(season == option, { setSeason(option) }, { Text(option.label) },
                        leadingIcon = if (option == Season.Default) null else ({
                            Spacer(Modifier.size(10.dp).background(if (theme == 1) option.light else option.dark, CircleShape))
                        }))
                }
            }
            SwitchRow("Плавные анимации", motion, setMotion)
            SwitchRow("Визуализатор", visualizer, setVisualizer)
            SwitchRow("ARGB-обводка", rgb, setRgb)
            SwitchRow("Тактильная отдача", graphics.haptics) { setGraphics(graphics.copy(haptics = it)) }
            Text("Liquid Glass 2.0")
            val actual = LocalGlass.current.options.graphics
            if (actual != graphics.graphics) Text("Защита от нагрева · ${actual.title}")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                GraphicsMode.entries.forEach { mode ->
                    FilterChip(graphics.graphics == mode, { setGraphics(graphics.copy(graphics = mode)) }, { Text(mode.title) })
                }
            }
            Text("Подсветка")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                LightMode.entries.forEach { mode ->
                    FilterChip(graphics.light == mode, { setGraphics(graphics.copy(light = mode)) }, { Text(mode.title) })
                }
            }
            PercentSlider("Яркость", graphics.brightness) { setGraphics(graphics.copy(brightness = it)) }
            PercentSlider("Скорость", graphics.speed) { setGraphics(graphics.copy(speed = it)) }
            PercentSlider("Интенсивность эффектов", graphics.intensity) { setGraphics(graphics.copy(intensity = it)) }
            if (graphics.light == LightMode.Custom) {
                Text("Тон · ${graphics.hue}°", color = Color.hsv(graphics.hue.toFloat(), .65f, .95f))
                Slider(graphics.hue.toFloat(), { setGraphics(graphics.copy(hue = it.roundToInt())) }, valueRange = 0f..359f)
            }
        }
        Section("Память рекомендаций")
        OutlinedButton(onClick = { reset = true }, modifier = Modifier.lightFrame(24)) { Text("Сбросить память ИИ") }
        Section("Фонотека")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = importFolder) { Text("Импорт папки") }
            if (!granted) TextButton(onClick = mediaAccess) { Text("Доступ к аудио") }
        }
        Section("Звук")
        SoundControls(model)
        SleepTimer(model)
    }
}

@Composable
private fun PercentSlider(label: String, value: Int, update: (Int) -> Unit) {
    var dragging by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Text("$label · ${dragging.roundToInt()}%")
    Slider(dragging, { dragging = it }, valueRange = 0f..100f,
        onValueChangeFinished = { update(dragging.roundToInt()) })
}

@Composable
private fun SoundControls(model: MusicModel) {
    val p = LocalPalette.current
    var enabled by rememberSaveable { mutableStateOf(model.prefs.getBoolean("eqEnabled", false)) }
    var bass by remember { mutableFloatStateOf(model.prefs.getInt("bass", 0).toFloat()) }
    fun changeBass(amount: Int) {
        bass = amount.toFloat()
        val editor = model.prefs.edit().putInt("bass", amount)
        if (amount > 0) editor.putInt("lastBoost", amount)
        editor.apply()
        model.updateEffects()
    }
    val levels = remember { mutableStateListOf(*Array(eqCenters.size) { model.prefs.getInt("eq$it", 0).toFloat() }) }
    var quality by remember { mutableFloatStateOf(model.prefs.getInt("eqQ", 10) / 10f) }
    var normalize by remember { mutableStateOf(model.prefs.getBoolean("normalize", false)) }
    var lowTone by remember { mutableFloatStateOf(model.prefs.getInt("lowTone", 0).toFloat()) }
    var highTone by remember { mutableFloatStateOf(model.prefs.getInt("highTone", 0).toFloat()) }
    var fade by remember { mutableFloatStateOf(model.prefs.getInt("fade", 0).toFloat()) }
    var createPreset by rememberSaveable { mutableStateOf(false) }
    var presetName by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    val factory = mapOf("Ровный" to listOf(0,0,0,0,0,0,0,0),
        "Бас" to listOf(5,3,0,-1,0,55,2,0), "Вокал" to listOf(-3,-1,3,4,0,0,0,1),
        "Чистый верх" to listOf(-1,0,1,3,5,0,0,2))
    fun applyPreset(raw: List<Int>) {
        val values = expandPreset(raw) ?: return
        quality = values.last() / 10f
        val editor = model.prefs.edit().putBoolean("eqEnabled", true).putInt("eqQ", values.last())
        enabled = true
        for (i in levels.indices) {
            levels[i] = values[i].toFloat()
            editor.putInt("eq$i", values[i])
        }
        bass = values[10].toFloat()
        lowTone = values[11].toFloat()
        highTone = values[12].toFloat()
        editor.putInt("bass", values[10]).putInt("lowTone", values[11]).putInt("highTone", values[12]).apply()
        model.updateEffects()
    }
    val presets = remember {
        runCatching { org.json.JSONObject(model.prefs.getString("soundPresets", "{}").orEmpty()) }
            .getOrElse { org.json.JSONObject() }
    }
    if (createPreset) AlertDialog(onDismissRequest = { createPreset = false }, title = { Text("Свой пресет") },
        text = { OutlinedTextField(presetName, { presetName = it.take(35) }, label = { Text("Название") }, singleLine = true) },
        confirmButton = { TextButton(enabled = presetName.isNotBlank(), onClick = {
            val values = levels.map(Float::roundToInt) + listOf(bass.roundToInt(), lowTone.roundToInt(), highTone.roundToInt(), (quality * 10).roundToInt())
            presets.put(presetName.trim(), org.json.JSONArray(values))
            model.prefs.edit().putString("soundPresets", presets.toString()).apply()
            createPreset = false
            presetName = ""
        }) { Text("Сохранить") } },
        dismissButton = { TextButton(onClick = { createPreset = false }) { Text("Отмена") } })
    LaunchedEffect(Unit) { model.updateEffects() }
        Column(Modifier.fillMaxWidth().glass().padding(14.dp)) {
            Text("Режим баса", fontWeight = FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(bass == 0f, { changeBass(0) }, { Text("Обычный") }, modifier = Modifier.weight(1f))
                FilterChip(bass > 0f, { changeBass(model.prefs.getInt("lastBoost", 60).coerceIn(1, 100)) },
                    { Text("Bass Boost") }, modifier = Modifier.weight(1f))
            }
            Text("Усиление басов · ${bass.roundToInt()}%", color = p.muted)
            Slider(bass, { bass = it }, valueRange = 0f..100f, onValueChangeFinished = { changeBass(bass.roundToInt()) })
            Row {
                Box {
                    TextButton(onClick = { menu = true }) { Text("Пресеты") }
                    DropdownMenu(menu, { menu = false }) {
                        factory.forEach { (name, values) ->
                            DropdownMenuItem(text = { Text(name) }, onClick = { applyPreset(values); menu = false })
                        }
                        presets.keys().asSequence().toList().forEach { name ->
                            DropdownMenuItem(text = { Text(name) }, onClick = {
                                val values = presets.optJSONArray(name)
                                if (values != null) applyPreset(List(values.length()) { values.optInt(it) })
                                menu = false
                            })
                        }
                    }
                }
                TextButton(onClick = { createPreset = true }) { Text("Сохранить свой") }
            }
            SwitchRow("Эквалайзер", enabled) {
                enabled = it
                model.prefs.edit().putBoolean("eqEnabled", it).apply()
                model.updateEffects()
            }
            val spectrum = LocalGlass.current.spectrum
            val active by remember(spectrum) { derivedStateOf { spectrum.value !== Waveform.silence } }
            if (active) Visualizer(true)
            Text("Добротность Q · %.1f".format(quality), color = p.muted)
            Slider(quality, { quality = it }, enabled = enabled, valueRange = .5f..3.5f,
                steps = 29, onValueChangeFinished = {
                    model.prefs.edit().putInt("eqQ", (quality * 10).roundToInt()).apply()
                    model.updateEffects()
                })
            eqCenters.indices.sortedBy { eqCenters[it] }.forEach { index ->
                val hz = "${eqCenters[index]} Гц"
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
            Text("Низкие частоты · ${lowTone.roundToInt()} дБ", color = p.muted)
            Slider(lowTone, { lowTone = it }, valueRange = -8f..8f, onValueChangeFinished = {
                model.prefs.edit().putInt("lowTone", lowTone.roundToInt()).apply()
                model.updateEffects()
            })
            Text("Высокие частоты · ${highTone.roundToInt()} дБ", color = p.muted)
            Slider(highTone, { highTone = it }, valueRange = -8f..8f, onValueChangeFinished = {
                model.prefs.edit().putInt("highTone", highTone.roundToInt()).apply()
                model.updateEffects()
            })
            SwitchRow("Нормализация громкости", normalize) {
                normalize = it
                model.prefs.edit().putBoolean("normalize", it).apply()
                model.updateEffects()
            }
            Text("Затухание между треками · ${fade.roundToInt()} с", color = p.muted)
            Slider(fade, { fade = it }, valueRange = 0f..5f, steps = 4, onValueChangeFinished = {
                model.prefs.edit().putInt("fade", fade.roundToInt()).apply()
            })
        }
}

@Composable
private fun SwitchRow(label: String, value: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).toggleable(value, role = Role.Switch, onValueChange = set),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = LocalPalette.current.text)
        Switch(value, null)
    }
}
