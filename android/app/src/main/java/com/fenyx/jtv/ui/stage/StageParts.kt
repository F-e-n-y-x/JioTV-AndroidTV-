package com.fenyx.jtv.ui.stage

import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.closeOnOutsideTap
import com.fenyx.jtv.ui.components.keepTapsInside
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.TvTabs
import com.fenyx.jtv.ui.main.ignoreHeldOk

// The parts every page is built from. One of each: a page frame, a panel, a row, a text field.
// Pictures and text fields show focus as a white ring; everything else as a solid white fill.

/** The app's only corner sizes. Words you press (tabs, buttons) are fully round. */
internal object StageShape {
    val Picture = RoundedCornerShape(8.dp)
    val Row = RoundedCornerShape(12.dp)
    val Sheet = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val Round = CircleShape
}

/** A row's text padding. Rows hang this far outside the margin ([hang]) so their text lines up with it. */
internal val RowInset = 14.dp

/** Width of the left column on wide pages (sections, titles, sign-in text). */
internal val SideColumn = 272.dp

/** Page margin left and right. */
internal val pageGutter: Dp
    @Composable get() = when (Jtv.form) { FormFactor.Tv -> 48.dp; FormFactor.Tablet -> 28.dp; else -> if (Jtv.isPhoneLandscape) 24.dp else 16.dp }

/** Wide enough for two columns (TV, tablet, phone held sideways). */
internal val isWideForm: Boolean @Composable get() = !Jtv.isPhonePortrait

/** Lets a list of rows stick out [by] on both sides, so the text inside lines up with the page. */
internal fun Modifier.hang(by: Dp = RowInset): Modifier = layout { m, k ->
    val h = by.roundToPx()
    val p = m.measure(k.copy(minWidth = k.maxWidth + h * 2, maxWidth = k.maxWidth + h * 2))
    layout(k.maxWidth, p.height) { p.place(-h, 0) }
}

/** Rows fade out at a scrolling list's top and bottom instead of being cut through. */
internal fun Modifier.fadeEdges(top: Dp = 0.dp, bottom: Dp = 28.dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val t = top.toPx(); val b = bottom.toPx()
        if (t > 0) drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = t), size = Size(size.width, t), blendMode = BlendMode.DstIn)
        if (b > 0) drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), startY = size.height - b, endY = size.height),
            topLeft = Offset(0f, size.height - b), size = Size(size.width, b), blendMode = BlendMode.DstIn)
    }

/** The page: plain black (light theme: off-white) everywhere. Colour comes from the pictures only. */
@Composable
internal fun Modifier.stageGround(): Modifier = background(Jtv.colors.bg)

/** A panel, sheet or bar lying on the page. */
@Composable
internal fun Modifier.stagePlate(): Modifier = background(Jtv.colors.panel)

// ───────────────────────── Page ─────────────────────────

/**
 * The frame of Search, Settings and their pages: the ground, the page margins, then the sections and the clock
 * (TV) or the page's [title] (phone, tablet; [onBack] adds the arrow).
 */
@Composable
internal fun StagePage(
    modifier: Modifier, tab: PhoneTab, onTab: ((PhoneTab) -> Unit)?, title: String, onBack: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val tv = Jtv.isTv
    Column(modifier.fillMaxSize().stageGround().padding(horizontal = pageGutter).padding(top = if (tv) 27.dp else 8.dp)) {
        if (tv) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onTab != null) TvTabs(tab, onTab)
            Spacer(Modifier.weight(1f))
            StageClock(rememberMinuteClock(), onArt = false)
        } else StageTitle(title, onBack)
        Spacer(Modifier.height(if (tv) 18.dp else 4.dp))
        content()
    }
}

