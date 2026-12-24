# Oracle Cloud の Android 通知ワーカー

Oracle Cloud Compute 上のワーカーが、P2P地震情報の緊急地震速報と観測最大震度5弱以上の地震情報、気象庁の津波情報、GitHub Releases の更新情報を確認し、Firebase Cloud Messaging（FCM）に渡します。Android アプリは通知設定と登録予報区に応じて FCM のトピックを購読します。ワーカーの受信用 HTTPS API や端末トークンの保存は不要です。

## 配備

Node.js 24 以降を使用します。リポジトリを配置し、push-server で `npm ci --omit=dev` を実行します。assets/tsunami-regions.json を同じリポジトリ内に置きます。実行ユーザーに PUSH_STATE_FILE の親ディレクトリの書き込み権限を与えます。

```dotenv
PUSH_DELIVERY=disabled
FIREBASE_PROJECT_ID=
GOOGLE_APPLICATION_CREDENTIALS=
PUSH_STATE_FILE=/var/lib/earthquake-monitor-android/tsunami.json
```

Android パッケージ jp.earthquakemonitor.app を同じ Firebase プロジェクトに登録し、Android 側の android/google-services.json を取得します。ワーカーでは FCM 権限を持つサービスアカウントの認証ファイルを実行ユーザーからのみ読める場所に置きます。ファイルの内容はリポジトリに含めません。

`node --test server.test.mjs` はローカルのテストデータと偽の送信関数を使います。実配信を始めるときだけ PUSH_DELIVERY を enabled に設定します。FCM のトピックは配信先の台数に応じて遅延することがあります。[FCM の仕様](https://firebase.google.com/docs/cloud-messaging/topic-messaging)
