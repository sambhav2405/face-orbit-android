package com.facesorter.app

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.selection.selectable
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

/* The colours come from Look.kt (theme + accent chosen by the person). */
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

/** One line that shrinks until the whole of it fits; a word is never cut. */
@Composable
fun FitText(text: String, modifier: Modifier = Modifier, color: Color = Color.Unspecified, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelLarge) {
    var shrink by remember(text) { androidx.compose.runtime.mutableFloatStateOf(1f) }
    Text(text, modifier, color = color, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
        style = style.copy(fontSize = style.fontSize * shrink, letterSpacing = 0.sp),
        onTextLayout = { if (it.hasVisualOverflow && shrink > 0.55f) shrink *= 0.92f })
}

/** A few choices side by side; longer words get more room. */
@Composable
fun <T> Segmented(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.fillMaxWidth().height(48.dp).border(3.dp, Look.border, shape).clip(shape)) {
        options.forEachIndexed { i, (key, label) ->
            val on = key == selected
            if (i > 0) Box(Modifier.width(3.dp).fillMaxHeight().background(Look.border))
            Box(Modifier.weight(label.length + 5f).fillMaxHeight()
                .background(if (on) (if (enabled) Brut.Yellow else Brut.Off) else Brut.White)
                .selectable(on, enabled = enabled, role = Role.RadioButton) { onSelect(key) }.padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center) {
                FitText(label, color = if (on) Brut.OnFill else if (enabled) Brut.Ink else Color(0xFF777777))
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
                        color = Brut.OnFill, trackColor = Color.White, strokeCap = StrokeCap.Butt)
                    Text("${100L * done / total}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                } else CircularProgressIndicator(Modifier.fillMaxSize(), color = Brut.OnFill, strokeWidth = 5.dp, strokeCap = StrokeCap.Butt)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title.ifEmpty { "Working" }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                if (total > 0) Text(
                    "$done of $total" + when { left < 0 -> ""; left < 90 -> " · about ${left}s left"; else -> " · about ${(left + 30) / 60} min left" },
                    style = MaterialTheme.typography.bodySmall)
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
            Icon(icon, null, Modifier.size(38.dp), tint = Brut.OnFill)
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
    val fill = listOf(Brut.Pink, Brut.Blue, Brut.Green, Brut.Yellow, Brut.Pink)[(title.length * 3 + title.first().code) % 5]
    Card(onClick, modifier.heightIn(min = 124.dp), shape = MaterialTheme.shapes.large, colors = CardDefaults.cardColors(containerColor = fill)) {
        Column(Modifier.padding(16.dp)) {
            Box(Modifier.size(44.dp).background(Color.White, MaterialTheme.shapes.medium).border(3.dp, Brut.OnFill, MaterialTheme.shapes.medium), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = Brut.OnFill)
            }
            Spacer(Modifier.height(14.dp))
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (note.isNotEmpty()) { Spacer(Modifier.height(3.dp)); Text(note, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Height of the phone's own navigation bar. Read it BEFORE opening a Dialog: inside one, Android reports nothing. */
@Composable
fun phoneBarHeight(): androidx.compose.ui.unit.Dp = maxOf(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding(), 48.dp)   // never less than a 3-button bar
