package com.facesorter.app

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * How the app looks, chosen by the person: theme, accent colour, size, and which tabs the bottom bar shows (and in what order).
 * Saved in its own small preferences file; the defaults are the original look.
 */
object Look {
    const val HOME = 0; const val PEOPLE = 1; const val SCAN = 2; const val BEST = 3; const val GROUPS = 4
    val tabNames = listOf("Home", "People", "Scan", "Best", "Groups")

    val accents = listOf(
        "Yellow" to Color(0xFFFFD93D), "Orange" to Color(0xFFFFA94D), "Green" to Color(0xFF7CE38B),
        "Blue" to Color(0xFF6BCBFF), "Pink" to Color(0xFFFF8FB8), "Lilac" to Color(0xFFC4A6FF),
    )

    var theme by mutableStateOf("paper")            // paper | dark | black
    var accent by mutableIntStateOf(0)
    var size by mutableStateOf("normal")            // compact | normal | large
    var barStyle by mutableStateOf("classic")       // classic | floating | minimal
    var labels by mutableStateOf(true)
    var tabs by mutableStateOf(listOf(HOME, PEOPLE, SCAN, BEST, GROUPS))   // shown tabs, in order
    private var loaded = false

    val dark get() = theme != "paper"
    val accentColor get() = accents[accent.coerceIn(accents.indices)].second
    val density get() = when (size) { "compact" -> 0.9f; "large" -> 1.1f; else -> 1f }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("look", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = prefs(ctx)
        theme = p.getString("theme", "paper")?.takeIf { it in listOf("paper", "dark", "black") } ?: "paper"
        accent = p.getInt("accent", 0).coerceIn(accents.indices)
        size = p.getString("size", "normal")?.takeIf { it in listOf("compact", "normal", "large") } ?: "normal"
        barStyle = p.getString("bar", "classic")?.takeIf { it in listOf("classic", "floating", "minimal") } ?: "classic"
        labels = p.getBoolean("labels", true)
        val t = p.getString("tabs", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.filter { it in 0..4 }?.distinct().orEmpty()
        tabs = if (t.size >= 2) t else listOf(HOME, PEOPLE, SCAN, BEST, GROUPS)
    }

    fun save(ctx: Context) {
        prefs(ctx).edit().putString("theme", theme).putInt("accent", accent).putString("size", size).putString("bar", barStyle)
            .putBoolean("labels", labels).putString("tabs", tabs.joinToString(",")).apply()
    }

    fun reset(ctx: Context) {
        theme = "paper"; accent = 0; size = "normal"; barStyle = "classic"; labels = true
        tabs = listOf(HOME, PEOPLE, SCAN, BEST, GROUPS); save(ctx)
    }

    // palette -------------------------------------------------------------------------------------
    val paper get() = when (theme) { "dark" -> Color(0xFF1C1C21); "black" -> Color(0xFF000000); else -> Color(0xFFFFFBE6) }
    val surface get() = when (theme) { "dark" -> Color(0xFF2A2A31); "black" -> Color(0xFF141416); else -> Color(0xFFFFFFFF) }
    val surfaceOff get() = when (theme) { "dark" -> Color(0xFF3A3A42); "black" -> Color(0xFF26262A); else -> Color(0xFFE4E0CB) }
    val text get() = if (dark) Color(0xFFF2F0E6) else Color(0xFF111111)
    val border get() = when (theme) { "dark" -> Color(0xFF6A6A74); "black" -> Color(0xFF55555C); else -> Color(0xFF111111) }
    val shadow get() = when (theme) { "dark" -> Color(0xFF0C0C0F); "black" -> Color(0xFF2A2A2E); else -> Color(0xFF111111) }
}

/** Dark ink for text on bright fills, light ink on dark ones, so contrast holds in every theme. */
fun onFill(fill: Color): Color = if (fill.luminance() > 0.42f) Color(0xFF111111) else Color(0xFFF2F0E6)

@Composable
fun appColors(): ColorScheme {
    val bg = Look.paper; val sf = Look.surface; val tx = Look.text
    val base = if (Look.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = tx, onPrimary = bg,
        primaryContainer = Look.accentColor, onPrimaryContainer = Color(0xFF111111),
        secondary = tx, onSecondary = bg,
        secondaryContainer = Look.accentColor, onSecondaryContainer = Color(0xFF111111),
        tertiary = if (Look.dark) Color(0xFF6FD98A) else Color(0xFF1B8A3A), onTertiary = Color(0xFF111111),
        tertiaryContainer = if (Look.dark) Color(0xFF2E4A36) else Color(0xFFD6F5DC), onTertiaryContainer = tx,
        background = bg, onBackground = tx, surface = bg, onSurface = tx,
        surfaceVariant = Look.surfaceOff, onSurfaceVariant = if (Look.dark) Color(0xFFC9C7BC) else Color(0xFF3F3C33),
        surfaceContainerLowest = sf, surfaceContainerLow = sf, surfaceContainer = sf,
        surfaceContainerHigh = Look.surfaceOff, surfaceContainerHighest = Look.surfaceOff,
        error = if (Look.dark) Color(0xFFFF7A84) else Color(0xFFD8222F), outline = Look.border, outlineVariant = Look.border,
    )
}

// ------------------------------------------------------------------------------------------------ the Look page
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LookScreen(onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onClose)
    fun commit() = Look.save(ctx)
    Scaffold(topBar = {
        TopAppBar(title = { Text("Look") }, navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Section("Theme") {
                Segmented(listOf("paper" to "Light", "dark" to "Dark", "black" to "Black"), Look.theme, { Look.theme = it; commit() })
            }
            Section("Accent colour") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Look.accents.forEachIndexed { i, (name, c) ->
                        val on = i == Look.accent
                        Box(Modifier.size(46.dp).clip(CircleShape).background(c).border(if (on) 4.dp else 2.dp, Look.text, CircleShape)
                            .clickable { Look.accent = i; commit() }
                            .semantics { contentDescription = "$name accent" })
                    }
                }
            }
            Section("Size") {
                Segmented(listOf("compact" to "Compact", "normal" to "Normal", "large" to "Large"), Look.size, { Look.size = it; commit() })
            }
            Section("Bottom bar") {
                Segmented(listOf("classic" to "Classic", "floating" to "Floating", "minimal" to "Minimal"), Look.barStyle, { Look.barStyle = it; commit() })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Show names", Modifier.weight(1f))
                    Switch(Look.labels, { Look.labels = it; commit() })
                }
                Text("Tabs: switch off, or move up and down", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val order = Look.tabs + (0..4).filter { it !in Look.tabs }
                order.forEach { id ->
                    val shown = id in Look.tabs
                    val pos = Look.tabs.indexOf(id)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Switch(shown, { on ->
                            if (on) Look.tabs = Look.tabs + id else if (Look.tabs.size > 2) Look.tabs = Look.tabs - id
                            commit()
                        })
                        Spacer(Modifier.width(12.dp))
                        Text(Look.tabNames[id], Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                        IconButton(enabled = shown && pos > 0, onClick = { Look.tabs = Look.tabs.toMutableList().also { it.add(pos - 1, it.removeAt(pos)) }; commit() }) { Icon(Icons.Default.ArrowUpward, "Move up") }
                        IconButton(enabled = shown && pos < Look.tabs.size - 1, onClick = { Look.tabs = Look.tabs.toMutableList().also { it.add(pos + 1, it.removeAt(pos)) }; commit() }) { Icon(Icons.Default.ArrowDownward, "Move down") }
                    }
                }
                Text("A hidden tab is still reachable from Home.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { Look.reset(ctx) }, Modifier.fillMaxWidth()) { Text("Back to original look") }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall)
        content()
    }
}

// ------------------------------------------------------------------------------------------------ About
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(onClose: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    androidx.activity.compose.BackHandler(onBack = onClose)
    val ver = remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?" }.getOrDefault("?") }
    fun open(url: String) = runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("About") }, navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column {
                Text("Face Orbit", style = MaterialTheme.typography.headlineSmall)
                Text("Version $ver", style = MaterialTheme.typography.bodyMedium)
                Text("Made by Sambhav Jain", style = MaterialTheme.typography.bodyMedium)
            }
            Button(onClick = { open("mailto:jainsambhav877@gmail.com") }, Modifier.fillMaxWidth()) { Text("Email: jainsambhav877@gmail.com") }
            OutlinedButton(onClick = { open("https://sambhav2405.github.io/apps/") }, Modifier.fillMaxWidth()) { Text("More apps") }
            OutlinedButton(onClick = { open("https://github.com/sambhav2405/face-orbit-android") }, Modifier.fillMaxWidth()) { Text("Source code") }
            if (!BuildConfig.PLAY) OutlinedButton(onClick = { (ctx as? android.app.Activity)?.let { Updater.check(it, "face-orbit-android", if (BuildConfig.BUILD_TYPE == "pro") "FaceOrbitPro.apk" else "FaceOrbit.apk", byHand = true) } }, Modifier.fillMaxWidth()) { Text("Check for update") }
            if (BuildConfig.PLAY) OutlinedButton(onClick = { open("https://faceorbit-groups.jainsambhav877.workers.dev/privacy") }, Modifier.fillMaxWidth()) { Text("Privacy policy") }
            Text(if (BuildConfig.PLAY) "Open-source models and libraries: YuNet face detector (MIT, \u00a9 Shiqi Yu), SFace recogniser (Apache-2.0, OpenCV Zoo), NIMA (Apache-2.0), ONNX Runtime (MIT), LiteRT, Coil and ZXing (Apache-2.0), Google ML Kit."
                else "Face models: InsightFace (non-commercial research use). ONNX Runtime, LiteRT, ML Kit and Coil are open source. Photos stay on this phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
