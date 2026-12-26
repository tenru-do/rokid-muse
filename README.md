# RokidMuse

**Rokid Glasses（RV101 / YodaOS-Sprite / Android 12）上で Meta Muse を単体動作させるネイティブ Android アプリ** です。

PC や AIUI ランチャーに依存せず、グラスのホーム画面アイコンから直接起動でき、**64×64 ドット絵キャラアニメーション・日本語字幕・外部 TTS（さくらのクラウド AppRun / edge-tts 等）による日本語音声読み上げ** まで 1 本の APK で完結します。

![RokidMuse Architecture](docs/architecture.png)

## 主な特徴
- **グラス単体起動（PC不要）**: ホームランチャーに `Muse` アイコンを表示。グローバル版 **Hi Rokid** アプリ環境でもそのまま起動可能
- **BLE ペアリング内蔵**: スマホの Muse アプリ（開発者モード > デバイス追加）と直接ペアリングし、認証情報をアプリ専用領域へ安全に保存
- **Meta Muse クラウド直結**: `Noise_XX_25519_AESGCM_SHA256` 暗号化 WebSocket ＋ Protobuf 多重化でリアルタイム会話＆履歴同期
- **64×64 ドット絵キャラアニメーション**: M5Stack StopWatch 版と同じプロシージャルピクセルキャラを緑モノクロ Micro-LED（480×640）向けに最適化（待機・録音・思考・発話口パク・`♪` 演出）
- **外部 HTTP TTS 連携（日本語読み上げ）**: `POST /tts`（JSON `{"text": "..."}` ＋ `X-Key` 認証 → MP3 返却）対応サーバーと連携し、グラスのスピーカーから日本語で読み上げ（ON/OFF 切替・割り込み停止対応）
- **Rokid 実機最適化**:
  - `AudioSource.MIC` 固定（RV101 で `VOICE_RECOGNITION` が無音になる仕様を回避）
  - タッチパッド重複イベント吸収（`DPAD_LEFT/RIGHT` のみ 180ms デバウンス処理）
  - 長押し・カメラボタンを横取りしない衝突ゼロ設計
- **Android Studio / Gradle 不要**: OpenJDK 17 ＋ Android Command-Line Tools だけで約 5 秒でビルド可能

---

## 動作要件
- **Rokid Glasses（RV101 / YodaOS-Sprite）**＋ データ通信対応の開発用 USB ケーブル
- **Mac（macOS）**＋ Homebrew（Linux でも `JAVA_HOME` / `ANDROID_SDK_ROOT` 指定で動作可）
- **Meta Muse SDK トークン**（[gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens) で発行）
- （任意）日本語読み上げ用 TTS サーバー（`POST /tts` で MP3 を返すエンドポイント）

---

## クイックスタート（Windows）

JDK 17 と Android SDK を用意し、PowerShell で次を実行します。

```powershell
.\build.ps1
.\deploy.ps1
```

`deploy.ps1` は必要ならビルドし、ADB でインストール、権限付与、SDK トークンのアプリ専用領域への転送、起動まで行います。グラスのシリアルは未指定なら接続中の Rokid Glasses を自動検出します。既存の Rokid Bluetooth 登録は解除しません。

## クイックスタート（macOS）

### 1. ビルド環境の準備（初回のみ）
```bash
brew install --cask android-platform-tools
brew install openjdk@17
brew install --cask android-commandlinetools

JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home \
  sdkmanager --sdk_root=/opt/homebrew/share/android-commandlinetools \
  "platforms;android-31" "build-tools;35.0.0"
```

### 2. ローカル設定ファイルの作成（APK に秘密情報を含めない設計）
```bash
mkdir -p ~/.config/muse-gadgets
cat <<'EOF' > ~/.config/muse-gadgets/sdkconfig.sdk_token
CONFIG_GADGET_SDK_TOKEN="mgst_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx"
# 以下2行は日本語音声読み上げを使う場合のみ設定（未設定なら字幕のみで動作）
CONFIG_MUSE_LOCAL_TTS=y
CONFIG_MUSE_LOCAL_TTS_URL="https://your-tts-server.example.com/tts"
CONFIG_MUSE_LOCAL_TTS_KEY="your_32_char_secret_key"
EOF
chmod 600 ~/.config/muse-gadgets/sdkconfig.sdk_token
```

### 3. Rokid Glasses の開発者モードを ON にする
1. スマホの **Hi Rokid** アプリ → 設定（歯車）→ **開発者オプション（Developer）** → **開発者モード / ADB デバッグを ON**
2. 開発用 USB ケーブルで Mac と接続し、`adb devices -l` で `device` 表示を確認

