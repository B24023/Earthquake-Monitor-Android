# 地震観測モニタ

気象庁から発表された地震と各地の観測震度を、独自の日本周辺地図と一覧で表示します。震度は配信された階級を使用し、観測点は詳細データ中の緯度・経度で描画します。速報で地点が未掲載の場合は地域別の最大震度を表示します。

## Android 版

Android 8.0 以降に対応しています。Android 版は Web 版と同じ画面・地図を使い、表示中は気象庁の地震一覧を25秒ごとに確認します。

モニタは、P2P地震情報の緊急地震速報（警報）を受信した時点で、対象地域と警報の発表時刻をポップアップに補助表示します。発表の更新や取消に対応し、同じ地震の観測結果が届くと観測最大震度を表示します。直近の震度3以上の観測結果も、気象庁の地震一覧に載るまで表示します。ポップアップは一覧への掲載時か発生から10分で閉じます。発生時刻を含まない警報では、発表時刻を表示期限の起点にします。[P2P地震情報 API 仕様](https://www.p2pquake.net/develop/json_api_v2/) · [二次利用条件](https://www.p2pquake.net/secondary_use/)

### 地震ニュース（v1.6.0）

- 「地震ニュース」タブで震度速報、震源情報、震源・震度情報、顕著な地震の震源要素更新、長周期地震動の観測情報、南海トラフ地震臨時情報・関連解説情報を新着順で読めます。種類で絞り込み、気象庁が配信した本文を開けます。[気象庁の公開 XML](https://xml.kishou.go.jp/xmlpull.html)
- 緊急地震速報は、警報を P2P地震情報から受信します。予報は気象庁の公開履歴を表示し、発表から掲載まで10〜30分程度かかります。[警報の配信元](https://www.p2pquake.net/develop/) · [予報の公開履歴](https://www.data.jma.go.jp/eew/data/nc/fc_hist/index.html)

### 登録地域の津波警告（v1.5.0）

- Android 版の画面下部にある「地域登録」で市町村名を検索し、該当する津波予報区を端末内に保存できます。境界にまたがる市町村では、対応する沿岸を確認して選べます。[気象庁の津波予報区と市町村の対応表](https://www.jma.go.jp/jma/kishou/know/jishin/joho/tsunami-yohoku.html)
- 登録地域に大津波警報・津波警報が出ると「すぐに避難！」、津波注意報では「海から離れて！」とアプリ全体に大きく表示します。バックグラウンド受信中は、Android の通知をタップすると詳細を確認できます。[気象庁の警報・注意報ごとの行動](https://www.jma.go.jp/jma/kishou/know/jishin/joho/tsunamiinfo.html)
- 「地域登録」の「表示テスト」から、3 種類の警告画面を確認できます。

### 臨時情報と津波警報（v1.4.0）

- 地震観測画面の上部に、北海道・三陸沖後発地震注意情報と南海トラフ地震臨時情報の発表日時・区分を表示します。調査終了、取消、南海トラフの続報による呼びかけ終了にも対応します。[北海道・三陸沖の発表](https://www.jma.go.jp/bosai/nceq/) · [南海トラフの発表](https://www.jma.go.jp/bosai/nteq/)
- 「津波警報」へ切り替えると、気象庁の大津波警報、津波警報、津波注意報、解除と、予報区ごとの第1波の到達予想時刻・予想の高さを確認できます。取得できない場合は確認不能と表示します。[気象庁の津波情報](https://www.jma.go.jp/bosai/map.html?contents=tsunami)

### 初回起動とアップデート（v1.3.0）

初めて開いたときに、アプリの説明と通知の許可を選ぶ画面が表示されます。GitHub Releases に新しい APK が公開されると、アプリの表示中は既定のブラウザでダウンロードを開きます。アプリを閉じている間は、アップデート通知を許可した端末に通知で案内します。

### バックグラウンド受信とデモ通知（v1.2.0）

1. アプリの最下部にある「通知設定」を開きます。
2. 「バックグラウンド受信を開始」を選び、Android の通知を許可します。
3. 「地震速報を監視中」と表示されている間は、最近使ったアプリ一覧から画面を閉じたあとも、P2P地震情報の緊急地震速報を受信して補助通知を表示します。

常駐通知の「監視を停止」、または Android の「強制停止」で受信を終了します。通知の受信は、通信環境や端末の省電力設定に左右されます。

「通知設定 → デモ通知を表示」で、通知欄に表示されるメッセージを確認できます。デモには「地震速報の通知デモ」と表示されます。

- [Android 版の詳しい使い方、APK のビルド方法、エミュレーターでの試し方](android/README.md)

## Web 版をローカルで起動

Python 3.11 で動作を確認しています。リポジトリのルートで次のコマンドを実行し、[モニタ](http://127.0.0.1:8000/) を開いてください。

Windows（PowerShell）

```powershell
python -m venv venv
.\venv\Scripts\python.exe -m pip install -r requirements.txt
.\venv\Scripts\python.exe -m uvicorn main:app --reload
```

macOS・Linux

```sh
python3 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python -m uvicorn main:app --reload
```

## 公開環境

公開先では `main:app` を HTTPS の配信環境から起動してください。本番用起動時は `--reload` を外します。アプリは気象庁の地震一覧をプロセスごとに20秒間共有し、ブラウザはサーバーの次回取得時刻に合わせて確認します。画面を表示し直したときにも確認します。

## データの出典

- [気象庁「地震情報」](https://www.jma.go.jp/bosai/map.html#contents=earthquake_map) の公開データを編集し、地図・一覧を独自に作成しています。[気象庁ホームページの利用規約](https://www.jma.go.jp/jma/kishou/info/coment.html)
- 背景地図は [Natural Earth 1:50m Admin 0 Countries v5.1.2](https://github.com/nvkelso/natural-earth-vector/tree/v5.1.2/geojson) を日本周辺向けに抽出したものです。[Natural Earth の利用条件](https://www.naturalearthdata.com/about/terms-of-use/)

画面には気象庁の発表後に反映されます。発生時刻・発表時刻・アプリが最後に一覧を取得した時刻をそれぞれ表示します。

## 気象・水害と Oracle Cloud 配信（v1.7.0）

「気象・水害」で iOS 版と同じサーバーから指定河川洪水予報と大雨警報・注意報を表示します。通知ワーカーは Oracle Cloud Compute 上で動き、緊急地震速報、観測最大震度5弱以上、登録した津波予報区の警報・注意報、更新案内を FCM に配信します。[Oracle Cloud の配備手順](push-server/README.md)

FCM 対応 APK は android/google-services.json を配置して Android Studio からビルドします。コマンドラインでのビルドには Gradle 8.13 と JDK 21 を使えます。通知設定からバックグラウンド受信を開始します。
