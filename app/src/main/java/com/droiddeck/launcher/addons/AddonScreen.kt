package com.droiddeck.launcher.addons

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import coil.compose.AsyncImage
import com.droiddeck.addons.ui.ScreenParser
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import com.droiddeck.launcher.ui.ArtCard
import com.droiddeck.launcher.ui.BackLink
import com.droiddeck.launcher.ui.HeaderIconButton
import com.droiddeck.launcher.ui.StepAsk
import com.droiddeck.launcher.ui.StepChoice
import com.droiddeck.launcher.ui.StepList
import com.droiddeck.launcher.ui.StepSide
import com.droiddeck.launcher.ui.StepTitle
import com.droiddeck.launcher.ui.Steps
import com.droiddeck.launcher.ui.CheckRow
import com.droiddeck.launcher.ui.CheckState
import com.droiddeck.launcher.ui.ReadinessCard
import com.droiddeck.launcher.ui.SettingsGroup
import com.droiddeck.launcher.ui.SmallIconButton
import com.droiddeck.launcher.ui.ChipTone
import com.droiddeck.launcher.ui.LevelCells
import com.droiddeck.launcher.ui.LibraryDisplay
import com.droiddeck.launcher.ui.StateChip
import com.droiddeck.launcher.ui.TabChip
import com.droiddeck.launcher.ui.controllerConfirm
import com.droiddeck.launcher.ui.glideBorder
import com.droiddeck.launcher.ui.headingUppercase
import com.droiddeck.launcher.ui.rememberHot
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droiddeck.addons.runtime.AddonInstance
import com.droiddeck.addons.ui.Node
import com.droiddeck.addons.ui.Prop
import com.droiddeck.addons.ui.Scope
import com.droiddeck.addons.ui.Values
import com.droiddeck.launcher.R
import com.droiddeck.launcher.ui.LocalPalette
import com.droiddeck.launcher.ui.Note
import com.droiddeck.launcher.ui.PageHeader
import com.droiddeck.launcher.ui.PrimaryButton
import com.droiddeck.launcher.ui.SecondaryButton
import com.droiddeck.launcher.ui.SettingsRow
import com.droiddeck.launcher.ui.Shape12
import com.droiddeck.launcher.ui.ToggleSwitch
import com.droiddeck.launcher.ui.ValueSlider
import com.droiddeck.launcher.ui.focusGlide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Draws [screen] of an add-on with the launcher's own components. Values come from the add-on's state and settings, so
 * a change in either redraws the page; inputs write back through their bindings and actions run on the add-on's thread.
 * [embedded] pages, such as one in Settings, neither scroll nor show a title.
 */
@Composable
internal fun AddonPage(inst: AddonInstance, screen: String, params: Map<String, Any?>, route: String, modifier: Modifier, embedded: Boolean = false) {
    DisposableEffect(inst, route) {
        inst.current = route
        onDispose { if (inst.current == route) inst.current = null }
    }
    val parsed = remember(inst, screen) { inst.screen(screen) }
    val s = parsed.getOrNull()
    if (s == null) {
        Column(modifier) { Note(stringResource(R.string.addons_screen_error, parsed.exceptionOrNull()?.message.orEmpty())) }
        return
    }
    val r = remember(inst, route, params) { Renderer(inst, route, params) }
    LaunchedEffect(inst, route) { r.act(s.root, "onOpen", inst.scope(params)) }
    BoxWithConstraints(modifier) {
        val page = remember(maxWidth) { mapOf("width" to maxWidth.value.toLong(), "narrow" to (maxWidth < NARROW_PAGE)) }
        CompositionLocalProvider(LocalPage provides page) {
            val scope = inst.scope(params, screen = page)
            val root = s.root
            val scroll = !embedded && root.prop<Prop.Value>("scroll")?.let { Values.truthy(r.eval(it, scope)) } != false
            val spacing = root.prop<Prop.Num>("spacing")?.value?.dp ?: 12.dp
            Column(
                (if (embedded) Modifier.fillMaxWidth() else Modifier.fillMaxSize())
                    .then(if (scroll) Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp) else Modifier),
                verticalArrangement = Arrangement.spacedBy(spacing),
            ) {
                val entry = if (embedded) null else inst.entry(route)
                if (entry != null) {
                    val target = entry.parent ?: inst.manifest.navigation.firstOrNull()?.id
                    val home = inst.manifest.navigation.firstOrNull { it.id == target }?.let { inst.resolve(it.title) }
                    BackLink(home ?: stringResource(R.string.common_back)) { AddonManager.back(inst.id) }
                }
                if (!embedded) root.prop<Prop.Text>("title")?.let { PageHeader(r.text(it, scope)) }
                with(r) { ColumnChildren(root, scope, lazy = !scroll && !embedded) }
            }
        }
    }
    inst.dialog?.let { d ->
        AlertDialog(
            onDismissRequest = { inst.answer(false) },
            title = { Text(d.title) },
            text = { Text(d.text) },
            confirmButton = { TextButton({ inst.answer(true) }, Modifier.focusGlide(CircleShape)) { Text(d.confirm) } },
            dismissButton = d.dismiss?.let { label -> { TextButton({ inst.answer(false) }, Modifier.focusGlide(CircleShape)) { Text(label) } } },
        )
    }
}

