package com.shirahaze.appcloner.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class BytePatchTest {

    // 同じ長さのバイト列置換が全出現箇所に効くことを確認する。
    @Test
    fun replaceAllReplacesEveryOccurrence() {
        val data = "com.example.app and com.example.app".toByteArray()
        val count = BytePatch.replaceAll(
            data,
            "com.example.app".toByteArray(),
            "com.example.ap2".toByteArray()
        )
        assertEquals(2, count)
        assertEquals("com.example.ap2 and com.example.ap2", String(data))
    }

    // resources.arscのパッケージ名フィールドが書き換わることを確認する。
    @Test
    fun patchArscRewritesPackageName() {
        val arsc = buildArsc("com.example.app")
        val patched = BytePatch.patchArsc(arsc, "com.example.app", "com.example.ap2") {}
        val nameBytes = patched.copyOfRange(12 + 12, 12 + 12 + 256)
        val name = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000')
        assertEquals("com.example.ap2", name)
    }

    // 元と違うパッケージ名のarscは変更しないことを確認する。
    @Test
    fun patchArscLeavesOtherPackagesAlone() {
        val arsc = buildArsc("com.other.app")
        val patched = BytePatch.patchArsc(arsc, "com.example.app", "com.example.ap2") {}
        assertArrayEquals(arsc, patched)
        assertTrue(patched.isNotEmpty())
    }

    // 最小構成のresources.arsc（テーブルヘッダ＋パッケージチャンク）を組み立てる。
    private fun buildArsc(packageName: String): ByteArray {
        val headerSize = 12
        val packageChunkSize = 288
        val buf = ByteBuffer.allocate(headerSize + packageChunkSize)
            .order(ByteOrder.LITTLE_ENDIAN)
        // ResTable_header
        buf.putShort(0, 0x0002)
        buf.putShort(2, headerSize.toShort())
        buf.putInt(4, headerSize + packageChunkSize)
        buf.putInt(8, 1) // packageCount
        // ResTable_package
        buf.putShort(headerSize, 0x0200)
        buf.putShort(headerSize + 2, packageChunkSize.toShort())
        buf.putInt(headerSize + 4, packageChunkSize)
        buf.putInt(headerSize + 8, 0x7f) // id
        val name = packageName.toByteArray(Charsets.UTF_16LE)
        buf.position(headerSize + 12)
        buf.put(name)
        return buf.array()
    }
}
