package com.droiddeck.launcher.addons

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Extension
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import java.util.concurrent.ConcurrentHashMap

/**
 * Icons an add-on names: a Material icon (`Sync`, `outlined:Sync`) from the icon set the app ships, or `@asset:<file>.svg`
 * from its package, of which only the view box and the `d` of `<path>` elements are read.
 */
internal object AddonIcons {
    private val named = ConcurrentHashMap<String, Any>()
    private val NAME = Regex("[A-Z][A-Za-z0-9]{0,63}")
    private val STYLES = mapOf("filled" to Icons.Filled, "outlined" to Icons.Outlined, "rounded" to Icons.Rounded, "sharp" to Icons.Sharp, "twotone" to Icons.TwoTone)
    private val VIEW_BOX = Regex("""viewBox\s*=\s*"([-\d.eE\s,]+)"""")
    private val PATH = Regex("""<path\b([^>]*)>""")
    private val D = Regex("""\bd\s*=\s*"([^"]{1,20000})"""")
    private val EVEN_ODD = Regex("""fill-rule\s*=\s*"evenodd"""")

    val fallback: ImageVector get() = Icons.Filled.Extension

    /** [spec] as an icon; [asset] reads a package file. Unknown icons fall back to the add-on symbol. */
    fun resolve(spec: String?, asset: (String) -> String?): ImageVector {
        if (spec.isNullOrBlank()) return fallback
        if (spec.startsWith("@asset:")) return runCatching { asset(spec.removePrefix("@asset:"))?.let(::svg) }.getOrNull() ?: fallback
        return named(spec) ?: fallback
    }

    fun named(spec: String): ImageVector? {
        named[spec]?.let { return it as? ImageVector }
        val style = spec.substringBefore(':', "filled").lowercase()
        val name = spec.substringAfter(':')
        val owner = STYLES[style]
        val icon = if (owner == null || !NAME.matches(name)) null else runCatching {
            val holder = Class.forName("androidx.compose.material.icons.$style.${name}Kt")
            holder.getMethod("get$name", owner.javaClass).invoke(null, owner) as ImageVector
        }.getOrNull()
        named[spec] = icon ?: Unit
        return icon
    }

    fun svg(text: String): ImageVector? {
        if (text.length > 200_000) return null
        val box = VIEW_BOX.find(text)?.groupValues?.get(1)?.trim()?.split(Regex("[\\s,]+"))?.mapNotNull { it.toFloatOrNull() }
        val width = box?.getOrNull(2)?.takeIf { it > 0 } ?: 24f
        val height = box?.getOrNull(3)?.takeIf { it > 0 } ?: 24f
        val builder = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = width, viewportHeight = height)
        var paths = 0
        for (m in PATH.findAll(text)) {
            val attrs = m.groupValues[1]
            val d = D.find(attrs)?.groupValues?.get(1) ?: continue
            val nodes = runCatching { addPathNodes(d) }.getOrNull() ?: continue
            builder.addPath(nodes, fill = SolidColor(Color.Black), pathFillType = if (EVEN_ODD.containsMatchIn(attrs)) PathFillType.EvenOdd else PathFillType.NonZero)
            if (++paths >= 64) break
        }
        return if (paths == 0) null else builder.build()
    }
}
