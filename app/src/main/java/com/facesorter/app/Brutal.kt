package com.facesorter.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/*
 * Neo-brutalist look for the whole app: thick black outlines, hard offset shadows, flat bright colours.
 * The functions below have the same names as Material's, so every screen picks them up without being rewritten
 * (a function in this package wins over the star-imported Material one).
 */
object Brut {
    /** Text and lines on plain surfaces (follows the chosen theme). */
    val Ink get() = Look.text
    /** Dark ink for text on bright fills. */
    val OnFill = Color(0xFF111111)
    val Cream get() = Look.paper
    val White get() = Look.surface
    val Yellow get() = Look.accentColor
    val Pink = Color(0xFFFF6B9D); val Blue = Color(0xFF6BCBFF); val Green = Color(0xFF7CE38B)
    val Off get() = Look.surfaceOff
    val Round = RoundedCornerShape(12.dp)
}

/** Fill, thick outline and a hard shadow. When pressed the box sinks into its shadow. */
fun Modifier.brutal(fill: Color, shape: Shape = Brut.Round, pressed: Boolean = false, offset: Dp = 4.dp, stroke: Dp = 3.dp): Modifier =
    this.offset { val s = if (pressed) (offset * 0.75f).roundToPx() else 0; IntOffset(s, s) }
        .drawBehind {
            val o = (if (pressed) offset * 0.25f else offset).toPx()
            translate(o, o) {
                when (val out = shape.createOutline(size, layoutDirection, this@drawBehind)) {
                    is Outline.Rectangle -> drawRect(Look.shadow, out.rect.topLeft, out.rect.size)
                    is Outline.Rounded -> drawPath(Path().apply { addRoundRect(out.roundRect) }, Look.shadow)
                    is Outline.Generic -> drawPath(out.path, Look.shadow)
                }
            }
        }
        .background(fill, shape)
        .border(stroke, Look.border, shape)

@Composable
private fun Pressable(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, fill: Color, shape: Shape, content: @Composable BoxScope.() -> Unit) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    Box(modifier.padding(end = 4.dp, bottom = 4.dp).brutal(if (enabled) fill else Brut.Off, shape, pressed && enabled)
        .clickable(source, null, enabled, role = Role.Button, onClick = onClick)) {
        CompositionLocalProvider(LocalContentColor provides onFill(fill)) { content() }
    }
}

@Composable
private fun Label(color: Color, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalContentColor provides color) { ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold), content) }

@Composable
private fun ButtonBody(onClick: () -> Unit, modifier: Modifier, enabled: Boolean, fill: Color, content: Color, shape: Shape,
                       padding: PaddingValues, body: @Composable RowScope.() -> Unit) {
    Pressable(onClick, modifier, enabled, fill, shape) {
        Row(Modifier.matchParentSize().padding(padding), Arrangement.Center, Alignment.CenterVertically) {
            Label(if (enabled) content else onFill(Brut.Off).copy(alpha = .55f)) { Row(verticalAlignment = Alignment.CenterVertically, content = body) }
        }
    }
}

private val padding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)

@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Brut.Round, colors: ButtonColors? = null,
           elevation: ButtonElevation? = null, border: BorderStroke? = null, contentPadding: PaddingValues = padding,
           interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    ButtonBody(onClick, modifier.defaultMinSize(minHeight = 46.dp), enabled, colors?.containerColor ?: Brut.Pink, colors?.contentColor ?: Brut.OnFill, shape, contentPadding, content)

@Composable
fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Brut.Round, colors: ButtonColors? = null,
                      elevation: ButtonElevation? = null, border: BorderStroke? = null, contentPadding: PaddingValues = padding,
                      interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    ButtonBody(onClick, modifier.defaultMinSize(minHeight = 46.dp), enabled, colors?.containerColor ?: Brut.Yellow, colors?.contentColor ?: Brut.OnFill, shape, contentPadding, content)

@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Brut.Round, colors: ButtonColors? = null,
                   elevation: ButtonElevation? = null, border: BorderStroke? = null, contentPadding: PaddingValues = padding,
                   interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    ButtonBody(onClick, modifier.defaultMinSize(minHeight = 46.dp), enabled, colors?.containerColor?.takeIf { it != Color.Transparent } ?: Brut.White,
        colors?.contentColor?.takeIf { it != Color.Unspecified } ?: onFill(colors?.containerColor?.takeIf { it != Color.Transparent } ?: Brut.White), shape, contentPadding, content)

@Composable
fun Card(modifier: Modifier = Modifier, shape: Shape = Brut.Round, colors: CardColors? = null, elevation: CardElevation? = null,
         border: BorderStroke? = null, content: @Composable ColumnScope.() -> Unit) {
    val fill = colors?.containerColor ?: Brut.White
    Column(modifier.padding(end = 4.dp, bottom = 4.dp).brutal(fill, shape)) { CompositionLocalProvider(LocalContentColor provides onFill(fill)) { content() } }
}

@Composable
fun Card(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Brut.Round, colors: CardColors? = null,
         elevation: CardElevation? = null, border: BorderStroke? = null, interactionSource: MutableInteractionSource? = null,
         content: @Composable ColumnScope.() -> Unit) =
    Pressable(onClick, modifier, enabled, colors?.containerColor ?: Brut.White, shape) { Column(content = content) }

@Composable
fun Surface(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape = Brut.Round, color: Color = Brut.White,
            contentColor: Color = Color.Unspecified, tonalElevation: Dp = 0.dp, shadowElevation: Dp = 0.dp, border: BorderStroke? = null,
            interactionSource: MutableInteractionSource? = null, content: @Composable () -> Unit) =
    Pressable(onClick, modifier, enabled, if (color == Color.Transparent) Color.Transparent else color, shape) {
        CompositionLocalProvider(LocalContentColor provides (if (contentColor == Color.Unspecified) onFill(color) else contentColor)) { content() }
    }

