# バッテリー管理 (BatteryManager)

インストール済みアプリのバッテリー使用量を一覧表示し、詳細の確認・設定画面への移動・アンインストールができる Android アプリ。

- 一覧：使用量（mAh）または使用時間の多い順、並び替え、検索（アプリ名・パッケージ名）、システムアプリ表示切替（並び順と表示切替は保存されます）
- 詳細：推定消費量と内訳、直近24時間の使用時間、最終使用、バージョン等
- 管理：バッテリー設定（バックグラウンド制限）、アプリ情報（強制停止・無効化）、起動、アンインストール

対応: Android 10 (API 29) 以上。依存ライブラリなし（Kotlin + フレームワーク標準 View）。

## ビルド

Android Studio で開いて実行、または:

```
./gradlew testDebugUnitTest   # パーサの単体テスト
./gradlew assembleDebug
adb install app/build/outputs/apk/debug/app-debug.apk
```

GitHub に push すると `.github/workflows/build.yml` が単体テストを実行して APK をビルドし、Actions の Artifacts に `BatteryManager-debug` として出力します。

## 権限のセットアップ

| 機能 | 必要な権限 | 付与方法 |
|---|---|---|
| 使用時間 | 使用状況へのアクセス | アプリ内「セットアップ」→ 設定画面で許可 |
| アプリ別 mAh | BATTERY_STATS / DUMP（＋使用状況へのアクセス） | PC から adb で一度だけ付与 |

```
adb shell pm grant com.nobbytasso.batterymanager android.permission.BATTERY_STATS
adb shell pm grant com.nobbytasso.batterymanager android.permission.DUMP
adb shell pm grant com.nobbytasso.batterymanager android.permission.PACKAGE_USAGE_STATS
```

Android は通常アプリにアプリ別の消費量 API を公開していないため、mAh は `dumpsys batterystats` の
"Estimated power use (mAh)" を読み取っています（前回のフル充電以降の推定値）。adb 権限なしでも
使用時間ベースの一覧として動作します。

## 既知の制約

- 強制停止・無効化は通常アプリからは実行できないため、システムのアプリ情報画面を開きます。
- アンインストールはシステムの確認ダイアログ経由です。
- `dumpsys` の出力形式は OS バージョンで変わります。パーサは `BatteryRepo.parsePowerUse` にあります。
