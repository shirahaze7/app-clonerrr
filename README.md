# clonerrr

<p align="center"><img src="docs/icon.png" width="128" alt="clonerrr icon"></p>

APK書き換え方式でAndroidアプリを複製するツールです。
インストール済みアプリを一覧から選び、パッケージ名を書き換えて再署名したAPKを作成し、そのままインストールします。同じアプリを別アカウント用にもう1つ入れたい場合などに使えます。

## 使い方

1. アプリを起動し、複製したいアプリを選ぶ
2. 複製先パッケージ名とアプリ名を確認する（パッケージ名の初期値は元の名前と同じ長さの候補、アプリ名は変更可能）
3. 「複製する」を押すとAPKの書き換えと署名が行われ、インストール画面が開く

複製したアプリは「複製済み」タブで管理できます。開く、さらに複製する、アプリ情報、アンインストールができます。

初回は「不明なアプリのインストール」の許可が必要です。

## 仕組み

- AndroidManifest.xml のパッケージ名、providerのauthorities、カスタム権限名、アクション名を書き換え
- resources.arsc のパッケージ名を書き換え
- 複製先パッケージ名が元の名前と同じ長さの場合、dex内やコンパイル済みリソースXML内のパッケージ名文字列も置換し、ハードコードされた参照（BuildConfig.APPLICATION_ID、authorities等）との整合を保つ
- 署名は端末内で生成した自己署名鍵で付け直す（v1/v2/v3）

## 制限

- 分割APK（App Bundle形式）はベースAPKと全分割APKを複製してまとめてインストールします
- 自分の署名を検証するアプリは起動しないことがある
- Google Play連携、課金、Play Integrity等は元のアプリとは別扱いになる
- 複製先パッケージ名の長さが元と違う場合、dex内の文字列は書き換えないため互換性が下がる
- 複製したアプリのデータは元のアプリとは共有されない

## ビルド

Android Studioで開くか、コマンドラインでビルドします。

```sh
gradle testDebugUnitTest assembleDebug
```

APKは `app/build/outputs/apk/debug/app-debug.apk` に出力されます。

## ライセンス

MIT License

---

# clonerrr (English)

An Android app cloner based on APK rewriting.
Pick an installed app from the list, and it creates a copy with a rewritten
package name, re-signs it, and installs it right away. Useful when you want a
second copy of the same app, for example for another account.

## Usage

1. Launch the app and pick the app to clone
2. Confirm the clone package name (the default candidate has the same length
   as the original) and the app name, which you can change
3. Tap "Clone" to rewrite and sign the APK, then install it

Cloned apps can be managed in the "複製済み" (Cloned) tab: open, clone
again, app info, and uninstall.

You need to allow "install unknown apps" on first use.

## How it works

- Rewrites the package name, provider authorities, custom permission names,
  and action names in AndroidManifest.xml
- Rewrites the package name in resources.arsc
- When the clone package name has the same length as the original, package
  name strings inside dex files and compiled resource XML are also replaced,
  keeping hardcoded references (BuildConfig.APPLICATION_ID, authorities, ...)
  consistent
- Re-signs the APK with a self-signed key generated on the device (v1/v2/v3)

## Limitations

- Split APKs (App Bundles) are cloned together with the base APK and
  installed in a single session
- Apps that verify their own signature may refuse to start
- Google Play services, billing, and Play Integrity treat the clone as a
  different app
- If the clone package name has a different length, dex strings are not
  rewritten and compatibility drops
- Clone data is not shared with the original app

## Build

Open the project in Android Studio, or build from the command line:

```sh
gradle testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License

MIT License
