<p align="center"><img src="docs/assets/obfaryn-logo.png" alt="Obfaryn" width="600"></p>

# Obfaryn

<p align="center">
  <a href="https://central.sonatype.com/namespace/com.peco2282.obfaryn"><img src="https://img.shields.io/maven-central/v/com.peco2282.obfaryn/obfaryn-core?label=Maven%20Central&color=blue" alt="Maven Central"></a>
  <a href="https://github.com/Obfaryn/Obfaryn/actions/workflows/verification.yml"><img src="https://img.shields.io/github/actions/workflow/status/Obfaryn/Obfaryn/verification.yml?branch=main&label=build" alt="Build"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/Obfaryn/Obfaryn?color=brightgreen" alt="License: MPL-2.0"></a>
  <img src="https://img.shields.io/badge/Java-8%2B-ED8B00?logo=openjdk&logoColor=white" alt="Java 8+ (library & CLI bytecode)">
  <img src="https://img.shields.io/badge/Kotlin-2.1-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin 2.1 (language level)">
  <a href="https://obfaryn.github.io/Obfaryn/api/ja/"><img src="https://img.shields.io/badge/API%20docs-Dokka-025997" alt="API docs"></a>
</p>

[English](README.md) · [APIドキュメント](https://obfaryn.github.io/Obfaryn/api/ja/)

ASMベースのKotlin/JVM・Java JAR難読化ツールです: 文字列/数値リテラル暗号化、クラス・メソッド・フィールドのリネーム、任意の制御フロー・呼び出し間接化保護、VM風メソッド仮想化、オフライン整合性封印。リリースは[Maven Central](https://central.sonatype.com/namespace/com.peco2282.obfaryn)で公開しています。

目的に合う入口から読み始めてください。

| 目的 | 入口 |
| --- | --- |
| GradleからJARを保護する | [Gradleクイックスタート](#gradle-plugin-デフォルト) |
| ターミナルからJARを保護する | [CLIクイックスタート](#cli-デフォルト) |
| 要件とモジュール構成を確認する | [要件](#要件) |
| ポリシー・予算・事前解決を設定する | [保護設定](docs/protection.ja.md) |
| 拡張や独自recipeを作る | [組み立てガイド](docs/assembly.ja.md) |
| 実行時・変換時コストを測る | [性能計測](docs/performance.ja.md) |
| 新しい強度機能をリリース前に評価する | [保護強度の評価](docs/strength-evaluation.ja.md) |

> [!IMPORTANT]
> 難読化はcodeの表現を変えますが、信頼境界にはなりません。秘密情報や認可判断を配布するclient codeに置かないでください。まず既定profileで変換後JARを検証し、コストの高い保護は必要なmethodだけに有効化してください。

## クイックスタート

### Gradle plugin: デフォルト

`settings.gradle.kts`:
```kotlin
pluginManagement {
  repositories {
    gradlePluginPortal()
    mavenCentral()
  }
}
```

`build.gradle.kts`:
```kotlin
plugins {
  java
  id("com.peco2282.obfaryn") version "1.2.0" // 実際に公開されている最新バージョンに置き換えてください
}
```

`obfaryn { ... }`ブロックは不要です。`protection = "standard"`、`platform = "auto"`、文字列/数値暗号化、デバッグ情報除去、リネームはいずれも既定で有効です。実行:
```bash
./gradlew obfuscateJar
```
出力は`build/libs/<名前>-obfuscated.jar`、同じ場所に`.mapping.txt`も出力されます。全オプションは[Gradle プラグイン](#gradle-プラグイン)を参照してください。

### Gradle plugin: 再現可能なstrong保護

```kotlin
obfaryn {
  seed = 123L                              // 実行ごとに再現可能な出力
  protection = "strong"                    // 制御フローと厳格な出力チェックを追加
  applicationPackages = listOf("com.example.myapp") // strong保護に必須
  keep = listOf("com.example.myapp.PublicApi")      // 公開エントリポイントの名前を保持
}
```

### CLI: デフォルト

GitHub Releaseからインストール(Linux/macOS):
```bash
curl -fsSL https://raw.githubusercontent.com/Obfaryn/Obfaryn/main/scripts/install.sh | bash
```
Windows(PowerShell):
```powershell
iwr https://raw.githubusercontent.com/Obfaryn/Obfaryn/main/scripts/install.ps1 -UseBasicParsing | iex
```
またはチェックアウトしてビルド:
```bash
git clone https://github.com/Obfaryn/Obfaryn.git && cd Obfaryn
./gradlew :obfaryn-cli:installDist
./obfaryn-cli/build/install/obfaryn/bin/obfaryn input.jar
```
以降はどこからでも:
```bash
obfaryn input.jar
```
Gradle pluginと同じ`standard`デフォルトです。出力は入力と同じ場所の`input-obfuscated.jar`。全フラグは[CLI](#cli)を参照してください。

### CLI: よく使うオプション

```bash
obfaryn input.jar -o output.jar --seed 123 --protection strong \
  --application-package com.example.myapp --keep com.example.myapp.PublicApi
```

複数プロジェクトで使い回すフラグの組み合わせは、名前付きプリセットとして保存できます。詳しくは[名前付きプリセット](#名前付きプリセット)を参照してください。

### platform連携: PaperまたはSpring Boot

```kotlin
dependencies {
  obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-paper:1.2.0")
  // または: obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-springboot:1.2.0")
}
obfaryn {
  platform = "paper" // または "springboot"
}
```
`obfarynPlatform`はplugin自身と同じリリースリポジトリから解決され、アプリケーション自身のクラスパスや出力JARには追加されません。CLIで同じことをするには、プラットフォームのJARを自分でダウンロードし`--extension`で渡します: `obfaryn input.jar --extension obfaryn-platform-paper-1.2.0.jar --platform paper`。[拡張JARの読み込み](docs/assembly.ja.md#拡張jarとして配る)を参照してください。

`obfaryn-platform-paper`は`plugin.yml`または`paper-plugin.yml`からプラグインを検出し、それらのリソースと、そこで参照されるエントリポイントのクラス名（`main`・`bootstrapper`・`loader`）を保持します。さらにイベントハンドラ（`@EventHandler`）、スケジューラーコールバック（`BukkitRunnable`/`Runnable.run`）、プラグインのライフサイクルメソッド（`onLoad`/`onEnable`/`onDisable`）とそれらが呼び出す先を、VM化せず素のバイトコードとして保持します。加えてBukkitのリフレクティブな`ConfigurationSerializable`契約も保護します。プラグイン自身のパッケージにあるシリアライズ可能型について、Bukkitがリフレクションで探す`public static deserialize(Map)` / `valueOf(Map)`メソッド名を保持し、明示的な`@SerializableAs`エイリアスを持たない型についてはそのクラス名も保持します（エイリアスのない型はYAML上で自身のクラス名で保存されるため）。フィールドなど他のメンバー名はリネーム対象のままです。プラットフォームオプション`keep-configuration-serializable=false`（例: `--platform-option keep-configuration-serializable=false`、または`platformOptions = mapOf("keep-configuration-serializable" to "false")`）で無効化できます。同様に、カスタム`Event`サブクラスの`public static getHandlerList()`アクセサ（Bukkitがイベント登録時にリフレクションで呼び出す）も保持します。無効化は`keep-event-handler-list=false`です。

`obfaryn-platform-springboot`は`@SpringBootApplication`クラスか`META-INF/MANIFEST.MF`の`Start-Class`属性だけからSpring Bootアプリケーションを検出します。Spring Boot/Frameworkのjarをクラスパスに置く必要はありません。Spring Boot実行可能jarの`BOOT-INF/classes`/`BOOT-INF/lib`というネストされたレイアウトは展開しないため、素の(fatでない)jarを難読化してから、その結果をパッケージしてください。このネストされたレイアウトのjarやWARを入力するとエラーで停止します。`@Scheduled`/`@EventListener`/`@Async`メソッドとアプリケーションの`main`メソッド、およびそれらが呼び出す先をVM化から保護する点は、`obfaryn-platform-paper`がイベントハンドラやtickコールバックを保護するのと同じ仕組みです。
`@ConfigurationProperties`を付けた型は、外部property keyからのbindを維持するため、クラス名とpublic
member名を保持します。private実装memberは引き続き改名できます。factory methodに付けた場合は、その
method名とアプリケーション内の戻り値型のpublic契約を保持します。アプリケーション自身のクラスにある
`@Bean`ファクトリメソッドは名前を保持します。`@Bean`メソッド名は生成されるBeanの既定IDであり、名前による
参照（`@Qualifier`・`getBean(String)`・`@DependsOn`・SpELの`@beanName`）がそれに依存するためです。
プラットフォームオプション`keep-bean-method-names=false`で無効化できます。

`obfaryn-platform-mc-mod`はMinecraftのmod-loaderプロバイダーを3つ追加します(`fabric`/`forge`/
`neoforge`)。loaderのディスクリプタ(`fabric.mod.json`/`META-INF/mods.toml`/
`META-INF/neoforge.mods.toml`)か、loader固有のマーカー(Fabricのinitializer interface、Forge/
NeoForgeの`@Mod`クラス)から、loaderのjarをクラスパスに置かずに検出します。いずれもmod/entrypoint
クラス名とloaderリソースをそのまま保持し、Forge/NeoForgeはさらに`@SubscribeEvent`ハンドラとその
呼び出し先を素のバイトコードとして保持します(Paper/Spring Bootと同じhot-pathポリシー。Fabricは
コールバックをlambdaで登録するため、annotation起点の除外は宣言しません)。CLI配布物と
`:platforms:mc-mod:jar`をビルドした後、`python3 scripts/verify-mc-mod-extension.py`でproviderの
ロード、policy適用、出力JARの実行を検証できます。

配布するPaper/Spring Boot/Minecraft mod platform JARには、必要な小さな`obfaryn-platform-kit`実装を同梱します。
そのためCLI利用者が`--extension`へ渡すのは、選択したplatform JARだけです。リポジトリの開発者は
CLI配布物とplatform JARをビルドした後、`python3 scripts/verify-springboot-extension.py`でproviderの
ロード、policy適用、変換、出力JARの実行を検証できます。このスクリプトはオフラインで動く互換
annotation stubを使い、Spring Framework自体は起動せず、アプリケーションレベルのSpring互換性までは
主張しません。
別のネットワーク依存検証`python3 scripts/verify-springboot-runtime.py`は、固定した実Spring Boot
アプリケーションをビルドし、元のplain JARとstrong変換後のplain JARをそれぞれ実行します。component
scan、constructor injection、configuration property binding、schedule、event listener、async proxy、contextの正常終了を対象とし、変換
後の実行クラスパスには元のアプリケーションJARを含めません。

---

APIだけに依存して独自パーツ・構成パッケージを定義できます。coreは標準Transformerへ依存しません。[組み立てと拡張契約](docs/assembly.ja.md)を参照してください。

小さなKotlinラムダにも文字列暗号化を適用できるよう、増加率予算には既定64命令の累積増加許容量があります。Gradle の `performance { growthAllowanceInstructions = 64 }`、CLI の `--growth-allowance-instructions 64` で調整でき、`0` は厳密な比率制限です。追加命令数と出力コード長の上限は引き続き適用します。計算式と優先順位は[保護設定の詳細](docs/protection.ja.md#構造的な変換予算)を参照してください。

機能別アノテーション、累積の構造予算、整数演算変換、範囲指定の事前解決、公開プロジェクト・性能の継続検証は [保護設定の詳細](docs/protection.ja.md) を参照してください。

予算対象パスの生成ヘルパークラスにもコード長の予算とメソッド別報告を適用します。出力先の衝突検査は、入力や他の成果物のハードリンク・シンボリックリンクによる別名も拒否します。

Gradle では `controlFlow { mode = "light" }`・`calls { enabled = true; prelink = true }`・
`arithmetic { enabled = true; maxOperationsPerMethod = 4 }`・`reports { methods = "build/methods.json" }`・
`rules { method("com/example/.*") { calls = false } }` で設定を整理できます。CLI では
`--control-flow-mode light`・`--disable-feature 'calls=com/example/.*'` を使えます。
[設定例と優先順位](docs/protection.ja.md#gradlecli-からの設定)も参照してください。

## 要件

ビルドには JDK 21 および Kotlin Gradle Plugin 2.4.21 を使用します。`obfaryn-api`、`obfaryn-annotations`、`obfaryn-core`、`obfaryn-standard`、`obfaryn-transformer`、および CLI モジュールは Kotlin 言語/API バージョン 2.1 と Java 8 バイトコードを使用します。任意の `obfaryn-runtime` は Java のみで Java 8 を対象とし、外部依存はありません。Gradle プラグインは Java 17 以降を必要とします。難読化対象の JAR に必要な Java バージョンは、入力ファイルと有効化された変換内容に依存します。

| モジュール | 用途 |
| --- | --- |
| `obfaryn-api` | プラットフォームおよびトランスフォーマーのインターフェース |
| `obfaryn-annotations` | ソースレベルの変換ポリシーアノテーション |
| `obfaryn-runtime` | 任意の Java 8 事前解決 API と依存なしの実行時テンプレート |
| `obfaryn-standard` | 標準構成・改名・VM・整合性保護・設定付き実行API |
| `obfaryn-core` | 標準処理に依存しない実行エンジン・構成・予算・検証 |
| `obfaryn-transformer` | 標準トランスフォーマー（文字列、数値、制御フロー、メタデータ） |
| `obfaryn-bytecode` | 難読化拡張を書くときにメソッドのバイトコードを生成・編集するための、標準フリーな ASM ヘルパ（命令ビルダーと DSL、ディスクリプタ/アノテーション/サブタイプ補助）。拡張作者向けの作成ヘルパであり、汎用バイトコード解析ライブラリではありません |
| `obfaryn-cli` | コマンドラインアプリケーション |
| `obfaryn-gradle-plugin` | Gradle 統合プラグイン |
| `obfaryn-platform-kit` | `Platform`実装を書くためのKotlinヘルパー(アノテーション/継承/呼び出しグラフ判定)、生ASMを隠す |
| `platforms/paper` | 外部 Paper プラットフォームプロバイダー (`obfaryn-platform-paper`) |
| `platforms/springboot` | 外部 Spring Boot プラットフォームプロバイダー (`obfaryn-platform-springboot`) |
| `platforms/mc-mod` | 外部 Minecraft mod プラットフォームプロバイダー (`obfaryn-platform-mc-mod`: `fabric`/`forge`/`neoforge`) |
| `obfaryn-benchmarks` | 変換パスごとの呼び出しオーバーヘッドを計測する JMH マイクロベンチマーク。[docs/performance.ja.md](docs/performance.ja.md) 参照 |

## ライセンス

Obfaryn の独自ソースコード（API、アノテーション、core、transformer、CLI、Gradle プラグインを含む）は [Mozilla Public License 2.0](LICENSE) の下で提供されます。Obfaryn のソースファイルを改変して配布する場合は、そのファイルのソースを MPL 2.0 の条件で公開する必要があります。Obfaryn を単に利用する別ファイルには独自のライセンスを適用できます。Gradle Wrapper およびサードパーティ依存関係は、それぞれのライセンスを保持します。

Obfaryn は自前のランタイムコード（`obfaryn-runtime` テンプレートと、検証・仮想化・prelink/連結・呼び出し間接化・リテラル復号のコード）を生成・注入して出力 JAR に埋め込みます。この性質を踏まえ、[Obfaryn Output and Runtime Exception](LICENSE-EXCEPTION)（出力・ランタイム例外）が追加の許可を与えます。すなわち、出力に埋め込まれたこれらのコードは、あなたが選ぶ任意の条件（プロプライエタリを含む）で難読化出力の一部として配布でき、出力やあなた自身のコードが MPL の対象になることはありません。例外は「出力に埋め込まれるコード」に対してのみ許可を追加するもので、Obfaryn 本体の配布は MPL のままです。

## CLI

Windows の場合、アプリケーション配布物をビルドして実行します:

```powershell
.\gradlew.bat :obfaryn-cli:installDist
.\obfaryn-cli\build\install\obfaryn\bin\obfaryn.bat input.jar -o output.jar --platform paper --seed 123 --keep com.example.PublicApi
```

その他のプラットフォームでは `./gradlew` と生成された `bin/obfaryn` スクリプトを使用します。`--platform` は `auto`（既定値）、`generic`、および導入されたプラットフォームプロバイダーが提供する ID（`paper`、`springboot`、`fabric`、`forge`、`neoforge`など）を受け付けます。Paper の例では実行時クラスパスに `obfaryn-platform-paper` が必要です。

インストールされた配布物の `bin` ディレクトリを `PATH` に追加している場合:

```shell
obfaryn input.jar                         # 既定では入力と同じ場所に input-obfuscated.jar を出力
obfaryn --seed=42 input.jar --keep-debug-info
obfaryn obfuscate input.jar -o output.jar  # 明示的な obfuscate コマンドは省略可能
obfaryn @obfaryn.args
obfaryn --help
```

オプションは入力 JAR の前後に指定可能で、`--option=value` 形式もサポートしています。長い設定は引数ファイルで再利用できます。例 (`obfaryn.args`):

```text
input.jar
--output "build/protected jars/output.jar"
--seed 42
--keep 'com.example.api.**'
--keep-debug-info
```

空白や `#` を含む値はクォートで囲んでください。`--keep-debug-info` はソース/デバッグ情報を保持します。`--no-string-constant-fields` および `--no-number-constant-fields` はメソッド内のリテラル変換を無効化することなく、定数フィールドの展開処理のみを個別に無効化します。

### 名前付きプリセット

`obfaryn.args`は便利ですが、実行するたびにファイルのパスを指定する必要があります。
よく使う設定を名前で保存するには、`--preset NAME`を使用します。

#### プリセットの検索順

プリセットの実体は、`<プリセット名>.args`という名前の引数ファイルです。
次のディレクトリを上から順に検索し、最初に見つかったファイルを使用します。

1. `--preset-dir DIR`で指定したディレクトリ(複数回指定可能)
2. プロジェクト内の`.obfaryn/presets/`
3. ユーザー共通の`~/.obfaryn/presets/`

たとえば`--preset strong-paper`を指定すると、検索対象のディレクトリから`strong-paper.args`を読み込みます。

自分だけが使うプリセットは`~/.obfaryn/presets/`に保存しておくと、どのプロジェクトからでも利用できます。

#### プリセットファイルの形式

`--preset`と`--preset-dir`は、Picocliによる通常の引数解析より前に処理されます。
見つかったプリセットは`@file`形式の引数ファイルとして読み込まれます。

ファイルの内容は、前述の`obfaryn.args`と同じ形式で記述できます。
プリセットから別の`@file`や`--preset`を参照することもできます。

```shell
mkdir -p ~/.obfaryn/presets
cat > ~/.obfaryn/presets/strong-paper.args <<'EOF'
--platform paper
--protection strong
--control-flow-mode light
EOF
obfaryn input.jar --preset strong-paper -o output.jar
obfaryn list-presets          # 何も適用せずに利用可能なプリセットを確認
obfaryn list-presets --show   # 各プリセットの引数行も併せて表示
obfaryn save-preset mine --from-profile aggressive   # 組み込みプロファイルから編集可能なプリセットを作成
```

#### プリセット名の制約

プリセット名の先頭には英数字を使用してください。
2文字目以降には、英数字・`-`・`_`・`.`を使用できます。
パス区切り文字は使用できません。

名前が不正な場合やプリセットが見つからない場合は、通常の引数解析を始める前にエラーになります。

#### 利用可能なプリセットの確認

`list-presets`は、利用可能なプリセットを一覧表示するコマンドです。
このコマンドでも`--preset-dir DIR`を指定でき、そのディレクトリを検索対象に追加できます。

ほかのコマンドとは異なり、`list-presets`の`--preset-dir`はプリセットの読み込みには使いません。
一覧を検索するディレクトリを指定する、通常のコマンドオプションとして解析されます。
`--show` を付けると各プリセットの引数行も表示され、ファイルを開かずにレシピを確認できます。

`save-preset NAME --from-profile PROFILE` は、組み込みプロファイルのオプションを `<dir>/NAME.args`（既定はプロジェクトローカルの `.obfaryn/presets`、または `--preset-dir`）へ書き出します。これはプロファイルとプリセットの橋渡しで、組み込み束から始めてファイルを編集し、`--preset NAME` で適用できます。既存プリセットは `--force` を付けない限り上書きしません。

### プロファイル: 組み込みのデフォルト束

`--profile NAME` は、組み込みの推奨デフォルト束（`minimal`・`balanced`・`aggressive`）をベースラインとして適用します。多数のオプションを並べなくても、1 フラグで妥当な設定に到達できます。これは Gradle プラグインの `profile = "..."` と**同じ束**で、一度だけ定義して共有しているため、どちらのサーフェスからでも同じ設定になります。

`--profile` は `--preset` と同様に解析前に消費され、ロックではなくベースラインです。**後ろに**書いた明示オプションが優先されるので、プロファイルを選んでから個別ノブを上書きしてください。

```bash
obfaryn input.jar --profile balanced -o output.jar
obfaryn input.jar --profile aggressive --control-flow-mode none   # ベースライン後に1ノブ上書き
obfaryn list-profiles   # 各組み込みプロファイルと適用される設定を表示
```

`--profile` が選べるのは組み込み束のみです。独自の再利用可能な束は `--preset`（上記）で作成してください。`--no-*` 形しか持たない CLI ノブは、プロファイルが無効化した後に再有効化できません——別のプロファイルを選ぶか、存在する個別オプションを設定してください。

### シェルの補完

`scripts/install.sh`はbash補完スクリプトを自動でインストールします(`${XDG_DATA_HOME:-~/.local/share}/bash-completion/completions/obfaryn`。自動読み込みには`bash-completion`パッケージが必要です)。PowerShellには補完スクリプトがありません(picocliの`AutoComplete`はbash/zsh用のみ生成します)。自分で生成したい場合やZshの場合:

シェルで補完スクリプトを生成して読み込むことで、コマンド、オプション、選択肢、ファイルパスの補完が可能になります:

```bash
obfaryn completion bash > obfaryn-completion.bash
source ./obfaryn-completion.bash
```

Zsh の場合（生成スクリプトが `compinit` / `bashcompinit` を初期化します）:

```zsh
obfaryn completion zsh > obfaryn-completion.zsh
source ./obfaryn-completion.zsh
```

生成したファイルを保存し、以降のセッションのために `.bashrc` / `.zshrc` から読み込んでください。CLI アップグレード後は再生成してください。

| オプション | 効果 |
| --- | --- |
| `--mapping path` | マッピングファイルの出力パスを指定。既定では名前変更時に出力 JAR の隣に `*.mapping.txt` を生成。 |
| `--report path` | 変換件数と警告を JSON 形式で出力。 |
| `--dry-run` | JAR やマッピングを書き込まずに、計画された件数とマッピングのみを確認。 |
| `--verify-output` | ASM の `CheckClassAdapter` を使用して出力クラスを検証。フレーム再計算時は、参照の型も JVM の検証器と同様に検査する。失敗時は `--classpath` に無い型(環境側の欠落で、依存を案内)と、真に不正なバイトコードを区別し、対象クラスと実行中の非標準パスを名指しする。 |
| `--experimental-reflection-scan` | オプトインのヒューリスティック: `Class.forName`/`ClassLoader.loadClass` の名前が動的に組み立てられつつアプリのパッケージ接頭辞を含む場合にも警告する。既定で無効、単独では何も keep しない——対象クラスには明示的な `--keep` か除外を追加する。 |
| `--classpath dependency.jar` | 外部依存関係を追加（複数指定可能）。 |
| `--apply-mapping file` | 別途難読化した成果物のマッピングを再適用し、その成果物への参照を配布済みの名前に合わせる（複数指定可能）。対象成果物は `--classpath` にも必要。[配布済み成果物のマッピング再適用](#配布済み成果物のマッピング再適用)を参照。 |
| `--recompute-frames` | StackMap フレームを再計算。 |
| `--application-package package` | アプリケーションパッケージルートを追加（複数指定可能）。 |
| `--strip-generic-signatures`, `--keep-method-parameters` | シグネチャおよびメソッドパラメータのメタデータを制御。 |
| `--strip-parameter-names` | Kotlin の `Intrinsics` null チェック・非 null 型へのキャスト・lateinit アクセスエラーに埋め込まれる名前を空文字化。opt-in。該当例外メッセージが変わるため、それをリフレクションで読むクラスは keep すること。 |
| `--keep-obfuscation-annotations` | Obfaryn 自身のビルド時ポリシーアノテーションを出力に残す。既定では除去される（実行時には不可視だが、どのメソッドを保護対象としたかが平文で露見するため）。 |
| `--keep-annotation ANNOTATION`, `--strip-annotation ANNOTATION` | 特定のアノテーション型（FQCN または descriptor）を出力で保持／追加で除去。繰り返し可。keep はすべての strip 指定に優先し、両方に挙げると拒否。 |
| `--no-string-encryption`, `--no-number-obfuscation`, `--no-rename` | 各難読化パスを個別に無効化。 |
| `--externalize-strings`, `--externalize-numbers` | 暗号化された文字列ペイロード／選択された数値を、インラインの定数プールエントリではなく 1 つのアーカイブリソース（`META-INF/obfaryn/c0`）に格納し、埋め込まれた Java 8 リーダーが実行時に読み込む。それぞれ文字列暗号化／数値難読化が前提で既定は無効。値はクラスの定数プールから消えるためクラス単体の素朴な定数走査を無効化するが、暗号学的・anti-dump 保証ではない。Gradle: `string { externalize = true }` ／ `number { externalize = true }`。 |
| `--floating-point-constant-fields` | 選択された各 `float`/`double` リテラルを合成した `static final` フィールドへ退避し、`GETSTATIC` 1 回で読み戻す。値の難読化を呼び出しごとのインラインではなく `<clinit>` での 1 回限りの代入へ移し、非仮想化のホットメソッド本体からリテラルを消しつつ定常コストをフィールド読み 1 回に抑える。`float`/`double` のみ、かつ `--externalize-numbers` が値を格納しない箇所に限る。数値難読化が前提で既定は無効。Gradle: `number { floatingPointFields = true }`。 |
| `--require-virtualized REGEX` | 選択済みかつ適格なメソッドが（元の `owner.method(descriptor)` 識別子に対し）この正規表現に一致しなければビルドを失敗させる。中核メソッドが黙って仮想化から外れる事故を防ぐガードレール。繰り返し可。Gradle: `virtualize { requireMethods = listOf("...") }`。 |
| `--virtualize-follow-lambdas` | 選択済みメソッド内で生成されたラムダ／SAM 変換の synthetic 本体も仮想化する（元の識別子に対するオーナー解析＝`LambdaMetafactory` ハンドルと `EnclosingMethod` の synthetic クラス）。ラムダ内に書いたロジックを手抽出せずに封印できる。特定のラムダは本体に `Obfaryn.noVirtualize()` を置いて個別除外。囲みメソッドの `@HotPath`/`@NoVirtualize` は伝播する。仮想化が前提で既定は無効。Gradle: `virtualization { followLambdas = true }`。 |
| `--virtualize-decoders` | 注入された実行時復号器自体を仮想化し、素の可逆な復号ルーチンを出力バイトコードから消す（出荷復号器を lift/エミュレートするツールは VM プログラムに当たる）。ただし組み込みの OSS codec 単体では静的復元を阻止しない——アルゴリズムは公開、サイト単位の鍵は呼び出し側に残るため、ソースを知る攻撃者は decode を再実装できる。真価は非公開 codec（出荷復号器が唯一の実装）＋鍵/tweak 秘匿との併用で出る。v1 はクラス単位の文字列復号器が対象。サイト単位キャッシュにより VM 解釈は各文字列サイトの初回のみ。文字列暗号化が前提で既定は無効。Gradle: `virtualization { decoders = true }`。 |
| `--diversify-string-codecs` | 文字列暗号化 codec をアーカイブ全体で1つ使うのではなく、クラスごとに組み込みセット（設定した strategy ＋その他の組み込み codec）から1つ引く。1つの復号器を再実装する静的攻撃が全クラスを覆えなくなる。ベースラインの多様化のみ：クラス単位の復号器オラクルは除去しない（出荷復号器を実行する攻撃者には無効）。文字列暗号化が前提で既定は無効、無効時は単一 codec 経路とバイト一致。Gradle: `string { diversifyCodecs = true }`。 |
| `--stacktrace` | 失敗時に1行のエラーだけでなく、原因チェーン全体とスタックトレースを出力する。`--preset`と同様、解析前に消費される通常のオプションではない。 |

`--keep` は完全一致クラス名、単一パッケージ用の `com.example.*`、再帰パッケージ用の `com.example.api.**`、メソッド用の `com.example.Class#method()V`、フィールド用の `com.example.Class#field` を受け付けます。メソッドシグネチャには JVM 記述子（descriptor）を使用します。`@KeepName` は宣言の名前のみを保持します。

`native` メソッドを宣言するクラスは、`--keep` 指定なしで自動的に保持されます。クラス名・フィールド名・`native` メソッド名・static/オーバーライド不可のメソッド名がいずれも保持されるため、手書きの JNI ライブラリがデフォルトの `Java_<package>_<Class>_<method>` リンクシンボルや、ネイティブ側からの `GetFieldID`（名前引き）でそのまま動作します。唯一の境界として、そのクラスの *オーバーライド可能な* インスタンスメソッドは、継承ファミリーと歩調を合わせて改名されます（実装元のスーパータイプのメソッドと名前を揃えるために必須で、揃えないと `AbstractMethodError` になります）。そのため、ネイティブコードが `GetMethodID` で名前引きするインスタンスメソッドがある場合は、`--keep`/`@KeepName` で明示的に保持してください。

保存されたマッピングを使用してスタックトレースを復元する場合:

```shell
obfaryn deobfuscate-stacktrace --mapping output.mapping.txt stacktrace.txt
```

スタックフレーム(`at app//a.b.c(...)`。クラスローダーやモジュールの接頭辞は省略可)と、例外ヘッダー(`Exception in thread "main" a.b`、`Caused by: a.b`、`Suppressed: a.b`)を元のクラス名に書き戻します。メソッド名は、難読化後の名前が元の名前 1 つにだけ対応するときに復元します。ファイルを省略するか `-` を渡すと標準入力から読むので、`... | obfaryn deobfuscate-stacktrace --mapping output.mapping.txt` のようにも使えます。例外メッセージ本文中のクラス名は書き換えません。フレームだけでは区別できない同名のメソッドはそのまま残り、削除された行番号とソースファイル名は復元できません。

### 診断

2つの読み取り専用サブコマンドが、ビルドの成果物を再難読化なしに実用的な答えへ変えます。

`diagnose` はビルドのマッピングと `--transformation-report` を突き合わせ、ある元名または難読化後の名前のクラス/メソッドについて、どの報告対象パスがどう触れたか(`applied`/`rejected`/`skipped`)と理由を説明します。これにより、配布 JAR のクラッシュから得た名前が「どの設定を絞って再検証するか」に変わり、保護を広く無効化して切り分ける必要がなくなります。さらに各検出結果について、その決定の provenance（`applied` のパスは難読化後に出た不具合の有力な容疑、予算で `rejected` になったパスはメソッドを元のバイトコードに巻き戻しているため原因ではない、等）と、変更すべき具体的なレバー（そのパス自身の `--disable-feature`／`--exclude-virtualization` をクラスにアンカー付き正規表現で絞ったもの、`--control-flow-mode none`、該当する予算レバー、スキップ要因のアノテーション/機能ポリシーの解除）を提示します。`--jar` はマッピングの provenance を出力と照合してビルド違いを検出し、`--json` では `suggestions` 配列を含む機械可読出力になります。

```shell
obfaryn diagnose --transformation-report report.json --mapping output.mapping.txt --jar output.jar com.example.App#handle
```

`diagnose-set` はその N アーティファクト版です。複数アーティファクトのレポート(とマッピング)と 1 つのクラス/メソッドを与えると、各アーティファクトがそのメンバーをどう扱ったか（`applied`／`rejected`／`skipped`／`absent`）を並べ、メンバーを含むアーティファクト間で状態が揃わないパスを `DIVERGENT` として示します。あるリリースの一方の jar では強化されたのに他方では黙って強化されていないメンバーは、`residual-leak-scan --release-set` の uniform/partial 判定のアーティファクト別版です。`--fail-on-divergence` は CI 用に非ゼロ終了、`--json` はアーティファクト別セルを出力します。

```shell
obfaryn diagnose-set --artifact api.report.json=api.mapping.txt --artifact app.report.json=app.mapping.txt com.example.Shared#check
```

`abi-diff` は前回と今回の出力 JAR の public/protected 表面を比較し、旧 JAR に対してコンパイルした利用者が解決できなくなるメンバー(リネーム・削除・可視性低下・JVM ディスクリプタ変更)を破壊的、追加を互換として報告します。破壊があれば CI ゲート用に非ゼロ終了し、`--json` で機械可読出力になります。

```shell
obfaryn abi-diff --old previous-obfuscated.jar current-obfuscated.jar
```

`consistency-check` は、すでにビルドされた複数の成果物（各々 出力 JAR ＋ その `.mapping.txt`）を**再ビルドせずに**突き合わせ、リリースセット内でリネームが食い違っていないかを監査します。検出対象は、後から再ビルドされた依存に古いマッピングを当てた取り違え、2 経路が別バージョンを前提にビルドされたダイヤモンド依存、JAR とマッピングの取り違え、実行時にリンクできなくなる成果物横断参照です。3 つのチェック（provenance digest・マッピング間の同一 identity 同一名・成果物横断の参照解決）を行い、不一致があれば CI ゲート用に非ゼロ終了します。`--json` で機械可読出力になります。マッピングから original 名を読むため、入力は配布物に含めないでください。whole-program アセンブリ（1 マッピング＋複数出力 JAR）は、各 JAR をその 1 つのマッピングと組にして列挙すれば監査できます。

```shell
obfaryn consistency-check --artifact api-obfuscated.jar=api.mapping.txt --artifact app-obfuscated.jar=app.mapping.txt
```

### 成果物横断アセンブリ（experimental）

内部 API ライブラリ・その実装・それを利用するアプリケーションが別々の JAR の場合、1 つずつ難読化すると成果物間のリンクが壊れます。API 記号を改名しても、利用側は古い名前を指したままになるためです。`assemble` サブコマンドは複数の JAR を**1 つの命名宇宙**で難読化し、API 記号とその実装・利用側の参照すべてが同じ改名・keep に追従するようにします。入力ごとに 1 つの出力 JAR と、単一の統合マッピングを書き出します。これは一緒にビルドされるプログラム全体を対象とするもので、難読化済み API を配布して後から再ビルドする運用は対象外です。

```shell
obfaryn assemble \
  -a api=api.jar \
  -a impl=impl.jar \
  -a app=app.jar=build/app-obf.jar \
  --artifact-args app=app.args \
  --seed 7 \
  --mapping build/assembly.mapping.txt
```

各 `--artifact`/`-a` は `ID=INPUT[=OUTPUT]`（繰り返し可）で、出力を省略すると入力の隣に `INPUT-obfuscated.jar` を生成します。改名はセッションオプション（`--no-rename[-classes|-methods|-fields]`、`--flatten-packages`、`--target-package`、`--application-package`、`--seed`）でプログラム全体に対して 1 回だけ決定されます。各成果物は `--artifact-args ID=FILE` によって**自分の** platform と body 系パスを個別に選択します。この引数ファイルは `obfuscate` と同じオプションを使います（改名オプションは無視されます＝改名はプログラム全体）。兄弟成果物は命名宇宙を構成するため `--classpath` から自動で除外されます。`--classpath` には外部依存のみを、プロバイダー JAR は `--extension` で指定してください。単一マッピングは既定で最初の出力の隣の `assembly.mapping.txt` です。

同名の内部クラスを持つ 2 つの成果物は拒否されます（1 つの命名宇宙では重複を許しません）。成果物個別の `--call-indirection`/`--prelink-calls` と integrity 署名は、グローバル改名の後に実行されます。署名済みの各 JAR が検証するのは自分自身だけです。引数ファイル内の `--dry-run` は拒否されます。body の `--seed` を共有する成果物にも、別々のヘルパー名が割り当てられます。複数の成果物が名前付きモジュールで、同じ（生成ヘルパーの）パッケージを含む結果になった場合は、クラスパス上でしか同時に読み込めないことを警告します。出力 JAR は出力先の隣にステージングされ、全成果物の書き出しと検証が終わってからまとめて公開されます。失敗時（出力プロセッサ内を含む）は以前のファイルが復元されます。ベストエフォートであり、ファイルロックやクラッシュ耐性のあるトランザクションではありません。

### 配布済み成果物のマッピング再適用

成果物横断アセンブリは全 JAR が同時に揃っている必要があります。一方、難読化済み成果物（典型的には内部 API）を**先に配布**し、利用側を**後から別ビルドで**難読化する場合は、先行成果物のマッピングを再適用して、利用側の参照が配布済みの名前に一致するようにします。

```shell
obfaryn app.jar --output app-obf.jar \
  --application-package app \
  --apply-mapping api.mapping.txt --classpath api-obf.jar
```

`--apply-mapping` は、利用側が名前を採番する前に API の改名を固定割当として投入します。これにより API への参照は配布済みの名前に解決され、利用側自身の名前はそれらを避けます。配布済みの API JAR は `--classpath` で渡します。複数の上流成果物には `--apply-mapping` を繰り返します。利用側のマッピングは自己完結（適用した改名をマージ）し、各成果物の SHA-256 を provenance として記録するため、連鎖全体が検証可能なまま保たれます。

ガード: 適用マッピングと利用側入力の両方に存在するクラスは拒否されます。2 つの適用マッピングが名前で食い違う場合は拒否されます（同一エントリはマージされるため、共通の上流が複数ファイル経由で届くのは問題ありません）。classpath 上の成果物が、マッピング作成時のビルドと異なる場合は stale として拒否されます。Gradle では `appliedMappings` が相当します。

### 互換性ルール

Kotlin メタデータモードの既定値は `AUTO` です。`AUTO` と `PRESERVE`（`--preserve-kotlin-metadata`）はどちらもアプリケーションのメタデータを保持し、名前変更や再配置に合わせてクラス名、型、JVM シグネチャ、Kotlin モジュールマップを安全に書き換えます。対象となる Kotlin 関数・プロパティと JVM メンバーシグネチャも連携して名前を変更します。keep ルールと外部 API のオーバーライドは引き続き保護します。マルチファイルファサード、値クラスの ABI ヘルパー、`@JvmStatic`、データクラスの component 関数、callable reference など、コンパイラが名前で参照するメンバーは保守的に保護します。対応するデフォルト引数付きメソッドと `$default` ヘルパーは連動してリネームし、Kotlin の既定引数呼び出しとリフレクションを維持します。保持は宣言クラスとシグネチャに限定し、無関係な同名メソッドには波及しません。enum 定数名も保持します。選択されたプラットフォームプロバイダーが報告するエントリポイント、またはマニフェストのエントリポイントによってアプリケーションパッケージルートが確定し、既知のルート外にある同梱クラスの名前は保持されます。`--application-package` でルートを追加できます。明示的な `STRIP`（`--strip-kotlin-metadata`）のみが、除外指定やアノテーションポリシーに従って JAR 全体でのメタデータ削除を要求します。削除は Kotlin リフレクションや `kotlinx.serialization` を破損させる可能性があるため、対象ランタイムでテストしてください。

メタデータの対応範囲は `kotlin-metadata-jvm` 2.4.21 の `readStrict` に従い、読み取り可能な 1.1 形式以降を扱います。1.4 未満の形式は書き出し時に 1.4 へ更新されます。未知の形式や不透明なプラグインペイロードは、安全でない書き換えをせず、出力前に明示的に拒否します。これはメタデータ形式の互換性を示すもので、すべての Kotlin コンパイラバージョンを検証済みという意味ではありません。

仮想メソッドは JAR 内のオーバーライドファミリー単位でまとめて名前変更されます。外部 API（`Runnable.run` など）をオーバーライドするファミリーや、未解決の外部スーパークラスに依存するファミリーは保持されます。`--classpath` で依存関係を指定することで、階層およびアクセス解析の精度が向上します。フレーム再計算時に未解決の外部型が必要になった場合、Obfaryn は推測せずに失敗します。それ以外の場合は既存のフレームが保持されます。

Record のクラス名は、Kotlin の入れ子 Record を含めて変更・再配置できます。Record を理由に外側のクラス名を保持することもありません。構成要素名・フィールド・アクセサなどの Record メンバーはまとめて保持し、リフレクション、正規コンストラクタ、自動生成メソッドとの整合性を維持します。明示的な keep、シリアライズ時の識別名、native メソッドによる制約は引き続き適用します。

Kotlin の value class はクラス名に加えて、通常の関数・プロパティ・バッキングフィールドも変更できます。boxing・unboxing・構築・等価比較などに必要な ABI ヘルパー名は保持します。Kotlin の呼び出し側が再配置後の型名から互換性のないメソッド名を再計算しないよう、`@JvmName` とメタデータを連動させます。既存の `@JvmName` の値と基底プロパティのメタデータも更新します。別の Kotlin コードから利用する場合はメタデータの保持が必要です。

enum クラス名は通常の keep ルールに従いますが、列挙定数名は `name()` や `valueOf()` のために保持されます。アノテーション型名は変更される可能性がありますが、アノテーション要素名は保持されます。外部コードや設定ファイルから参照される宣言は keep 指定してください。

アプリケーションパッケージ内の対象となる `static final` および Kotlin の `const val` 文字列・数値フィールドは、リテラル変換パスで処理できるように `ConstantValue` 属性からクラス初期化処理へ移動されます。明示的に keep されたフィールドは除外されます。これらのフィールドは Java のコンパイル時定数ではなくなるため、外部 API として公開する定数は keep してください。 `Object` 以外を継承するクラス、または実装・継承インターフェースを持つクラスでは、上位型の初期化中に `<clinit>` より先に再入する可能性があるため `ConstantValue` を保持します。定数フィールドのレポートでは `initializationSkippedClasses` に集計し、メソッド内のリテラル変換は継続します。文字列の復号もキャッシュ初期化前の再入に対応します。差分テストの検証範囲は[動作の回帰検証](docs/semantic-validation.ja.md)を参照してください。

## Gradle プラグイン

プラグイン ID は `com.peco2282.obfaryn` で、[Maven Central](https://central.sonatype.com/namespace/com.peco2282.obfaryn) に公開しています。利用側プロジェクトの `settings.gradle.kts`の`pluginManagement.repositories`に`gradlePluginPortal()`・`mavenCentral()`を追加してください:

```kotlin
pluginManagement {
  repositories {
    gradlePluginPortal()
    mavenCentral()
  }
}
```

Obfaryn自身の未リリースのローカルチェックアウトを対象にする場合は、上記の代わりにコンポジットビルドを使います:

```kotlin
pluginManagement { includeBuild("../Obfaryn") }
```

利用側プロジェクトの `build.gradle.kts` で設定します(デフォルトのみ・`obfaryn{}`ブロック不要なケースは[クイックスタート](#クイックスタート)参照):

プロバイダーと推移的な実行時依存は `obfarynPlatform` から難読化時に読み込まれ、アプリケーションのクラスパスや出力 JAR には追加されません。Obfaryn プラグインとバージョンを揃えてください。Groovy DSL: `obfarynPlatform "com.peco2282.obfaryn:obfaryn-platform-paper:VERSION"`。

```kotlin
plugins {
  java
  id("com.peco2282.obfaryn") version "1.2.0" // 実際に公開されている最新バージョンに置き換えてください
}

repositories {
  mavenCentral()
}

dependencies {
  obfarynPlatform("com.peco2282.obfaryn:obfaryn-platform-paper:1.2.0")
  compileOnly("com.peco2282.obfaryn:obfaryn-annotations:1.2.0")
}

obfaryn {
  platform = "paper"
  seed = 123L
  recomputeFrames = true
  string {
    enabled = true
    includeConstantFields = true
    externalize = false // 暗号化ペイロードをインラインでなく 1 つのアーカイブリソースに格納
    // strategy = RollingStringEncryptionCodec() // 暗号化と復号コード生成を対で指定
  }
  number { enabled = true; includeConstantFields = true; externalize = false; floatingPointFields = false }
  metadata {
    stripDebugInfo = true
    kotlinMetadataMode = "auto" // auto, preserve, strip
    stripGenericSignatures = false
    stripMethodParameters = true
    stripParameterNames = false // Intrinsics の null チェック/lateinit 名を空文字化。aggressive プロファイルでは既定 ON
  }
  output {
    verify = true            // 実行時(obfuscation 時)の JVM バイトコード検証(verifyOutput の別名)
    directory = "build/obfaryn"
    fileName = "app-obfuscated.jar"
    mapping = "build/mappings/app.txt"
  }
  applicationPackages = listOf("com.example.app")
  keep = listOf("com.example.api.*")
  rename {
    classes = true
    methods = true
    fields = true
  }
}
```

`obfuscateJar` は `shadowJar` が存在すればそれを、なければ `jar` を入力として使用します。出力設定を省略した場合は `build/libs/*-obfuscated.jar` とマッピングを生成します。プラグインはメソッドの名前変更、フレームの再計算、およびアノテーションで選択された仮想化のために、`runtimeClasspath` と `compileClasspath` を自動で供給します。

別途難読化した依存のマッピングを再適用する（先に配布して後から再ビルドする運用。`obfuscateAssembly` の対になるもの）には、`appliedMappings = listOf("api.mapping.txt")`（または同じリストを背後に持つ `applyMapping { from("api.mapping.txt") }`）を設定し、その難読化済み依存を classpath に残します。これにより依存への参照が配布済みの名前に一致します。衝突・同名クラス・stale の各ガードは同様に適用されます。[配布済み成果物のマッピング再適用](#配布済み成果物のマッピング再適用)を参照してください。

**推奨スタイル:** 機能はネストブロック（`string`・`number`・`metadata`・`rename`・`virtualize`・`controlFlow`・`calls`・`arithmetic`・`exclude`・`annotations`・`integrity`・`reports`・`output`）で設定し、見出し級のスカラー（`profile`・`protection`・`seed`・`applicationPackages`・`keep`）はトップレベルに置きます。各ネストプロパティは対応するフラットプロパティと同じ値に裏打ちされており、フラット側は後方互換のため引き続きサポートされます。両者は自由に混在でき、後に代入した方が優先されます。

ネストされた `string` / `number` の `enabled` フラグおよび `metadata` のプロパティは、既存のフラットプロパティ（`stringEncryption`、`numberObfuscation`、`stripDebugInfo` など）と値を共有し、後に代入された設定が優先されます。Groovy DSL でも同じブロックが機能します。`includeConstantFields = false` はその定数種別に対する展開処理のみを無効化します。`string { externalize = true }` ／ `number { externalize = true }`（CLI `--externalize-strings` ／ `--externalize-numbers`）は、暗号化された文字列ペイロード／選択された数値をクラスの定数プールから 1 つのアーカイブリソースへ移し、実行時に読み込みます。それぞれ文字列暗号化／数値難読化が前提で、既定は無効、無効時はインライン／算術変換とバイト単位で同一です。両方のリテラルブロックは任意の `random` ジェネレーターを受け付けます。省略した場合は既存の `seed` に従います。個別にカスタマイズする場合は `import java.util.Random` を追加し、`random = Random(10)` を設定します。`string.strategy` は暗号化と復号コード生成を対にする `StringEncryptionCodec` を受け付けます。数値には `number.strategy` と `number.selector` を指定できます。`number { floatingPointFields = true }`（CLI `--floating-point-constant-fields`）は、選択された各 `float`/`double` リテラルを合成した `static final` フィールドへ退避し、`GETSTATIC` 1 回で読み戻します。値の難読化を呼び出しごとのインラインではなく `<clinit>` での 1 回限りの代入へ移すことで、非仮想化のホットメソッド本体からリテラルを消しつつ定常コストをフィールド読み 1 回に抑えます。`float`/`double` のみ、かつ `externalize` が値を格納しない箇所に限り、無効時はインライン経路とバイト単位で同一です。

`output.directory` / `fileName` で出力先フォルダーと名前をカスタマイズできます。明示的な `output.file = "dist/protected.jar"` は両方の設定に優先します。`output.verify` と `output.reproducible` はフラットの `verifyOutput` / `reproducible` の別名で、出力まわりの挙動を同じブロックにまとめられます。`mapping` を省略した場合は出力 JAR の隣に配置されます。パスはプロジェクト相対または絶対パスです。既定のディレクトリは Gradle の `buildDirectory` に従い、既存の `outputSuffix` も既定名に適用されます。入力 JAR、出力 JAR、およびマッピングのパスはすべて異なる必要があります。カスタム戦略や乱数ジェネレーターの状態を確実にフィンガープリントできないため、`obfuscateJar` は実行ごとに毎回実行されます。

### 難読化 JAR のスモークテスト

`smokeTestObfuscatedJar` タスクは、難読化後の JAR をフォーク JVM 上で実行します。実際のクラスローダーが読み込む各クラスを検証し、設定したエントリポイントが実際に動作します。これは `verifyOutput`（難読化時のインプロセス ASM バイトコード検証）を補完するもので、出荷されるのと同じ成果物に対してエンドツーエンドの*実行*チェックを加えます。JVM は既定でアプリケーションクラスをロード時に検証し、エントリポイントの実行で到達可能な経路（文字列デコーダーなど実行時生成コードを含む）を実際に通します。

```kotlin
obfaryn {
  smokeTest {
    mainClass = "com.example.App"   // 必須。未設定ならタスクはスキップ
    args = listOf("--selftest")      // 任意のプログラム引数
    jvmArgs = listOf("-Xverify:all") // 任意。全ロードクラスの検証を強制
    additionalClasspath = listOf("test-fixtures.jar") // 任意の追加ランタイムエントリ
  }
}
```

```bash
./gradlew smokeTestObfuscatedJar
```

このタスクは `obfuscateJar` に依存し、難読化 JAR とプロジェクトの解決済み `runtimeClasspath`（外部依存）に対して `mainClass` を実行します。元のプロジェクト JAR は意図的にそのクラスパスから除外され、未難読化クラスへ暗黙にフォールバックしないようにしています。非ゼロ終了はビルドを失敗させます。エントリポイントは難読化 JAR 内に存在する名前で指定してください（通常どおりランチャークラスをリネーム対象外にするか、リネーム後の名前を指定）。エントリポイントを持たないライブラリは `mainClass` を未設定にしてスキップし、`verifyOutput` とコンシューマーテストで検証してください。スモークテストの性質上、到達可能な経路のみを通し全クラスは通しません。またライブのプラットフォーム挙動を保証するものではありません。

### プロファイル: 推奨デフォルトの束

`profile = "..."` は推奨デフォルトの束を名前で適用し、設定一式を毎回作り直さずに済むようにします。これは CLI の `--profile NAME` が公開するものと同じ束で、一度だけ定義して共有しています。プラットフォーム非依存のプロファイルが 3 つ組み込まれています。

- `minimal` — リテラル秘匿のみ（文字列/数値の暗号化）。リネームや構造変更は行いません。最も低リスクでデバッグが容易です。
- `balanced` — リネームに加えてリテラルと整数演算の難読化を standard レベルで適用し、出力検証を有効化。制御フローや呼び出し間接化は使わないため互換性が広く保たれます。
- `aggressive` — strong 保護に加え、キー付き switch ディスパッチ・呼び出し間接化・整数演算を、リネーム／リテラル難読化の上に適用。さらに Kotlin メタデータ除去と `stripParameterNames`（デコンパイラが容易に読む可読性の痕跡を除去）も有効化します。解析コストは最大で、壊れやすい入力に負荷をかけやすく、Keep 依存のリフレクションや `kotlinx.serialization` を壊し得るため、実際のランタイムで検証してください。

プロファイルは**ロックではなくベースライン**です。`profile` を代入した瞬間に通常のオプションを設定するので、後から設定したものが優先されます。`profile` を先に書き、個別設定で上書きしてください。

```kotlin
obfaryn {
  profile = "aggressive"   // ベースライン
  callIndirection = false  // プロファイルの 1 項目だけ上書き
}
```

独自の束は `registerProfile("name") { ... }` で登録できます（それを使う `profile = "name"` より前に。例えば先に適用される convention/platform プラグインから）。組み込み名は再定義できません。プラットフォーム固有の束はここにハードコードせず、この方法でプラットフォームプロバイダーが供給します。プロファイルの選択は任意で、指定しなければ上記のデフォルトが適用されます。Groovy DSL でも同様に動作します。

利用可能なプロファイル（`registerProfile` で登録したものを含む）は `./gradlew obfarynProfiles` で一覧できます——CLI の `list-profiles` に対応する Gradle 版です。概念は 3 つに分かれます。**profile** は共有の組み込み束で、CLI（`--profile`）と Gradle（`profile = "..."`）で同一。**preset** は CLI の編集可能な `.args` ファイル（CLI 固有の利便機能。Gradle では代わりに DSL を書きます）。**`registerProfile`** は Gradle 固有の、プログラム的に束を供給する方法です。これらは互いの重複ではなく、各サーフェスに適した別物です。

具体例 — **公開 Paper プラグイン**向けの束。JAR はサーバーの `PluginClassLoader` が名前でロードするため、最大限の構造変更よりも検証とホットパスの軽さが重要になります。

```kotlin
obfaryn {
  // `profile` 代入より前に一度登録する（ここで直接、または convention プラグインから）。
  registerProfile("paper-plugin") {
    profile = "balanced"       // リネーム＋リテラル/整数演算難読化、verifyOutput ON
    platform = "paper"         // plugin.yml の `main`・イベント HandlerList・
                               // ConfigurationSerializable（リフレクション依存でリネームに弱い）を自動 keep
    callIndirection = false    // 毎tick/毎パケット経路に余計な間接化を入れない
    controlFlowMode = "none"   // ホットループを軽く保つ。必要を計測したメソッドだけ個別に上げる
  }
  profile = "paper-plugin"
}
```

公開 Paper プラグインで毎回導き直しがちな判断——プラットフォームのリフレクション契約 keep 付きのリネーム ON、出力検証 ON、ホットパスに効くノブは保守的に——を 1 つの選択可能なベースラインにまとめたものです。`profile` 行の後で任意の 1 ノブだけ上書きできます（上記のとおり）。

### 成果物横断アセンブリ（experimental）

内部 API・その実装・アプリケーションが別々のサブプロジェクトであるマルチモジュールビルドでは、各 JAR を個別に難読化すると成果物間の参照が壊れます。`obfarynAssembly` ブロックは複数のサブプロジェクト JAR を**1 つの命名宇宙**で難読化し、改名された API 記号が全成果物で一貫するようにします。プラグインを集約プロジェクト（通常はルート）に適用して対象サブプロジェクトを列挙します。各サブプロジェクトは自分の `obfaryn { }` ブロックで**自分の** body 系を個別設定し、改名はここでプログラム全体に対して 1 回だけ決定されます。

```kotlin
// ルートの build.gradle.kts
plugins { id("com.peco2282.obfaryn") version "1.2.0" }

obfarynAssembly {
  artifact(project(":api"))
  artifact(project(":impl"))
  artifact(project(":app"))
  rename { classes = true; methods = true; fields = true }
  seed = 7L                     // 改名（セッション）seed。body seed はサブプロジェクトごと
  // flattenPackages = true; targetPackage = "shaded"
  // outputDirectory = "build/obf"  // 既定: 各サブプロジェクトの build/libs
}
```

`obfuscateAssembly` タスクは列挙した各サブプロジェクトの `jar`（または `shadowJar`）に依存し、それらの設定と JAR を 1 つのセッションに集約して、サブプロジェクトごとに難読化 JAR を 1 つと単一マッピング（既定 `build/obfaryn/assembly.mapping.txt`）を書き出します。兄弟成果物は命名宇宙を構成するため依存 classpath から自動で除外されます。タスクはプラグイン適用先すべてに登録されますが、`artifact(...)` を宣言したプロジェクトでのみ実行されます。成果物間の同名クラスは拒否され、成果物個別の `callIndirection`/`prelinkCalls`、integrity 署名、`transformationPackage(...)`、`pipeline { }` は `obfuscateJar` と同様に適用されます。ただし独自の改名パスは実行されず（警告が出ます）、`dryRun` は拒否されます。出力 JAR はステージングされてまとめて公開され、失敗時は以前のファイルが復元されます（ベストエフォート、ロックなし）。Groovy DSL でも同じブロックが使えます。既存の単一成果物向け `obfuscateJar` タスクは変更ありません。

## Core および Platform API

`Obfuscator(ObfuscationConfig(...)).obfuscate(input, output)` がコアのエントリポイントです:

```kotlin
val config = ObfuscationConfig(
  platform = "paper",
  platformConfiguration = {
    keepClass("com.example.PublicApi")
    keepMethod("com.example.Plugin", "publicEntry", "()V")
    keepResource("config.yml")
  },
)
Obfuscator(config).obfuscate(input, output)
```

Platform SPI はフレームワーク非依存です。Paper、Velocity、プライベートランタイム、プロジェクト固有の規約などはすべて同じ `Platform` インターフェースを実装します。`PlatformProvider` はメタデータを提供し、実行ごとに新しいプラットフォームインスタンスを生成します。`META-INF/services/com.peco2282.obfaryn.api.PlatformProvider` に登録してください。`detect` は信頼度スコアと理由を返し、`configure` は keep、リソース、リフレクション、および仮想化性能ポリシーを提供します。`entrypoints` は外部から呼び出されるライフサイクルクラスを報告します。ID は一意かつ空でない文字列である必要があり、`auto` は予約済みです。また、プロバイダーの API バージョンは `PlatformApi.VERSION` と一致している必要があります。

Paper サポートは core の外部の `platforms/paper` に配置されており、`com.peco2282.obfaryn:obfaryn-platform-paper` として公開されます。このプロバイダーが存在しない場合、core は `plugin.yml` を通常のリソースとして扱います。

プラットフォームの検出場所は意図的に SPI の一部として定義されていません。将来のローダーは CLI から任意の数の JAR ファイルやディレクトリを受け取る可能性があるため、実装は `platforms` という名前のディレクトリを前提にしてはなりません。プラットフォーム固有のフロントエンド設定には `PlatformOptions` を使用し、CLI からは繰り返し可能な `--platform-option key=value` 引数で、Gradle からは `platformOptions` で指定します。

```kotlin
class CustomPlatformProvider : PlatformProvider {
  override val metadata: PlatformMetadata = DefaultPlatformMetadata(
    id = "custom",
    displayName = "Custom Runtime",
    implementationVersion = "1.0.0",
  )

  override fun create(): Platform = CustomPlatform(metadata)
}

class CustomPlatform(
  override val metadata: PlatformMetadata,
) : Platform {
  override fun detect(context: PlatformContext): PlatformDetection =
    if ("custom-runtime.json" in context.resources)
      DefaultPlatformDetection(100, listOf("custom-runtime.json found"))
    else DefaultPlatformDetection(0)

  override fun entrypoints(context: PlatformContext, options: PlatformOptions): Set<String> =
    setOf("example/Bootstrap")

  override fun configure(
    context: PlatformContext,
    options: PlatformOptions,
    target: PlatformConfiguration,
  ) {
    target.keepResource("custom-runtime.json")
    target.keepClassNameOnly("example/Bootstrap")
    target.excludeMethodFromVirtualization("example/Bootstrap", "tick", "()V", "custom hot loop")
  }
}
```

プラットフォームは `Platform.extensions()` から制限付き拡張を返すことができます。`AnnotationPolicyProvider` はサードパーティのバイナリアノテーションを `obfaryn-annotations` に追加することなく、`NO_OBFUSCATION`、`RENAME_ONLY`、`KEEP_NAME`、`VIRTUALIZE`、または `HOT_PATH` にマッピングします。`ResourceContributor` は非クラス JAR エントリを追加し、`ClassContributor` はコンパイル済みの完全なクラスファイルを追加します。追加されたクラスは通常の Obfaryn パイプラインに入り、名前変更、パッケージ平坦化、本体変換、フレーム計算、および検証に参加します。

`ArchiveContributor` は `MERGE` と `EMBED_AS_RESOURCE` をサポートします。Merge は重複エントリ、署名付きアーカイブ、`module-info.class`、マルチリリースエントリを拒否し、マニフェストはコピーされません。埋め込みアーカイブは明示的なリソースパスを必要とし、データとして扱われます。`PlatformPackages`から独自の構成パッケージとASM変換を共通レジストリへ登録できます。ソースのコンパイルは拡張実装の責務です。

## Transformer 拡張 API

初めて拡張を書く方向けの実装・実行例は [API 開発ガイド](obfaryn-api/README.ja.md) を参照してください。依存関係、コンテキスト、プラットフォームの登録、リテラル変換、検証手順を説明しています。

外部拡張は `obfaryn-api` の `Transformer` と `PipelineConfigurer` を実装し、ランチャーがこれらを core に渡します。文字列暗号化、数値難読化、制御フロー変換、定数フィールド変換、およびメタデータ削除は `obfaryn-transformer` に分離されています。このモジュールは API と小さな実行時テンプレートのモジュールに依存し、core やプラットフォームには依存しません（バイトコード解析に ASM も使用します）。既存のパッケージ名は維持され、`obfaryn-standard`が標準パーツを推移的に公開します。coreはtransformerへ依存しません。

名前変更・仮想化・整合性保護・標準構成は`obfaryn-standard`に配置しました。coreはAPIで定義した利用者のパッケージを独立して実行できます。[組み立て契約](docs/assembly.ja.md)を参照してください。

```kotlin
import com.peco2282.obfaryn.api.transformer.PipelineConfigurer

val extension = PipelineConfigurer {
  // 実行間での状態共有を避けるため、ステートフルなパスはここで生成します。
  val customTransformer = CustomStringTransformer() // id = "string-encryption"
  if (this[customTransformer.id] != null) {
    replace(customTransformer.id, customTransformer)
  } else {
    this += customTransformer
  }
}

Obfuscator(config = config, pipelineConfigurers = listOf(extension))
  .obfuscate(input, output)
```

`registry["id"]` は登録済みのパスまたは `null` を返します。`add` / `+=` は重複 ID を拒否し、`disable` は未知の ID を拒否し、`replace` は既存の ID と一致する置換 ID を要求します。無効化された標準パスは登録されません。コンフィグラーはレガシーな `configurePipeline` コールバックの後にリスト順で実行され、その後に依存関係の欠落や循環が検証されます。依存関係は数値順よりも優先され、実行可能なパスは `order`、次いで ID の順に選択されます。同一 ID に対する複数回の置換は後勝ちです。

このように構築した `PipelineConfigurer` は、`Obfuscator(...)` を直接呼び出すランチャー内か、Gradleビルドスクリプトの `pipeline { }` ブロック内に埋め込んだ場合にのみ動作します。自前のランチャーを持たずJARとしてモジュールを配布するなら、代わりに同じレジストリ専用の編集を`TransformationPackageProvider`/`--package`/`packageIds`で公開してください。これはServiceLoaderで検出でき、`id`で明示的に選択できます。providerのJARを導入しただけでは暗黙に実行されません。recipeがレジストリしか必要としない場合は、`TransformationPackage.configure`が受け取る`context`引数を単に無視するだけで済みます。[サンプルprovider](examples/custom-extension/src/main/kotlin/example/extension/ExamplePackage.kt)を参照してください。何も変換せずに、あるクラスパスで実際にどのplatform・packageのprovider IDが見えているかを確認するには、`obfaryn list-extensions [--extension JAR]`またはGradleの`listObfarynExtensions`タスクを実行してください。

カスタム本体変換は、標準の本体変換やメソッドメタデータ削除と同様に、`context.transformationPolicy.canTransformBody(owner, method)` を参照する必要があります。クラス/フィールドのメタデータ削除は `canTransformMetadata(owner)` を参照し、定数変換は `canTransformConstant(owner, field)` を参照します。追加された 2 つのメソッドは既定で変更を許可し、SAM 構築を維持します。カスタムコンテキストでは既定ですべての変換が許可されます。ポリシーは推奨事項の確認用であり、ASM による変更を強制的に防ぐガードではありません。`@HotPath` を含む既存のアノテーションセマンティクスは変更されていません。

### 独自の数値変換方式

`obfaryn-api` のインターフェース `NumberObfuscationStrategy` を実装します。`generateInt(value, random)` と `generateLong(value, random)` は式の生成だけを担当します。`generateFloat` / `generateDouble` の既定実装は整数式とrawビット変換を使い、符号付きゼロとNaNペイロードを保持します。浮動小数点専用の式が必要な場合だけオーバーライドしてください。除外する場合は `null`、変換する場合は元のJVM型の値を積む新しい空でない `InsnList` を返します。既存のスタック・ローカル変数を維持し、分岐には有効なフレームを用意してください。実行時依存は自動同梱されません。

対象判定は別の `NumberObfuscationSelector.shouldTransform(site, random)` が担当します。コンテキスト・クラス・メソッド・命令・値を参照し、自作アノテーションや乱数で選択できます。渡されたASMノードは変更しない契約です。Transformerは本体変換ポリシー確認、対象判定、型の振り分け、命令置換を担当します。`DefaultNumberObfuscationSelector` は整数・長整数の -1〜1 を除外し、`DefaultNumberObfuscationStrategy` は従来の3種類の式だけを生成します。小さい整数も対象にする場合は `selector = NumberObfuscationSelector { _, _ -> true }` を指定します。

```kotlin
val passes = transformers {
  number {
    strategy = MyNumberStrategy()
    selector = NumberObfuscationSelector { site, random ->
      site.method.name != "hotLoop" && random.nextInt(100) < 70
    }
  }
  string { codec = MyStringCodec() }
}
```

`NumberObfuscationSelector` は `com.peco2282.obfaryn.api.transformer` からインポートします。コア設定には `numberStrategy` / `numberSelector`、Gradleには `number { strategy = ...; selector = ... }` を用意しています。フィールド定数は先行パスで命令へ変換されるため、フィールド単位の除外には定数変換ポリシーを使用してください。

### 独自の文字列暗号化方式

`obfaryn-api` の `StringEncryptionCodec` は、`encrypt(value, key): StringEncryptionResult` と `generateDecryptor(owner, method)` を対で実装する拡張口です。方式の実装自体は API モジュールだけに依存できます。標準パスのビルダーでは `string { codec = MyCodec() }`、直接置換する場合は `StringEncryptionTransformer(java.util.Random(10), MyCodec())` を `PipelineConfigurer` から登録してください。

復号結果はクラスごとの固定スロットに遅延キャッシュし、intern によって JVM の文字列リテラルの参照同一性を維持します。再取得時は atomic なキャッシュ参照だけを行い、初回の並行呼び出しでは複数回復号される場合があります。大きな暗号文は定数プールに収まる単位に分割し、キャッシュ未取得時だけ組み立てます。スロット数に応じたメモリを使用し、一度使用した平文はメモリに保持されます。カスタム復号処理は決定的かつ並行実行可能である必要があります。復号メソッドはクラスごとに必要な場合のみ生成され、引数は暗号化結果の `payload: String` と `key: Int`、戻り値は元の文字列です。渡された `MethodNode` の名前・記述子・アクセスフラグを維持し、命令・ローカル変数数・スタック上限と、分岐に必要なスタックマップフレームを生成してください（ホストでフレーム再計算を有効にする場合を除く）。復号コードから参照する外部ライブラリは出力先の実行環境にも必要で、方式の実装クラスが自動で同梱されるわけではありません。

`codec` の既定値は `RollingStringEncryptionCodec()` です。鍵付きの状態更新と暗号文フィードバックで UTF-16 コード単位を加工し、孤立サロゲートや NUL も維持します。暗号学的な秘匿性を保証する方式ではなく、復号コードと鍵は出力に含まれます。`XorStringEncryptionCodec()` は互換用に引き続き利用できます。標準方式も独自方式も同じインターフェース・実行経路を使い、暗号化専用の `StringEncryptionStrategy` は削除しました。コアの `stringEncryptionStrategy` とGradleの `string.strategy` も `StringEncryptionCodec` を受け取ります。`encrypt` は難読化時の加工、`generateDecryptor` は出力プログラムで動く復元コードの生成です。アノテーションによる本体変換ポリシーは独自方式でも優先されます。

### 標準パスのビルダー

`obfaryn-transformer` は `TransformersBuilder` と、公開の `StringBuilder` / `NumberBuilder` / `MetadataBuilder` インターフェース（および内部実装）を提供します:

```kotlin
import com.peco2282.obfaryn.transformer.builder.transformers

val passes = transformers {
  string {
    codec = com.peco2282.obfaryn.transformer.RollingStringEncryptionCodec()
    includeConstantFields = true
    random = java.util.Random(10)
  }
  number { includeConstantFields = false }
  metadata { stripDebugInfo = true }
}
```

`string()` および `number()` は登録時にオプションをスナップショットします。`includeConstantFields` の既定値は `true` です。`build()` は要求された値の型に対して最大 1 つの共有定数フィールドプリプロセッサを追加します。要求されていない型に対するパスは追加されません。文字列/数値の重複登録や、手動で追加された定数プリプロセッサとの競合は拒否されます。旧 `constants {}` / `ConstantsBuilder` / `ObfTransformers.constants*` エントリポイントはこれらのオプションに置き換えられました。戦略や乱数の引数は `string {}` または `number {}` 内に移動してください。ビルダーとパスは実行ごとに新しく作成してください。`build()` を繰り返し呼び出すとリストはスナップショットされますが、登録済みパスインスタンスは再利用されます。乱数の既定値はホストのシードと連動しないため、再現性が必要な場合はシード付きの `java.util.Random` インスタンスを渡してください。core は引き続き依存関係の検証とパスの順序付けを行います。標準パスを置き換えるには、`PipelineConfigurer` と `replace`（存在しない場合は `add`）を使用し、必要に応じてプリプロセッサも含めてください。

`context.transformationInputs` はアプリケーションスコープ、定数保持判定、およびクラスごとの Kotlin メタデータ削除判定を提供します。core はカスタムパスやフィルタリングされたコンテキストを含め、現在の実行からこれらを設定します。未知のスコープはすべてのクラスではなく、対象クラスなし（アプリケーションクラスなし）として扱われます。ルート、keep 述語、メタデータクラスセットを受け取る従来のコンストラクタ引数は引き続き利用可能ですが、新しいビルダーではユーザーオプションのみを指定します。明示的なルートはコンテキストのスコープを上書きし、keep 判定は合算され、メタデータ削除要求は加算的に適用されます。既存のアノテーションポリシーのチェックは変更されていません。標準構成は`obfaryn-standard`の`StandardPackage`が担当し、coreからtransformerへの依存はありません。

VM選択は明示指定主体です。`context.namePreservation`からAPIのみの独自renamerも保持ルールを参照でき、`RenamingTransformer`が公開するマッピングを元識別子の追跡と出力に使います。置換するrenamerは、除外クラスを含む影響する全参照を更新する責任を持ちます。Paper 固有のコールバック検出は引き続き `platforms/paper` に配置されます。

### InstructionBuilder によるバイトコード生成

`obfaryn-platform-kit` は `com.peco2282.obfaryn.platformkit.asm.InstructionBuilder` を提供します。これは 1 メソッド本体ぶんの ASM `InsnList` を組み立てる fluent なビルダーで、オペコードの細部を意識せずに独自変換や命令注入のバイトコードを生成できます。**コア層**は命令ノードと 1:1 対応し（`insn`、`varInsn`、`methodInsn`、`ldc`、`jump`/`mark`/`newLabel` など）、`loadThis()`、`pushInt`/`pushLong`/`pushFloat`/`pushDouble`、`invokeStatic`/`invokeVirtual`/`invokeSpecial`/`invokeInterface` といった便利メソッドを備えます。**構造化層**は `lookupSwitch`/`tableSwitch`（`on`/`otherwise` を持つ `SwitchBuilder` 経由）、`tryCatch`、および `ifThen`/`ifElse`/`whileLoop` ヘルパーのラベル管理を隠蔽します。

```java
InstructionBuilder b = InstructionBuilder.create();
b.loadThis()
 .fieldInsn(GETFIELD, "com/example/Counter", "value", "I")
 .pushInt(1).insn(IADD)
 .insn(IRETURN)
 .build().applyTo(methodNode);
```

`build()` は命令列と `tryCatch` のハンドラテーブルを束ねた `BuiltMethod` を返します。`BuiltMethod.applyTo(methodNode)` が両方を一度に追加するため、ASM が `InsnList` ではなく `MethodNode` 側に保持するハンドラ登録を渡し忘れる心配がありません。`build()` は 1 インスタンスにつき 1 回のみで（2 回目の呼び出しやその後の編集は例外）、`buildCopy()` はハンドラブロックのラベルも含めて整合的に張り替えた、再利用可能な `BuiltMethod` のクローンを返します。ビルダーはスレッドセーフではなく、スタック検証も行いません。オペランドスタックの辻褄は呼び出し側の責任で、誤りは ASM の検証器・フレーム計算で初めて露見します。

Kotlin では同じビルダーに対する薄い `buildMethod { … }` receiver DSL を利用でき、メンテナンス箇所は 1 つで済みます（`tryCatch` を使わない場合は `.instructions()` を取り出せます）:

```kotlin
buildMethod {
  loadThis()
  fieldInsn(GETFIELD, "com/example/Counter", "value", "I")
  pushInt(1); insn(IADD)
  insn(IRETURN)
}.applyTo(methodNode)
```

既存のメソッド本体を（末尾追加ではなく）**編集**する場合は、`com.peco2282.obfaryn.bytecode.asm.InstructionEditor` が変換で繰り返す 2 つのイディオムを名前付きで提供します。`snapshot(method)` は現在の命令をリストに複製し、挿入した命令を再訪せずに走査しながら置換・削除できるようにします。`replace(method, target, …)` / `prepend(method, …)` / `remove(method, target)` は新しい列を差し込みます。`replace` に `BuiltMethod` を渡すと（`BuiltMethod.insertBefore` 経由で）その `tryCatch` のハンドラテーブルも一緒に運ばれます——`built.instructions()` を中間に手で差し込むと落ちてしまう部分です。ビルダー同様、エディタは命令を移動するだけで、フレームや `maxStack`/`maxLocals` の再計算は行いません。

## 正規表現除外と制御フロー

CLI は繰り返し可能な `--exclude-class regex`、`--exclude-resource regex`、`--exclude-renaming regex`、および `--exclude-virtualization regex` を受け付けます。正規表現は元の JVM 内部クラス名（`com/example/Type`）、リソースパス、または `owner.method(descriptor)` に対する**完全一致**です。不正なパターンは変換処理の開始前に失敗します。

`excludeClasses` は本体変換と名前変更を抑止しますが、名前変更された宣言への参照は引き続き更新されます。`excludeRenaming` は名前変更のみを抑止します。`excludeResources` はリソース変換を抑止しますが、不要になった古い JAR 署名は削除されます。そのため、除外されたエントリであってもバイト単位で同一であることは保証されません。Gradle DSL では、これら 3 つを `exclude { classes = [...]; resources = [...]; renaming = [...] }` ブロックでもグループ化できます（フラットプロパティと同じ値を共有）。

`--target-package hidden --flatten-packages` は、メタデータを安全に書き換えられる Kotlin クラスを含め、名前変更の対象となったクラスを共通パッケージへ集約します。Kotlin の入れ子クラスと inner クラスも外側のクラスとの関係を維持して短い名前に変更します。companion object 名は Kotlin リフレクションのため保持します。両方の設定を同時に指定する必要があり、keep ルールも引き続き適用されます。Obfaryn は保護された構造、パッケージプライベートアクセス、未解決の同一パッケージ内参照、または相対リソース取得を持つパッケージを保守的に保護し、警告を出力します。設定ファイル内に埋め込まれた任意のクラス名を書き換えるものではありません。

`--control-flow` は適用可能なメソッドをキー付き switch ディスパッチへ変換します。遷移先は現在の状態から辺ごとの XOR または加算で求め、変換したブロック内の数値もその状態を使って復元します。数値の復元と制御フロー解析を関連付けますが、記号実行による復元を防ぐものではありません。適用できないメソッドは設定された数値変換方式を維持します。追加の整数演算により実行負荷が増える場合があります。コンストラクタ、クラス初期化子、および大きなメソッドは対象外です。制御フローおよび仮想化を適用するとフレームの再計算が自動でトリガーされるため、クラスパスに外部依存関係が必要になる場合があります。

既存の `tableswitch`・`lookupswitch` 分岐（Kotlin の `when` など）も平坦化に組み込めます。スタックに値が残る境界やローカルスロットの型再利用で平坦化できないメソッドには、基本ブロックを再配置し、直接の JVM 分岐で接続する軽量変換を適用します。この代替変換はインタープリタ、ボックス化、ヘルパー呼び出し、状態ディスパッチを追加しません。例外処理の保護範囲はブロック境界で分割して維持します。コンストラクタと大きすぎるメソッドは引き続き除外し、アノテーションとクラス除外設定も維持します。

速度を重視する通常コードには `--lightweight-control-flow`（Gradle/core: `lightweightControlFlow = true`）を指定してください。強化保護でも状態ディスパッチより優先し、条件式やスタック上の値の受け渡しを変えずに、直接分岐によるブロック再配置だけを行います。ただし追加ジャンプや配置変更は JIT・実行速度に影響し得るため、難読化前と同等の速度も、デコンパイラの失敗も保証しません。最新のデコンパイラでは構造を復元される場合があります。実負荷で測定してください。この設定は別途選択した VM 化・文字列暗号化・数値難読化を無効化しません。`@HotPath` によるメソッド本体変換の除外は維持します。

## VM を使わない呼び出しの間接化

CLI の `--call-indirection`、Gradle/core の `callIndirection = true` で、対象の static・virtual・interface 呼び出しを `invokedynamic` に変換できます。呼び出し先のクラス名・メソッド名・ディスクリプタは、名前変更後に呼び出し箇所ごとの鍵で符号化します。生成した Java 8 対応ヘルパーが元の呼び出し元の lookup で解決し、`ConstantCallSite` に固定します。復号と検索はリンク時に実施し、通常の呼び出しごとには行いません。JVM による最適化が可能ですが、初回リンクと実行時のコストがなくなる保証はありません。鍵と解決済みハンドルは解析可能であり、暗号学的な保護境界ではありません。

この機能は `applicationPackages` または起点から得られるアプリケーション範囲を必須とし、fat JAR の依存ライブラリ本体には適用しません。コンストラクタ・クラス初期化子・synthetic メソッド・special 呼び出し・配列所有者・シグネチャ多態呼び出し・一部の呼び出し元依存 API は除外します。既存のラムダや文字列連結の bootstrap は維持します。`@HotPath`、`@NoObfuscation`、`@RenameOnly` とクラス除外を尊重します。生成物は JDK のみで動作し、別配布の Obfaryn ランタイムは不要です。カスタムパイプラインでは、名前変更と再配置をすべて終えた後に適用してください。文字列・メソッドサイズ・定数プールが class ファイルの上限を超える場合は、一部を直接呼び出しのまま残します。

Paper の fat JAR では、次のように VM を使わず設定できます。

```kotlin
obfaryn {
  platform = "paper"
  applicationPackages += "com.example.plugin"
  protection = "strong"
  lightweightControlFlow = true
  callIndirection = true
  flattenPackages = true
  targetPackage = "com.example.plugin"
}
```

`@Virtualize` や明示的な選択がなければ、この設定による VM 化はありません。高頻度な処理には `@HotPath` を指定してください。実行コストを増やして制御フローを強めたい場合は `lightweightControlFlow = false` にすると、strong によって対応可能なメソッドへ状態ディスパッチを適用します。`transformers { ... }` はリストを作る関数であり、`obfaryn { ... }` 内に置くだけでは Gradle のパイプラインに登録されません。有効な変換の差し替えには `pipeline { replace("control-flow", ControlFlowTransformer(Random(42))) }` を使い、新しい ID の変換には `add` を使ってください。CLI・JSON レポート・Gradle ログで `indirectedCalls`、`rearrangedMethods`、`dispatchedMethods` などの変換量を確認できます。

ブロック再配置は `try/catch/finally` を含むメソッドにも対応します。保護範囲をブロック境界で分割し、例外ハンドラの優先順位を維持します。コンストラクタと大きすぎるメソッドは引き続き除外します。

既存の `@Virtualize` も無効にして比較する場合は、CLI で `--exclude-virtualization ".*"` を指定します。Gradle ではビルドスクリプトの先頭に `@file:OptIn(com.peco2282.obfaryn.gradle.VirtualizeOptIn::class)` を置き、`virtualize { excludeMethods = listOf(".*") }` を指定します。この除外を外せば、アノテーションに基づく VM 化に戻ります。

Paper は `tick` / `onTick` のような任意の名前から高頻度処理を推測しません。イベントのアノテーションや実際のスケジューラ・ライフサイクルの契約に基づく VM 化除外のみを提供します。アプリ固有の性能方針はアノテーションか設定で指定し、core の変換は Paper 固有の名前判定を持ちません。

## 強化保護

Gradle ではアプリケーション範囲の強化保護を次の設定で有効にできます。

```kotlin
obfaryn {
  protection = "strong"
  applicationPackages += "com.example.plugin"
  platform = "paper" // ビルドツールのクラスパスに Paper provider が必要
}
```

CLI では `obfaryn input.jar --protection strong --application-package com.example.plugin --classpath dependency.jar`、core API では `protectionLevel = ProtectionLevel.STRONG` を使用します。既定値は従来の `standard` です。

strong は制御フロー変換、ASM 出力検証、フレーム再計算を有効にします。VM 化の対象は自動で増やしません。`@Virtualize` で明示的に選択します。既存のメソッドパターン指定も引き続き利用できます。アプリケーションルートの明示指定、またはプラットフォーム・マニフェストの起点からの検出が必要です。ルート外の同梱クラスは本体変換と名前変更から除外し、変更されたアプリケーション型への参照は更新します。リテラル変換と Kotlin Metadata の設定は引き続き指定できます。パッケージの flatten は独立した設定です。

strong は出力 JAR の隣に `<出力名>.virtualization.json` を生成します。`virtualizationReport` による出力先指定も可能です。明示指定には設定した選択モードを適用し、`strict` では未対応なら失敗します。VM 化されるメソッドがゼロでも成功します。`@HotPath`、`@NoVirtualize` とユーザー指定の除外も利用できます。

Paper の性能除外はメソッドパターンによる選択に適用します。明示的な `@Virtualize` は Paper の性能除外を上書きします。パターン選択で性能除外を解除する場合は、Gradle で `platformOptions["virtualization-protect-hot-paths"] = "false"`、CLI で `--platform-option virtualization-protect-hot-paths=false` を指定できます。Paper による起動・イベント・スケジューラ・その呼び出し先の自動除外を解除し、起点名とプラグイン記述ファイルの保護は維持します。ユーザー指定の除外とソースの `@HotPath` は引き続き適用されます。tick の実行コストが増える可能性があるため、配備前に実際の負荷で計測してください。

コンストラクタ、モニタなどの未対応部分は読み取れる状態で残る場合があります。重要メソッドごとにレポートを確認してください。VM 化には実行時間とメモリのコストがあるため、実際のサーバー負荷で検証してください。JVM の検証成功やデコンパイル失敗だけでは、動作の同一性や解析への耐性を証明できません。元名を含むマッピング・解析レポートを公開 JAR と一緒に配布しないでください。

JDK 21 用の検証補助ツールも用意しています。

- `java -Xverify:all scripts/VerifyClasses.java output.jar dependencies.txt com.example.plugin` はクラスを初期化せず読み込み、宣言メンバーを検証します。`dependencies.txt` には依存 JAR・ディレクトリを1行1件で記載します。再配置した場合は移動先パッケージを指定してください。プラグインの起動・ゲーム動作を実行するものではありません。
- `java -cp "obfaryn-cli/build/install/obfaryn/lib/*" scripts/RemapTestClasses.java output.mapping.txt original-test-classes remapped-test-classes` はコンパイル済みテストの参照名をマッピングに合わせて更新します。元 JAR に対する元テストと、出力 JAR に対する更新済みテストを、必要な実行時依存とともに実行して比較できます。シンボル参照以外のアサーションと本体は保持します。文字列によるリフレクションは別途対応が必要です。

`java -Xmx512m -cp "obfaryn-cli/build/install/obfaryn/lib/*" scripts/BenchmarkStringLiterals.java` は生成した Java 8 クラスで、従来の XOR 復号・状態更新型の復号・キャッシュ済み状態更新型の文字列取得を比較します。先に `:obfaryn-cli:installDist` をビルドし、JDK 21 で実行してください。ウォーム状態での取得時間とスレッドの割り当て量を出力します。起動・初回取得・変換パイプライン全体・アプリケーションの性能は測定しません。

## メソッドの仮想化（VM化）

VM 化は密な switch・疎な switch、クラスリテラル、型別の catch、finally にも対応します。

対象クラスまたはメソッドには `@Virtualize` アノテーションを使用することを推奨します。正規表現パターンによる選択は実験的機能であり、Gradle Kotlin DSL では `@file:OptIn(VirtualizeOptIn::class)` が必要です:

```kotlin
@file:OptIn(com.peco2282.obfaryn.gradle.VirtualizeOptIn::class)

obfaryn {
  virtualize {
    methods = listOf("com/example/logic/Calc\\.compute\\(I\\)I")
    excludeMethods = listOf("com/example/logic/Calc\\.tick\\(.*")
    runtimeGroupSize = 8
    mode = "strict" // strict または eligible
    analyzeOnly = false
    report = "build/reports/obfaryn/virtualization.json"
  }
}
```

CLI の対応オプションは `--virtualize-method regex`、`--exclude-virtualization regex`、`--virtualization-runtime-group-size N`、`--virtualization-mode strict|eligible`、`--virtualization-analyze-only`、および `--virtualization-report path` です。明示的な除外が優先されます。`strict` モードは選択されたメソッドに対象外のものが含まれていた場合、変換前に処理を中断して失敗します。`eligible` モードは非対応メソッドを JVM バイトコードのまま残し、警告を出力します。解析専用（analyze-only）モードでは JAR、マッピング、ランタイム、ブリッジは生成されません。

「この中核メソッドは必ず仮想化されていること」をビルド時の契約にするには、`--require-virtualized regex`（繰り返し可。Gradle では `virtualize { requireMethods = listOf("...") }`）を追加します。各正規表現は元の `owner.method(descriptor)` 識別子に対して照合され、選択済みかつ適格（eligible）なメソッドに 1 つ以上一致しなければビルドが失敗します。これは、セレクタのパターンがリネーム／削除された、`@Virtualize` が消えた、あるいはメソッドがビルド時に非適格になった等で中核メソッドが黙って仮想化対象から外れる事故を防ぎます。`--virtualization-mode strict` 単体ではこれを検出できません（他に選択済みメソッドが 1 つでもあれば strict は通ってしまう）。未指定時は何も変わりません。

クラスやメソッドに付けた `@Virtualize` は、*ラムダ内に書いたロジック*までは届きません。コンパイラは各ラムダを別の synthetic 本体へ落とすため、名前付きメソッドへ手抽出しない限りそのコードは平文のまま出荷されます。`--virtualize-follow-lambdas`（Gradle では `virtualization { followLambdas = true }`、設定では `virtualizeFollowLambdas`）はこれを塞ぎます。選択済みメソッド内で生成されたラムダ／SAM 変換の synthetic 本体も仮想化します。対象は元の識別子に対するオーナー解析で特定し（`invokedynamic` ラムダの `LambdaMetafactory` 実装ハンドルと、`object : Runnable` のような `EnclosingMethod` 付き synthetic クラス）、推移的に追従するためリネーム後も選択が保たれます。ラムダは、囲みメソッドが選択されていない場合（＝囲みメソッドの `@HotPath`/`@NoVirtualize` が伝播）、ユーザー除外に一致する場合、または本体が `Obfaryn.noVirtualize()` を呼ぶ場合に対象外になります。後者は、インタプリタを通したくない特定のホットなラムダ 1 つのための個別 opt-out です。このマーカーは no-op で出力から除去されるため、何も参照が残りません（ラムダ式に `@NoVirtualize` は付けられないので、opt-out は呼び出しの形を取ります）。仮想化が有効であることが前提で、既定は無効です。

文字列暗号化の実行時復号器自体は素のバイトコードです。`--virtualize-decoders`（Gradle では `virtualization { decoders = true }`、設定では `virtualizeDecoders`）は、その注入された復号器自体を仮想化します——v1 はクラス単位の文字列復号器が対象——ので、素の可逆な復号ルーチンが出力バイトコードに残らなくなり、出荷復号器を lift/エミュレートして値を復元するツールは VM プログラムに当たります。できないことも明記します：組み込みの OSS codec 単体では静的復元を阻止しません。復号アルゴリズムは公開で、サイト単位の鍵は呼び出し側に残るため、ソースを知る攻撃者は decode を再実装できます（静的復元の再現でも、このフラグの有無にかかわらず同じ文字列が復元されます）。真価は非公開 codec（出荷復号器がそのアルゴリズムの唯一の実装になる）＋鍵/tweak 秘匿との併用で出ます。組み込みの文字列暗号は依然「低努力攻撃者のふるい落とし」であって暗号学的秘匿ではありません。復号器の注入後・リネーム前の後段パスとして eligible モードで実行します（エンコードできない復号器は素のバイトコードのまま）。各復号器は既にサイト単位でキャッシュするため、VM 解釈は各文字列リテラルの初回アクセスのみで、定常コストは変わりません。文字列暗号化が前提で、既定は無効です。

`@HotPath` はレイテンシに敏感な高頻度メソッドを仮想化から除外します。`@NoVirtualize` はクラスまたはメソッドを仮想化からのみ除外し、文字列暗号化・数値難読化・制御フローなどその他の本体変換は引き続き適用します。メソッドの `@Virtualize` はクラスの `@NoVirtualize` を、メソッドの `@NoVirtualize` はクラスの `@Virtualize` を上書きします。`@KeepName` は名前のみを保持します。`@RenameOnly` は名前変更を許可しますが本体変換を抑止します。`@NoObfuscation` は名前変更と本体変換の両方を抑止します。これらはバイナリ保持アノテーションであり、実行時依存関係は不要です。メソッドのアノテーションはクラスレベルの `@HotPath`、`@RenameOnly`、`@NoVirtualize`、または `@Virtualize` を上書きできますが、クラスレベルの `@NoObfuscation` は最終決定となります。同一宣言に対して矛盾するアノテーション（`@Virtualize` と `@NoVirtualize` の併用を含む）が指定された場合は検証でエラーとなります。

これらのポリシーアノテーションはビルド時専用のため、**既定で出力から除去されます**。実行時リフレクションには出ませんが、残すと `javap`/デコンパイラにどのメソッドを保護したかが読み取られてしまうためです。残す場合は `--keep-obfuscation-annotations`（Gradle `keepObfuscationAnnotations = true`）、個別に保持／除去する場合は `--keep-annotation`／`--strip-annotation`（Gradle `keepAnnotations`／`stripAnnotations`）を使います。keep 指定はすべての strip 指定に優先します。Gradle DSL では `annotations { keepObfaryn = true; keep = [...]; strip = [...] }` ブロックでもグループ化できます（同じ値を共有）。

繰り返し付けるアノテーションの束はバンドル化できます。自前の `annotation class` に `@ObfuscationBundle` と、束ねたいポリシーアノテーションを一緒に付けておくと、その1アノテーションで束全体を適用できます:

```kotlin
@ObfuscationBundle
@Protection(stringEncryption = ProtectionMode.ENABLED, callIndirection = ProtectionMode.ENABLED)
@HotPath
annotation class SecureHot

@SecureHot fun compute() { /* @Protection(...) @HotPath を書いたのと同じに解決される */ }
```

バンドル宣言は入力またはクラスパス上にあり、バイトコードに保持（`BINARY`/`RUNTIME`）されている必要があります。展開は opt-in（`@ObfuscationBundle` が付いたものだけ展開）で、固定引数値を運び、ネストしたバンドルへ再帰し、宣言に直接書いたアノテーションがバンドル由来の同種に優先します。バンドルは既存パスが理解するアノテーションを束ねるだけで、新しい変換挙動は生みません。

composite はユーザー定義の通常アノテーションなので、既定ではその付与自体が出力に残ります（Obfaryn 自身のポリシーアノテーションと違う点）。`@ObfuscationBundle(strip = true)` を宣言すると、展開と解決がアノテーションを読み終えたあとに、**そのバンドルが各ノードへ展開したもの（composite の付与自身＋展開で足された注釈）を出力から削除**し、どのメンバーを対象としたかの痕跡を残しません。ノードに直接書いたアノテーションは影響を受けません。削除は descriptor 単位で出力全体に効くため、`strip = true` のバンドルが運ぶ非 Obfaryn アノテーションは出力中のどこでも削除されます。別の箇所で残したい型は `--keep-annotation` で保持してください（keep 指定はバンドルの strip に優先します）。既定の `strip = false` では composite はそのまま残ります。

```kotlin
@HotPath
fun monitorEntities() { /* 頻繁に呼び出されるメソッド: JVM バイトコードのまま維持 */ }

@Virtualize
fun determineMatchResult(): Int = 1 // 呼び出し頻度が低く重要なメソッドを選択

@RenameOnly
fun updateProjectilePositions() { /* 本体の変換を行わずに名前のみ変更 */ }

@NoObfuscation
fun externallyReferencedEntryPoint() { /* 名前と本体の両方を維持 */ }
```

Paper プラットフォームはライフサイクルコールバック、`@EventHandler`、`Runnable`/`BukkitRunnable.run()V`、およびそれらから呼び出される JAR 内メソッドを自動的に除外します。解析レポート（スキーマバージョン 2）にはポリシーによる除外と理由が記載されます。その他の高頻度メソッドには `@HotPath` または明示的な除外パターンを使用してください。

コンパイラはサポート対象のバイトコードを型付きブロックベースの独自 IR に変換します。IR ベリファイアがローカル変数、分岐、スタック境界、値の種類、合流点を検証します。出力 JAR には専用のインタープリターと、選択されたフィールド、メソッド呼び出し、キャスト、配列、コンストラクタ操作用の整数 ID ブリッジが含まれます。実行時に Obfaryn 自体は不要です。サポートされる値には int 相当のプリミティブ、参照型、float、long、double、void 戻り値が含まれます。配列、分岐、ループ、throw、および特定のメソッド呼び出しがサポートされます。メソッド本体内のコンストラクタ、クラス初期化子、モニター、任意の未初期化オブジェクト、レガシーサブルーチンは仮想化されません。安全基準を満たす直線的な `NEW → DUP → 引数評価 → invokespecial <init>` コンストラクタ呼び出しのみがブリッジ化されます。

IR は JVM のローカルインデックスを保持し、long と double はインデックスを 2 つ進めます。float と double の値は raw ビット表現で保持されるため、負のゼロ（`-0.0`）や NaN もブリッジへそのまま伝達されます。復号済みプログラムは遅延キャッシュされ、スレッドごとに小さな実行フレームが再利用されます。ブロックの並べ替え、フォールスルーの明示化、条件反転、および特定の定数演算の融合が適用される場合があります。現在の演算融合は任意のハンドラー自動生成ではなく、定数との加算および乗算を対象としています。

`runtimeGroupSize` は正の整数で、既定値は 8 です。アクセス権を維持するため、グループは元のパッケージ内に留まります。値 1 はメソッドごとに独立したランタイムを生成するため分離強度は高まりますが、クラス数やメモリ使用量が増加します。16〜32 はオーバーヘッドを抑える設定です。シードが指定されている場合、同一の入力、設定、シード、ツールバージョンに対して再現性のある出力が生成されます。ランタイムコードと鍵は解析可能であり、仮想化は暗号学的な秘匿性を保証するものではありません。

VM化したメソッドはJITコンパイル済みバイトコードではなくインタプリタ経由で実行されるため、呼び出しコストは明確に増加します。これは欠陥ではなく、想定されたトレードオフです。ローカルでの合成測定(同一JVM内で、分岐・ループ・配列アクセス・ネストした呼び出し・型付き例外ハンドラを含む同一ロジックのVM化版/非VM化版を交互に50万回ウォームアップ→交互に50万回計測)では、**中央値(p50)で約60倍の遅延増加**、テイル(p99)は60〜100倍で実行ごとのばらつきが大きいという結果でした。これは個別のメソッドに対する保証ではなく、似た形状のメソッドに対する桁感覚として扱ってください。実際のオーバーヘッドはメソッド自体の形状(ループが多いほど1呼び出しあたりの解釈命令数が増える)とホストJVM/JITに依存します。そのため、`@Virtualize`はメソッド単位で明示的に有効化し、`@HotPath`で遅延に敏感なメソッドを除外できる設計になっています。頻繁に呼ばれるホットパスではなく、頻度が低く機密性の高いロジックをVM化してください。

各ランタイムグループは命令 ID、ワード幅、スロット配置、ヘッダー/マスク位置、分岐テーブル形式、エンコード鍵を変化させます。未使用のワードはランダム化され、以降の復号状態に寄与します。ブリッジは元の呼び出し元クラス内の synthetic static メソッドとして配置され、通常の JVM アクセス命令を使用するため、後続の名前変更に追従します。ランタイムは Java テンプレートから特殊化されるため、解析によってメソッドとプログラムの対応関係を復元可能です。

出力 JAR を生成せずに仮想化の適格性を確認する場合:

```shell
obfaryn input.jar --virtualize-method 'com/example/.*' --virtualization-analyze-only --virtualization-report virtualization.json
```

レポートには元のシンボルが含まれるため、公開配布物ではなくビルド情報として扱ってください。

JSON レポートにはスキーマバージョン 2、解析対象/選択/適格/拒否の各件数、ポリシー除外、命令位置付きのメソッド別理由、opcode および参照サマリー、推定 VM 命令数、ブリッジ数が含まれます。解析専用でない実際の変換を行った場合は、選択・適格だがエンコード後に変換を適用できなかったメソッドを示す `skipped` 配列と `skippedCount` も含まれます（現在は `OVERSIZE_PROGRAM` のみ＝エンコード済み VM プログラムが定数プール文字列上限を超えたメソッド。`eligible` モードでは元のバイトコードのまま残ります）。これにより、レポートは変換前の適格性だけでなく実際に VM 化された結果を反映します。ラベル、フレーム、行番号ノードは命令数から除外されます。選択にマッチするメソッドが存在しない場合と、選択された中に適格なメソッドが存在しない場合は区別して報告されます。

## オフライン JAR 整合性検証

整合性保護を有効にするには、**両方**の RSA 鍵を指定します:

```shell
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out private.pem
openssl pkey -in private.pem -pubout -out public.pem
obfaryn input.jar -o output.jar --integrity-private-key private.pem --integrity-public-key public.pem
```

Gradle 拡張機能および core 設定では `integrityPrivateKey` と `integrityPublicKey` を使用します。秘密鍵は非暗号化 PKCS#8 PEM/DER、公開鍵は X.509 SubjectPublicKeyInfo PEM/DER 形式である必要があり、RSA 鍵は 2048 ビット以上である必要があります。鍵が一致しない場合は出力前に失敗します。秘密鍵はソース管理や配布 JAR に含めないでください。Gradle DSL では、整合性と鍵素材のノブを `integrity { privateKey = "..."; publicKey = "..."; keyBinding = "key"; chainedKeys = "linear"; splitKeyMaterial = true }` ブロックにまとめられます（フラットの `integrityPrivateKey`／`integrityPublicKey`／`integrityKeyBinding`／`chainedKeys`／`splitKeyMaterial` と同じ値を共有）。

Obfaryn は最終的な JAR エントリのパスと内容の SHA-256 リストに対して SHA256withRSA で署名し、公開鍵のみを埋め込みます。検証は最初に対象となるクラスの初期化時に実行され、改ざん、欠落、追加、または重複したファイルが存在する場合に `SecurityException` をスローします。整合性メタデータエントリ自体はハッシュリストから除外されます。ディレクトリエンティティ、圧縮方式、タイムスタンプは検査されません。署名済みの入力を再処理することはできず、少なくとも 1 つの非除外クラスが必要です。検証にはファイルベースの JAR が必要であり、認証サーバーや Obfaryn ランタイムは不要です。実行中のメモリやファイルの継続的な監視を行うものではありません。ベリファイアと埋め込み公開鍵を差し替えることができる攻撃者は、この検証を回避できます。アンカークラスのコードソースが封印済み JAR に解決できない場合（展開済みのプラグインディレクトリやクラスディレクトリ、`file` 以外のロケーション、あるいはプラグインを実 JAR 以外のパスで読み込む起動経路＝例えばプラグインをサイドロードするサーバー）、`SecurityException` のメッセージはその旨を明示し、「JAR は開けたが封印されていない」ケースと区別します。これにより、検証不能な起動経路を改ざんと取り違えることを防ぎます。ランタイムが実際に読み込むパス上に、封印した実 JAR を配置してください。

Obfaryn の出力後に JAR を再変換する環境では、最終的なデプロイ成果物に署名する必要があります。標準の `jarsigner` も代替手段となりますが、その場合はアプリケーション側で保護対象エントリをすべて読み込み、信頼できる証明書や公開鍵を固定する必要があります（署名単体では未署名エントリの追加をすべて拒否できるわけではありません）。

### 整合性ダイジェストを復号鍵に結合する

既定の整合性検証は独立した検証子です。攻撃者が `verify` 呼び出し 1 個を NOP 化すれば検証は無効化され、残りの難読化はそのまま解けます。`--integrity-key-binding key`（Gradle/core の `integrityKeyBinding = "key"`）は、ダイジェストを文字列暗号化の鍵に結合します。Obfaryn はアーカイブ全体のビルドダイジェスト `D_build`（整合性メタデータと鍵材料キャリアを除く全エントリ）を算出し、既存のビルド毎キーミキサー経由で実効鍵に織り込みます。実行時の `keySeed()` が同じダイジェストを実行中の JAR から再計算します。この項は除去不能です。格納鍵は `trueKey ^ secret`、キャリアは `secret ^ D_build` を保持するため、`keySeed()` の項を削除したり、ダイジェスト対象のいずれかを改竄すると鍵が狂って文字列が壊れます（単に消せる検査ではありません）。`key` は整合性鍵とファイルベースの封印済み JAR（検証と同じ起動経路要件）を必要とし、dry-run ではバイパスされます。`off`（既定）と `detect` は本オプションなしのビルドとバイト等価です。これは 1 つの復号サイトを単独で逆算するコスト（アーカイブ全体のダイジェスト再計算が必要になる）を上げますが、秘匿性や耐改竄の保証ではなく、ダイジェストを再導出できる攻撃者は依然として鍵を復元できます。独自レシピは `KeySeedSource` 拡張点で独自の結合を差し込めます。数値難読化はランタイム鍵を持たないインライン算術のため、結合対象外です。

### 復号鍵を実行順に連鎖する

`--chained-keys linear`（Gradle/core の `chainedKeys = "linear"`）は、文字列復号鍵を実行順に結合し、通常の制御フローから持ち出した復号（1 サイトを別プログラムにコピーする、デコーダを headless で呼ぶ等）が誤った鍵を得るようにします。メソッド内で 2 つ以上の復号サイトが並ぶ直線（straight-line）区間ごとに、隠し `long` アキュムレータを通します。各サイトの鍵はその区間のビルド時アキュムレータ値で畳み込んで格納し、呼び出し地点で実行時アキュムレータを XOR で戻すため、順番どおりの実行では両者が打ち消し合って従来どおり復号され、誤ったアキュムレータで到達したサイトは鍵が壊れます。`off`（既定）は本オプションなしのビルドとバイト等価です。OSS のアキュムレータはビルド毎定数のみを混ぜるため解析者が定数畳み込みで除去できます（＝実行順の土台）。`KeyChainMixer` 拡張点により、有料ティアの実装が実際の復号結果をアキュムレータへ織り込み、後続サイトの鍵を先行サイトを順に復号せずには復元できないようにできます。これは 1 つの復号を文脈から持ち出すコストを上げますが、秘匿性ではなく、全プログラム正規化で除去可能です。直線区間の `linear` モードのみ実装済みで、ブロック横断の `dominator` モードは予約です。鍵結合と同様、数値難読化はランタイム鍵を持たないため連鎖対象外です。

### 鍵材料をシャードに分散する

`--split-key-material`（Gradle/core の `splitKeyMaterial = true`）は、`AssemblyContext.keyShards` 経由で `KeyShardWriter` を公開します。これは出荷される復号鍵リソースを複数の XOR シャードに分散し（＝持ち出すべき単一の鍵リソースが存在しなくなる）、さらに実装（プロバイダ）コーデックが再結合後の鍵を実行時コンテキスト項（起動時に注入される値・整合性ダイジェスト・デバッガ検知結果など）に束縛できるようにします。これにより、通常の制御フローから持ち出した復号や headless 実行は誤った鍵を得ます。`false`（既定）はバイト等価です。標準パイプライン自体は鍵リソースを出荷しないため、標準ビルド単体では効果はなく、有料ティアの `pro:hardened-*`（文字列・数値・呼び出し保護）などの実装コーデック向けの接続点です。XOR 再結合は解析者が辿れる純粋関数（＝弱い土台）で、強度はプロバイダの実行時コンテキスト束縛に由来します。鍵の持ち出しコストを上げますが、それ自体は秘匿性ではありません。

## 安全性と現在の制限

- 保持する Kotlin メタデータは対応形式に限り書き換え、非対応のメタデータは出力前に拒否します。リフレクションやメタデータに依存するフレームワークは対象ランタイムでテストしてください。
- リフレクション保護は対象クラスを解析して限定し、同名メンバーを一括保持しません。対象を特定できない場合は警告し、明示的な keep ルールが必要です。設定ファイル内の名前にも明示的な keep ルールが必要になる場合があります。Paper/マニフェストのエントリポイントおよび ServiceLoader 名には組み込みの保護が適用されます。
- ワイヤ上のキーをフィールド名で対応付けるリフレクティブなシリアライザ（Gson・Jackson など）——リテラルのフィールド名ではなく、クラスの宣言フィールドを列挙して対応付ける方式——は自動検出できません。バイトコード上に手掛かりとなる名前トークンが無いためです。リネーム後、明示的なワイヤ名アノテーションの無いシリアライズ対象フィールドはキーと一致しなくなり、エラーにならず型の既定値（`0`/`null`/空）として読み戻されます。シリアライズ対象のモデルフィールドには明示的なワイヤ名アノテーション（`@SerializedName`・`@JsonProperty`）を付けるか、モデルのメンバーを覆う `--keep` を指定してください。キーが既にそうしたアノテーション由来のフィールドは、キーがフィールド名ではなくアノテーション値にあるため影響を受けません。Kotlin メタデータや `kotlinx.serialization` と同様、シリアライザ依存のモデルは対象ランタイムで検証してください。
- `kotlinx.serialization` は、呼び出し箇所で具体型が名指しされない場合、`@Serializable` クラスが生成する `Companion`/`$serializer` の構造を通じて**リフレクションで**シリアライザを解決します。広く使われる Ktor の `ContentNegotiation` 経路（`call.respond(value)`・`call.receive<T>()`）や `Json.encodeToString(value)` はいずれもこの経路を通ります。そのためモデルをリネームすると、Kotlin メタデータの書き換えを行っていても実行時に解決が失敗します（`Serializer for class '…' is not found`）。解決がメタデータだけでなくリネームに弱いシリアライザ構造に依存しているためで、これは `kotlinx.serialization` が ProGuard/R8 用の keep ルールを同梱しているのと同じ理由です。シリアライズ対象のモデルを keep する（`--keep 'com.example.model.**'`）か、呼び出し箇所でシリアライザを明示的に解決する（`Json.encodeToString(Thing.serializer(), value)`。リフレクション経路を避けられます）ようにしてください。`scripts/verify-ktor-runtime.py` は実際の Ktor/Netty サーバでこのパターンを動かし、モデルを keep した場合に OSS strong レシピと Pro プロバイダ（`encrypt-classes` 両モード）で維持されることを確認します。
- **メソッドのパラメータ名**をリフレクションで読むフレームワークは、`MethodParameters` バイトコード属性に依存します。この属性は既定で除去されます（`metadata { stripMethodParameters = true }`）。代表例は Spring MVC です。明示名を伴わない `@PathVariable`/`@RequestParam`/`@RequestHeader` や、コンストラクタでバインドする `@ConfigurationProperties` は、この属性からバインド名を推論します。除去後はバインド名が得られず、リクエストが失敗します（`Name for argument … not specified, and parameter name information not available via reflection`）。`--keep-method-parameters`（Gradle `metadata { stripMethodParameters = false }`）で属性を保持するか、各バインドに明示的な名前を付けてください（`@PathVariable("msg")`）。`scripts/verify-springboot-web-runtime.py` は組込 Tomcat の実際の `@RestController` REST アプリ（リクエストマッピング、パス/ボディパラメータ、Jackson の HTTP 変換）を動かし、属性を保持した場合に OSS strong レシピと Pro プロバイダで維持されることを確認します。
- JPQL/HQL など**エンティティ名やプロパティ名を文字列で指定するクエリ**（`from Customer where name = :n`）は、バイトコード上の文字列リテラルです。文字列暗号化は実行時に元のテキストへ復号するため、クエリが名指しするエンティティクラス（JPQL は既定でその単純クラス名を使います）とプロパティ名を keep した場合にのみ解決します。フィールドがリネームされた `@Entity` は Hibernate 自身のマッピングと生成 DDL の範囲では整合します（リフレクションによる状態アクセスとカラム名は残ったフィールド名に従います）が、JPQL 文字列は依然として元の名前を参照します。エンティティのパッケージを keep するか、名前文字列ではなく JPA Criteria/メタモデル API でクエリを組み立ててください。`scripts/verify-jpa-hibernate-runtime.py` は Hibernate ORM を H2 に対して動かし（スキーマ生成、persist、主キー検索、JPQL のエンティティ+プロパティクエリ）、エンティティを keep した場合に OSS strong レシピと Pro プロバイダ（`encrypt-classes` 両モード）で維持されることを確認します。
- マルチリリース JAR のバージョン付きクラスは、名前変更対象のアプリケーションパッケージへの参照がないと Obfaryn が判断できる場合にのみ保持されます。それ以外の場合は処理が失敗します。
- VM サポートは特定のバイトコードパターンを対象としており、すべての JVM 命令を網羅しているわけではありません。VM の強化とパフォーマンスバジェットは今後の課題です。耐性は見かけの複雑さから主張しません。強度候補機能はリリース前に、実測の実行時/サイズコストに対する復元コストで評価され、各評価の正直な限界が記録されます。[保護強度の評価](docs/strength-evaluation.ja.md)を参照してください。
- 整合性保護は署名されたマニフェストに従って変更を検出します。自己完結型の JAR 単体で改変やリバースエンジニアリングを完全に不可能にすることはできません。
- 入力に`module-info.class`がある場合、`--flatten-packages`使用時にその`exports`/`opens`/隠しパッケージ(concealed package)は実際にアプリケーションクラスが移動した先に追従して書き換えられます。`uses`・`provides`・モジュールのmainクラスは、flatten-packagesの有無に関わらず、既に改名後のクラスに追従しています。`requires`ディレクティブとモジュール自身の宣言名は意図的に書き換えません。最小の名前付きモジュールのケースについては、obfuscate後のモジュールをmodule path上で実際に実行する回帰テストを用意しています（書き換え後の`provides`/`uses`/`exports`が整合していなければ`ServiceLoader`のプロバイダがロードできないため、これで一括検証できます）。ただし、より広範なmodule pathのシナリオは別途検証していません。

### 組み込みパイプラインのカスタマイズ

```kotlin
val obfuscator = Obfuscator(
  config = ObfuscationConfig.lightweight().copy(seed = 42),
  configurePipeline = {
    add(MyTransformer())
    // replace("rename", MyRenameTransformer()) // 同じ ID を維持
    // disable("rename")
  },
)
val result = obfuscator.obfuscate(input, output)
println(result.transformerReports)
```

`lightweight()` は文字列および数値の本体変換を無効化し、名前変更とメタデータのクリーンアップを維持します。既存のコンストラクタの既定値は変更されていません。パイプラインの編集は実行ごとに新しい組み込みパスに適用されます。設定で無効化されたオプションに対するパスは生成されません。重複 ID、未知の置換/削除 ID、欠落した `Transformer.requires` 依存関係、および依存関係の循環は、パスの実行前に失敗します。依存関係は数値の `order` より優先され、それ以外は `order`、次いで ID 順で並べ替えられます。カスタムパスは `report()` からメトリクスと警告を返すことができます。組み込みの結果カウンターとマッピング出力は組み込みパスのみを対象としています。カスタムの名前変更パスを導入する場合は、独自にマッピングを提供する必要があります。既存の全リスト指定コンストラクタも引き続き利用可能です。

`@HotPath` は文字列、数値、制御フロー、および仮想化の本体変換を除外します。クラスレベルで指定した場合、定数フィールドの展開も抑止します。メソッドレベルの `@Virtualize` はクラスレベルの `@HotPath` を上書きできます。プラットフォームのコールバック検出は引き続き仮想化のみを除外します。
# 変換の拡張

Gradle DSLから独自パスを登録できます。実行ごとに新しいレジストリへ設定を適用するため、状態を持つTransformerはブロック内で生成してください。

```kotlin
import com.peco2282.obfaryn.api.transformer.*

obfaryn {
  pipeline {
    add(MyTransformer())
    // disable("number-obfuscation")
    // replace("string-encryption", MyStringTransformer()) // 同じIDを使用
  }
}
```

パスの必須依存は`requires`、任意の実行順は`before` / `after`で指定します。任意の対象が未登録なら無視し、循環は実行前にエラーにします。実行可能なパスの優先順位には`order`を使用します。新しいスタックマップフレームが必要な独自パスは`requiresFrameRecomputation = true`を指定し、必要な依存JARを`classpath`へ追加してください。

`context.forEachTransformableMethod { owner, method -> ... }`は、メソッド一覧のスナップショットに対して本体変更ポリシーを確認して走査します。`owner.uniqueMethodName("helper")`は未使用の補助メソッド名を返します。任意のバイトコード変更の検証やランタイム依存の登録は行いません。生成するメソッドには正しい本体とスタック・ローカル変数の上限を設定してください。

数値の検出処理を書き直さずに、複数の生成方式と適用率を組み合わせられます。

```kotlin
import com.peco2282.obfaryn.api.transformer.*
import com.peco2282.obfaryn.transformer.*

obfaryn {
  number {
    strategy = WeightedNumberObfuscationStrategy(listOf(
      WeightedNumberStrategy(DefaultNumberObfuscationStrategy(), 3),
      WeightedNumberStrategy(MyNumberStrategy(), 1),
    ))
    selector = DefaultNumberObfuscationSelector() and NumberObfuscationSelector.probability(0.75)
  }
}
```

例の`MyTransformer`、`MyStringTransformer`、`MyNumberStrategy`は利用者が実装するクラスです。重みは正の整数で指定し、選択された方式が`null`を返すと再試行せずその定数を保持します。float/double専用実装も維持されます。選択には渡された乱数源を使い、シードと設定が同じなら再現できます。方式の種類を増やすだけで解析耐性が保証されるわけではありません。
