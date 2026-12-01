package com.digonto.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// ---------------------------------------------------------------- Data

data class FeatureTab(val name: String, val url: String, val iconPath: String?)

class Store(private val ctx: Context) {
    private val sp = ctx.getSharedPreferences("digonto", Context.MODE_PRIVATE)

    fun loadTabs(): List<FeatureTab> {
        val arr = JSONArray(sp.getString("tabs", "[]"))
        return List(8) { i ->
            val o = arr.optJSONObject(i)
            FeatureTab(
                name = o?.optString("name")?.ifBlank { null } ?: "Tab ${i + 1}",
                url = o?.optString("url") ?: "",
                iconPath = o?.optString("icon")?.ifBlank { null }
            )
        }
    }

    fun saveTabs(tabs: List<FeatureTab>) {
        val arr = JSONArray()
        tabs.forEach {
            arr.put(JSONObject().put("name", it.name).put("url", it.url).put("icon", it.iconPath ?: ""))
        }
        sp.edit().putString("tabs", arr.toString()).apply()
    }

    fun loadPosters(): List<String> {
        val arr = JSONArray(sp.getString("posters", "[]"))
        return List(arr.length()) { arr.getString(it) }.filter { File(it).exists() }
    }

    fun savePosters(list: List<String>) {
        sp.edit().putString("posters", JSONArray(list).toString()).apply()
    }

    fun defaultPoster(): String? = sp.getString("defaultPoster", null)?.takeIf { File(it).exists() }
    fun saveDefault(p: String?) = sp.edit().putString("defaultPoster", p).apply()

    // Poster auto-change settings (mode 0 = on app open, otherwise minutes)
    var autoOn: Boolean
        get() = sp.getBoolean("auto_on", false)
        set(v) { sp.edit().putBoolean("auto_on", v).apply() }
    var autoMode: Int
        get() = sp.getInt("auto_mode", 0)
        set(v) { sp.edit().putInt("auto_mode", v).apply() }
    var autoRandom: Boolean
        get() = sp.getBoolean("auto_random", false)
        set(v) { sp.edit().putBoolean("auto_random", v).apply() }

    fun lastPoster(): String? = sp.getString("lastPoster", null)
    fun saveLast(p: String?) = sp.edit().putString("lastPoster", p).apply()

    /** Copies the picked image into app-private storage so it stays available offline. */
    fun importImage(uri: Uri, dir: String): String? = runCatching {
        val d = File(ctx.filesDir, dir).apply { mkdirs() }
        val f = File(d, "${System.currentTimeMillis()}_${(0..9999).random()}.img")
        ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        f.absolutePath
    }.getOrNull()
}

// ---------------------------------------------------------------- Helpers

private val Bg = Color(0xFF07040F)
private val Panel = Color(0xFF14102A)
private val Muted = Color(0xFFA9A3C4)

private val CardColors = listOf(
    listOf(Color(0xFF7C3AED), Color(0xFF1B1464)),
    listOf(Color(0xFF22A32A), Color(0xFF0B3D1A)),
    listOf(Color(0xFFE5391C), Color(0xFF6B0F0F)),
    listOf(Color(0xFF0E8BD6), Color(0xFF0A2E5C)),
    listOf(Color(0xFF12B8A0), Color(0xFF0A3A3A)),
    listOf(Color(0xFFF59E0B), Color(0xFF7A3304)),
    listOf(Color(0xFF3FB43A), Color(0xFF0C4A1B)),
    listOf(Color(0xFF2B5BE0), Color(0xFF14196B))
)

private fun decode(path: String, maxPx: Int): ImageBitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, o)
    var s = 1
    while (o.outWidth / s > maxPx) s *= 2
    return BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
}

@Composable
fun LocalImage(
    path: String?, modifier: Modifier, scale: ContentScale,
    alignment: Alignment = Alignment.Center, maxPx: Int = 1200
) {
    val bmp by produceState<ImageBitmap?>(null, path) {
        value = path?.let { withContext(Dispatchers.IO) { decode(it, maxPx) } }
    }
    bmp?.let { Image(it, null, modifier, alignment = alignment, contentScale = scale) }
}

private fun normalizeUrl(u: String) = if (u.startsWith("http://") || u.startsWith("https://")) u else "https://$u"

/** Next poster in order (or random, never the same one twice in a row). */
fun nextOf(list: List<String>, cur: String?, random: Boolean): String? {
    if (list.isEmpty()) return null
    if (list.size == 1) return list[0]
    if (random) return list.filter { it != cur }.random()
    val i = list.indexOf(cur)
    return list[(i + 1) % list.size]
}

