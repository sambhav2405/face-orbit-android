package com.facesorter.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border

/* One look for the whole app: neo-brutalist. Cream paper, thick black outlines, hard shadows, bright flat colours. */
val AppColors = lightColorScheme(
    primary = Brut.Ink, onPrimary = Brut.Cream,
    primaryContainer = Brut.Yellow, onPrimaryContainer = Brut.Ink,
    secondary = Brut.Ink, onSecondary = Brut.Cream,
    secondaryContainer = Color(0xFFFFE98A), onSecondaryContainer = Brut.Ink,
    tertiary = Color(0xFF1B8A3A), onTertiary = Color.White,
    background = Brut.Cream, onBackground = Brut.Ink, surface = Brut.Cream, onSurface = Brut.Ink,
    surfaceVariant = Color(0xFFF2EBC4), onSurfaceVariant = Color(0xFF3F3C33),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFFFDF0), surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFFFF4B8), surfaceContainerHighest = Color(0xFFFFEE8A),
    error = Color(0xFFD8222F), outline = Brut.Ink, outlineVariant = Color(0xFF8C8872),
)

val AppShapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(12.dp), extraLarge = RoundedCornerShape(12.dp))

val AppType = Typography().let {
    it.copy(
        headlineMedium = it.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        headlineSmall = it.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.4).sp),
        titleLarge = it.titleLarge.copy(fontWeight = FontWeight.ExtraBold), titleMedium = it.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
        titleSmall = it.titleSmall.copy(fontWeight = FontWeight.Bold), labelLarge = it.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
        bodyLarge = it.bodyLarge.copy(fontWeight = FontWeight.Medium), bodyMedium = it.bodyMedium.copy(fontWeight = FontWeight.Medium),
    )
}

/** The one search box used everywhere. */
@Composable
fun SearchField(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier) {
    val focus = LocalFocusManager.current
    TextField(
        value, onChange, modifier.fillMaxWidth().padding(end = 4.dp, bottom = 4.dp).brutal(Brut.White, CircleShape), singleLine = true, shape = CircleShape,
        placeholder = { Text(hint, maxLines = 1) },
        leadingIcon = { Icon(Icons.Default.Search, null) },
        trailingIcon = { if (value.isNotEmpty()) IconButton(onClick = { onChange("") }) { Icon(Icons.Default.Close, "Clear") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

/** Two or three choices side by side; replaces rows of loose chips and radio buttons. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (key, label) ->
            SegmentedButton(key == selected, { onSelect(key) }, SegmentedButtonDefaults.itemShape(i, options.size, RoundedCornerShape(12.dp)), enabled = enabled, icon = {},
                border = BorderStroke(3.dp, Brut.Ink),
                colors = SegmentedButtonDefaults.colors(activeContainerColor = Brut.Yellow, activeContentColor = Brut.Ink, activeBorderColor = Brut.Ink,
                    inactiveContainerColor = Brut.White, inactiveContentColor = Brut.Ink, inactiveBorderColor = Brut.Ink,
                    disabledActiveContainerColor = Brut.Off, disabledInactiveContainerColor = Brut.White, disabledActiveContentColor = Brut.Ink,
                    disabledInactiveContentColor = Color(0xFF777777), disabledActiveBorderColor = Brut.Ink, disabledInactiveBorderColor = Brut.Ink)) {
                Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** What is being worked on, how far it is and how long is left. */
@Composable
fun ProgressCard(title: String, done: Int, total: Int, onStop: (() -> Unit)?, modifier: Modifier = Modifier) {
    val first = remember(total) { done to System.currentTimeMillis() }
    val passed = (System.currentTimeMillis() - first.second) / 1000
    val read = done - first.first
    val left = if (read > 5 && total > done && passed > 3) passed * (total - done) / read else -1L
    Card(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = Brut.Blue)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (total > 0) {
                    val part by animateFloatAsState(done.toFloat() / total, label = "part")
                    CircularProgressIndicator({ part }, Modifier.fillMaxSize(), strokeWidth = 5.dp,
                        color = Brut.Ink, trackColor = Brut.White, strokeCap = StrokeCap.Butt)
                    Text("${100L * done / total}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else CircularProgressIndicator(Modifier.fillMaxSize(), color = Brut.Ink, strokeWidth = 5.dp, strokeCap = StrokeCap.Butt)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title.ifEmpty { "Working" }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                if (total > 0) Text(
                    "$done of $total" + when { left < 0 -> ""; left < 90 -> " · about ${left}s left"; else -> " · about ${(left + 30) / 60} min left" },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (onStop != null) TextButton(onClick = onStop) { Text("Stop") }
        }
    }
}

/** A friendly middle of the screen when there is nothing to list yet. */
@Composable
fun EmptyState(icon: ImageVector, title: String, body: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(end = 5.dp, bottom = 5.dp).size(84.dp).brutal(Brut.Pink, RoundedCornerShape(20.dp), offset = 5.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(38.dp), tint = Brut.Ink)
        }
        Spacer(Modifier.height(18.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, lineHeight = 21.sp)
    }
}

/** A tappable square on the home screen. */
@Composable
fun ActionTile(icon: ImageVector, title: String, note: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val fill = listOf(Brut.Pink, Brut.Blue, Brut.Green, Brut.Yellow, Brut.White)[(title.length * 3 + title.first().code) % 5]
    Card(onClick, modifier.heightIn(min = 148.dp), shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = fill)) {
        Column(Modifier.padding(16.dp)) {
            Box(Modifier.size(44.dp).background(Brut.White, MaterialTheme.shapes.medium).border(3.dp, Brut.Ink, MaterialTheme.shapes.medium), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Brut.Ink)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(3.dp))
            Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
