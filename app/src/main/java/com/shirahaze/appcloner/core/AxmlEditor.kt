package com.shirahaze.appcloner.core

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal editor for Android binary XML (AXML), enough to rewrite the
 * package name related strings in AndroidManifest.xml.
 *
 * Only the string pool is rebuilt; every other chunk is copied as-is.
 * String indices stay the same, so resource map / attribute references
 * remain valid.
 */
object AxmlEditor {

    private const val CHUNK_STRING_POOL = 0x0001
    private const val CHUNK_START_ELEMENT = 0x0102
    private const val UTF8_FLAG = 0x100
    private const val NO_INDEX = -1

    /**
     * Rewrite manifest strings for cloning [originalPackage] to [clonePackage].
     *
     * Replaced:
     * - manifest/@package
     * - provider/@authorities (each entry of the ";" separated list)
     * - permission, permission-group, permission-tree, uses-permission系の@name
     *   when it belongs to the original package
     * - action/category/@name when it belongs to the original package
     *   (only when [rewriteActions] is true, i.e. dex strings are patched too)
     *
     * Component class names (activity/@name etc.) are intentionally untouched,
     * because the classes in the dex files keep their original names.
     */
    fun rewriteManifest(
        data: ByteArray,
        originalPackage: String,
        clonePackage: String,
        rewriteActions: Boolean,
        newLabel: String? = null,
        log: (String) -> Unit
    ): ByteArray {
        // 文字列プールを解析し、書き換え対象の文字列だけを差し替える。
        val parsed = parse(data)
        val strings = parsed.strings.toMutableList()
        var changed = 0

        fun swapPrefix(value: String): String? = when {
            value == originalPackage -> clonePackage
            value.startsWith("$originalPackage.") ->
                clonePackage + value.substring(originalPackage.length)
            else -> null
        }

        // 要素と属性の組み合わせで、パッケージ名に関わる文字列を判定する。
        for (element in parsed.elements) {
            for (attr in element.attributes) {
                val valueIndex = attr.valueStringIndex ?: continue
                val value = strings[valueIndex]
                val newValue: String? = when {
                    element.name == "manifest" && attr.name == "package" -> clonePackage
                    // sharedUserIdが元のままだと、署名が違うため
                    // インストールに失敗する。複製先パッケージ名で一意化する。
                    element.name == "manifest" && attr.name == "sharedUserId" -> clonePackage
                    // 相対クラス名（".MainActivity"等）はmanifestのパッケージ名
                    // 基準で解決されるため、元のパッケージ名で絶対化しないと
                    // 複製先でクラスが見つからなくなる。
                    attr.name in CLASS_NAME_ATTRIBUTES &&
                        element.name in COMPONENT_ELEMENTS ->
                        expandRelativeClassName(value, originalPackage)
                    // 絶対プロセス名が元のパッケージ名を含む場合、元アプリと
                    // プロセス名が競合するので複製先に寄せる。
                    attr.name == "process" -> swapPrefix(value)
                    attr.name == "taskAffinity" -> swapPrefix(value)
                    element.name == "provider" && attr.name == "authorities" -> {
                        value.split(';').joinToString(";") { authority ->
                            swapPrefix(authority.trim())
                                ?: "$clonePackage.$authority"
                        }
                    }
                    element.name in PERMISSION_ELEMENTS && attr.name == "name" ->
                        swapPrefix(value)
                    // provider等のandroid:permission系属性も、元のカスタム権限を
                    // 指したままだと複製側で権限が一致しなくなる。
                    attr.name in PERMISSION_ATTRIBUTES -> swapPrefix(value)
                    element.name == "instrumentation" && attr.name == "targetPackage" &&
                        value == originalPackage -> clonePackage
                    rewriteActions && element.name in ACTION_ELEMENTS && attr.name == "name" ->
                        swapPrefix(value)
                    else -> null
                }
                if (newValue != null && newValue != value) {
                    strings[valueIndex] = newValue
                    changed++
                    log("manifest: ${element.name}/@${attr.name}: $value -> $newValue")
                }
            }
        }
        if (changed == 0) {
            log("manifest: no strings rewritten (unexpected)")
        }
        // アプリ名の変更: label属性は文字列リソース参照になっていることが
        // 多いため、参照先ではなく属性自体を新しい文字列に差し替える。
        // ランチャー表示はActivity側のlabelが優先されるので両方を対象にする。
        val labelAttrOffsets = mutableListOf<Int>()
        if (!newLabel.isNullOrBlank()) {
            for (element in parsed.elements) {
                if (element.name !in LABEL_ELEMENTS) continue
                for (attr in element.attributes) {
                    if (attr.name == "label") labelAttrOffsets += attr.chunkOffset
                }
            }
            if (labelAttrOffsets.isNotEmpty()) {
                strings += newLabel
                log("manifest: アプリ名 -> $newLabel")
            } else {
                log("manifest: label属性がないためアプリ名は変更できませんでした")
            }
        }
        val result = rebuild(data, parsed, strings)
        if (labelAttrOffsets.isNotEmpty()) {
            // 文字列プールのサイズ変化分だけ属性チャンクの位置がずれる。
            val shift = result.size - data.size
            val labelIndex = strings.lastIndex
            val buf = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
            for (offset in labelAttrOffsets) {
                val attrOffset = offset + shift
                buf.putInt(attrOffset + 8, labelIndex) // rawValue
                buf.putShort(attrOffset + 12, 8) // typedValue size
                buf.put(attrOffset + 14, 0) // res0
                buf.put(attrOffset + 15, 0x03) // TYPE_STRING
                buf.putInt(attrOffset + 16, labelIndex) // data
            }
        }
        return result
    }

