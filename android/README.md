# 地震観測モニタ Android 版

`android/build/earthquake-monitor.apk` を Android 8.0（API 26）以降の端末へ転送して開きます。端末の Android System WebView または Chrome を更新してお使いください。地震一覧と観測震度の取得にはインターネット接続が必要です。地図はアプリに同梱しています。

Android 版は Web 版の `index.html` と `assets/` を使って同じ画面を表示します。地震情報は端末から気象庁に直接取得し、Python サーバーを起動する必要はありません。

画面を表示している間は、発表から30秒以内の反映を目標に、気象庁の地震一覧を25秒ごとに確認します。アプリに戻ったときはすぐに確認します。反映までの時間は気象庁の配信状況と通信環境に左右されます。

緊急地震速報（警報）は、アプリ画面で P2P地震情報の WebSocket から受信して補助表示します。起動時と再接続時は直近の履歴を確認します。警報の対象地域・発表時刻、取消、観測最大震度への切り替え、気象庁の一覧への掲載時または10分経過時の自動終了は、Web 版と共通です。[P2P地震情報 API 仕様](https://www.p2pquake.net/develop/json_api_v2/)

## Windows で再ビルド

Android SDK Platform 36 以降、Android SDK Build-Tools 36.0.0 以降、JDK 17 以降を用意し、プロジェクトのルートで実行します。Android Studio の標準インストール先も自動で探します。

```powershell
powershell -ExecutionPolicy Bypass -File .\android\build.ps1
```

SDK または JDK のインストール先が異なる場合は、`-Sdk` と `-JavaHome` で指定できます。APK は `android/build/earthquake-monitor.apk` に生成されます。既存の端末へ更新インストールする場合は、同じ `android/build/debug.keystore` を使って再ビルドしてください。

## Android Studio で試す

1. Device Manager で Android エミュレーターを起動し、ホーム画面が表示されるまで待ちます。
2. ビルドした `earthquake-monitor.apk` をエミュレーターの画面にドラッグ＆ドロップします。
3. アプリ一覧から「地震観測モニタ」を開きます。「地震情報を取得済み」と表示されたら接続成功です。

APK を配布する場合は、[GitHub Releases](https://docs.github.com/ja/repositories/releasing-projects-on-github/managing-releases-in-a-repository) に添付できます。
