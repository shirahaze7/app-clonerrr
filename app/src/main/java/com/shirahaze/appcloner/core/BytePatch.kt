package com.shirahaze.appcloner.core

/**
 * Same-length byte replacement helpers.
 *
 * When the clone package name has the same length as the original, package
 * name occurrences inside dex files and resources.arsc can be replaced in
 * place without rebuilding those formats. This keeps hardcoded strings such
 * as BuildConfig.APPLICATION_ID, provider authorities and custom permission
 * names consistent with the rewritten manifest.
 */
object BytePatch {

    /**
     * Patch a dex file: replace package name strings (same length only),
     * then fix the header checksum and signature. Without the header fix
     * the runtime treats the dex as corrupt and its classes go missing
     * (ClassNotFoundException for the Application class).
     * Returns the number of replaced occurrences.
     */
    fun patchDex(data: ByteArray, originalPackage: String, clonePackage: String): Int {
        val count = replaceAll(
            data,
            originalPackage.toByteArray(Charsets.UTF_8),
            clonePackage.toByteArray(Charsets.UTF_8)
        )
        if (count > 0) fixDexHeader(data)
        return count
    }

    // dexヘッダのSHA-1署名（12〜32バイト目）とAdler32チェックサム
    // （8〜12バイト目）を、書き換え後の内容で再計算する。
    private fun fixDexHeader(data: ByteArray) {
        if (data.size < 32) return
        val magic = String(data, 0, 4, Charsets.US_ASCII)
        if (magic != "dex\n") return
        // 署名は32バイト目以降のSHA-1。
        val sha1 = java.security.MessageDigest.getInstance("SHA-1")
        sha1.update(data, 32, data.size - 32)
        sha1.digest().copyInto(data, 12)
        // チェックサムは12バイト目以降のAdler32。
        val adler = java.util.zip.Adler32()
        adler.update(data, 12, data.size - 12)
        val value = adler.value
        data[8] = (value and 0xFF).toByte()
        data[9] = ((value shr 8) and 0xFF).toByte()
        data[10] = ((value shr 16) and 0xFF).toByte()
        data[11] = ((value shr 24) and 0xFF).toByte()
    }

    /** Replace every occurrence of [from] with [to] (same length). Returns count. */
    fun replaceAll(data: ByteArray, from: ByteArray, to: ByteArray): Int {
        require(from.size == to.size) { "same length required" }
        if (from.isEmpty()) return 0
        var count = 0
        var i = 0
        while (i <= data.size - from.size) {
            var matched = true
            for (j in from.indices) {
                if (data[i + j] != from[j]) {
                    matched = false
                    break
                }
            }
            if (matched) {
                to.copyInto(data, i)
                count++
                i += from.size
            } else {
                i++
            }
        }
        return count
    }

    /**
     * Patch resources.arsc: the package name field of each ResTable_package
     * chunk, plus (same-length only) plain and UTF-16LE occurrences of the
     * package name in string pools.
     */
    fun patchArsc(
        data: ByteArray,
        originalPackage: String,
        clonePackage: String,
        log: (String) -> Unit
    ): ByteArray {
        // 元データを壊さないようコピーに対してパッチを当てる。
        val result = data.copyOf()
        // ResTable_package chunks: type 0x0200, id at +8, name[128] UTF-16 at +12.
        var offset = 0
        while (offset + 12 <= result.size) {
            val type = (result[offset].toInt() and 0xFF) or
                ((result[offset + 1].toInt() and 0xFF) shl 8)
            val size = readIntLE(result, offset + 4)
            if (size < 8) break
            if (type == 0x0200 && offset + 12 + 256 <= result.size) {
                val nameBytes = result.copyOfRange(offset + 12, offset + 12 + 256)
                val name = String(nameBytes, Charsets.UTF_16LE).trimEnd('\u0000')
                if (name == originalPackage) {
                    val encoded = clonePackage.take(127).toByteArray(Charsets.UTF_16LE)
                    result.fill(0, offset + 12, offset + 12 + 256)
                    encoded.copyInto(result, offset + 12)
                    log("resources.arsc: package name -> $clonePackage")
                }
            }
            // Only walk top-level chunks of the table.
            if (offset == 0) {
                val headerSize = (result[2].toInt() and 0xFF) or
                    ((result[3].toInt() and 0xFF) shl 8)
                if (headerSize < 8) break
                offset = headerSize
            } else {
                offset += size
            }
        }
        // 同じ長さの場合のみ、文字列プール内の出現箇所も置換できる。
        if (originalPackage.length == clonePackage.length) {
            val plain = replaceAll(
                result,
                originalPackage.toByteArray(Charsets.UTF_8),
                clonePackage.toByteArray(Charsets.UTF_8)
            )
            val utf16 = replaceAll(
                result,
                originalPackage.toByteArray(Charsets.UTF_16LE),
                clonePackage.toByteArray(Charsets.UTF_16LE)
            )
            if (plain + utf16 > 0) {
                log("resources.arsc: replaced ${plain + utf16} package name occurrences")
            }
        }
        return result
    }

    private fun readIntLE(data: ByteArray, offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }
}
