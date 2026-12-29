package com.shirahaze.appcloner.core

import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Clones an APK by rewriting its package name and re-signing it.
 *
 * What is rewritten:
 * - AndroidManifest.xml package name, provider authorities and custom
 *   permission / action names (see [AxmlEditor])
 * - resources.arsc package name
 * - when the clone package name has the same length as the original,
 *   package name strings inside dex files and compiled resource XML,
 *   so hardcoded references stay consistent
 *
 * Known limits of this prototype:
 * - split APKs must be cloned one by one with the same signing key and
 *   installed together in a single PackageInstaller session
 * - apps that verify their own signature will refuse to run
 * - native library alignment is not preserved specially
 */
object ApkCloner {

    fun clone(
        sourceApk: File,
        outputApk: File,
        originalPackage: String,
        clonePackage: String,
        signingKey: CertGen.SigningKey,
        log: (String) -> Unit,
        progress: (done: Int, total: Int) -> Unit
    ) {
        // 同じ長さのパッケージ名なら、dex内の文字列まで置換できる。
        val sameLength = originalPackage.length == clonePackage.length
        if (!sameLength) {
            log("注意: 複製先パッケージ名の長さが元の名前と違うため、dex内の文字列は書き換えません")
        }
        // まず未署名APKを作り、次に署名して検証する。
        val unsigned = File(outputApk.parentFile, outputApk.name + ".unsigned")
        try {
            rewriteZip(
                sourceApk, unsigned, originalPackage, clonePackage,
                sameLength, log, progress
            )
            log("署名中...")
            sign(unsigned, outputApk, signingKey)
            log("署名を検証中...")
            val result = ApkVerifier.Builder(outputApk).build().verify()
            if (result.isVerified) {
                log(
                    "署名検証OK (v1=${result.isVerifiedUsingV1Scheme}, " +
                        "v2=${result.isVerifiedUsingV2Scheme}, v3=${result.isVerifiedUsingV3Scheme})"
                )
            } else {
                val errors = result.errors.joinToString { it.toString() }
                throw IllegalStateException("署名検証に失敗しました: $errors")
            }
        } finally {
            unsigned.delete()
        }
    }

    private fun rewriteZip(
        sourceApk: File,
        unsigned: File,
        originalPackage: String,
        clonePackage: String,
        sameLength: Boolean,
        log: (String) -> Unit,
        progress: (done: Int, total: Int) -> Unit
    ) {
        // 進捗表示のため、まずエントリ数だけ数える。
        var total = 0
        ZipInputStream(FileInputStream(sourceApk)).use { zip ->
            while (zip.nextEntry != null) total++
        }

        var done = 0
        ZipInputStream(FileInputStream(sourceApk)).use { zip ->
            ZipOutputStream(FileOutputStream(unsigned)).use { out ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val name = entry.name
                    // 旧署名ファイルは除去し、それ以外は内容に応じて書き換える。
                    if (isSignatureEntry(name)) {
                        log("旧署名を除去: $name")
                    } else if (!entry.isDirectory) {
                        var bytes = zip.readBytes()
                        bytes = when {
                            name == "AndroidManifest.xml" -> AxmlEditor.rewriteManifest(
                                bytes, originalPackage, clonePackage,
                                rewriteActions = sameLength, log = log
                            )
                            name == "resources.arsc" -> BytePatch.patchArsc(
                                bytes, originalPackage, clonePackage, log
                            )
                            sameLength && isDex(name) -> {
                                val count = BytePatch.replaceAll(
                                    bytes,
                                    originalPackage.toByteArray(Charsets.UTF_8),
                                    clonePackage.toByteArray(Charsets.UTF_8)
                                )
                                if (count > 0) log("$name: パッケージ名文字列を${count}件置換")
                                bytes
                            }
                            sameLength && name.startsWith("res/") && name.endsWith(".xml") ->
                                AxmlEditor.rewriteExactPackageStrings(
                                    bytes, originalPackage, clonePackage
                                ) ?: bytes
                            else -> bytes
                        }
                        writeEntry(out, entry, bytes)
                    }
                    done++
                    progress(done, total)
                    entry = zip.nextEntry
                }
            }
        }
    }

    // 元エントリの圧縮方式を保って書き出す（STOREDはCRCとサイズが必要）。
    private fun writeEntry(out: ZipOutputStream, source: ZipEntry, bytes: ByteArray) {
        val entry = ZipEntry(source.name)
        entry.time = source.time
        if (source.method == ZipEntry.STORED) {
            entry.method = ZipEntry.STORED
            entry.size = bytes.size.toLong()
            entry.compressedSize = bytes.size.toLong()
            val crc = CRC32()
            crc.update(bytes)
            entry.crc = crc.value
        } else {
            entry.method = ZipEntry.DEFLATED
        }
        out.putNextEntry(entry)
        out.write(bytes)
        out.closeEntry()
    }

    private fun isDex(name: String): Boolean =
        name.matches(Regex("classes\\d*\\.dex"))

    private fun isSignatureEntry(name: String): Boolean {
        if (!name.startsWith("META-INF/")) return false
        val upper = name.uppercase()
        return upper == "META-INF/MANIFEST.MF" ||
            upper.endsWith(".SF") || upper.endsWith(".RSA") ||
            upper.endsWith(".DSA") || upper.endsWith(".EC")
    }

    // apksigでv1/v2/v3署名を付ける。
    private fun sign(unsigned: File, outputApk: File, signingKey: CertGen.SigningKey) {
        val signerConfig = ApkSigner.SignerConfig.Builder(
            "app-cloner",
            signingKey.privateKey,
            listOf(signingKey.certificate)
        ).build()
        ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(unsigned)
            .setOutputApk(outputApk)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(true)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(true)
            .build()
            .sign()
    }

    /**
     * Default clone package name with the same length as the original,
     * by changing the last character. [isTaken] checks for collisions.
     */
    fun suggestClonePackage(originalPackage: String, isTaken: (String) -> Boolean): String {
        val candidates = "23456789abcdefghijklmnopqrstuvwxyz"
        for (c in candidates) {
            if (originalPackage.last() == c) continue
            val candidate = originalPackage.dropLast(1) + c
            if (!isTaken(candidate)) return candidate
        }
        // Fallback: longer name (dex strings will not be rewritten).
        var suffix = 2
        while (isTaken("$originalPackage$suffix")) suffix++
        return "$originalPackage$suffix"
    }

    fun isValidPackageName(name: String): Boolean =
        name.matches(Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+"))
}