/** Phone and tablet page title, with the way back in front of it on second-level pages. */
@Composable
internal fun StageTitle(title: String, onBack: (() -> Unit)? = null) {
    val c = Jtv.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            val back = stringResource(R.string.common_back)
            JtvClickable(onBack, Modifier.offset(x = (-12).dp).size(48.dp).semantics { contentDescription = back }, shape = StageShape.Round) { focused ->
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = if (focused) c.invTx else c.tx,
                    modifier = Modifier.align(Alignment.Center).size(24.dp))
            }
        }
        // The arrow lines up with the page margin, and the title keeps clear of its touch area.
        Text(title, Modifier.offset(x = if (onBack != null) (-4).dp else 0.dp), style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Title and a line or two of explanation: the left column of a two-column page, the top of a narrow one. */
@Composable
internal fun StageIntro(title: String?, text: String?, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    Column(modifier) {
        if (title != null) {
            Text(title, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
        }
        if (text != null) Text(text, style = textStyle(15.sp), color = c.t2)
    }
}

/** A second-level settings page: what it does on the left (above, on a phone), its rows on the right. */
@Composable
internal fun StageSubPage(
    modifier: Modifier, title: String, intro: String?, onTab: ((PhoneTab) -> Unit)?, onBack: () -> Unit,
    side: @Composable ColumnScope.() -> Unit = {},
    rows: @Composable (Modifier) -> Unit,
) {
    StagePage(modifier, PhoneTab.Settings, onTab, title, onBack) {
        if (isWideForm) Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(SideColumn).padding(end = 40.dp)) {
                StageIntro(title.takeIf { Jtv.isTv }, intro)
                side()
            }
            rows(Modifier.weight(1f).fillMaxHeight())
        } else {
            StageIntro(null, intro)
            side()
            Spacer(Modifier.height(8.dp))
            rows(Modifier.fillMaxWidth().weight(1f))
        }
    }
}

/** Heading of a group of rows or cards. */
@Composable
internal fun StageHeading(text: String, modifier: Modifier = Modifier) {
    Text(text, style = textStyle(17.sp, FontWeight.Bold), color = Jtv.colors.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(top = 18.dp, bottom = 8.dp))
}

// ───────────────────────── Row ─────────────────────────

/** One line you can press: label, an optional explanation under it, its value (or a tick) on the right. */
@Composable
internal fun StageLine(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    value: String = "", hint: String? = null, current: Boolean = false, destructive: Boolean = false,
    icon: ImageVector? = null,
    /** On or off: draws a switch. */
    on: Boolean? = null,
    /** Opens a list or a page: an arrow after the value. */
    more: Boolean = false,
    leading: (@Composable () -> Unit)? = null, onLongClick: (() -> Unit)? = null,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick, onLongClick = onLongClick, shape = StageShape.Row,
        modifier = modifier.fillMaxWidth().heightIn(min = if (Jtv.isTv) 50.dp else 60.dp).semantics {
            if (current) selected = true
            if (on != null) { role = Role.Switch; toggleableState = ToggleableState(on) }
        },
    ) { focused ->
        val fg = if (focused) c.invTx else c.tx
        val fg2 = if (focused) c.invTx.copy(alpha = 0.72f) else c.t2
        Row(Modifier.fillMaxWidth().align(Alignment.CenterStart).padding(horizontal = RowInset, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = if (destructive && !focused) c.error else fg2, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(18.dp))
            }
            if (leading != null) { leading(); Spacer(Modifier.width(14.dp)) }
            Column(Modifier.weight(1f)) {
                Text(label, style = textStyle(17.sp, FontWeight.Medium), color = if (destructive && !focused) c.error else fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (!hint.isNullOrBlank()) Text(hint, style = textStyle(14.sp), color = fg2, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (value.isNotEmpty()) Text(value, style = textStyle(15.sp), color = fg2, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 16.dp).widthIn(max = 200.dp))
            if (on != null) StageSwitch(on, focused, Modifier.padding(start = 16.dp))
            if (more) Icon(StageIcons.ChevronRight, contentDescription = null, tint = fg2, modifier = Modifier.padding(start = 6.dp).size(22.dp))
            if (current) Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.settings_selected), tint = if (focused) c.invTx else c.acc,
                modifier = Modifier.padding(start = 14.dp).size(20.dp))
        }
    }
}