sealed interface Screen {
    data object Home : Screen
    data object Settings : Screen
    data class Web(val url: String) : Screen
}

// ---------------------------------------------------------------- Activity

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        val store = Store(applicationContext)
        setContent { MaterialTheme(colorScheme = darkColorScheme()) { App(store) } }
    }
}

@Composable
fun App(store: Store) {
    val ctx = LocalContext.current
    val tabs = remember { mutableStateListOf<FeatureTab>().apply { addAll(store.loadTabs()) } }
    val posters = remember { mutableStateListOf<String>().apply { addAll(store.loadPosters()) } }
    var default by remember { mutableStateOf(store.defaultPoster()) }
    var autoOn by remember { mutableStateOf(store.autoOn) }
    var autoMode by remember { mutableIntStateOf(store.autoMode) }
    var autoRandom by remember { mutableStateOf(store.autoRandom) }
    var current by remember {
        mutableStateOf(
            if (store.autoOn && posters.size > 1) {
                val last = store.lastPoster()?.takeIf { it in posters }
                if (store.autoMode == 0)
                    nextOf(posters, last, store.autoRandom).also { store.saveLast(it) }  // new poster on every app open
                else last ?: default ?: posters.first()
            } else default ?: posters.firstOrNull()
        )
    }
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    val onHome = screen is Screen.Home

    // Timed auto-change runs only while the home screen is visible.
    LaunchedEffect(onHome, autoOn, autoMode, autoRandom, posters.size) {
        if (onHome && autoOn && autoMode > 0 && posters.size > 1) {
            while (true) {
                delay(autoMode * 60_000L)
                current = nextOf(posters, current, autoRandom)
                store.saveLast(current)
            }
        }
    }

    when (val s = screen) {
        Screen.Home -> Home(
            tabs = tabs, poster = current,
            onRefresh = {
                // Only swaps the poster image. Never reloads a web page.
                if (posters.size > 1) {
                    current = nextOf(posters, current, false)
                    if (autoOn) store.saveLast(current)
                }
            },
            onSettings = { screen = Screen.Settings },
            onOpen = { t ->
                if (t.url.isBlank()) android.widget.Toast
                    .makeText(ctx, "সেটিংস থেকে URL যোগ করুন", android.widget.Toast.LENGTH_SHORT).show()
                else screen = Screen.Web(normalizeUrl(t.url))
            }
        )

        Screen.Settings -> {
            BackHandler { screen = Screen.Home }
            SettingsScreen(
                tabs = tabs, posters = posters, default = default,
                autoOn = autoOn, autoMode = autoMode, autoRandom = autoRandom,
                onBack = { screen = Screen.Home },
                onTab = { i, t -> tabs[i] = t; store.saveTabs(tabs) },
                onIcon = { i, uri ->
                    store.importImage(uri, "icons")?.let {
                        tabs[i] = tabs[i].copy(iconPath = it); store.saveTabs(tabs)
                    }
                },
                onAddPosters = { uris ->
                    uris.forEach { u -> store.importImage(u, "posters")?.let { posters.add(it) } }
                    store.savePosters(posters)
                    if (current == null) current = posters.firstOrNull()
                },
                onDelete = { p ->
                    posters.remove(p); File(p).delete(); store.savePosters(posters)
                    if (default == p) { default = null; store.saveDefault(null) }
                    if (current == p) current = default ?: posters.firstOrNull()
                    if (posters.size < 2) { autoOn = false; store.autoOn = false }
                },
                onDefault = { p -> default = p; store.saveDefault(p); current = p },
                onAuto = { on, m, r ->
                    autoOn = on; autoMode = m; autoRandom = r
                    store.autoOn = on; store.autoMode = m; store.autoRandom = r
                }
            )
        }

        is Screen.Web -> WebScreen(s.url) { screen = Screen.Home }
    }
}

// ---------------------------------------------------------------- Home

