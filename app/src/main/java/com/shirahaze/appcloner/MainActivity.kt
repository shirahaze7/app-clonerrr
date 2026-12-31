package com.shirahaze.appcloner

import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Button
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import com.shirahaze.appcloner.core.ApkCloner
import com.shirahaze.appcloner.core.CertGen
import top.niunaijun.blackbox.BlackBoxCore
import java.io.File
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * アプリ一覧から複製対象を選び、複製APKの作成とインストールを行う画面。
 *
 * 処理の流れ:
 * 1. ランチャーに表示されるアプリを一覧表示する
 * 2. 選択されたアプリについて複製先パッケージ名を確認する
 * 3. バックグラウンドでAPKを書き換えて再署名する（[ApkCloner]）
 * 4. PackageInstallerでインストールを開始する
 */
class MainActivity : Activity() {

    private data class AppEntry(
        val label: String,
        val packageName: String,
        val icon: Drawable,
        val appInfo: ApplicationInfo
    )

    private val executor = Executors.newSingleThreadExecutor()
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private var allApps: List<AppEntry> = emptyList()
    private var shownApps: List<AppEntry> = emptyList()
    private lateinit var adapter: AppAdapter
    private lateinit var listView: ListView
    private var showingClones = false
    private var clones: List<CloneEntry> = emptyList()
    private var pendingClone: CloneEntry? = null

    // 複製済みアプリの記録（複製先・複製元・アプリ名・作成日時・方式）。
    // 仮想化方式ではclonePackageは元のパッケージ名のままで、
    // userId（仮想ユーザー）でインスタンスを区別する。
    private data class CloneEntry(
        val clonePackage: String,
        val originalPackage: String,
        val label: String,
        val createdAt: Long,
        val method: String = METHOD_REWRITE,
        val userId: Int = -1
    ) {
        val isVirtual: Boolean get() = method == METHOD_VIRTUAL
    }