/** On: a filled track. Off: an outline. Never by colour alone, and it turns dark on a focused (white) row. */
@Composable
internal fun StageSwitch(on: Boolean, focused: Boolean, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val ink = if (focused) c.invTx else if (on) c.tx else c.t3
    val under = if (focused) c.inv else c.bg
    Box(
        modifier.size(42.dp, 24.dp).then(if (on) Modifier.background(ink, StageShape.Round) else Modifier.border(2.dp, ink, StageShape.Round)).padding(horizontal = if (on) 3.dp else 5.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) { Box(Modifier.size(if (on) 18.dp else 14.dp).background(if (on) under else ink, StageShape.Round)) }
}

/** A section in the left column: white fill under focus, a quiet one while its rows are being used. */
@Composable
internal fun SectionTab(label: String, current: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, count: Int? = null, icon: ImageVector? = null) {
    val c = Jtv.colors
    JtvClickable(onClick, modifier.fillMaxWidth().heightIn(min = if (Jtv.isTv) 46.dp else 54.dp).semantics { selected = current },
        shape = StageShape.Row, container = if (current) c.s2 else Color.Transparent) { focused ->
        val fg = if (focused) c.invTx else if (current) c.tx else c.t2
        Row(Modifier.fillMaxWidth().align(Alignment.CenterStart).padding(horizontal = RowInset), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(14.dp))
            }
            Text(label, style = textStyle(17.sp, if (current) FontWeight.Bold else FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = fg, modifier = Modifier.weight(1f))
            if (count != null) Text(count.toString(), style = textStyle(14.sp).copy(fontFeatureSettings = "tnum"), color = fg.copy(alpha = 0.7f), maxLines = 1)
        }
    }
}

// ───────────────────────── First start ─────────────────────────

/**
 * First-start pages (which device, how to sign in, server, phone number): what is asked on the left, the
 * answers on the right; one under the other on a phone. [top] keeps fields clear of a TV's keyboard.
 */
@Composable
internal fun StageEntry(
    title: String, text: String?, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, top: Boolean = false,
    side: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit,
) {
    val c = Jtv.colors
    val scroll = rememberScrollState()
    val heading: @Composable ColumnScope.() -> Unit = {
        Text(title, style = textStyle(30.sp, FontWeight.Bold).copy(lineHeight = 34.sp), color = c.tx)
        if (text != null) Text(text, style = textStyle(17.sp), color = c.t2, modifier = Modifier.padding(top = 8.dp))
        side()
    }
    // The ground is painted first: the page keeps its colour behind the system bars and the keyboard.
    Box(Modifier.fillMaxSize().stageGround()) {
        if (isWideForm) Row(
            modifier.fillMaxSize().padding(horizontal = pageGutter, vertical = 27.dp),
            verticalAlignment = if (top) Alignment.Top else Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(0.42f).padding(end = 48.dp), content = heading)
            Column(Modifier.weight(0.58f).verticalScroll(scroll).padding(horizontal = RowInset), content = content)
        } else Column(modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = pageGutter, vertical = 16.dp)) {
            if (onBack != null) StageTitle("", onBack)
            heading()
            Spacer(Modifier.height(20.dp))
            content()
        }
    }
}

// ───────────────────────── Panel ─────────────────────────

/**
 * The app's one pop-up: a panel along the right edge (TV, tablet, phone held sideways) or a sheet from the
 * bottom (phone). [title] and [text] on top, then rows or buttons.
 */
@Composable
internal fun StagePanel(
    onDismiss: () -> Unit, title: String, text: String? = null, header: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val wide = isWideForm
        val enter = remember { Animatable(0f) }
        LaunchedEffect(Unit) { enter.animateTo(1f, tween(160)) }
        Box(
            Modifier.fillMaxSize().ignoreHeldOk()
                .drawBehind { drawRect(Color.Black.copy(alpha = 0.5f * enter.value)) }
                .then(if (Jtv.isTv) Modifier else Modifier.closeOnOutsideTap(onDismiss)),
        ) {
            val slide = Modifier.graphicsLayer {
                val off = (1f - enter.value) * 48.dp.toPx()
                if (wide) translationX = off else translationY = off
                alpha = enter.value
            }
            Column(
                (if (wide) slide.align(Alignment.CenterEnd).fillMaxHeight().width(PanelWidth)
                else slide.align(Alignment.BottomCenter).fillMaxWidth().imePadding()
                    .heightIn(max = LocalConfiguration.current.screenHeightDp.dp * 0.86f).clip(StageShape.Sheet))
                    .then(if (Jtv.isTv) Modifier else Modifier.keepTapsInside())
                    .stagePlate()
                    .then(if (wide) Modifier.imePadding() else Modifier.navigationBarsPadding())
                    .verticalScroll(rememberScrollState())
                    .panelPadding(),
            ) {
                PanelTitle(title, text, header)
                content()
            }
        }
    }
}