### 4. ビルド＆実機インストール
```bash
./build.sh
./deploy.sh
```
`deploy.sh` は APK インストール・実行時権限付与・ローカル設定のアプリ専用領域（`chmod 600`）への安全な転送・起動まで一括で行います。

### 5. 初回 BLE ペアリング（スマホ側）
1. **Muse アプリ** → 設定 → デバイス → 開発者モード ON → **Allow community devices** → **デバイス追加**
2. 表示された **`MuseGadgetXXXXXX`** をタップして承認し、Wi-Fi 選択では **`Use current connection`** を選択
3. ペアリング完了後、Rokid の Bluetooth 名は自動で元に戻ります

既存の Rokid Bluetooth 登録解除は、Hi Rokid 接続を切るため、本人の了承なしには行いません。

---

## 操作方法（右テンプルタッチパッド）
画面構成とボタンは電脳秘書ロキに合わせ、会話相手だけ Muse です。
```text
CAM  READ  PLAY  BT90  NAV  TOPIC  KEEP  VOICE  SET
```
- **シングルタップ**：選択中のアクションを実行（初期選択は `VOICE`）
- **CAM**：ズームカメラアプリを開きます
- **READ**：グラスで撮影し、電脳秘書ロキの READ と同じ読み取り方針で Muse に説明を依頼します
- **PLAY / STOP**：Bluetooth 再生の開始と一時停止。再生中は `STOP` と表示します
- **BT90**：再生位置を 90 秒送ります
- **NAV**：電脳秘書ロキと同じく画面モードを開きます。操作モード（小さい地図）、大きい地図・現在地追従、全体マップを選べます。地図には OpenStreetMap の道路を表示します
- **SET**：表示は顔／全身、表示範囲は全画面／下半分／上半分、ナビ案内の詳しさも切り替えられます
- **TOPIC / KEEP**：話題と周囲入力、連続撮影を開きます
- **VOICE**：タップで連続会話を始めます。話し終えると送り、返答のあとまた聞きます。もう一度タップするかダブルタップで終了します
- **前後スワイプ**：下部ボタンを 1 つずつ移動
- **ダブルタップ（戻る）**：メニューを閉じる／録音キャンセル／読み上げ停止／アプリ終了
- 日時、充電、歩数、カロリー、天気、現在地は上部ではなく下部の情報帯に出ます
- 周囲の入力は TOPIC または設定から、聴覚・Bluetooth・視覚・両方を切り替えます。Bluetooth は送信元端末の再生音を聞き取り、その内容に反応します
- 英語の返答は、Muse の音声で読めるときはそのまま再生し、日本語音声しか使えないときは日本語に訳して読み上げます
- ※ **長押し（Hi Rokid）** や **カメラボタン** は横取りしません

---

## セキュリティとプライバシー
- `sdk-token` / `tts-config.json` / `muse-auth.json` / `bt-relay-token` / Loki 連携トークンはグラス内のアプリ専用領域にのみ保存され、**APK 本体や Git リポジトリには含まれません**。
- `debug.keystore`・`build/`・`deps/` は `.gitignore` で除外されています。
- 天気、歩数、カロリー、予定、現在地は、質問への回答用コンテキストとして Muse クラウドへ送られます。メール本文は HUD 表示用で、このコンテキストには含めません。
- READ と KEEP はグラスのカメラを使います。KEEP の写真はグラス内に保存し、スマホの電脳秘書ロキへ送ります。PC ではロキと同じ「写真・会話」画面から一覧、保存、削除ができます。削除するとグラスの原本も消えます。Muse へは自動送信しません。会話の「キープ開始」「キープ停止」でも操作できます。
- 歩数とカロリーはスマホの電脳秘書ロキ経由です。歩数は Health Connect、カロリー収支は HEALBE 連携の最新値を表示します。
- ナビの案内文と地図はスマホのロキが持つ経路と現在地から描きます。道路地図は OpenStreetMap のタイルを緑の HUD 向けに変換して表示します。表示範囲の地図取得のため、周辺タイル座標が OpenStreetMap へ送られます。Muse 側の Gemini API は使いません。
- Bluetooth 再生音の中継は同一 LAN 上の共有トークン付き HTTP です。信頼できる自宅 LAN での利用を前提にしています。
- 開発用インストールのため、現行ビルドは `debuggable` です。配布用 APK を作る場合は無効にしてください。

## ライセンス・謝辞
Apache License 2.0（詳細は [LICENSE](LICENSE) および [THIRD-PARTY.md](THIRD-PARTY.md) を参照してください）。
- Meta Platforms [muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk)
- [Eis4TY/rokid-muse-aiui](https://github.com/Eis4TY/rokid-muse-aiui)
