# SoundClinic

**アカペラ和声・リズム診断 Android アプリ（100% オンデバイス動作）**

SoundClinic は、アカペラ練習の録音音源と楽譜（または録音音源のみ）を端末内で高速解析し、音程（ハモり・ピッチドリフト・誤音/欠音）およびリズム（走り・モタり・入り遅れ・縦ズレ）の課題を小節・拍・パート単位で可視化する Android アプリケーションです。

---

## 概要・特徴

- **100% オンデバイス完結**: 音声デコード・信号処理（DSP）・楽譜解析・PDF オーバーレイ・お手本合成・レポート出力まですべて端末ローカルで実行（外部サーバー通信・クラウド課金なし）。
- **幅広い対応形式**:
  - **楽譜・MIDI**: `.mxl`（圧縮 MusicXML）, `.xml` / `.musicxml`, `.mscz` / `.mscx`（MuseScore）, `.mid` / `.midi`, `.pdf`（原譜オーバーレイ）
  - **音声ファイル**: `.m4a`, `.mp3`, `.wav`, `.aac`, `.flac`, `.ogg`, `.opus`, `.3gp` など Android `MediaExtractor` / `MediaCodec` 対応フォーマット全般
  - **アプリ内録音**: 端末マイクからリアルタイム波形・レベルメータ・クロマチックチューナー付きで WAV 録音して即診断
- **高速解析**: 4〜5 分クラスのフル尺アカペラ音源を端末上で数秒〜十数秒以内に解析完了（Android 14 x86_64 エミュレータ環境での 4 分超フル尺音源実測 15〜18 秒、端末性能により変動）。
- **3 つの診断モード**:
  1. **楽譜照合診断 (`SCORE_GUIDED`)**: MusicXML / MuseScore / MIDI と録音を同期し、和声・パート帰属・リズム・テンポを精密診断（PDF 連携可）
  2. **PDF 付き音響単独診断 (`AUDIO_ONLY_WITH_PDF`)**: PDF 原譜のみと録音から全体ピッチドリフト・テンポ揺れを診断し原譜上へ表示
  3. **音響単独診断 (`AUDIO_ONLY`)**: 録音ファイルのみ、またはアプリ内録音から即座にピッチ・テンポ安定度を診断
- **Swiss International Typographic Style UI**: 練習スタジオや舞台袖でも瞬時に読める高コントラスト・モノクロ＋スイスレッド設計。

---

## アーキテクチャ

Gradle マルチモジュール構成（4 モジュール）を採用し、ドメインモデル・楽譜パーサ・DSP エンジンを純粋 Kotlin/JVM ライブラリとして分離することで高いテスト性と保守性を確保しています。

```text
SoundClinic/
├── core/
│   ├── model/   # 純粋 Kotlin 不変ドメインモデル (ScoreDocument, AnalysisReport, ClinicIssue, MusicTheoryUtil 等)
│   ├── score/   # 楽譜パーサ (MusicXML/.mxl, MuseScore/.mscz, MIDI), PDF 小節レイアウト推定, お手本和音シンセサイザ
│   └── dsp/     # アカペラ特化 DSP エンジン (HPSS, 10-cent ピッチサリエンス, Subsequence DTW, SuperFlux, 和声/リズム診断)
└── app/         # Android Jetpack Compose アプリ (Swiss UI, AudioRecord/MediaCodec/AudioTrack, PdfRenderer, 履歴保存, レポート出力)
```

### DSP パイプライン (`:core:dsp`)

1. **前処理・リサンプリング**: 入力音声を 16 kHz モノラル PCM へ正規化（WAV 高速直読 / `MediaCodec` 汎用デコード）。
2. **HPSS（調波・打撃音分離）**: ボーカルパーカッション（ボイパ）や子音アタックの打撃成分を分離し、和声解析は調波成分・リズム解析は打撃/オンセット成分を優先使用。
3. **10-cent 高分解能ピッチサリエンス**: 1 半音あたり 10 ビン（10-cent 刻み）の多声ピッチサリエンスを算出し、未分離の混声アカペラから構成音と重心偏差を推定。
4. **Subsequence DTW（時間軸同期）**: 楽譜から合成したクロマ列と実録音のクロマ列を Subsequence DTW で非線形アライメントし、曲前無音・テンポ変動・変拍子（4/4→2/4 等）に追従。
5. **純正律配慮の和声診断**: 長 3 度・短 7 度などアカペラ特有の純正律響きに対してトレランス（+5¢許容）を設定可能。診断感度プリセット（`厳格` / `標準` / `実践`）に対応。
6. **SuperFlux オンセット・リズム診断**: ビブラート耐性のある SuperFlux オンセット検出により、走り/モタり（局所 BPM 偏差）、早入り/遅れ、パート間の縦ズレ（アンサンブル・スプレッド）を定量化。

---

## 主要機能一覧