    /**
     * For compiled resource XML files (res/&#42;&#42;/&#42;.xml): replace strings that
     * are exactly the original package name, plus authority / account type
     * attributes (authenticator and sync adapter XML) that belong to the
     * original package. Returns null when the file is not binary XML or
     * nothing changed.
     */
    fun rewriteExactPackageStrings(
        data: ByteArray,
        originalPackage: String,
        clonePackage: String
    ): ByteArray? {
        val parsed = try {
            parse(data)
        } catch (e: Exception) {
            return null
        }
        val strings = parsed.strings.toMutableList()
        var changed = false
        for ((i, s) in strings.withIndex()) {
            if (s == originalPackage) {
                strings[i] = clonePackage
                changed = true
            }
        }
        // アカウント認証・同期アダプタのXMLでは、authorityやaccountTypeが
        // 元のまま残ると元アプリと競合する。
        for (element in parsed.elements) {
            for (attr in element.attributes) {
                if (attr.name !in AUTHORITY_ATTRIBUTES) continue
                val valueIndex = attr.valueStringIndex ?: continue
                val value = strings[valueIndex]
                val newValue = when {
                    value == originalPackage -> clonePackage
                    value.startsWith("$originalPackage.") ->
                        clonePackage + value.substring(originalPackage.length)
                    else -> null
                }
                if (newValue != null && newValue != value) {
                    strings[valueIndex] = newValue
                    changed = true
                }
            }
        }
        if (!changed) return null
        return rebuild(data, parsed, strings)
    }

    private val LABEL_ELEMENTS = setOf("application", "activity", "activity-alias")
    private val AUTHORITY_ATTRIBUTES = setOf(
        "contentAuthority", "accountType", "authorities"
    )

    private val PERMISSION_ELEMENTS = setOf(
        "permission", "permission-group", "permission-tree",
        "uses-permission", "uses-permission-sdk-23", "uses-permission-sdk-m"
    )
    private val ACTION_ELEMENTS = setOf("action", "category")
    private val PERMISSION_ATTRIBUTES = setOf(
        "permission", "readPermission", "writePermission"
    )
    private val COMPONENT_ELEMENTS = setOf(
        "application", "activity", "activity-alias", "service",
        "receiver", "provider", "instrumentation"
    )
    private val CLASS_NAME_ATTRIBUTES = setOf(
        "name", "targetActivity", "backupAgent",
        "appComponentFactory", "manageSpaceActivity", "zygotePreloadName"
    )

    // 相対クラス名を元のパッケージ名で絶対化する。既に絶対名ならそのまま。
    private fun expandRelativeClassName(value: String, originalPackage: String): String? =
        when {
            value.startsWith(".") -> originalPackage + value
            !value.contains('.') -> "$originalPackage.$value"
            else -> null
        }

    private class Attribute(
        val name: String,
        val valueStringIndex: Int?,
        val chunkOffset: Int
    )
    private class Element(val name: String, val attributes: List<Attribute>)