    // PackageInstallerからのインストール結果を受け取るレシーバ。
    private val installReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (confirm != null) startActivity(confirm)
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    pendingClone?.let { saveCloneRecord(it) }
                    pendingClone = null
                    log("インストール完了")
                    Toast.makeText(context, "インストール完了", Toast.LENGTH_LONG).show()
                }
                else -> {
                    val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
                    log("インストール失敗 (status=$status): $message")
                    Toast.makeText(context, "インストール失敗: $message", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "clonerrr"

        // 画面構成: 検索欄、アプリ一覧、ログ表示の縦並び。
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
        }
        val search = EditText(this).apply {
            hint = "アプリ名・パッケージ名で検索"
        }
        root.addView(search)

        // アプリ一覧と複製済み一覧の切り替え。
        val tabs = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(Button(this@MainActivity).apply {
                text = "アプリ一覧"
                setOnClickListener { switchTab(false) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(Button(this@MainActivity).apply {
                text = "複製済み"
                setOnClickListener { switchTab(true) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(tabs)

        val list = ListView(this)
        listView = list
        adapter = AppAdapter()
        list.adapter = adapter
        root.addView(
            list,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
            )
        )
        list.setOnItemClickListener { _, _, position, _ ->
            if (showingClones) {
                clones.getOrNull(position)?.let { showCloneActions(it) }
            } else {
                shownApps.getOrNull(position)?.let { showCloneDialog(it) }
            }
        }

        logView = TextView(this).apply {
            textSize = 12f
            setTextIsSelectable(true)
        }
        logScroll = ScrollView(this).apply { addView(logView) }
        root.addView(
            logScroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(150)
            )
        )
        setContentView(root)

        // 検索欄の入力に合わせて一覧を絞り込む。
        search.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) = filterApps(s?.toString().orEmpty())
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        // インストール結果レシーバを登録する。
        val filter = IntentFilter(ACTION_INSTALL_RESULT)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(installReceiver, filter)
        }

        loadApps()
        log("複製したいアプリを選んでください")
    }

    override fun onDestroy() {
        unregisterReceiver(installReceiver)
        executor.shutdown()
        super.onDestroy()
    }

    // ランチャー表示対象のアプリを取得し、自分自身を除いて名前順に並べる。
    private fun loadApps() {
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
        allApps = resolved
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != packageName }
            .map { info ->
                AppEntry(
                    label = info.loadLabel(packageManager).toString(),
                    packageName = info.packageName,
                    icon = info.loadIcon(packageManager),
                    appInfo = info
                )
            }
            .sortedBy { it.label.lowercase() }
        filterApps("")
    }

    // 検索文字列でアプリ名・パッケージ名を部分一致検索する。
    private fun filterApps(query: String) {
        shownApps = if (query.isBlank()) {
            allApps
        } else {
            allApps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }
        adapter.notifyDataSetChanged()
    }

    // パッケージ名が既に使われていないか確認する。
    private fun isPackageInstalled(name: String): Boolean = try {
        packageManager.getPackageInfo(name, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    // 複製先パッケージ名の入力ダイアログを表示する。
    private fun showCloneDialog(app: AppEntry) {
        val suggested = ApkCloner.suggestClonePackage(app.packageName, ::isPackageInstalled)
        val input = EditText(this).apply {
            setText(suggested)
            setSingleLine(true)
        }
        val labelInput = EditText(this).apply {
            setText(app.label)
            setSingleLine(true)
            hint = "アプリ名"
        }
        val splits = app.appInfo.splitSourceDirs
        val message = buildString {
            append("元パッケージ: ${app.packageName}\n")
            append("複製先パッケージ名（同じ長さだと互換性が高くなります）:")
            if (!splits.isNullOrEmpty()) {
                append("\n\nこのアプリは分割APK（${splits.size}件）です。")
                append("ベースAPKと合わせて複製します。")
            }
        }
        // 複製方式の選択。デフォルトはAPK書き換え方式。
        val methodGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(RadioButton(this@MainActivity).apply {
                id = View.generateViewId()
                text = "APK書き換え"
                isChecked = true
            })
            addView(RadioButton(this@MainActivity).apply {
                id = View.generateViewId()
                text = "仮想化"
            })
        }
        val methodNote = TextView(this).apply {
            text = "パッケージ名を変えた複製APKを作ってインストールします。"
        }
        // 仮想化方式ではパッケージ名の入力は不要なので無効化する。
        methodGroup.setOnCheckedChangeListener { _, checkedId ->
            val virtual = checkedId == methodGroup.getChildAt(1).id
            input.isEnabled = !virtual
            methodNote.text = if (virtual) {
                "元のパッケージ名のまま仮想環境で動かします。個数制限はなく、" +
                    "ライセンスがパッケージ名に紐づくアプリでも使えます。" +
                    "アプリ名は一覧とショートカットの表示名に反映されます。"
            } else {
                "パッケージ名を変えた複製APKを作ってインストールします。"
            }
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(this@MainActivity).apply { text = "複製方式:" })
            addView(methodGroup)
            addView(methodNote)
            addView(TextView(this@MainActivity).apply { text = message })
            addView(input)
            addView(TextView(this@MainActivity).apply { text = "アプリ名:" })
            addView(labelInput)
        }
        AlertDialog.Builder(this)
            .setTitle("${app.label} を複製")
            .setView(container)
            .setPositiveButton("複製する") { _, _ ->
                val newLabel = labelInput.text.toString().trim().ifBlank { app.label }
                val virtual = methodGroup.checkedRadioButtonId ==
                    methodGroup.getChildAt(1).id
                if (virtual) {
                    startVirtualClone(app, newLabel)
                    return@setPositiveButton
                }
                val clonePackage = input.text.toString().trim()
                when {
                    !ApkCloner.isValidPackageName(clonePackage) ->
                        toast("パッケージ名の形式が正しくありません")
                    clonePackage == app.packageName ->
                        toast("元と同じパッケージ名にはできません")
                    isPackageInstalled(clonePackage) ->
                        toast("そのパッケージ名は既にインストールされています")
                    else -> startClone(app, clonePackage, newLabel)
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    // 仮想化方式で複製する。新しい仮想ユーザーを作り、その中に
    // 元アプリをインストールする。パッケージ名は元のままなので、
    // ライセンスがパッケージ名に紐づくアプリでも起動できる。
    private fun startVirtualClone(app: AppEntry, newLabel: String) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("仮想化複製中")
            .setMessage("仮想環境へインストールしています...")
            .setCancelable(false)
            .show()
        executor.execute {
            try {
                val core = BlackBoxCore.get()
                // 既存の仮想ユーザーと重ならないIDを割り当てる。
                val usedIds = loadCloneRecords()
                    .filter { it.isVirtual }.map { it.userId }.toMutableSet()
                try {
                    core.users.forEach { usedIds += it.id }
                } catch (e: Exception) {
                    log("仮想ユーザー一覧の取得に失敗: ${e.message}")
                }
                var userId = 1
                while (userId in usedIds) userId++
                log("仮想化複製開始: ${app.packageName} (user=$userId)")
                core.createUser(userId)
                val result = core.installPackageAsUser(app.packageName, userId)
                if (!result.success) {
                    throw IllegalStateException(result.msg ?: "インストールに失敗しました")
                }
                saveCloneRecord(
                    CloneEntry(
                        clonePackage = app.packageName,
                        originalPackage = app.packageName,
                        label = newLabel,
                        createdAt = System.currentTimeMillis(),
                        method = METHOD_VIRTUAL,
                        userId = userId
                    )
                )
                log("仮想化複製完了: $newLabel (user=$userId)")
                runOnUiThread {
                    dialog.dismiss()
                    toast("仮想化複製が完了しました")
                    if (showingClones) {
                        loadClones()
                        listView.adapter = CloneAdapter()
                    }
                }
            } catch (e: Exception) {
                log("仮想化複製エラー: ${e.javaClass.simpleName}: ${e.message}")
                runOnUiThread {
                    dialog.dismiss()
                    toast("仮想化複製に失敗しました。ログを確認してください")
                }
            }
        }
    }

    // 仮想化インスタンスをホーム画面ショートカットとして置く。
    // 表示名は複製時に指定したアプリ名になる。
    private fun createVirtualShortcut(clone: CloneEntry) {
        try {
            val shortcutManager =
                getSystemService(android.content.pm.ShortcutManager::class.java)
            if (shortcutManager == null || !shortcutManager.isRequestPinShortcutSupported) {
                toast("この端末ではショートカットを作成できません")
                return
            }
            val intent = Intent(this, VirtualLaunchActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra(VirtualLaunchActivity.EXTRA_PACKAGE, clone.clonePackage)
                putExtra(VirtualLaunchActivity.EXTRA_USER_ID, clone.userId)
            }
            val icon = appEntryFor(clone.originalPackage)?.icon
            val builder = android.content.pm.ShortcutInfo.Builder(
                this, "virtual-${clone.clonePackage}-${clone.userId}"
            )
                .setShortLabel(clone.label)
                .setIntent(intent)
            if (icon is android.graphics.drawable.BitmapDrawable) {
                builder.setIcon(
                    android.graphics.drawable.Icon.createWithBitmap(icon.bitmap)
                )
            }
            shortcutManager.requestPinShortcut(builder.build(), null)
        } catch (e: Exception) {
            log("ショートカット作成エラー: ${e.message}")
            toast("ショートカットを作成できませんでした")
        }
    }

    // インストール許可を確認したうえで、複製処理をバックグラウンドで実行する。
    private fun startClone(app: AppEntry, clonePackage: String, newLabel: String) {
        if (!packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(this)
                .setTitle("インストール許可が必要です")
                .setMessage("複製したアプリをインストールするため、「不明なアプリのインストール」を許可してください。")
                .setPositiveButton("設定を開く") { _, _ ->
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:$packageName")
                        )
                    )
                }
                .setNegativeButton("キャンセル", null)
                .show()
            return
        }

        val status = TextView(this).apply { text = "準備中..." }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            .apply { max = 100 }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            addView(status)
            addView(progressBar)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("複製中")
            .setView(container)
            .setCancelable(false)
            .show()

        // APKの書き換えと署名は時間がかかるため専用スレッドで実行し、
        // 進捗はダイアログとログに反映する。
        executor.execute {
            try {
                // 分割APKがある場合はベースAPKと全分割APKを同じ署名鍵で複製し、
                // 1つのセッションでまとめてインストールする必要がある。
                // ベースだけ入れると INSTALL_FAILED_MISSING_SPLIT になる。
                val sources = listOf(app.appInfo.sourceDir) +
                    (app.appInfo.splitSourceDirs?.toList() ?: emptyList())
                val outDir = File(cacheDir, "clones").apply {
                    mkdirs()
                    // 前回の複製APKが溜まらないよう、開始前に掃除する。
                    listFiles()?.forEach { it.delete() }
                }
                val signingKey = CertGen.loadOrCreate(filesDir)
                log("複製開始: ${app.packageName} -> $clonePackage")
                if (sources.size > 1) {
                    log("分割APK ${sources.size - 1}件を含めて複製します")
                }
                val outputs = sources.mapIndexed { index, path ->
                    val source = File(path)
                    val output = if (index == 0) {
                        File(outDir, "$clonePackage.apk")
                    } else {
                        File(outDir, "$clonePackage-${source.name}")
                    }
                    log("複製中 (${index + 1}/${sources.size}): ${source.name}")
                    ApkCloner.clone(
                        sourceApk = source,
                        outputApk = output,
                        originalPackage = app.packageName,
                        clonePackage = clonePackage,
                        signingKey = signingKey,
                        // アプリ名の変更はベースAPKのmanifestだけに適用する。
                        newLabel = if (index == 0 && newLabel != app.label) newLabel else null,
                        log = { message -> log(message) },
                        progress = { done, total ->
                            runOnUiThread {
                                progressBar.progress =
                                    if (total > 0) done * 100 / total else 0
                                status.text =
                                    "APK書き換え中 (${index + 1}/${sources.size}) $done / $total"
                            }
                        }
                    )
                    log("複製APK作成完了: ${output.name} (${output.length() / 1024} KB)")
                    output
                }
                pendingClone = CloneEntry(
                    clonePackage = clonePackage,
                    originalPackage = app.packageName,
                    label = newLabel,
                    createdAt = System.currentTimeMillis()
                )
                runOnUiThread {
                    dialog.dismiss()
                    installApks(outputs, clonePackage)
                }
            } catch (e: Exception) {
                log("エラー: ${e.javaClass.simpleName}: ${e.message}")
                runOnUiThread {
                    dialog.dismiss()
                    toast("複製に失敗しました。ログを確認してください")
                }
            }
        }
    }

    // 作成した複製APK（分割APK含む）をPackageInstallerセッション経由で
    // まとめてインストールする。
    private fun installApks(apks: List<File>, clonePackage: String) {
        try {
            val installer = packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply { setAppPackageName(clonePackage) }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apks.forEachIndexed { index, apk ->
                    session.openWrite("clone-$index.apk", 0, apk.length()).use { out ->
                        FileInputStream(apk).use { it.copyTo(out) }
                        session.fsync(out)
                    }
                }
                val intent = Intent(ACTION_INSTALL_RESULT).setPackage(packageName)
                val pendingIntent = android.app.PendingIntent.getBroadcast(
                    this, sessionId, intent,
                    android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                        android.app.PendingIntent.FLAG_MUTABLE
                )
                session.commit(pendingIntent.intentSender)
            }
            log("インストールを開始しました")
        } catch (e: Exception) {
            log("インストール開始エラー: ${e.message}")
            toast("インストールを開始できませんでした")
        }
    }

    // アプリ一覧と複製済み一覧を切り替える。
    private fun switchTab(clonesTab: Boolean) {
        showingClones = clonesTab
        if (clonesTab) {
            loadClones()
            listView.adapter = CloneAdapter()
        } else {
            listView.adapter = adapter
            filterApps("")
        }
    }

    override fun onResume() {
        super.onResume()
        // アンインストール等から戻ったときに一覧を最新化する。
        if (showingClones) {
            loadClones()
            listView.adapter = CloneAdapter()
        }
    }

    // 複製済み一覧を読み込む。記録に加えて、複製用署名鍵の証明書と
    // 一致するアプリも複製済みとして拾う（記録が消えた場合の救済）。
    private fun loadClones() {
        val records = loadCloneRecords().toMutableList()
        val known = records.filter { !it.isVirtual }
            .map { it.clonePackage }.toMutableSet()
        try {
            val cloneCert = CertGen.loadOrCreate(filesDir).certificate.encoded
            for (app in allApps) {
                if (app.packageName in known) continue
                val info = packageManager.getPackageInfo(
                    app.packageName, PackageManager.GET_SIGNING_CERTIFICATES
                )
                val signers = info.signingInfo?.apkContentsSigners ?: continue
                if (signers.any { it.toByteArray().contentEquals(cloneCert) }) {
                    records += CloneEntry(
                        clonePackage = app.packageName,
                        originalPackage = "",
                        label = app.label,
                        createdAt = info.firstInstallTime
                    )
                    known += app.packageName
                }
            }
        } catch (e: Exception) {
            log("複製済みの走査に失敗: ${e.message}")
        }
        // アンインストール済みのものは一覧から除く。
        // 仮想化方式はエンジン側に残っているかで判定する。
        clones = records
            .filter { record ->
                if (record.isVirtual) {
                    try {
                        BlackBoxCore.get()
                            .isInstalled(record.clonePackage, record.userId)
                    } catch (e: Exception) {
                        true
                    }
                } else {
                    isPackageInstalled(record.clonePackage)
                }
            }
            .sortedByDescending { it.createdAt }
    }

    // 複製済みアプリに対する操作メニューを表示する。
    private fun showCloneActions(clone: CloneEntry) {
        if (clone.isVirtual) {
            showVirtualCloneActions(clone)
            return
        }
        val actions = arrayOf("開く", "さらに複製", "アプリ情報", "アンインストール", "一覧から削除")
        // AlertDialogはメッセージと選択肢を両方設定すると選択肢が
        // 表示されなくなるため、パッケージ名はタイトルに含める。
        AlertDialog.Builder(this)
            .setTitle("${clone.label}\n${clone.clonePackage}")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> packageManager.getLaunchIntentForPackage(clone.clonePackage)
                        ?.let { startActivity(it) }
                        ?: toast("起動できませんでした")
                    1 -> appEntryFor(clone.clonePackage)
                        ?.let { showCloneDialog(it) }
                        ?: toast("複製元が見つかりません")
                    2 -> startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${clone.clonePackage}")
                        )
                    )
                    3 -> startActivity(
                        Intent(
                            Intent.ACTION_DELETE,
                            Uri.parse("package:${clone.clonePackage}")
                        )
                    )
                    4 -> {
                        removeCloneRecord(clone)
                        loadClones()
                        listView.adapter = CloneAdapter()
                    }
                }
            }
            .show()
    }

    // 仮想化インスタンスに対する操作メニューを表示する。
    private fun showVirtualCloneActions(clone: CloneEntry) {
        val actions = arrayOf(
            "開く", "さらに複製", "ホーム画面にショートカットを作成",
            "データを削除", "削除"
        )
        AlertDialog.Builder(this)
            .setTitle("${clone.label}\n${clone.clonePackage}（仮想化 user=${clone.userId}）")
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> executor.execute {
                        val launched = try {
                            BlackBoxCore.get().launchApk(clone.clonePackage, clone.userId)
                        } catch (e: Exception) {
                            log("仮想化起動エラー: ${e.message}")
                            false
                        }
                        if (!launched) runOnUiThread { toast("起動できませんでした") }
                    }
                    1 -> appEntryFor(clone.originalPackage)
                        ?.let { showCloneDialog(it) }
                        ?: toast("複製元が見つかりません")
                    2 -> createVirtualShortcut(clone)
                    3 -> AlertDialog.Builder(this)
                        .setTitle("データを削除しますか？")
                        .setMessage("${clone.label} の仮想環境内のデータが消えます。")
                        .setPositiveButton("削除") { _, _ ->
                            executor.execute {
                                try {
                                    BlackBoxCore.get()
                                        .clearPackage(clone.clonePackage, clone.userId)
                                    log("仮想化データを削除: ${clone.label}")
                                } catch (e: Exception) {
                                    log("データ削除エラー: ${e.message}")
                                }
                            }
                        }
                        .setNegativeButton("キャンセル", null)
                        .show()
                    4 -> AlertDialog.Builder(this)
                        .setTitle("削除しますか？")
                        .setMessage("${clone.label} の仮想化インスタンスを削除します。")
                        .setPositiveButton("削除") { _, _ ->
                            executor.execute {
                                try {
                                    BlackBoxCore.get().uninstallPackageAsUser(
                                        clone.clonePackage, clone.userId
                                    )
                                } catch (e: Exception) {
                                    log("仮想化削除エラー: ${e.message}")
                                }
                                removeCloneRecord(clone)
                                runOnUiThread {
                                    loadClones()
                                    listView.adapter = CloneAdapter()
                                }
                            }
                        }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            }
            .show()
    }

    // パッケージ名から一覧表示用の情報を作る。
    private fun appEntryFor(packageName: String): AppEntry? = try {
        val info = packageManager.getApplicationInfo(packageName, 0)
        AppEntry(
            label = info.loadLabel(packageManager).toString(),
            packageName = packageName,
            icon = info.loadIcon(packageManager),
            appInfo = info
        )
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    // 複製記録をファイルから読み込む。
    private fun loadCloneRecords(): List<CloneEntry> {
        val file = File(filesDir, "clones.json")
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { i ->
                val obj = array.getJSONObject(i)
                CloneEntry(
                    clonePackage = obj.getString("clonePackage"),
                    originalPackage = obj.optString("originalPackage"),
                    label = obj.optString("label"),
                    createdAt = obj.optLong("createdAt"),
                    method = obj.optString("method", METHOD_REWRITE),
                    userId = obj.optInt("userId", -1)
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 複製記録を保存する（同じ複製先があれば置き換える）。
    private fun saveCloneRecord(entry: CloneEntry) {
        val records = loadCloneRecords().filterNot { sameClone(it, entry) } + entry
        writeCloneRecords(records)
    }

    private fun removeCloneRecord(entry: CloneEntry) {
        writeCloneRecords(loadCloneRecords().filterNot { sameClone(it, entry) })
    }

    // 同じ複製かどうかは方式・パッケージ名・仮想ユーザーIDで判定する。
    private fun sameClone(a: CloneEntry, b: CloneEntry): Boolean =
        a.method == b.method && a.clonePackage == b.clonePackage && a.userId == b.userId

    private fun writeCloneRecords(records: List<CloneEntry>) {
        val array = JSONArray()
        for (record in records) {
            array.put(
                JSONObject()
                    .put("clonePackage", record.clonePackage)
                    .put("originalPackage", record.originalPackage)
                    .put("label", record.label)
                    .put("createdAt", record.createdAt)
                    .put("method", record.method)
                    .put("userId", record.userId)
            )
        }
        File(filesDir, "clones.json").writeText(array.toString())
    }

    // 時刻付きでログ欄へ1行追加し、最下部までスクロールする。
    private fun log(message: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
        runOnUiThread {
            logView.append("[$time] $message\n")
            logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    // アプリ一覧の1行（アイコン、アプリ名、パッケージ名）を描画するアダプタ。
    private inner class AppAdapter : BaseAdapter() {
        override fun getCount(): Int = shownApps.size
        override fun getItem(position: Int): AppEntry = shownApps[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(40), dp(40)))
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                    addView(TextView(this@MainActivity).apply { textSize = 16f })
                    addView(TextView(this@MainActivity).apply { textSize = 12f })
                }
                addView(texts)
            }
            val app = shownApps[position]
            (row.getChildAt(0) as ImageView).setImageDrawable(app.icon)
            val texts = row.getChildAt(1) as LinearLayout
            (texts.getChildAt(0) as TextView).text = app.label
            (texts.getChildAt(1) as TextView).text = app.packageName
            return row
        }
    }

    // 複製済み一覧の1行（アイコン、アプリ名、パッケージ名と作成日時）を描画する。
    private inner class CloneAdapter : BaseAdapter() {
        override fun getCount(): Int = clones.size
        override fun getItem(position: Int): CloneEntry = clones[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(8), dp(8), dp(8), dp(8))
                addView(ImageView(this@MainActivity), LinearLayout.LayoutParams(dp(40), dp(40)))
                val texts = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, 0, 0)
                    addView(TextView(this@MainActivity).apply { textSize = 16f })
                    addView(TextView(this@MainActivity).apply { textSize = 12f })
                }
                addView(texts)
            }
            val clone = clones[position]
            val entry = appEntryFor(
                if (clone.isVirtual) clone.originalPackage else clone.clonePackage
            )
            (row.getChildAt(0) as ImageView).setImageDrawable(entry?.icon)
            val texts = row.getChildAt(1) as LinearLayout
            // 複製時に指定したアプリ名を優先して表示する。
            (texts.getChildAt(0) as TextView).text =
                clone.label.ifBlank { entry?.label ?: clone.clonePackage }
            val date = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN)
                .format(Date(clone.createdAt))
            val methodLabel = if (clone.isVirtual) "仮想化" else "書き換え"
            (texts.getChildAt(1) as TextView).text =
                "[$methodLabel] ${clone.clonePackage}（$date）"
            return row
        }
    }

    companion object {
        private const val ACTION_INSTALL_RESULT = "com.shirahaze.appcloner.INSTALL_RESULT"
        private const val METHOD_REWRITE = "rewrite"
        private const val METHOD_VIRTUAL = "virtual"
    }
}