@Composable
fun Home(
    tabs: List<FeatureTab>, poster: String?,
    onRefresh: () -> Unit, onSettings: () -> Unit, onOpen: (FeatureTab) -> Unit
) {
    Column(Modifier.fillMaxSize().background(Bg)) {
        // ---- Poster: takes all space left above the cards. No logo, no text.
        Box(Modifier.fillMaxWidth().weight(1f).heightIn(min = 140.dp)) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.linearGradient(listOf(Color(0xFF1B0B3A), Color(0xFF6D28D9), Color(0xFFF59E0B)))
                )
            )
            LocalImage(poster, Modifier.fillMaxSize(), ContentScale.Crop, Alignment.TopCenter, 1600)

            // soft fade into the background at the bottom of the poster
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.16f)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Bg)))
            )

            Box(
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 14.dp, end = 14.dp)
                    .size(44.dp).clip(RoundedCornerShape(12.dp))
                    .background(Color(0x55200A50))
                    .border(1.dp, Color(0xFF6D4BD8), RoundedCornerShape(12.dp))
                    .clickable(onClick = onSettings),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Settings, "Settings", tint = Color.White) }

            Box(
                Modifier.align(Alignment.BottomEnd).padding(end = 14.dp, bottom = 14.dp)
                    .size(40.dp).clip(CircleShape)
                    .background(Color(0x99000000))
                    .border(1.dp, Color(0x66FFFFFF), CircleShape)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.Refresh, "Change poster", tint = Color.White) }
        }

        // ---- 8 icon-only cards, 2 x 4, taller than before (ratio 1.8:1)
        Column(
            Modifier.padding(start = 9.dp, end = 9.dp, top = 4.dp, bottom = 12.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            tabs.chunked(2).forEachIndexed { r, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    row.forEachIndexed { c, t ->
                        val g = CardColors[r * 2 + c]
                        val shape = RoundedCornerShape(18.dp)
                        Box(
                            Modifier.weight(1f).aspectRatio(1.8f)
                                .clip(shape)
                                .background(Brush.linearGradient(g))
                                .border(1.5.dp, g[0].copy(alpha = 0.85f), shape)
                                .clickable { onOpen(t) }
                        ) {
                            if (t.iconPath != null) {
                                // icon fills the whole card
                                LocalImage(t.iconPath, Modifier.fillMaxSize(), ContentScale.Crop, maxPx = 900)
                            } else {
                                Icon(Icons.Default.Add, null, tint = Color(0x66FFFFFF),
                                    modifier = Modifier.align(Alignment.Center).size(36.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- WebView: no header, no address bar

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(url: String, onClose: () -> Unit) {
    var wv by remember { mutableStateOf<WebView?>(null) }
    // Phone back: previous page first; when there is none, return to Home.
    BackHandler {
        val w = wv
        if (w != null && w.canGoBack()) w.goBack() else onClose()
    }
    AndroidView(
        modifier = Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding(),
        factory = { c ->
            WebView(c).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Keep every navigation inside the app; non-web schemes are ignored.
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                        val sc = r.url.scheme
                        return !(sc == "http" || sc == "https")
                    }
                }
                loadUrl(url)
                wv = this
            }
        },
        onRelease = { it.destroy() }
    )
}

// ---------------------------------------------------------------- Settings

@Composable
private fun NavRow(title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel)
            .clickable(onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, color = Muted, fontSize = 13.sp)
        }
        Text("›", color = Muted, fontSize = 24.sp)
    }
}

@Composable
private fun IconThumb(i: Int, path: String?, size: Int, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape(12.dp))
            .background(Brush.linearGradient(CardColors[i]))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center
    ) {
        if (path != null) LocalImage(path, Modifier.fillMaxSize(), ContentScale.Crop, maxPx = 300)
        else Icon(Icons.Default.Add, null, tint = Color.White)
    }
}

private val AutoModes = listOf(0 to "অ্যাপ খুললে", 1 to "১ মিনিট", 5 to "৫ মিনিট", 10 to "১০ মিনিট", 30 to "৩০ মিনিট")