@Composable
fun AlertDialog(onDismissRequest: () -> Unit, confirmButton: @Composable () -> Unit, modifier: Modifier = Modifier, dismissButton: (@Composable () -> Unit)? = null,
                icon: (@Composable () -> Unit)? = null, title: (@Composable () -> Unit)? = null, text: (@Composable () -> Unit)? = null,
                shape: Shape = Brut.Round, containerColor: Color = Brut.White, iconContentColor: Color = Color.Unspecified, titleContentColor: Color = Color.Unspecified,
                textContentColor: Color = Color.Unspecified, tonalElevation: Dp = 0.dp, properties: DialogProperties = DialogProperties()) {
    Dialog(onDismissRequest, properties) {
        CompositionLocalProvider(LocalContentColor provides onFill(containerColor)) {
        Column(modifier.padding(end = 5.dp, bottom = 5.dp).brutal(containerColor, shape, offset = 5.dp).padding(20.dp)) {
            icon?.invoke()
            title?.let { ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)) { it() }; Spacer(Modifier.height(10.dp)) }
            text?.let { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() }; Spacer(Modifier.height(14.dp)) }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) { dismissButton?.invoke(); confirmButton() }
        }
        }
    }
}

@Composable
private fun Bar(modifier: Modifier, center: Boolean, title: @Composable () -> Unit, navigationIcon: @Composable () -> Unit, actions: @Composable RowScope.() -> Unit) {
    Box(modifier.fillMaxWidth().background(Brut.Yellow).drawBehind {
        drawRect(Look.border, topLeft = androidx.compose.ui.geometry.Offset(0f, size.height - 3.dp.toPx()), size = androidx.compose.ui.geometry.Size(size.width, 3.dp.toPx()))
    }.statusBarsPadding().heightIn(min = 58.dp).padding(bottom = 3.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp).align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            CompositionLocalProvider(LocalContentColor provides Brut.OnFill) { navigationIcon() }
            Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = if (center) Alignment.Center else Alignment.CenterStart) {
                CompositionLocalProvider(LocalContentColor provides Brut.OnFill) { ProvideTextStyle(MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold)) { title() } }
            }
            CompositionLocalProvider(LocalContentColor provides Brut.OnFill) { Row(verticalAlignment = Alignment.CenterVertically, content = actions) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopAppBar(title: @Composable () -> Unit, modifier: Modifier = Modifier, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
              windowInsets: WindowInsets? = null, colors: TopAppBarColors? = null, scrollBehavior: TopAppBarScrollBehavior? = null) =
    Bar(modifier, false, title, navigationIcon, actions)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CenterAlignedTopAppBar(title: @Composable () -> Unit, modifier: Modifier = Modifier, navigationIcon: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
                           windowInsets: WindowInsets? = null, colors: TopAppBarColors? = null, scrollBehavior: TopAppBarScrollBehavior? = null) =
    Bar(modifier, true, title, navigationIcon, actions)

@Composable
fun NavigationBar(modifier: Modifier = Modifier, containerColor: Color = Color.Unspecified, contentColor: Color = Color.Unspecified, tonalElevation: Dp = 0.dp,
                  windowInsets: WindowInsets? = null, content: @Composable RowScope.() -> Unit) {
    when (Look.barStyle) {
        "floating" -> Box(modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 18.dp, vertical = 10.dp)) {
            Row(Modifier.fillMaxWidth().padding(end = 4.dp, bottom = 4.dp).brutal(Brut.Yellow, RoundedCornerShape(30.dp)).padding(horizontal = 6.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.SpaceAround, content = content)
        }
        "minimal" -> Row(modifier.fillMaxWidth().background(Brut.Cream).drawBehind {
            drawRect(Look.border.copy(alpha = .35f), size = androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx()))
        }.navigationBarsPadding().padding(vertical = 2.dp), horizontalArrangement = Arrangement.SpaceAround, content = content)
        else -> Row(modifier.fillMaxWidth().background(Brut.Yellow).drawBehind {
            drawRect(Look.border, size = androidx.compose.ui.geometry.Size(size.width, 3.dp.toPx()))
        }.navigationBarsPadding().padding(top = 3.dp, bottom = 4.dp), horizontalArrangement = Arrangement.SpaceAround, content = content)
    }
}

@Composable
fun RowScope.NavigationBarItem(selected: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                               label: (@Composable () -> Unit)? = null, alwaysShowLabel: Boolean = true, colors: NavigationBarItemColors? = null,
                               interactionSource: MutableInteractionSource? = null) {
    val minimal = Look.barStyle == "minimal"
    val ink = if (minimal) Brut.Ink else Brut.OnFill
    val pill by androidx.compose.animation.animateColorAsState(if (selected) (if (minimal) Brut.Yellow else Brut.OnFill) else Color.Transparent, label = "pill")
    val iconTint = if (selected) (if (minimal) Brut.OnFill else Brut.Yellow) else ink
    Column(modifier.weight(1f).clickable(remember { MutableInteractionSource() }, null, enabled = enabled, role = Role.Tab, onClick = onClick).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.background(pill, RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 3.dp)) {
            CompositionLocalProvider(LocalContentColor provides iconTint) { icon() }
        }
        if (Look.labels) label?.let { CompositionLocalProvider(LocalContentColor provides ink) { ProvideTextStyle(MaterialTheme.typography.labelSmall.copy(fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold)) { it() } } }
    }
}