    private class Parsed(
        val strings: List<String>,
        val elements: List<Element>,
        val stringPoolOffset: Int,
        val stringPoolSize: Int,
        val stringPoolHeaderSize: Int,
        val styleCount: Int,
        val flags: Int,
        val styleData: ByteArray?,
        val styleOffsets: IntArray
    )

    // バイナリXMLのチャンクを走査し、文字列プールと開始要素を集める。
    private fun parse(data: ByteArray): Parsed {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        require(data.size >= 8) { "file too small" }
        val magic = buf.getInt(0)
        require(magic == 0x00080003) { "not binary XML (magic=%08x)".format(magic) }

        var offset = 8
        var strings: List<String>? = null
        var poolOffset = -1
        var poolSize = 0
        var poolHeaderSize = 0
        var styleCount = 0
        var flags = 0
        var styleData: ByteArray? = null
        var styleOffsets = IntArray(0)
        val elements = mutableListOf<Element>()

        while (offset + 8 <= data.size) {
            val type = buf.getShort(offset).toInt() and 0xFFFF
            val headerSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val size = buf.getInt(offset + 4)
            if (size < 8 || offset + size > data.size) break

            when (type) {
                CHUNK_STRING_POOL -> {
                    val stringCount = buf.getInt(offset + 8)
                    styleCount = buf.getInt(offset + 12)
                    flags = buf.getInt(offset + 16)
                    val stringsStart = buf.getInt(offset + 20)
                    val stylesStart = buf.getInt(offset + 24)
                    poolOffset = offset
                    poolSize = size
                    poolHeaderSize = headerSize
                    val utf8 = flags and UTF8_FLAG != 0
                    strings = (0 until stringCount).map { i ->
                        val rel = buf.getInt(offset + headerSize + i * 4)
                        readString(data, offset + stringsStart + rel, utf8)
                    }
                    if (styleCount > 0 && stylesStart > 0) {
                        styleData = data.copyOfRange(offset + stylesStart, offset + size)
                        styleOffsets = IntArray(styleCount) { i ->
                            buf.getInt(offset + headerSize + (stringCount + i) * 4)
                        }
                    }
                }
                CHUNK_START_ELEMENT -> {
                    val currentStrings = strings
                    if (currentStrings != null) {
                        elements += parseElement(buf, offset, headerSize, currentStrings)
                    }
                }
            }
            offset += size
        }
        val resultStrings = strings ?: throw IllegalArgumentException("no string pool")
        return Parsed(
            resultStrings, elements, poolOffset, poolSize,
            poolHeaderSize, styleCount, flags, styleData, styleOffsets
        )
    }

    // 開始要素チャンクから要素名と属性（名前と文字列値の位置）を取り出す。
    private fun parseElement(
        buf: ByteBuffer,
        offset: Int,
        headerSize: Int,
        strings: List<String>
    ): Element {
        // ResXMLTree_node (16 bytes) + ResXMLTree_attrExt
        val attrExt = offset + headerSize
        val nameIndex = buf.getInt(attrExt + 4)
        val attributeStart = buf.getShort(attrExt + 8).toInt() and 0xFFFF
        val attributeSize = buf.getShort(attrExt + 10).toInt() and 0xFFFF
        val attributeCount = buf.getShort(attrExt + 12).toInt() and 0xFFFF
        val attributes = (0 until attributeCount).map { i ->
            val attrOffset = attrExt + attributeStart + i * attributeSize
            val attrNameIndex = buf.getInt(attrOffset + 4)
            val rawValue = buf.getInt(attrOffset + 8)
            val dataType = buf.get(attrOffset + 15).toInt() and 0xFF
            val data = buf.getInt(attrOffset + 16)
            val valueIndex = when {
                rawValue != NO_INDEX -> rawValue
                dataType == 0x03 -> data // TYPE_STRING
                else -> null
            }
            Attribute(
                name = strings.getOrElse(attrNameIndex) { "" },
                valueStringIndex = valueIndex?.takeIf { it in strings.indices },
                chunkOffset = attrOffset
            )
        }
        return Element(strings.getOrElse(nameIndex) { "" }, attributes)
    }

