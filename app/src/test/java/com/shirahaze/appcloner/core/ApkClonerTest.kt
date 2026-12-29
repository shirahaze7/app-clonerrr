package com.shirahaze.appcloner.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
