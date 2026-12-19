package com.droiddeck.launcher.emulators

import java.io.File
import java.io.RandomAccessFile

/**
 * The packages in a NUP container (github.com/a55uka/nup, SPEC.md): title ID, kind and version from the table of
 * contents, and the name and icon from each package's optional metadata.
 */
object NupFile {
    class Package(
        val titleId: String,
        val kind: SwitchTitles.Kind,
        val version: Long,
        val name: String?,
        internal val iconAt: Long = 0,
        internal val iconSize: Int = 0,
    ) {
        val hasIcon: Boolean get() = iconSize > 0
    }

    private const val HEADER = 0x80
    private const val TOC_HEADER = 0x30
    private const val RECORD = 0x40
    private const val MAX_PACKAGES = 4096
    private const val MAX_TEXT = 4096
    private const val MAX_ICON = 4 * 1024 * 1024
    private const val TLV_ICON = 0x0003
    private const val TLV_NAME = 0x0005
    private const val TLV_NAMES = 0x0009
    private const val TLV_ICONS = 0x000A

    fun packages(file: File): List<Package> =
        runCatching { RandomAccessFile(file, "r").use(::read) }.getOrDefault(emptyList())

    fun base(packages: List<Package>): Package? =
        packages.firstOrNull { it.kind == SwitchTitles.Kind.BASE } ?: packages.firstOrNull()

    /** The icon the container carries, JPEG or PNG bytes, preferring the base package's. */
    fun icon(file: File): ByteArray? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val list = read(f)
            val p = list.firstOrNull { it.kind == SwitchTitles.Kind.BASE && it.hasIcon } ?: list.firstOrNull { it.hasIcon }
                ?: return null
            bytes(f, p.iconAt, p.iconSize).takeIf(::isImage)
        }
    }.getOrNull()

    internal fun isImage(b: ByteArray): Boolean = b.size > 8 && (
        (b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte()) ||
            (b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()))

    private fun read(f: RandomAccessFile): List<Package> {
        val length = f.length()
        if (length < HEADER) return emptyList()
        val head = bytes(f, 0, HEADER)
        if (String(head, 0, 3, Charsets.US_ASCII) != "NUP" || head[3] != 1.toByte()) return emptyList()
        val toc = le64(head, 0x08)
        if (toc < HEADER || toc > length - TOC_HEADER) return emptyList()
        val tocHead = bytes(f, toc, TOC_HEADER)
        if (String(tocHead, 0, 3, Charsets.US_ASCII) != "TOC" || tocHead[3] != 1.toByte()) return emptyList()
        val count = le32(tocHead, 4)
        if (count !in 1..MAX_PACKAGES || toc + TOC_HEADER + count.toLong() * RECORD > length) return emptyList()
        val records = bytes(f, toc + TOC_HEADER, count * RECORD)
        return (0 until count).mapNotNull { i ->
            val at = i * RECORD
            val kind = when (records[at + 0x18].toInt()) {
                0 -> SwitchTitles.Kind.BASE
                1 -> SwitchTitles.Kind.UPDATE
                2 -> SwitchTitles.Kind.DLC
                else -> return@mapNotNull null
            }
            val metaAt = le64(records, at + 0x20)
            val metaSize = le32(records, at + 0x28).toLong() and 0xffffffffL
            val meta = if (metaAt >= HEADER && metaSize > 0 && metaAt <= length - metaSize) meta(f, metaAt, metaSize) else null
            Package("%016X".format(le64(records, at)), kind, le32(records, at + 0x14).toLong() and 0xffffffffL,
                meta?.name, meta?.iconAt ?: 0, meta?.iconSize ?: 0)
        }
    }

    private class Meta(val name: String?, val iconAt: Long, val iconSize: Int)

    private fun meta(f: RandomAccessFile, start: Long, size: Long): Meta {
        var name: String? = null
        var localName: String? = null
        var icon: Pair<Long, Int>? = null
        var localIcon: Pair<Long, Int>? = null
        val end = start + size
        var at = start
        while (at <= end - 8) {
            val h = bytes(f, at, 8)
            val type = (h[0].toInt() and 0xff) or ((h[1].toInt() and 0xff) shl 8)
            val len = le32(h, 4).toLong() and 0xffffffffL
            val body = at + 8
            if (len > end - body) break
            when (type) {
                TLV_NAME -> if (len in 1..MAX_TEXT) name = text(bytes(f, body, len.toInt()))
                TLV_ICON -> if (len in 9..MAX_ICON) icon = body to len.toInt()
                TLV_NAMES -> if (localName == null) record(f, body, len)?.let { (dataAt, dataSize) ->
                    if (dataSize in 1..MAX_TEXT) localName = text(bytes(f, dataAt, dataSize))
                }
                TLV_ICONS -> if (localIcon == null) record(f, body, len)?.let { (dataAt, dataSize) ->
                    if (dataSize in 9..MAX_ICON) localIcon = dataAt to dataSize
                }
            }
            at = body + len
        }
        val image = icon ?: localIcon
        return Meta(name ?: localName, image?.first ?: 0, image?.second ?: 0)
    }

    /** The data of the first LocalizedRecord (u8 language length, language, u32 data length, data) in a TLV. */
    private fun record(f: RandomAccessFile, at: Long, size: Long): Pair<Long, Int>? {
        if (size < 5) return null
        val langLength = bytes(f, at, 1)[0].toInt() and 0xff
        if (size < 1L + langLength + 4) return null
        val dataSize = le32(bytes(f, at + 1 + langLength, 4), 0).toLong() and 0xffffffffL
        val dataAt = at + 1 + langLength + 4
        if (dataSize > at + size - dataAt || dataSize > Int.MAX_VALUE) return null
        return dataAt to dataSize.toInt()
    }

    private fun text(b: ByteArray): String? = String(b, Charsets.UTF_8).trimEnd('\u0000').trim().takeIf { it.isNotEmpty() }

    private fun bytes(f: RandomAccessFile, at: Long, size: Int): ByteArray = ByteArray(size).also { f.seek(at); f.readFully(it) }

    private fun le32(b: ByteArray, at: Int) = (b[at].toInt() and 0xff) or ((b[at + 1].toInt() and 0xff) shl 8) or
        ((b[at + 2].toInt() and 0xff) shl 16) or ((b[at + 3].toInt() and 0xff) shl 24)

    private fun le64(b: ByteArray, at: Int) = (le32(b, at).toLong() and 0xffffffffL) or (le32(b, at + 4).toLong() shl 32)
}