    // 文字列プール内のUTF-8 / UTF-16形式の文字列を読み取る。
    private fun readString(data: ByteArray, offset: Int, utf8: Boolean): String {
        return if (utf8) {
            var pos = offset
            // character length (1 or 2 bytes), then byte length (1 or 2 bytes)
            val first = data[pos++].toInt() and 0xFF
            if (first and 0x80 != 0) pos++
            var byteLength = data[pos++].toInt() and 0xFF
            if (byteLength and 0x80 != 0) {
                byteLength = ((byteLength and 0x7F) shl 8) or (data[pos++].toInt() and 0xFF)
            }
            String(data, pos, byteLength, Charsets.UTF_8)
        } else {
            var pos = offset
            var length = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
            pos += 2
            if (length and 0x8000 != 0) {
                val second = (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)
                pos += 2
                length = ((length and 0x7FFF) shl 16) or second
            }
            String(data, pos, length * 2, Charsets.UTF_16LE)
        }
    }

    // 新しい文字列プールで置き換え、ファイルサイズを修正して組み立て直す。
    private fun rebuild(data: ByteArray, parsed: Parsed, strings: List<String>): ByteArray {
        val utf8 = parsed.flags and UTF8_FLAG != 0
        val pool = buildStringPool(strings, parsed, utf8)
        val out = ByteArrayOutputStream(data.size + 1024)
        out.write(data, 0, parsed.stringPoolOffset)
        out.write(pool)
        val restStart = parsed.stringPoolOffset + parsed.stringPoolSize
        out.write(data, restStart, data.size - restStart)
        val result = out.toByteArray()
        // Fix the total file size in the header.
        val buf = ByteBuffer.wrap(result).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(4, result.size)
        return result
    }

    // 文字列一覧から文字列プールチャンクを構築する（オフセット表と実データ）。
    private fun buildStringPool(strings: List<String>, parsed: Parsed, utf8: Boolean): ByteArray {
        val headerSize = parsed.stringPoolHeaderSize
        val offsetsSize = (strings.size + parsed.styleCount) * 4
        val stringsStart = headerSize + offsetsSize

        val stringData = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            offsets[i] = stringData.size()
            writeString(stringData, s, utf8)
        }
        // Align string data to 4 bytes.
        while (stringData.size() % 4 != 0) stringData.write(0)

        val styleData = parsed.styleData ?: ByteArray(0)
        val stylesStart = if (parsed.styleCount > 0) stringsStart + stringData.size() else 0
        val totalSize = stringsStart + stringData.size() + styleData.size

        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, CHUNK_STRING_POOL.toShort())
        buf.putShort(2, headerSize.toShort())
        buf.putInt(4, totalSize)
        buf.putInt(8, strings.size)
        buf.putInt(12, parsed.styleCount)
        buf.putInt(16, parsed.flags)
        buf.putInt(20, stringsStart)
        buf.putInt(24, stylesStart)
        for ((i, rel) in offsets.withIndex()) {
            buf.putInt(headerSize + i * 4, rel)
        }
        // スタイルのオフセット表も元の値を引き継ぐ（スタイルデータ自体は
        // 文字列データの後ろにそのままコピーするため相対位置は変わらない）。
        for ((i, rel) in parsed.styleOffsets.withIndex()) {
            buf.putInt(headerSize + (strings.size + i) * 4, rel)
        }
        buf.position(stringsStart)
        buf.put(stringData.toByteArray())
        if (styleData.isNotEmpty()) buf.put(styleData)
        return buf.array()
    }

    // 文字列をプールのエンコーディング形式で書き出す。
    private fun writeString(out: ByteArrayOutputStream, s: String, utf8: Boolean) {
        if (utf8) {
            val bytes = s.toByteArray(Charsets.UTF_8)
            writeUtf8Length(out, s.length)
            writeUtf8Length(out, bytes.size)
            out.write(bytes)
            out.write(0)
        } else {
            val length = s.length
            if (length >= 0x8000) {
                val first = 0x8000 or (length shr 16)
                out.write(first and 0xFF); out.write(first shr 8)
                out.write(length and 0xFF); out.write((length shr 8) and 0xFF)
            } else {
                out.write(length and 0xFF); out.write(length shr 8)
            }
            out.write(s.toByteArray(Charsets.UTF_16LE))
            out.write(0); out.write(0)
        }
    }

    private fun writeUtf8Length(out: ByteArrayOutputStream, length: Int) {
        if (length > 0x7F) {
            out.write(0x80 or (length shr 8))
            out.write(length and 0xFF)
        } else {
            out.write(length)
        }
    }
}
