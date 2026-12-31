package com.shirahaze.appcloner

import android.app.Activity
import android.os.Bundle
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore

/**
 * ホーム画面ショートカットから仮想化インスタンスを起動するための入口。
 *
 * ショートカットの表示名は作成時に指定したアプリ名になるため、
 * 仮想化方式でも名前を変えた複製として置ける。
 */
class VirtualLaunchActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val packageName = intent.getStringExtra(EXTRA_PACKAGE)
        val userId = intent.getIntExtra(EXTRA_USER_ID, -1)
        if (packageName == null || userId < 0) {
            finish()
            return
        }
        // 起動はエンジン側の処理が重い場合があるため別スレッドで行う。
        Thread {
            val launched = try {
                BlackBoxCore.get().launchApk(packageName, userId)
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (!launched) {
                    Toast.makeText(this, "起動できませんでした", Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }.start()
    }

    companion object {
        const val EXTRA_PACKAGE = "package"
        const val EXTRA_USER_ID = "user_id"
    }
}