/** The `screen` root of the page being drawn: its width in dp and whether it is [NARROW_PAGE]. */
private val LocalPage = staticCompositionLocalOf<Map<String, Any?>?> { null }

/** Below this width the launcher's own pages stack their headers, as the game page does. */
private val NARROW_PAGE = 640.dp

/** Shown for a route of an add-on screen that is no longer remembered, as after a restart. */
@Composable
internal fun AddonGone(modifier: Modifier) {
    Column(modifier) { Note(stringResource(R.string.addons_screen_gone)) }
}

private class Renderer(val inst: AddonInstance, val route: String, val params: Map<String, Any?>) {
    fun eval(p: Prop.Value?, scope: Scope): Any? = p?.let { runCatching { it.eval(scope) }.getOrNull() }

    fun text(p: Prop?, scope: Scope): String = (p as? Prop.Text)?.let { runCatching { inst.text(it, scope) }.getOrDefault("") } ?: ""

    fun num(n: Node, name: String): Double? = n.prop<Prop.Num>(name)?.value

    fun choice(n: Node, name: String): String? = n.prop<Prop.Choice>(name)?.value

    fun act(n: Node, name: String, scope: Scope, extra: Map<String, Any?> = emptyMap()) {
        n.prop<Prop.Act>(name)?.let { inst.perform(it.action, scope, extra, route) }
    }

    fun enabled(n: Node, scope: Scope) = n.prop<Prop.Value>("enabled")?.let { Values.truthy(eval(it, scope)) } ?: true

    fun visible(n: Node, scope: Scope) = n.prop<Prop.Value>("visible")?.let { Values.truthy(eval(it, scope)) } ?: true

    fun common(n: Node): Modifier {
        var m: Modifier = n.id?.let { Modifier.testTag("addon-${inst.id}-$it") } ?: Modifier
        when (choice(n, "width")) { "fill" -> m = m.fillMaxWidth(); "wrap" -> m = m.wrapContentWidth() }
        when (choice(n, "height")) { "fill" -> m = m.fillMaxHeight(); "wrap" -> m = m.wrapContentHeight() }
        n.prop<Prop.Padding>("padding")?.let { p -> m = m.padding(start = p.start.dp, top = p.top.dp, end = p.end.dp, bottom = p.bottom.dp) }
        return m
    }

    fun vertical(n: Node): Arrangement.Vertical {
        val gap = (num(n, "spacing") ?: 8.0).dp
        return when (choice(n, "arrangement")) {
            "center" -> Arrangement.spacedBy(gap, Alignment.CenterVertically)
            "end" -> Arrangement.spacedBy(gap, Alignment.Bottom)
            "spaceBetween" -> Arrangement.SpaceBetween
            "spaceAround" -> Arrangement.SpaceAround
            else -> Arrangement.spacedBy(gap)
        }
    }

    fun horizontal(n: Node): Arrangement.Horizontal {
        val gap = (num(n, "spacing") ?: 8.0).dp
        return when (choice(n, "arrangement")) {
            "center" -> Arrangement.spacedBy(gap, Alignment.CenterHorizontally)
            "end" -> Arrangement.spacedBy(gap, Alignment.End)
            "spaceBetween" -> Arrangement.SpaceBetween
            "spaceAround" -> Arrangement.SpaceAround
            else -> Arrangement.spacedBy(gap)
        }
    }

    @Composable
    fun ColumnScope.ColumnChildren(n: Node, scope: Scope, lazy: Boolean) {
        for (c in n.children) {
            var m: Modifier = Modifier
            val weight = num(c, "weight")?.toFloat()?.takeIf { it > 0f } ?: if (lazy && c.type in ScreenParser.LISTS) 1f else null
            if (weight != null) m = m.weight(weight)
            when (choice(c, "align")) { "center" -> m = m.align(Alignment.CenterHorizontally); "end" -> m = m.align(Alignment.End); "start" -> m = m.align(Alignment.Start) }
            Draw(c, scope, m, lazy)
        }
    }

    @Composable
    fun RowScope.RowChildren(n: Node, scope: Scope) {
        for (c in n.children) {
            var m: Modifier = Modifier
            num(c, "weight")?.toFloat()?.takeIf { it > 0f }?.let { m = m.weight(it) }
            when (choice(c, "align")) { "start" -> m = m.align(Alignment.Top); "end" -> m = m.align(Alignment.Bottom); "center" -> m = m.align(Alignment.CenterVertically) }
            Draw(c, scope, m, lazy = false)
        }
    }

