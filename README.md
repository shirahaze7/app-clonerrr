# clonerrr

<p align="center"><img src="docs/icon.png" width="128" alt="clonerrr icon"></p>

Androidアプリを複製するツールです。複製方式は2つから選べます。

- **APK書き換え方式**（デフォルト）：パッケージ名を書き換えて再署名したAPKを作成し、そのままインストールします
- **仮想化方式**（v1.1.0-beta.1から、プレリリース）：元のパッケージ名のまま仮想環境で動かします。個数制限がなく、ライセンスがパッケージ名に紐づくアプリでも使えます

同じアプリを別アカウント用にもう1つ入れたい場合などに使えます。

## 使い方

1. アプリを起動し、複製したいアプリを選ぶ
2. 複製方式（APK書き換え／仮想化）、複製先パッケージ名、アプリ名を確認する（パッケージ名の初期値は元の名前と同じ長さの候補、アプリ名はどちらの方式でも変更可能）
3. 「複製する」を押す。書き換え方式ではAPKの書き換えと署名が行われ、インストール画面が開く。仮想化方式では仮想環境へインストールされる

複製したアプリは「複製済み」タブで管理できます。開く、さらに複製する、アプリ情報、アンインストールができます。仮想化インスタンスはホーム画面ショートカットの作成、データ削除、削除ができます。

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
- ライセンスやAPIキーが元のパッケージ名に紐づくアプリは、書き換え方式では起動しないことがある。その場合は仮想化方式を使う
- 仮想化方式はアプリによって動かないことがある（Play Integrity等の完全性チェック、Googleサービス連携など）
- 64bit端末では、32bit専用（ネイティブライブラリが32bitのみ）のアプリは仮想化方式でも動かないことがある

## ビルド

Android Studioで開くか、コマンドラインでビルドします。

仮想化エンジン（[Blacks-BlackBox](https://github.com/Black00Z/Blacks-BlackBox)、Apache-2.0）はリポジトリに含めず、ビルド前にコミット固定で取得します。

```sh
./scripts/fetch-engine.sh
gradle testDebugUnitTest assembleDebug
```

APKは `app/build/outputs/apk/debug/app-debug.apk` に出力されます。

## ライセンス

MIT License

仮想化エンジンには [Blacks-BlackBox](https://github.com/Black00Z/Blacks-BlackBox)（BlackBox / VirtualApp系、Apache License 2.0）を使っています。エンジンのソースはビルド時に取得し、このリポジトリには含めていません。

---

# clonerrr (English)

An Android app cloner with two cloning methods:

- **APK rewriting** (default): creates a copy with a rewritten package name,
  re-signs it, and installs it right away
- **Virtualization** (since v1.1.0-beta.1, prerelease): runs the app inside a
  virtual environment under its original package name, with no limit on the
  number of copies. Works even when an SDK license is bound to the package name

Useful when you want another copy of the same app, for example for another
account.

## Usage

1. Launch the app and pick the app to clone
2. Choose the method (APK rewriting / virtualization), confirm the clone
   package name (the default candidate has the same length as the original)
   and the app name, which you can change with either method
3. Tap "Clone". Rewriting rewrites and signs the APK, then opens the install
   screen. Virtualization installs the app into the virtual environment

Cloned apps can be managed in the "複製済み" (Cloned) tab: open, clone
again, app info, and uninstall. Virtual instances also support home-screen
shortcuts, clearing data, and deletion.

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
- Apps whose SDK license or API key is bound to the original package name
  may not start with APK rewriting; use virtualization for those
- Virtualization does not work for every app (integrity checks, Google
  services integration, ...)
- On 64-bit devices, 32-bit-only apps (32-bit native libraries only) may
  not run even with virtualization

## Build

The virtualization engine ([Blacks-BlackBox](https://github.com/Black00Z/Blacks-BlackBox),
Apache-2.0) is not included in this repository; fetch it at a pinned commit
before building:

```sh
./scripts/fetch-engine.sh
gradle testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

## License

MIT License

The virtualization engine is [Blacks-BlackBox](https://github.com/Black00Z/Blacks-BlackBox)
(BlackBox / VirtualApp lineage, Apache License 2.0), fetched at build time
and not included in this repository.