@Composable
fun SettingsScreen(
    tabs: List<FeatureTab>, posters: List<String>, default: String?,
    autoOn: Boolean, autoMode: Int, autoRandom: Boolean,
    onBack: () -> Unit,
    onTab: (Int, FeatureTab) -> Unit,
    onIcon: (Int, Uri) -> Unit,
    onAddPosters: (List<Uri>) -> Unit,
    onDelete: (String) -> Unit,
    onDefault: (String) -> Unit,
    onAuto: (Boolean, Int, Boolean) -> Unit
) {
    var page by remember { mutableStateOf("main") }   // main | tabs | tab:<i> | posters
    var pending by remember { mutableIntStateOf(0) }
    val iconPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { u ->
        u?.let { onIcon(pending, it) }
    }
    val posterPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { l ->
        if (l.isNotEmpty()) onAddPosters(l)
    }
    val goUp = {
        if (page == "main") onBack() else page = if (page.startsWith("tab:")) "tabs" else "main"
    }
    BackHandler(enabled = page != "main") { goUp() }

    val title = when {
        page == "main" -> "সেটিংস"
        page == "tabs" -> "ফিচার ট্যাব"
        page == "posters" -> "পোস্টার"
        else -> "ট্যাব ${page.removePrefix("tab:").toInt() + 1}"
    }

    Column(Modifier.fillMaxSize().background(Bg).statusBarsPadding().navigationBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton({ goUp() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }

        when {
            page == "main" -> Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NavRow("ফিচার ট্যাব", "৮টি ট্যাবের নাম, আইকন ও URL") { page = "tabs" }
                NavRow("পোস্টার", "ছবি, ডিফল্ট ও অটো-পরিবর্তন") { page = "posters" }
            }

            page == "tabs" -> LazyColumn(
                contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                itemsIndexed(tabs) { i, t ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel)
                            .clickable { page = "tab:$i" }.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconThumb(i, t.iconPath, 52)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.name, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text(t.url.ifBlank { "URL নেই" }, color = Muted, fontSize = 12.sp, maxLines = 1)
                        }
                        Text("›", color = Muted, fontSize = 24.sp)
                    }
                }
            }

            page.startsWith("tab:") -> {
                val i = page.removePrefix("tab:").toInt()
                val t = tabs[i]
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconThumb(i, t.iconPath, 96) { pending = i; iconPicker.launch("image/*") }
                        Spacer(Modifier.width(12.dp))
                        TextButton({ pending = i; iconPicker.launch("image/*") }) { Text("আইকন পরিবর্তন") }
                    }
                    OutlinedTextField(
                        value = t.name, onValueChange = { onTab(i, t.copy(name = it)) },
                        label = { Text("ট্যাবের নাম (শুধু সেটিংসে দেখাবে)") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = t.url, onValueChange = { onTab(i, t.copy(url = it.trim())) },
                        label = { Text("ওয়েবসাইট URL") },
                        singleLine = true, modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            else -> Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Button({ posterPicker.launch("image/*") }, Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("পোস্টার যোগ করুন")
                }

                // ---- Auto-change
                val canAuto = posters.size > 1
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Panel).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("অটো-পরিবর্তন", color = Color.White, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (canAuto) "পোস্টার নিজে নিজে বদলাবে" else "কমপক্ষে ২টি পোস্টার লাগবে",
                                color = Muted, fontSize = 12.sp
                            )
                        }
                        Switch(
                            checked = autoOn && canAuto, enabled = canAuto,
                            onCheckedChange = { onAuto(it, autoMode, autoRandom) }
                        )
                    }
                    if (autoOn && canAuto) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AutoModes.forEach { (m, label) ->
                                FilterChip(
                                    selected = autoMode == m,
                                    onClick = { onAuto(true, m, autoRandom) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("এলোমেলো ক্রম", color = Color.White, modifier = Modifier.weight(1f))
                            Switch(checked = autoRandom, onCheckedChange = { onAuto(true, autoMode, it) })
                        }
                    }
                }

                if (posters.isEmpty()) Text("কোনো পোস্টার সেভ করা নেই।", color = Muted)

                LazyVerticalGrid(
                    columns = GridCells.Fixed(2), modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(posters, key = { it }) { p ->
                        Box(
                            Modifier.fillMaxWidth().aspectRatio(1024f / 450f)
                                .clip(RoundedCornerShape(12.dp)).background(Panel)
                                .then(if (p == default) Modifier.border(2.dp, Color(0xFFFFC107), RoundedCornerShape(12.dp)) else Modifier)
                        ) {
                            LocalImage(p, Modifier.fillMaxSize(), ContentScale.Crop, maxPx = 500)
                            Row(Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
                                IconButton({ onDefault(p) }, Modifier.size(36.dp).background(Color(0x99000000), CircleShape)) {
                                    Icon(Icons.Default.Star, "Default",
                                        tint = if (p == default) Color(0xFFFFC107) else Color.White)
                                }
                                Spacer(Modifier.width(6.dp))
                                IconButton({ onDelete(p) }, Modifier.size(36.dp).background(Color(0x99000000), CircleShape)) {
                                    Icon(Icons.Default.Delete, "Delete", tint = Color.White)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