/** Panel width at the right edge, its screen margin included. */
internal val PanelWidth = 420.dp

@Composable
internal fun Modifier.panelPadding(): Modifier =
    if (Jtv.isTv) padding(start = 32.dp, end = 48.dp, top = 27.dp, bottom = 27.dp) else padding(horizontal = 24.dp, vertical = 22.dp)

@Composable
internal fun PanelTitle(title: String, text: String? = null, header: (@Composable () -> Unit)? = null) {
    val c = Jtv.colors
    if (header != null) { header(); Spacer(Modifier.height(10.dp)) }
    Text(title, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 3, overflow = TextOverflow.Ellipsis)
    if (!text.isNullOrBlank()) Text(text, style = textStyle(15.sp), color = c.t2, modifier = Modifier.padding(top = 4.dp))
    Spacer(Modifier.height(14.dp))
}

/** A panel's buttons, one under the other, all as wide as the panel. The action comes first, Cancel last. */
@Composable
internal fun PanelButtons(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** Remote focus lands on [r] once the panel (or the step named by [key]) is on screen. */
@Composable
internal fun FocusOnShow(r: FocusRequester, key: Any? = Unit) {
    val tv = Jtv.isTv
    LaunchedEffect(key) { if (tv) { withFrameNanos { }; runCatching { r.requestFocus() } } }
}

// ───────────────────────── Text field ─────────────────────────

/** The app's one text field. Focus opens the keyboard; [modifier] sits on the input itself (focus requester). */
@Composable
internal fun StageField(
    value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier,
    label: String? = null, placeholder: String = "", password: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default, actions: KeyboardActions = KeyboardActions.Default,
    style: TextStyle = textStyle(18.sp), openKeyboard: Boolean = true, onFocus: (Boolean) -> Unit = {},
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val c = Jtv.colors
    var focused by remember { mutableStateOf(false) }
    val ime = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current
    Column(Modifier.fillMaxWidth()) {
        if (label != null) Text(label, style = textStyle(14.sp, FontWeight.Medium), color = c.t2, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 6.dp))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).background(c.s1, StageShape.Row)
                .border(2.dp, if (focused) c.tx else Color.Transparent, StageShape.Row).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            leading?.invoke(this)
            BasicTextField(
                value = value, onValueChange = onChange, singleLine = true,
                textStyle = style.copy(color = c.tx), cursorBrush = SolidColor(c.tx),
                visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                keyboardOptions = keyboard, keyboardActions = actions,
                // One line: Up and Down leave it (the text field itself would only move the cursor).
                modifier = modifier.weight(1f).onPreviewKeyEvent { e ->
                    val to = when (e.key) { Key.DirectionUp -> FocusDirection.Up; Key.DirectionDown -> FocusDirection.Down; else -> return@onPreviewKeyEvent false }
                    if (e.type == KeyEventType.KeyDown) focus.moveFocus(to)
                    true
                }.onFocusChanged { st ->
                    if (st.isFocused == focused) return@onFocusChanged
                    focused = st.isFocused
                    onFocus(focused)
                    if (focused && openKeyboard) {
                        // Some TV boxes ignore Compose's own request: ask the system's keyboard service too.
                        ime?.show()
                        runCatching {
                            (view.context.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)
                                ?.showSoftInput(view, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
                        }
                    }
                },
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Text(placeholder, style = textStyle(18.sp), color = c.t3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        inner()
                    }
                },
            )
        }
    }
}

/** Words to pick one of, side by side (playlist type, search scope). */
@Composable
internal fun <T> StageChoice(options: List<Pair<T, String>>, current: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.hang(TabInset), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        options.forEach { (v, label) -> WordTab(label, v == current, { if (v != current) onSelect(v) }) }
    }
}

/** The focus handle of the row called [key]; made the first time it is asked for. */
internal fun <K> MutableMap<K, FocusRequester>.focusFor(key: K): FocusRequester = getOrPut(key) { FocusRequester() }
