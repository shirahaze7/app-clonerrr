package com.shirahaze.appcloner.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class CertGenTest {

    // 署名鍵が生成でき、2回目以降は保存済みの鍵が読み込まれることを確認する。
    @Test
    fun loadOrCreateGeneratesAndReloadsKey() {
        val dir = Files.createTempDirectory("certgen-test").toFile()
        try {
            val first = CertGen.loadOrCreate(dir)
            assertEquals("RSA", first.privateKey.algorithm)
            assertEquals("X.509", first.certificate.type)

            val second = CertGen.loadOrCreate(dir)
            assertArrayEquals(first.certificate.encoded, second.certificate.encoded)
            assertArrayEquals(first.privateKey.encoded, second.privateKey.encoded)
        } finally {
            dir.deleteRecursively()
        }
    }
}
