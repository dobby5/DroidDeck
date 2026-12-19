package com.droiddeck.launcher.addons

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
    val scope = inst.scope(params)
    LaunchedEffect(inst, route) { r.act(s.root, "onOpen", inst.scope(params)) }
    val root = s.root
    val scroll = !embedded && root.prop<Prop.Value>("scroll")?.let { Values.truthy(r.eval(it, scope)) } != false
    val spacing = root.prop<Prop.Num>("spacing")?.value?.dp ?: 12.dp
    Column(
        modifier.then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier),
        verticalArrangement = Arrangement.spacedBy(spacing),
    ) {
        if (!embedded) root.prop<Prop.Text>("title")?.let { PageHeader(r.text(it, scope)) }
        with(r) { ColumnChildren(root, scope, lazy = !scroll && !embedded) }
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
            val weight = num(c, "weight")?.toFloat()?.takeIf { it > 0f } ?: if (lazy && c.type == "LazyColumn") 1f else null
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
            else -> default
        }
        when (n.type) {
            "Column" -> Column(m, verticalArrangement = vertical(n)) { ColumnChildren(n, scope, lazy) }
            "Row" -> Row(m, horizontalArrangement = horizontal(n), verticalAlignment = Alignment.CenterVertically) { RowChildren(n, scope) }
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
                    else -> SecondaryButton(label, enabled = on, modifier = m) { act(n, "onClick", scope) }
                }
            }
            "Icon" -> Icon(
                AddonIcons.resolve(text(n.props["name"], scope)) { p -> inst.text(p) }, text(n.props["description"], scope).ifEmpty { null },
                m.size((num(n, "size") ?: 24.0).dp), tint = color(choice(n, "color"), colors.onBackground),
            )
            "Image" -> {
                val src = Values.text(eval(n.props["src"] as? Prop.Value, scope))
                val bitmap by produceState<ImageBitmap?>(null, src) { value = withContext(Dispatchers.IO) { image(src) } }
                bitmap?.let {
                    Image(
                        it, text(n.props["description"], scope).ifEmpty { null }, num(n, "size")?.let { s -> m.size(s.dp) } ?: m.fillMaxWidth(),
                        contentScale = when (choice(n, "scale")) { "crop" -> ContentScale.Crop; "fill" -> ContentScale.FillBounds; else -> ContentScale.Fit },
                    )
                }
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
                Box(m) {
                    val label = text(n.props["label"], scope)
                    if (label.isEmpty()) SecondaryButton(shown, enabled = on, compact = true) { open = true }
                    else SettingsRow(label, null, sideBySide = true) { SecondaryButton(shown, enabled = on, compact = true) { open = true } }
                    DropdownMenu(open, { open = false }) {
                        options.forEach { (v, l) ->
                            DropdownMenuItem(text = { Text(l) }, onClick = {
                                open = false
                                inst.write(b, v)
                                act(n, "onChange", scope, mapOf("value" to v))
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
                val keyProp = n.prop<Prop.Text>("key")
                val keys = items.mapIndexed { i, item -> keyProp?.let { text(it, inst.scope(params, item, i)) } ?: "#$i" }
                val unique = if (keys.toSet().size == keys.size) keys else keys.indices.map { "#$it" }
                val gap = Arrangement.spacedBy((num(n, "spacing") ?: 8.0).dp)
                if (lazy) {
                    LazyColumn(m, verticalArrangement = gap) {
                        itemsIndexed(items, key = { i, _ -> unique[i] }) { i, item -> Draw(template, inst.scope(params, item, i), Modifier, lazy = false) }
                    }
                } else {
                    Column(m, verticalArrangement = gap) {
                        items.take(MAX_EAGER_ITEMS).forEachIndexed { i, item -> key(unique[i]) { Draw(template, inst.scope(params, item, i), Modifier, lazy = false) } }
                    }
                }
            }
            "Spacer" -> Spacer(m.size((num(n, "size") ?: 8.0).dp))
            "Divider" -> HorizontalDivider(m, color = pal.line)
            "Dialog" -> AlertDialog(
                onDismissRequest = { act(n, "onDismiss", scope) },
                title = n.props["title"]?.let { t -> { Text(text(t, scope)) } },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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

    companion object {
        const val MAX_EAGER_ITEMS = 500
        const val MAX_IMAGE_PX = 1024
        const val MAX_IMAGE_BYTES = 16L shl 20
    }
}
