# RokidMuse

**Rokid Glasses（RV101 / YodaOS-Sprite / Android 12）上で Meta Muse を使う、電脳秘書ロキと同じ画面構成のネイティブ Android アプリ** です。

会話相手は Muse です。画面、ボタン、ナビ、予定、天気、歩数などの秘書機能は、電脳秘書ロキの使い方に合わせています。PC や AIUI ランチャーがなくても、グラスのホーム画面の `Muse` アイコンから起動できます。

![RokidMuse Architecture](docs/architecture.png)

## 電脳秘書ロキとの関係

このアプリは電脳秘書ロキの置き換えではありません。**同じグラス秘書の操作感で、AI だけ Muse にした版** です。

| 役割 | 担当 |
| --- | --- |
| グラス上の HUD、ボタン、会話、読み上げ | Muse（このアプリ） |
| 会話の中身 | Meta Muse クラウド |
| 予定、天気、メール、ニュース、歩数、カロリー、現在地、ナビ経路 | スマホの電脳秘書ロキ |
| KEEP 写真の一覧・保存・削除 | ロキと同じスマホ保管と、PC の「写真・会話」画面 |
| CAM のズーム撮影 | 別アプリの Zoom カメラ |

Muse アプリは Gemini API を使いません。ナビの経路計算、予定、メール、Health Connect、HEALBE も Muse 側では持たず、スマホのロキが集めた情報を読んで表示します。会話履歴は Muse 側にあり、ロキの Gemini 会話履歴とは別です。

秘書機能を使うときは、グラスとスマホを同じ信頼できる Wi-Fi、または自分のテザリングに接続し、スマホの電脳秘書ロキを起動したままにしてください。

## 関連アプリ

Muse 単体で会話はできます。秘書機能、CAM、Bluetooth 再生音の反応には、次のアプリが関わります。

### グラス

| アプリ | パッケージ | 役割 |
| --- | --- | --- |
| Muse | `com.takemako.rokidmuse` | このアプリ。HUD、VOICE、READ、KEEP、ナビ表示 |
| Zoom カメラ | `com.example.rokidzoomcamera` | `CAM` で開く別アプリ。Muse には含まれません |
| 電脳秘書ロキ | `com.example.rokidkeyboardbridge` | スマホロキとのペアリング情報の元。Muse の連携情報はここから取り込みます |
| Rokid 読み上げ | `com.rokid.os.sprite.assistserver` | Muse 音声が使えないときの読み上げ補助 |

`CAM` は Muse 内蔵の撮影ボタンではありません。Zoom カメラが入っていればそのアプリを開き、入っていなければ Muse の READ 撮影に切り替えます。長押しの Hi Rokid 操作とカメラボタンは横取りしません。

### スマホ

| アプリ | パッケージ / 表示名 | 役割 |
| --- | --- | --- |
| Hi Rokid | Rokid 公式 | グラス本体の Bluetooth 接続、開発者モード |
| Meta Muse | Muse 公式 | 初回の BLE ペアリング |
| 電脳秘書ロキ Bridge | `com.example.rokidgeminisecretary` | 予定、天気、メール、歩数、ナビ、KEEP 写真、PC の「写真・会話」 |
| Muse Bluetooth | `com.takemako.rokidmuserelay` | Bluetooth 再生音を同じ LAN 経由でグラスへ渡します |
| Health Connect | Android | 歩数の元データ。スマホのロキが読みます |
| HEALBE 補助 | ロキの任意アプリ | カロリー収支。スマホのロキ経由で表示します |

