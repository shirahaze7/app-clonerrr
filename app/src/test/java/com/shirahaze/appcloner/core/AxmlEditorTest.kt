package com.shirahaze.appcloner.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AxmlEditorTest {

    // manifestのパッケージ名・authorities・カスタム権限が書き換わり、
    // コンポーネントのクラス名は元のまま残ることを確認する。
    @Test
    fun rewriteManifestRewritesPackageRelatedStrings() {
        val manifest = buildManifest()
        val rewritten = AxmlEditor.rewriteManifest(
            manifest,
            originalPackage = "com.example.app",
            clonePackage = "com.example.ap2",
            rewriteActions = true
        ) {}
        val text = String(rewritten, Charsets.UTF_8)
        assertTrue(text.contains("com.example.ap2"))
        assertTrue(text.contains("com.example.ap2.provider"))
        assertTrue(text.contains("com.example.ap2.READ"))
        // 相対クラス名は元のパッケージ名で絶対化される。
        assertTrue(text.contains("com.example.app.SubActivity"))
        // sharedUserIdは複製先パッケージ名に置き換わる。
        assertFalse(text.contains("com.example.shared"))
        assertTrue(text.contains("com.example.ap2.CUSTOM"))
        // クラス名はdex側の名前と一致させるため変更しない。
        assertTrue(text.contains("com.example.app.MainActivity"))
        assertFalse(text.contains("com.example.app.provider"))
        assertFalse(text.contains("com.example.app.CUSTOM"))
    }

    // アプリ名の変更でlabel属性が新しい文字列を指すことを確認する。
    @Test
    fun rewriteManifestReplacesLabel() {
        val manifest = buildManifest()
        val rewritten = AxmlEditor.rewriteManifest(
            manifest,
            originalPackage = "com.example.app",
            clonePackage = "com.example.ap2",
            rewriteActions = true,
            log = {},
            newLabel = "複製アプリ"
        )
        val text = String(rewritten, Charsets.UTF_8)
        assertTrue(text.contains("複製アプリ"))
    }

    // 長さの違うパッケージ名でも文字列プールを作り直して書き換えられることを確認する。
    @Test
    fun rewriteManifestSupportsDifferentLength() {
        val manifest = buildManifest()
        val rewritten = AxmlEditor.rewriteManifest(
            manifest,
            originalPackage = "com.example.app",
            clonePackage = "com.example.clone.app",
            rewriteActions = false
        ) {}
        val text = String(rewritten, Charsets.UTF_8)
        assertTrue(text.contains("com.example.clone.app.provider"))
        assertTrue(text.contains("com.example.app.MainActivity"))
    }

    companion object {
    // テスト用の最小バイナリXML（文字列プール＋開始要素）を組み立てる。
    // uses-sdkを含まないため、分割APKのmanifestに近い形になっている。
    internal fun buildManifest(): ByteArray {
        val strings = listOf(
            "manifest", "package", "com.example.app",
            "provider", "authorities", "com.example.app.provider",
            "readPermission", "com.example.app.READ",
            "activity", "name", "com.example.app.MainActivity",
            "permission", "com.example.app.CUSTOM",
            "sharedUserId", "com.example.shared",
            "service", ".SubActivity",
            "application", "label", "元のアプリ名"
        )
        fun index(s: String) = strings.indexOf(s)

        val pool = buildStringPool(strings)
        val elements = ByteArrayOutputStream()
        elements.write(startElement(index("manifest"), listOf(
            index("package") to index("com.example.app"),
            index("sharedUserId") to index("com.example.shared")
        )))
        elements.write(startElement(index("provider"), listOf(
            index("authorities") to index("com.example.app.provider"),
            index("readPermission") to index("com.example.app.READ")
        )))
        elements.write(startElement(index("activity"), listOf(index("name") to index("com.example.app.MainActivity"))))
        elements.write(startElement(index("permission"), listOf(index("name") to index("com.example.app.CUSTOM"))))
        elements.write(startElement(index("service"), listOf(index("name") to index(".SubActivity"))))
        elements.write(startElement(index("application"), listOf(index("label") to index("元のアプリ名"))))

        val total = 8 + pool.size + elements.size()
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0, 0x00080003)
        out.putInt(4, total)
        out.position(8)
        out.put(pool)
        out.put(elements.toByteArray())
        return out.array()
    }

    // UTF-8文字列プールチャンクを組み立てる。
    private fun buildStringPool(strings: List<String>): ByteArray {
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val data = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for ((i, s) in strings.withIndex()) {
            offsets[i] = data.size()
            val bytes = s.toByteArray(Charsets.UTF_8)
            data.write(s.length)
            data.write(bytes.size)
            data.write(bytes)
            data.write(0)
        }
        while (data.size() % 4 != 0) data.write(0)
        val total = stringsStart + data.size()
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 0x0001)
        buf.putShort(2, headerSize.toShort())
        buf.putInt(4, total)
        buf.putInt(8, strings.size)
        buf.putInt(12, 0) // styleCount
        buf.putInt(16, 0x100) // UTF-8 flag
        buf.putInt(20, stringsStart)
        buf.putInt(24, 0) // stylesStart
        for ((i, rel) in offsets.withIndex()) {
            buf.putInt(headerSize + i * 4, rel)
        }
        buf.position(stringsStart)
        buf.put(data.toByteArray())
        return buf.array()
    }

    // 開始要素チャンクを組み立てる（属性は文字列値のみ）。
    private fun startElement(nameIndex: Int, attributes: List<Pair<Int, Int>>): ByteArray {
        val headerSize = 16
        val attrExtSize = 20
        val total = headerSize + attrExtSize + attributes.size * 20
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putShort(0, 0x0102)
        buf.putShort(2, headerSize.toShort())
        buf.putInt(4, total)
        buf.putInt(8, 1) // lineNumber
        buf.putInt(12, -1) // comment
        val attrExt = headerSize
        buf.putInt(attrExt, -1) // ns
        buf.putInt(attrExt + 4, nameIndex)
        buf.putShort(attrExt + 8, attrExtSize.toShort()) // attributeStart
        buf.putShort(attrExt + 10, 20) // attributeSize
        buf.putShort(attrExt + 12, attributes.size.toShort())
        for ((i, attr) in attributes.withIndex()) {
            val offset = attrExt + attrExtSize + i * 20
            buf.putInt(offset, -1) // ns
            buf.putInt(offset + 4, attr.first) // name
            buf.putInt(offset + 8, attr.second) // rawValue
            buf.putShort(offset + 12, 8) // typedValue size
            buf.put(offset + 14, 0) // res0
            buf.put(offset + 15, 0x03) // TYPE_STRING
            buf.putInt(offset + 16, attr.second) // data
        }
        return buf.array()
    }
    }
}