| カテゴリ | 機能 |
|---|---|
| **楽譜ビュー (`楽譜`)** | 全パート五線譜 Canvas 描画（ト音・G8vb・ヘ音・ハ音記号、フラット調スペリング対応）、ピンチ/ボタンズーム、リハーサルマーク **セクション移動バー**、再生プレイヘッド連動 |
| **PDF 原譜ビュー (`PDF原譜`)** | `PdfRenderer` による高精細描画、小節位置オーバーレイ、**ピンチ＆ボタンズーム（100%〜300%）＋パン移動**、ページ送り（`p.01/23`）、セクション移動連動 |
| **推移ダッシュボード (`推移`)** | **優先練習箇所 Top 5**（重要度・密度順の重点区間リスト）、ピッチドリフト推移グラフ、テンポ安定度グラフ、パート別診断サマリー、**総合スコア（Rehearsal Health Index 0–100 / Grade）** |
| **一覧＆フィルタ (`一覧`)** | 小節・拍・重要度順テーブル、カテゴリ（和声/リズム）・重大のみ・パート別・**未確認のみ**フィルタ、ワンタップ **確認済チェック（練習進捗トラッカー）** |
| **小節詳細＆A/B 聴き比べ** | 小節/指摘タップで下部シートを表示。日本語の具体的アドバイス、**録音 ↔ お手本**ワンタッチ切替再生、**マルチパートミキサー**（特定パート抽出）、**速度変更トレーナー（`0.75x` / `0.85x` / `1.0x`）** |
| **練習スタジオツール** | **音取りピッチパイプ**（12 音クロマチック鍵盤＋楽譜からの **曲頭和音**再生）、**4 拍カウントインメトロノーム**、録音中 **リアルタイムクロマチックチューナー** |
| **履歴＆共有出力** | ローカル **練習履歴（JSON 永続化）** と同一曲 **前回比較バナー**（スコア・指摘件数差分）、メンバー共有用 **Markdown テキスト＆印刷対応 Swiss HTML レポート出力** |

---

## ビルド・テスト手順

### 動作要件

- **JDK**: Java 17（例: Eclipse Adoptium JDK 17）
- **Android SDK**: `compileSdk = 35`, `minSdk = 26`, `targetSdk = 35`
- リポジトリ直下に `local.properties`（Git 管理外）を作成し `sdk.dir` を指定してください:
  ```properties
  sdk.dir=C\:\\Users\\<user>\\AppData\\Local\\Android\\Sdk
  ```

### 全 JVM ユニットテスト＆Debug / Release APK ビルド

```powershell
# 全モジュールの JVM ユニットテスト + Debug APK + R8 最適化済み Release APK をビルド
.\gradlew.bat :core:model:test :core:score:test :core:dsp:test :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease --no-daemon --console=plain
```

生成物:
- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK（R8 / ProGuard 縮小・リソース最適化済）: `app/build/outputs/apk/release/app-release-unsigned.apk`

### Android 実機 / エミュレータ Instrumented E2E テスト

起動中の Android エミュレータまたは実機（`adb devices` で認識済み）に対して Compose UI E2E テストを実行できます。テストはアプリ専用外部ストレージ内に自己完結型の合成フィクスチャ（`fixture.mxl` / `fixture.pdf` / `fixture.wav`）を自動生成して実行するため、外部ファイルを事前配置していないクリーンなエミュレータでもスキップゼロ（3/3 PASS）で決定論的に完走します:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest --no-daemon --console=plain
```

---

## APK インストール方法

```powershell
# Debug APK を端末 / エミュレータへインストール
adb install -r app/build/outputs/apk/debug/app-debug.apk

# アプリを起動
adb shell am start -n com.soundclinic.app/.MainActivity
```

> **補足**: Release APK（`app-release-unsigned.apk`）を実機配布する場合は、手元のリリース用 keystore で `apksigner` により署名してからインストールしてください（keystore ファイルはセキュリティ上リポジトリへコミットしません）。

---

## 使い方ガイド

1. **01 楽譜・MIDI（任意）**: 「楽譜を選択」から `.mxl` / `.mscz` / `.mid` などを読み込みます。必要に応じて「PDF原譜を追加」で原譜 PDF も連携できます。
2. **02 練習音源・録音**: 「音声ファイルを選択」で録音データを読み込むか、「録音開始」でその場の歌声を録音します。録音前に「音取りピッチパイプ」「曲頭和音」「4拍カウントイン」を活用できます。
3. **03 診断設定**: 練習段階に応じて診断感度（`厳格` / `標準` / `実践`）と「純正律トレランス」を設定し、画面下部の **「解析を開始」** をタップします。
4. **診断結果の活用**:
   - **「推移」タブ** の「優先練習箇所 Top 5」から最も効果の高い練習区間を確認。
   - **「楽譜」／「PDF原譜」／「一覧」タブ** で指摘箇所をタップし、下部シートで **録音 ↔ お手本** を `0.75x` スロー再生やパート別ミキサーで聴き比べ。
   - 修正できた指摘は **「確認済にする」** でチェックし、「未確認のみ」フィルタで残り課題を効率よく潰します。
   - 練習後は右上の **「共有」** からメンバーへ Markdown / HTML レポートを共有し、次回録音時に **「前回比較」** で上達を確認できます。
