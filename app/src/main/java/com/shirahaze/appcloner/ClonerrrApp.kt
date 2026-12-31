package com.shirahaze.appcloner

import android.app.Application
import android.content.Context
import android.util.Log
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.app.configuration.ClientConfiguration

/**
 * 仮想化エンジン（BlackBox）の初期化を行うApplicationクラス。
 *
 * エンジンはプロセス起動直後（attachBaseContext）での初期化が必要なため、
 * ここで初期化する。初期化に失敗してもAPK書き換え方式は使えるよう、
 * 例外は握ってログに残すだけにする。
 */
class ClonerrrApp : Application() {

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        try {
            val core = BlackBoxCore.get()
            core.closeCodeInit()
            core.onBeforeMainApplicationAttach(this, base)
            // ホスト（clonerrr自身）のパッケージ名をエンジンへ伝える。
            core.doAttachBaseContext(base, object : ClientConfiguration() {
                override fun getHostPackageName(): String = base.packageName
            })
            core.onAfterMainApplicationAttach(this, base)
        } catch (e: Exception) {
            Log.e(TAG, "仮想化エンジンの初期化に失敗: ${e.message}", e)
        }
    }

    override fun onCreate() {
        super.onCreate()
        try {
            BlackBoxCore.get().doCreate()
        } catch (e: Exception) {
            Log.e(TAG, "仮想化エンジンのdoCreateに失敗: ${e.message}", e)
        }
    }

    companion object {
        private const val TAG = "ClonerrrApp"
    }
}