    @Composable
    fun Draw(n: Node, scope: Scope, outer: Modifier, lazy: Boolean) {
        if (!visible(n, scope)) return
        val m = outer.then(common(n))
        val colors = MaterialTheme.colorScheme
        val pal = LocalPalette.current
        fun color(style: String?, default: Color): Color = when (style) {
            "primary", "accent" -> pal.signal
            "muted", "secondary" -> colors.onSurfaceVariant
            "error" -> pal.error
            "ok" -> pal.good
            "warn" -> pal.warning
            else -> default
        }
        when (n.type) {
            "Column" -> Column(m, verticalArrangement = vertical(n)) { ColumnChildren(n, scope, lazy) }
            "Row" -> {
                val scrolls = n.prop<Prop.Value>("scroll")?.let { Values.truthy(eval(it, scope)) } == true
                Row(
                    m.then(if (scrolls) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                    horizontalArrangement = horizontal(n), verticalAlignment = Alignment.CenterVertically,
                ) { RowChildren(n, scope) }
            }
            "Chip" -> {
                val label = text(n.props["text"], scope)
                if (n.prop<Prop.Act>("onClick") != null) {
                    val on = enabled(n, scope)
                    TabChip(label, Values.truthy(eval(n.props["selected"] as? Prop.Value, scope)), m) { if (on) act(n, "onClick", scope) }
                } else Box(m) {
                    when (val t = tone(Values.text(eval(n.props["tone"] as? Prop.Value, scope)))) {
                        ChipTone.OK, ChipTone.PLAIN -> com.droiddeck.launcher.ui.Chip(label, ok = t == ChipTone.OK)
                        else -> StateChip(label, t, small = true)
                    }
                }
            }
            "Tile" -> Tile(n, scope, m)
            "Header" -> Box(m) {
                val b = n.prop<Prop.Binding>("query")!!
                val title = text(n.props["title"], scope)
                val count = text(n.props["count"], scope)
                val colors = MaterialTheme.colorScheme
                val narrow = com.droiddeck.launcher.ui.LocalNarrowPane.current
                com.droiddeck.launcher.ui.ModeHeader(
                    title, inst.read(b)?.let(Values::text).orEmpty(),
                    { v -> inst.write(b, v); act(n, "onQuery", scope, mapOf("value" to v)) },
                    placeholder = text(n.props["placeholder"], scope), inlineWhenStacked = true,
                    lead = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(end = 4.dp)) {
                            Text(title, fontSize = if (narrow) 20.sp else 24.sp, fontWeight = FontWeight.Bold, color = colors.onBackground, maxLines = 1)
                            if (count.isNotEmpty()) Text(count, fontSize = 13.sp, color = colors.onSurfaceVariant, maxLines = 1)
                        }
                    },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RowChildren(n, scope)
                        if (n.prop<Prop.Value>("display")?.let { Values.truthy(eval(it, scope)) } == true) com.droiddeck.launcher.ui.DisplayButton()
                    }
                }
            }
            "Group" -> Box(m) {
                SettingsGroup(text(n.props["title"], scope), detail = text(n.props["detail"], scope).ifEmpty { null }, tag = n.id?.let { "addon-${inst.id}-$it" }) {
                    ColumnChildren(n, scope, lazy = false)
                }
            }
            "Setting" -> Box(m) {
                SettingsRow(
                    text(n.props["title"], scope), text(n.props["summary"], scope).ifEmpty { null },
                    stacked = n.prop<Prop.Value>("stacked")?.let { Values.truthy(eval(it, scope)) } == true,
                ) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { RowChildren(n, scope) } }
            }
            "Check" -> Box(m) {
                val state = when (Values.text(eval(n.props["state"] as? Prop.Value, scope))) { "ok" -> CheckState.OK; "busy" -> CheckState.BUSY; else -> CheckState.WARN }
                CheckRow(
                    state, text(n.props["title"], scope), text(n.props["detail"], scope).ifEmpty { null },
                    divider = n.prop<Prop.Value>("divider")?.let { Values.truthy(eval(it, scope)) } ?: true, detailLines = 3,
                    action = if (n.children.isEmpty()) null else { { Row(verticalAlignment = Alignment.CenterVertically) { RowChildren(n, scope) } } },
                )
            }
            "Readiness" -> Box(m) {
                val b = n.prop<Prop.Binding>("open")!!
                val passing = Values.number(eval(n.props["passing"] as? Prop.Value, scope))?.toInt() ?: 0
                val total = Values.number(eval(n.props["total"] as? Prop.Value, scope))?.toInt() ?: 0
                ReadinessCard(
                    passing, total, text(n.props["line"], scope), open = Values.truthy(inst.read(b)), onDetails = { inst.write(b, !Values.truthy(inst.read(b))) },
                    title = text(n.props["title"], scope).ifEmpty { null },
                    ready = n.prop<Prop.Value>("ready")?.let { Values.truthy(eval(it, scope)) } ?: (passing == total),
                ) { Column { ColumnChildren(n, scope, lazy = false) } }
            }
            "Choice" -> ChoiceRow(n, scope, m)
            "Box" -> Box(m, contentAlignment = box(choice(n, "contentAlign"))) {
                for (c in n.children) Draw(c, scope, choice(c, "align")?.let { Modifier.align(box(it)) } ?: Modifier, lazy = false)
            }
            "Card" -> {
                val clickable = n.prop<Prop.Act>("onClick") != null
                Column(
                    m.fillMaxWidth().clip(Shape12).background(colors.surface).border(1.dp, pal.line2, Shape12)
                        .then(if (clickable) Modifier.focusGlide().clickable { act(n, "onClick", scope) } else Modifier)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy((num(n, "spacing") ?: 8.0).dp),
                ) { ColumnChildren(n, scope, lazy = false) }
            }
            "Text" -> {
                val style = choice(n, "style")
                val (size, weight) = when (style) {
                    "headline" -> 24.sp to FontWeight.Bold
                    "title" -> 18.sp to FontWeight.SemiBold
                    "label" -> 13.sp to FontWeight.Medium
                    "caption" -> 12.sp to FontWeight.Normal
                    else -> 14.sp to FontWeight.Normal
                }
                Text(
                    text(n.props["text"], scope), m, fontSize = size, fontWeight = weight,
                    color = color(choice(n, "color"), if (style == "caption") colors.onSurfaceVariant else colors.onBackground),
                    maxLines = num(n, "maxLines")?.toInt()?.coerceAtLeast(1) ?: Int.MAX_VALUE, overflow = TextOverflow.Ellipsis,
                )
            }
            "Button" -> {
                val label = text(n.props["text"], scope)
                val on = enabled(n, scope)
                val icon = n.prop<Prop.Text>("icon")?.let { AddonIcons.resolve(text(it, scope)) { p -> inst.text(p) } }
                when (choice(n, "style")) {
                    "primary" -> PrimaryButton(label, enabled = on, modifier = m, icon = icon) { act(n, "onClick", scope) }
                    "text" -> TextButton({ act(n, "onClick", scope) }, m.focusGlide(CircleShape), enabled = on) { Text(label) }
                    "compact" -> SecondaryButton(label, enabled = on, compact = true, modifier = m) { act(n, "onClick", scope) }
                    else -> SecondaryButton(label, enabled = on, modifier = m) { act(n, "onClick", scope) }
                }
            }
            "Icon" -> Icon(
                AddonIcons.resolve(text(n.props["name"], scope)) { p -> inst.text(p) }, text(n.props["description"], scope).ifEmpty { null },
                m.size((num(n, "size") ?: 24.0).dp), tint = color(choice(n, "color"), colors.onBackground),
            )
            "Image" -> {
                val src = Values.text(eval(n.props["src"] as? Prop.Value, scope))
                val size = num(n, "size")
                val framed = when (choice(n, "shape")) { "capsule" -> 5f / 7f; "wide" -> 16f / 9f; else -> null }
                val box = when {
                    framed != null -> (if (size != null) m.width(size.dp) else m.fillMaxWidth()).aspectRatio(framed).clip(RoundedCornerShape(12.dp)).background(colors.surfaceVariant)
                    size != null -> m.size(size.dp)
                    else -> m.fillMaxWidth()
                }
                val fit = when (choice(n, "scale")) { "crop" -> ContentScale.Crop; "fill" -> ContentScale.FillBounds; else -> if (framed != null) ContentScale.Crop else ContentScale.Fit }
                if (src.startsWith("https://") || src.startsWith("package:") || src.endsWith(".svg", ignoreCase = true)) {
                    val model = picture(src)
                    if (model != null) AsyncImage(
                        model = model, contentDescription = text(n.props["description"], scope).ifEmpty { null },
                        imageLoader = AddonImages.loader(LocalContext.current, inst), modifier = box, contentScale = fit,
                    )
                    else if (framed != null) Box(box)
                    return
                }
                val bitmap by produceState<ImageBitmap?>(null, src) { value = withContext(Dispatchers.IO) { image(src) } }
                val shown = bitmap
                if (shown != null) Image(shown, text(n.props["description"], scope).ifEmpty { null }, box, contentScale = fit)
                else if (framed != null) Box(box)
            }
            "TextField" -> TextInput(n, scope, m)
            "Checkbox" -> {
                val b = n.prop<Prop.Binding>("checked")!!
                val checked = Values.truthy(inst.read(b))
                val on = enabled(n, scope)
                val toggle = { v: Boolean -> inst.write(b, v); act(n, "onChange", scope, mapOf("value" to v)) }
                Row(m.clip(Shape12).focusGlide().clickable(enabled = on) { toggle(!checked) }.padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, { toggle(it) }, enabled = on)
                    Text(text(n.props["label"], scope), fontSize = 14.sp, color = colors.onBackground)
                }
            }
            "Switch" -> {
                val b = n.prop<Prop.Binding>("checked")!!
                val label = text(n.props["label"], scope)
                Box(m) {
                    SettingsRow(label, text(n.props["summary"], scope).ifEmpty { null }, sideBySide = true) {
                        ToggleSwitch(Values.truthy(inst.read(b)), enabled = enabled(n, scope), label = label) { v ->
                            inst.write(b, v)
                            act(n, "onChange", scope, mapOf("value" to v))
                        }
                    }
                }
            }
            "Slider" -> {
                val b = n.prop<Prop.Binding>("value")!!
                val min = num(n, "min") ?: 0.0
                val max = (num(n, "max") ?: 100.0).let { if (it <= min) min + 1 else it }
                val steps = num(n, "steps")?.toInt() ?: 0
                val positions = if (steps > 0) steps + 1 else (max - min).roundToInt().coerceIn(1, 1000)
                val current = Values.number(inst.read(b)) ?: min
                val at = ((current - min) / (max - min) * positions).roundToInt().coerceIn(0, positions)
                fun valueAt(p: Int) = Values.num(min + (max - min) * p / positions)
                val label = text(n.props["label"], scope).ifEmpty { null }
                ValueSlider(at, 0..positions, 1, enabled(n, scope), label, { Values.text(valueAt(it)) }, modifier = m) { p ->
                    val v = valueAt(p)
                    inst.write(b, v)
                    act(n, "onChange", scope, mapOf("value" to v))
                }
            }
            "Dropdown" -> {
                val b = n.prop<Prop.Binding>("selected")!!
                val options = (eval(n.props["options"] as? Prop.Value, scope) as? List<*>).orEmpty().map { o ->
                    if (o is Map<*, *>) o["value"] to inst.resolve(Values.text(o["label"] ?: o["value"])) else o to Values.text(o)
                }
                var open by remember { mutableStateOf(false) }
                val selected = inst.read(b)
                val shown = options.firstOrNull { Values.equal(it.first, selected) }?.second ?: "—"
                val on = enabled(n, scope)
                val choose = { v: Any? -> inst.write(b, v); act(n, "onChange", scope, mapOf("value" to v)) }
                val iconName = text(n.props["icon"], scope)
                if (iconName.isNotEmpty()) {
                    IconChoice(n, AddonIcons.resolve(iconName) { p -> inst.text(p) }, text(n.props["label"], scope).ifEmpty { shown }, options, selected, on, m, choose)
                    return
                }
                Box(m) {
                    val label = text(n.props["label"], scope)
                    if (label.isEmpty()) SecondaryButton(shown, enabled = on, compact = true) { open = true }
                    else SettingsRow(label, null, sideBySide = true) { SecondaryButton(shown, enabled = on, compact = true) { open = true } }
                    DropdownMenu(open, { open = false }) {
                        options.forEach { (v, l) ->
                            DropdownMenuItem(text = { Text(l) }, onClick = {
                                open = false
                                choose(v)
                            })
                        }
                    }
                }
            }
            "LazyColumn" -> {
                val items = (eval(n.props["items"] as? Prop.Value, scope) as? List<*>).orEmpty()
                if (items.isEmpty()) {
                    n.empty?.let { Draw(it, scope, m, lazy = false) }
                    return
                }
                val template = n.item ?: return
                val unique = keys(n, items)
                val gap = Arrangement.spacedBy((num(n, "spacing") ?: 8.0).dp)
                if (lazy) {
                    val state = rememberLazyListState()
                    KeepTop(unique, eval(n.props["resetOn"] as? Prop.Value, scope), { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }) { state.requestScrollToItem(0) }
                    LazyColumn(m, state = state, verticalArrangement = gap) {
                        itemsIndexed(items, key = { i, _ -> unique[i] }) { i, item -> Draw(template, itemScope(item, i), Modifier, lazy = false) }
                    }
                } else {
                    Column(m, verticalArrangement = gap) {
                        items.take(MAX_EAGER_ITEMS).forEachIndexed { i, item -> key(unique[i]) { Draw(template, itemScope(item, i), Modifier, lazy = false) } }
                    }
                }
            }
            "LazyGrid" -> {
                val items = (eval(n.props["items"] as? Prop.Value, scope) as? List<*>).orEmpty()
                if (items.isEmpty()) {
                    n.empty?.let { Draw(it, scope, m, lazy = false) }
                    return
                }
                val template = n.item ?: return
                val unique = keys(n, items)
                val width = (num(n, "minWidth") ?: 116.0).coerceIn(48.0, 600.0).dp
                val gap = (num(n, "spacing") ?: 12.0).dp
                if (lazy) {
                    val level = LibraryDisplay.level
                    val state = rememberLazyGridState()
                    KeepTop(unique, eval(n.props["resetOn"] as? Prop.Value, scope), { state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 }) { state.requestScrollToItem(0) }
                    LazyVerticalGrid(
                        columns = remember(width, level) { LevelCells(width, level) }, modifier = m, state = state,
                        horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(items.size, key = { unique[it] }) { i -> Draw(template, itemScope(items[i], i), Modifier, lazy = false) }
                    }
                } else {
                    Flow(m, gap) {
                        items.take(MAX_EAGER_ITEMS).forEachIndexed { i, item -> key(unique[i]) { Draw(template, itemScope(item, i), Modifier.width(width), lazy = false) } }
                    }
                }
            }
            "Spacer" -> Spacer(m.size((num(n, "size") ?: 8.0).dp))
            "Divider" -> HorizontalDivider(m, color = pal.line)
            "Dialog" -> AlertDialog(
                onDismissRequest = { act(n, "onDismiss", scope) },
                modifier = if (Values.truthy(eval(n.props["wide"] as? Prop.Value, scope))) Modifier.widthIn(max = 640.dp).fillMaxWidth(0.92f) else Modifier,
                properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = !Values.truthy(eval(n.props["wide"] as? Prop.Value, scope))),
                title = n.props["title"]?.let { t -> { Text(text(t, scope)) } },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        n.props["text"]?.let { Text(text(it, scope)) }
                        ColumnChildren(n, scope, lazy = false)
                    }
                },
                confirmButton = {
                    n.prop<Prop.DialogButton>("confirm")?.let { btn ->
                        TextButton({ btn.action?.let { inst.perform(it, scope, from = route) } }, Modifier.focusGlide(CircleShape)) { Text(text(btn.text, scope)) }
                    }
                },
                dismissButton = n.prop<Prop.DialogButton>("dismiss")?.let { btn ->
                    { TextButton({ btn.action?.let { inst.perform(it, scope, from = route) } }, Modifier.focusGlide(CircleShape)) { Text(text(btn.text, scope)) } }
                },
            )
            "Qr" -> {
                val value = text(n.props["value"], scope).take(MAX_QR_TEXT)
                val size = (num(n, "size") ?: 200.0).coerceIn(80.0, 480.0).dp
                val bitmap = remember(value) { qr(value) }
                if (bitmap != null) Image(
                    bitmap, n.props["description"]?.let { text(it, scope) }, filterQuality = FilterQuality.None,
                    modifier = m.size(size).clip(RoundedCornerShape(14.dp)).background(Color.White).padding(10.dp),
                )
            }
            "ProgressIndicator" -> {
                val progress = Values.number(eval(n.props["progress"] as? Prop.Value, scope))?.toFloat()?.coerceIn(0f, 1f)
                if (choice(n, "style") == "circular") {
                    if (progress == null) CircularProgressIndicator(m, color = pal.signal) else CircularProgressIndicator({ progress }, m, color = pal.signal)
                } else {
                    if (progress == null) LinearProgressIndicator(m.fillMaxWidth(), color = pal.signal) else LinearProgressIndicator({ progress }, m.fillMaxWidth(), color = pal.signal)
                }
            }
        }
    }

    @Composable
    fun itemScope(item: Any?, index: Int): Scope = inst.scope(params, item, index, LocalPage.current)

    fun keys(n: Node, items: List<*>): List<String> {
        val keyProp = n.prop<Prop.Text>("key")
        val keys = items.mapIndexed { i, item -> keyProp?.let { text(it, inst.scope(params, item, i)) } ?: "#$i" }
        return if (keys.toSet().size == keys.size) keys else keys.indices.map { "#$it" }
    }

    /** A header icon that opens the launcher's side list of [options], as the library's sort and display buttons do. */
    @Composable
    fun IconChoice(
        n: Node, icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, options: List<Pair<Any?, String>>, selected: Any?, on: Boolean,
        m: Modifier, choose: (Any?) -> Unit,
    ) {
        val pal = LocalPalette.current
        var at by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
        Box(m.onGloballyPositioned { at = it.boundsInRoot() }) {
            HeaderIconButton(title, icon, "addon-${inst.id}-${n.id ?: "choice"}-open", enabled = on) {
                val from = at ?: return@HeaderIconButton
                Steps.ask(StepAsk(
                    anchor = from, side = StepSide.Left, accent = pal.signal, pillCorner = 8.dp, items = options.size,
                    handle = { Icon(icon, null, tint = pal.signal, modifier = Modifier.size(18.dp)) },
                ) {
                    StepTitle(title)
                    StepList {
                        options.forEachIndexed { i, (v, l) ->
                            val chosen = Values.equal(v, selected)
                            StepChoice(
                                l, selected = chosen, enabled = open,
                                modifier = Modifier.fillMaxWidth().stepItem(i).then(if (chosen) Modifier.focusRequester(first) else Modifier),
                            ) {
                                choose(v)
                                Steps.fold()
                            }
                        }
                    }
                })
            }
        }
    }

    /**
     * A lazy list keeps the item that was first in view when its items change, so one at its top would follow that item
     * down once others are sorted in above it. At the top it stays at the top, and a new [reset] value scrolls it up.
     */
    @Composable
    fun KeepTop(keys: List<String>, reset: Any?, atTop: () -> Boolean, toTop: () -> Unit) {
        val top by remember { derivedStateOf(atTop) }
        val last = remember { arrayOf<Any?>(keys, reset) }
        if (last[1] != reset || (last[0] != keys && top)) toTop()
        last[0] = keys
        last[1] = reset
    }

    fun tone(t: String?) = when (t) { "ok" -> ChipTone.OK; "busy" -> ChipTone.BUSY; "warn" -> ChipTone.WARN; else -> ChipTone.PLAIN }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Flow(m: Modifier, gap: androidx.compose.ui.unit.Dp, content: @Composable () -> Unit) {
        FlowRow(m, horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) { content() }
    }

    /**
     * What a tile or image shows: an allowed https URL, an installed app's icon (`package:<name>`, with
     * `packages.query`), a file of the add-on's own (`file:`), or a package asset.
     */
    fun picture(raw: String): Any? = when {
        raw.isEmpty() -> null
        raw.startsWith("https://") -> raw.takeIf { AddonImages.allowed(inst, it) }
        raw.startsWith("package:") -> raw.removePrefix("package:").takeIf { inst.granted("packages.query") && PACKAGE.matches(it) }?.let(AddonEntries::AppIcon)
        raw.startsWith("file:") -> runCatching { inst.files.resolve(raw.removePrefix("file:")) }.getOrNull()?.takeIf { it.isFile }
        else -> inst.asset(raw.removePrefix("@asset:"))?.takeIf { it.isFile }
    }

    @Composable
    fun ChoiceRow(n: Node, scope: Scope, m: Modifier) {
        val colors = MaterialTheme.colorScheme
        val pal = LocalPalette.current
        val src = remember { MutableInteractionSource() }
        val hot = rememberHot(src)
        val shape = RoundedCornerShape(10.dp)
        val on = enabled(n, scope)
        val selected = Values.truthy(eval(n.props["selected"] as? Prop.Value, scope))
        val alpha = if (on) 1f else 0.45f
        val onClick = { act(n, "onClick", scope) }
        val status = text(n.props["status"], scope)
        val copy = text(n.props["copy"], scope)
        Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = m.fillMaxWidth().clip(shape)
                .background(if (selected) pal.signal.copy(alpha = 0.12f) else Color.Transparent)
                .glideBorder(hot, shape, pal.signal, if (selected) pal.signal.copy(alpha = 0.5f) else pal.line)
                .hoverable(src).clickable(enabled = on, interactionSource = src, indication = LocalIndication.current, role = Role.RadioButton, onClick = onClick)
                .controllerConfirm(enabled = on, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Box(Modifier.size(18.dp).clip(CircleShape).background(if (selected) pal.signal else Color.Transparent)
                .glideBorder(false, CircleShape, pal.signal, if (selected) pal.signal else colors.onSurfaceVariant.copy(alpha = alpha)), contentAlignment = Alignment.Center) {
                if (selected) Box(Modifier.size(7.dp).clip(CircleShape).background(colors.background))
            }
            Column(Modifier.weight(1f)) {
                Text(text(n.props["label"], scope), fontSize = 14.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = colors.onBackground.copy(alpha = alpha), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (status.isNotEmpty()) Text(status, fontSize = 11.sp, color = colors.onSurfaceVariant.copy(alpha = alpha), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (copy.isNotEmpty()) SmallIconButton(Icons.Outlined.ContentCopy, stringResource(R.string.addons_copy_path), colors.onSurfaceVariant) { inst.copyText(copy) }
        }
    }

    @Composable
    fun Tile(n: Node, scope: Scope, m: Modifier) {
        val pal = LocalPalette.current
        val src = remember { MutableInteractionSource() }
        val hot = rememberHot(src)
        val shape = RoundedCornerShape(10.dp)
        val onClick = { act(n, "onClick", scope) }
        val clickable = n.prop<Prop.Act>("onClick") != null
        val badge = text(n.props["badge"], scope)
        val corner = text(n.props["corner"], scope)
        val subtitle = text(n.props["subtitle"], scope)
        fun model(name: String) = picture(Values.text(eval(n.props[name] as? Prop.Value, scope)))
        Column(
            m.fillMaxWidth().clip(shape).glideBorder(hot, shape, pal.signal, pal.line)
                .then(if (clickable) Modifier.hoverable(src).clickable(role = Role.Button, interactionSource = src, indication = LocalIndication.current, onClick = onClick)
                    .controllerConfirm(onClick = onClick) else Modifier),
        ) {
            ArtCard(
                text(n.props["title"], scope), wide = model("wide"), tall = model("image"), download = null, hot = hot,
                capsule = choice(n, "shape") != "wide", chip = null, loader = AddonImages.loader(LocalContext.current, inst),
                badge = {
                    // Backed, since the chips' own fills are see-through and covers can be any colour.
                    if (badge.isNotEmpty()) Box(Modifier.align(Alignment.TopStart).padding(6.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.7f))) {
                        StateChip(headingUppercase(badge), tone(Values.text(eval(n.props["badgeTone"] as? Prop.Value, scope))), small = true)
                    }
                    if (corner.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) { StateChip(corner, ChipTone.PLAIN, small = true) }
                },
            ) {
                if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 10.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    @Composable
    fun TextInput(n: Node, scope: Scope, m: Modifier) {
        val b = n.prop<Prop.Binding>("value")!!
        val raw = inst.read(b)
        val current = if (raw == null) "" else Values.text(raw)
        var touched by remember { mutableStateOf(false) }
        val rules = n.prop<Prop.Rules>("validate")
        val required = stringResource(R.string.addons_field_required)
        val invalid = stringResource(R.string.addons_field_invalid)
        fun problem(v: String): String? = rules?.let { check(it, v, scope, required, invalid) }
        val error = if (touched) problem(current) else null
        val keyboard = choice(n, "keyboard")
        OutlinedTextField(
            current,
            { v ->
                touched = true
                inst.write(b, v)
                act(n, "onChange", scope, mapOf("value" to v, "valid" to (problem(v) == null)))
            },
            m.fillMaxWidth().focusGlide(),
            enabled = enabled(n, scope),
            label = n.props["label"]?.let { l -> { Text(text(l, scope)) } },
            placeholder = n.props["placeholder"]?.let { l -> { Text(text(l, scope)) } },
            singleLine = n.prop<Prop.Value>("singleLine")?.let { Values.truthy(eval(it, scope)) } ?: true,
            isError = error != null,
            supportingText = error?.let { e -> { Text(e) } },
            visualTransformation = if (keyboard == "password") PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = when (keyboard) {
                    "number" -> KeyboardType.Decimal
                    "email" -> KeyboardType.Email
                    "password" -> KeyboardType.Password
                    "uri" -> KeyboardType.Uri
                    else -> KeyboardType.Text
                },
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = {
                touched = true
                act(n, "onSubmit", scope, mapOf("value" to current, "valid" to (problem(current) == null)))
            }),
        )
    }

    fun check(r: Prop.Rules, v: String, scope: Scope, required: String, invalid: String): String? {
        val message = r.message?.let { text(it, scope) }
        if (v.isBlank()) return if (r.required) message ?: required else null
        val number = v.trim().toDoubleOrNull()
        val min = r.min
        val max = r.max
        val bad = r.minLength?.let { v.length < it } == true || r.maxLength?.let { v.length > it } == true ||
            r.pattern?.let { !it.containsMatchIn(v) } == true ||
            ((min != null || max != null) && (number == null || (min != null && number < min) || (max != null && number > max)))
        return if (bad) message ?: invalid else null
    }

    fun box(align: String?): Alignment = when (align) {
        "center" -> Alignment.Center
        "end" -> Alignment.BottomEnd
        else -> Alignment.TopStart
    }

    /** A package asset, or `file:<path>` in the add-on's own files, decoded at most [MAX_IMAGE_PX] on a side. */
    fun image(src: String): ImageBitmap? = runCatching {
        val file = if (src.startsWith("file:")) inst.files.resolve(src.removePrefix("file:")) else inst.asset(src.removePrefix("@asset:"))
        if (file == null || !file.isFile || file.length() > MAX_IMAGE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / sample > MAX_IMAGE_PX || bounds.outHeight / sample > MAX_IMAGE_PX) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })?.asImageBitmap()
    }.getOrNull()

    fun qr(value: String): ImageBitmap? = runCatching {
        val matrix = com.google.zxing.qrcode.QRCodeWriter().encode(value, com.google.zxing.BarcodeFormat.QR_CODE, 0, 0)
        val pixels = IntArray(matrix.width * matrix.height) { i ->
            if (matrix[i % matrix.width, i / matrix.width]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
        android.graphics.Bitmap.createBitmap(pixels, matrix.width, matrix.height, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
    }.getOrNull()

    companion object {
        const val MAX_EAGER_ITEMS = 500
        private val PACKAGE = Regex("[A-Za-z][\\w]*(?:\\.[A-Za-z][\\w]*)+")
        const val MAX_QR_TEXT = 1000
        const val MAX_IMAGE_PX = 1024
        const val MAX_IMAGE_BYTES = 16L shl 20
    }
}
