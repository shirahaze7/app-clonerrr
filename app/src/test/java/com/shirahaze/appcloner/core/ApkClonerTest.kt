package com.shirahaze.appcloner.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ApkClonerTest {

    // 提案される複製先パッケージ名が元の名前と同じ長さになることを確認する。
    @Test
    fun suggestClonePackageKeepsLength() {
        val suggested = ApkCloner.suggestClonePackage("com.example.app") { false }
        assertEquals("com.example.app".length, suggested.length)
        assertTrue(suggested != "com.example.app")
    }

    // 既に使われている候補は避けることを確認する。
    @Test
    fun suggestClonePackageAvoidsTakenNames() {
        val first = ApkCloner.suggestClonePackage("com.example.app") { false }
        val second = ApkCloner.suggestClonePackage("com.example.app") { it == first }
        assertTrue(second != first)
        assertEquals("com.example.app".length, second.length)
    }

    // uses-sdkのないmanifest（分割APK）でも署名検証を通ることを確認する。
    // 検証時の最低プラットフォームを固定しないと、古いAPIレベル前提で
    // v1署名の検証に失敗扱いになっていた。
    @Test
    fun cloneSplitLikeApkWithoutUsesSdk() {
        val dir = Files.createTempDirectory("clonerrr-test").toFile()
        val source = File(dir, "split_config.arm64_v8a.apk")
        ZipOutputStream(FileOutputStream(source)).use { out ->
            out.putNextEntry(ZipEntry("AndroidManifest.xml"))
            out.write(AxmlEditorTest.buildManifest())
            out.closeEntry()
            val so = ByteArray(1024) { it.toByte() }
            val lib = ZipEntry("lib/arm64-v8a/libfoo.so").apply {
                method = ZipEntry.STORED
                size = so.size.toLong()
                compressedSize = so.size.toLong()
                crc = CRC32().apply { update(so) }.value
            }
            out.putNextEntry(lib)
            out.write(so)
            out.closeEntry()
        }
        val output = File(dir, "clone.apk")
        ApkCloner.clone(
            sourceApk = source,
            outputApk = output,
            originalPackage = "com.example.app",
            clonePackage = "com.example.ap2",
            signingKey = CertGen.loadOrCreate(dir),
            log = {},
            progress = { _, _ -> }
        )
        assertTrue(output.length() > 0)
    }

    // パッケージ名の形式チェックを確認する。
    @Test
    fun isValidPackageNameChecksFormat() {
        assertTrue(ApkCloner.isValidPackageName("com.example.app"))
        assertTrue(ApkCloner.isValidPackageName("jp.co.example.my_app2"))
        assertFalse(ApkCloner.isValidPackageName("app"))
        assertFalse(ApkCloner.isValidPackageName("com.example.2app"))
        assertFalse(ApkCloner.isValidPackageName("com.example."))
        assertFalse(ApkCloner.isValidPackageName(""))
    }
}