配布と導入の詳細は [電脳秘書ロキ](https://github.com/tenru-do/dennou-hisho-loki) を参照してください。HEALBE 補助はカロリー表示を使う場合だけ必要です。

## APK

公開APKは [Releases](https://github.com/tenru-do/rokid-muse/releases) に置きます。

- グラス: `rokid-muse-release.apk`（2,355,757バイト）  
  SHA-256 `06251ce67dddb3f6b09bccbf534c3885c79b8619f6c9dbda9de38d28d660c312`
- 任意の Bluetooth 再生音中継: `rokid-muse-relay-release.apk`（16,794バイト）  
  SHA-256 `d2bf72d016450c21cecf06086ec6599baab43f68d37703ef248121ea42c0901e`

配布APKは `debuggable` を無効にし、開発用の debug 署名とは別のリリース署名です。証明書SHA-256は `7cb5a346c38582146c434e3461ccf8990f92df826ec7643747a88ad0409d8846` です。開発用APKが入っている端末へは、署名が違うため上書きできません。既存アプリを消すと、Muse のペアリング情報やアプリ専用の設定も失います。

### PC

KEEP 写真の確認・保存・削除は、ロキと同じ PC / タブレットの「写真・会話」画面から行います。スマホのロキで共有を開き、同じ Wi-Fi から接続します。USB 接続時だけ、補助として `pull-keep.ps1` と `keep-console.ps1` も使えます。

## スタンドアロンでできること

ここでのスタンドアロンは、**グラスとインターネットと Muse ペアリングだけで動かす状態** です。スマホの電脳秘書ロキや Muse Bluetooth は起動していません。グラスの通信は、自宅 Wi-Fi でもスマホのテザリングでも構いません。

できること:

- `VOICE` の連続会話、字幕、キャラクター表示、読み上げ
- `READ`。グラスのカメラで撮り、Muse に内容の説明を頼みます
- `KEEP`。グラス内へ写真を保存します
- グラスのマイクやカメラを使う周囲入力
- 表示の顔／全身、全画面／下半分／上半分
- グラス側で取れる Bluetooth の再生／一時停止
- `CAM`。Zoom カメラが入っていれば開きます

グラスにインターネットがないと、Muse クラウド会話、READ、周囲入力の送信はできません。

## スタンドアロンでは使えない機能

次はスマホの電脳秘書ロキ、または関連アプリが必要です。接続できないときは画面に未取得と出し、推測では埋めません。

| 機能 | 必要なもの | スタンドアロン時 |
| --- | --- | --- |
| 歩数、カロリー | スマホのロキ。歩数は Health Connect、カロリーは HEALBE 連携 | `--` のまま |
| 天気、現在地 | スマホのロキ | 天気 `--`、現在地 `--` |
| 予定、ニュース、メール、朝のまとめ | スマホのロキ | 取得できない旨を表示 |
| ナビの開始、経路、案内、地図 | スマホのロキ。地図の道路は OpenStreetMap | ナビを開始できず、案内も出ません |
| `BT90` の一部 | グラス側で送れないときはスマホのロキ経由 | グラスだけで送れない再生では失敗します |
| KEEP の PC 確認、削除の同期 | スマホのロキと「写真・会話」画面 | 写真はグラス内に残りますが、ロキ画面には出ません |
| Bluetooth 再生音への反応 | 再生元端末の Muse Bluetooth | グラス側の取り込みはほぼ無音のため、反応できません |
| 会話への秘書情報の添付 | スマホのロキ | 天気や予定を聞いても、最新値を答えられません |

`READ` 自体はスタンドアロンでも動きます。ロキの READ 方針を取り込み済みなら、その方針を使います。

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
- 初回ペアリング用のスマホ **Meta Muse** アプリ
- グラス接続と開発者モード用のスマホ **Hi Rokid**
- （任意）日本語読み上げ用 TTS サーバー（`POST /tts` で MP3 を返すエンドポイント）
- 秘書機能を使う場合: スマホの **電脳秘書ロキ**、同じ Wi-Fi、事前のロキのグラス連携
- `CAM` を使う場合: グラスの **Zoom カメラ**
- Bluetooth 再生音に反応させる場合: 再生元端末の **Muse Bluetooth**

---

## クイックスタート（Windows）

JDK 17 と Android SDK を用意し、PowerShell で次を実行します。

```powershell
.\build.ps1
.\deploy.ps1
```

`deploy.ps1` は必要ならビルドし、ADB でインストール、権限付与、SDK トークンのアプリ専用領域への転送、起動まで行います。グラスのシリアルは未指定なら接続中の Rokid Glasses を自動検出します。既存の Rokid Bluetooth 登録は解除しません。

スマホに電脳秘書ロキが入っていれば、同じ配置で Muse Bluetooth も入れます。グラス側のロキ連携情報と READ 方針も、Muse のアプリ専用領域へ取り込みます。秘書機能を使う前に、スマホとグラスのロキ連携を済ませておいてください。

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
- **CAM**：ズームカメラアプリを開きます。未導入なら READ の撮影に切り替えます
- **READ**：グラスで撮影し、電脳秘書ロキの READ と同じ読み取り方針で Muse に説明を依頼します
- **PLAY / STOP**：Bluetooth 再生の開始と一時停止。再生中は `STOP` と表示します
- **BT90**：再生位置を 90 秒送ります
- **NAV**：電脳秘書ロキと同じく画面モードを開きます。操作モード（小さい地図）、大きい地図・現在地追従、全体マップを選べます。地図には OpenStreetMap の道路を表示します。案内の開始と経路はスマホのロキが担当します
- **SET**：表示は顔／全身、表示範囲は全画面／下半分／上半分、ナビ案内の詳しさも切り替えられます
- **TOPIC / KEEP**：話題と周囲入力、連続撮影を開きます。天気、予定、ニュース、メールはスマホのロキから取ります
- **VOICE**：タップで連続会話を始めます。話し終えると送り、返答のあとまた聞きます。もう一度タップするかダブルタップで終了します
- **前後スワイプ**：下部ボタンを 1 つずつ移動
- **ダブルタップ（戻る）**：メニューを閉じる／録音キャンセル／読み上げ停止／アプリ終了
- 日時、充電、歩数、カロリー、天気、現在地は上部ではなく下部の情報帯に出ます。歩数以降はスマホのロキ接続時に更新されます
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
- 配布APKは `debuggable` を無効にしています。手元の `build.ps1` は開発用のため、従来どおり debug 署名と `debuggable` のままです。USB の `keep-console.ps1` と `pull-keep.ps1` は、その開発用ビルド向けです。
- 配布APKの署名鍵とパスワードは、このリポジトリには含めません。

## ライセンス・謝辞
Apache License 2.0（詳細は [LICENSE](LICENSE) および [THIRD-PARTY.md](THIRD-PARTY.md) を参照してください）。
- Meta Platforms [muse-gadget-sdk](https://github.com/facebookincubator/muse-gadget-sdk)
- [Eis4TY/rokid-muse-aiui](https://github.com/Eis4TY/rokid-muse-aiui)
- 画面構成と秘書機能の参照元: [電脳秘書ロキ](https://github.com/tenru-do/dennou-hisho-loki)
- 地図: © OpenStreetMap contributors
