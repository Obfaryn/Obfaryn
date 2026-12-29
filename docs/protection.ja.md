# 機能別ポリシー・変換予算・呼び出し先の事前解決

このガイドでは、互いに独立した3種類の制御を扱います。

| 制御 | 目的 |
| --- | --- |
| 機能別policy | 元のmethodごとに、適用してよい変換を決める |
| 構造的な変換予算 | code増加量を制限し、超過したclass/passをまとめてrollbackする |
| 明示的なprelink | targetを実行せず、上限付きのcall siteを準備する |

設定は元のmethod identityを使って解決します。まずbody restrictionが優先され、その後にannotationとmatching ruleが個別機能を調整します。method単位で許可しても、globalに登録されていないpassは有効になりません。

Paper に依存しない JVM 共通の機能です。ルールは名前変更前の `com/example/Physics.step(I)I` に対する完全一致の正規表現で指定します。呼び出し間接化と整数演算変換にはアプリケーション範囲が必要です。VM 化の選択は既存の `@Virtualize` と専用の除外・解析レポートを使います。以下の構造予算は通常の本体変換が対象で、インタープリタの実行時間を制限するものではありません。

## アノテーションと優先順位

```kotlin
import com.peco2282.obfaryn.annotations.*

@Protection(
  controlFlow = FlowProtection.LIGHT,
  callIndirection = ProtectionMode.DISABLED,
  integerArithmetic = ProtectionMode.DISABLED,
)
class Physics {
  @Protection(stringEncryption = ProtectionMode.ENABLED)
  @PerformanceBudget(maxAddedInstructions = 64, maxGrowthPercent = 175)
  fun step(n: Int): Int = n + 17
}
```

`Protection` は `stringEncryption`、`numberObfuscation`、`callIndirection`、`integerArithmetic`、`constantFields` を個別に制御します。各値は `INHERIT`・`ENABLED`・`DISABLED` です。`controlFlow` は `INHERIT`・`NONE`・`LIGHT`・`DISPATCH` から選べます。クラスの設定を引き継ぎ、メソッド側で個々の項目を上書きします。

`ENABLED` は有効なパスへの適用を許可する設定です。グローバルで無効な機能を登録するものではありません。通常メソッドの `constantFields` 指定は、そのメソッド外のフィールド抽出を変更しません。クラス側、またはクラス初期化子への API ルールで制御してください。

優先順位は次のとおりです。

1. クラス除外、および既存の `@NoObfuscation`・`@RenameOnly`・`@HotPath` による本体変換制限
2. メソッドの明示的な `Protection` の項目
3. クラスの明示的な `Protection` の項目
4. API の一致ルール。同じ項目には後の一致ルールを適用
5. 実行全体の既定値

既存の「クラス側の `@HotPath` / `@RenameOnly` に対する、メソッドの明示的な `@Virtualize`」の扱いは維持します。新しい `Protection` だけで既存の制限を回避できません。`@NoVirtualize` は仮想化のみを除外し、その他の本体変換は維持します。メソッドのアノテーションはクラスの判定をどちらの方向にも上書きし、同一宣言での `@Virtualize` と `@NoVirtualize` の併用は検証でエラーとなります。`@KeepName` は名前の保持のみです。core では `tick` / `onTick` のような名前から処理頻度を推測しません。

繰り返し付けるアノテーションの束は、自前の1アノテーションにまとめられます。`annotation class` に `@ObfuscationBundle` と束ねたいポリシーアノテーションを一緒に付けておくと、そのアノテーションを使ったクラス・メソッド・フィールドは、ポリシー解決前に、束の中身を直接書いたのと同じに解決されます。展開は opt-in（`@ObfuscationBundle` が付いた宣言のみ）、宣言は入力またはクラスパスから解決（見つからなければそのまま）、固定引数値を運び、ネストしたバンドルへ循環ガード付きで再帰し、宣言に直接書いたアノテーションがバンドル由来の同種に優先します。自己矛盾するバンドルはバンドル名付きで検証エラーになります。バンドルは既存パスが理解するアノテーションを束ねるだけで、新しい変換は生みません。composite はユーザー定義の通常アノテーションのため既定では出力に残りますが、`@ObfuscationBundle(strip = true)` を宣言すると、展開と解決が読み終えたあとに、そのバンドルが各ノードへ展開したもの（composite の付与自身＋展開で足した注釈）を出力からも削除します（ノードに直接書いたアノテーションは対象外）。削除は descriptor 単位で出力全体に効き、Obfaryn 自身の注釈は既定の strip ポリシーに従い、strip するバンドルが運ぶ非 Obfaryn 型は `keepAnnotations` で明示保持しない限り出力中のどこでも削除されます。

これらのアノテーションはビルド時専用（`BINARY` 保持・実行時リフレクションに不可視）のため、**既定で出力から除去されます** — 残すと `javap`/デコンパイラにどのメソッドが `@Protection(STRONG)`/`@Virtualize` を持つか読み取られてしまうためです。除去は全パス・全ポリシー解決がアノテーションを読み終えた後、書き出し直前に行われ、スタック/フレームは変えません。調整は `keepObfuscationAnnotations`（`com.peco2282.obfaryn.annotations.*` 群をまとめて保持）、`keepAnnotations`（指定型を保持。すべての strip 指定に優先）、`stripAnnotations`（追加で除去する型）で行い、同じ型を keep と strip の両方に挙げると拒否されます。CLI: `--keep-obfuscation-annotations`、`--keep-annotation`、`--strip-annotation`。

ソースを変更できない場合は API を使えます。

```kotlin
import com.peco2282.obfaryn.api.protection.*

obfaryn {
  protectionRules += ProtectionRule(
    methodPattern = "com/example/Physics\\.step\\(I\\)I",
    features = mapOf(BodyFeature.CALLS to false),
    controlFlow = ControlFlowMode.LIGHT,
    budget = TransformationBudget(maxAddedInstructions = 64),
  )
}
```

ルールは改名・再配置後も**元のメソッド識別子**に一致します。ルールの `budget` は実行全体の予算を置き換えます。その後、クラス・メソッドの予算アノテーションで項目ごとに継承・上書きします。アノテーションの `-1` は継承で、それ以外の負値は出力前に拒否します。

## Gradle・CLI からの設定

Gradle の Kotlin/Groovy DSL では、機能ごとに設定をまとめられます。

```kotlin
obfaryn {
  applicationPackages += "com.example"
  protection = "strong"
  controlFlow { mode = "light" }
  calls { enabled = true; prelink = true }
  arithmetic { enabled = true; maxOperationsPerMethod = 4 }
  reports {
    methods = "build/methods.json"
    virtualization = "build/virtualization.json"
  }
  rules {
    method("com/example/Physics\\.step\\(I\\)I") {
      calls = false
      integerArithmetic = false
      controlFlow = "none"
      performance { maxAddedInstructions = 64 }
    }
  }
}
```

`controlFlow.mode` は `inherit`・`none`・`light`・`dispatch` を受け付け、大文字小文字を区別しません。
明示モードは従来の制御フローフラグと `protection = "strong"` より優先します。
`none` はメソッド別指定も含めて制御フローパス全体を無効にします。`inherit` は従来のフラグと
保護レベルから判断します。どのモードも VM 化を自動選択しません。
他のネスト項目は従来のトップレベル設定と同じ値を参照するため、最後の代入が有効です。
`calls.prelink = true` には `calls.enabled = true` が必要です。

ルールの `strings`・`numbers`・`calls`・`integerArithmetic`・`constantFields` は省略または
`null` で継承する Boolean です。`controlFlow` は上記のモードを指定します。
宣言順と先述の優先順位を維持します。ルールの `performance` は実行全体の予算を置き換え、
ブロック内の省略項目は `TransformationBudget` の既定値となります。実行全体の予算項目からは
継承しません。既存の `protectionRules` API とこの DSL は同じルール一覧を使います。

レポートと Gradle の追加 `classpath` はプロジェクトからの相対パスです。
`reports.methods` は `transformationReport`、`reports.virtualization` は `virtualize { report = ... }`
と同じ値です。レポートの指定だけで VM 化の対象や解析を有効にはしません。
strong では出力先を省略した場合も既定の VM 解析レポートを生成します。

CLI では正規表現を引用符で囲み、シェルによる解釈を防ぎます。

```sh
obfaryn app.jar --platform generic --application-package com.example \
  --protection strong --control-flow-mode light \
  --call-indirection --prelink-calls --integer-arithmetic --arithmetic-operations 4 \
  --disable-feature 'calls=com/example/Physics\.step\(I\)I' \
  --disable-feature 'integer-arithmetic=com/example/Physics\.step\(I\)I' \
  --max-added-instructions 256 --transformation-report methods.json
```

`--disable-feature FEATURE=REGEX` は繰り返し指定でき、元のメソッド識別子に対する機能ポリシーを
作ります。機能名は `strings`・`numbers`・`control-flow`・`calls`・`integer-arithmetic`・
`constant-fields` です。最初の `=` だけを区切りとするため、正規表現内にも `=` を使えます。
既存のアノテーションは引き続き優先します。strong でも制御フローパス全体を無効にするには
`--control-flow-mode none` を使います。明示モードは引数の順序によらず
`--control-flow`・`--lightweight-control-flow` より優先します。
`--no-rename-classes`・`--no-rename-methods`・`--no-rename-fields` で名前変更を個別に無効化でき、
`--no-rename` は三つすべてを無効化します。

繰り返し実行する設定は `@args.txt` に引数ごとに一行で保存できます。空白を含む引数は引用符で
囲んでください。メソッドの正規表現には JVM 内部名（`/`）、アプリケーションのルートには
パッケージ名（`.`）を使います。構造予算は個数の制限であり、時間制限ではありません。

## 構造的な変換予算

```kotlin
obfaryn {
  applicationPackages += "com.example"
  protection = "strong"
  controlFlow { mode = "light" }
  calls { enabled = true; prelink = true }
  arithmetic { enabled = true; maxOperationsPerMethod = 4 }
  reports { methods = "build/protection-decisions.json" }
  performance {
    maxInputInstructions = 2000
    maxInputBranches = 128
    maxAddedInstructions = 256
    maxGrowthPercent = 175
    growthAllowanceInstructions = 64
    maxOutputCodeBytes = 60000
  }
}
```

core の `ObfuscationConfig` にも `transformationBudget`・`protectionRules`・`integerArithmetic`・`maxArithmeticOperationsPerMethod`・`prelinkCalls`・`transformationReport` があります。`TransformationBudget.latencySensitive()` は上の予算を作成します。これは測定の出発点であり、実行時間の保証ではありません。

- 入力命令数と分岐命令数は各パスの直前に判定します。switch は分岐命令一つとして数えます。
- 追加命令数と増加率は、各パス単独ではなく元のメソッドからの**累積増加**を制限します。`maxAddedInstructions = 0` も有効で、追加を許可しません。
- 増加率の判定は `出力命令数 <= max(元の命令数 × maxGrowthPercent / 100, 元の命令数 + growthAllowanceInstructions)` です。小さなKotlinラムダやコンパイラ生成メソッドも暗号化できるよう、`growthAllowanceInstructions` の既定値は64です。この許容量は各パスでリセットせず、`maxGrowthPercent` の指定時だけ使います。型やメソッド名によるラムダの特別扱いはありません。`maxAddedInstructions`・出力コード長・classファイルの上限は独立して適用します。
- `growthAllowanceInstructions = 0` にすると従来の厳密な比率制限になります。例えば元が4命令、増加率175の場合、既定値では68命令まで、許容量0では7命令までです。アノテーションの `@PerformanceBudget(growthAllowanceInstructions = ...)` とルール内の `performance` でも指定でき、アノテーションの `-1` は継承、`0` は明示的な厳密指定です。
- 命令数からラベル・行番号・フレームを除きます。byte 数は ASM が算出する保守的な最大値です。分岐の拡張も見込むため、実際の符号化なら収まるメソッドを拒否する場合があります。
- 別クラスへ注入したものも含め、生成した補助メソッドには解決済みのコード長上限を適用します。別の補助クラスは自身の識別子・アノテーションと実行全体の既定予算を使います。元の本体がないため増加率の比較からは除きます。新規の初期化子には追加命令数の制限を適用します。
- 任意の構造制限の既定値は無制限です。対応するパスでは、class ファイルのコード長・定数プールの上限を常に検査します。

変更の確定は**クラスとパスの単位**です。一つの変更メソッドが出力予算を超えた場合、そのパスによるクラス全体の変更を、フィールド・初期化子・補助クラスも含めて取り消します。それ以前のパスで確定した変更は残します。定数だけがフィールドから除去された状態や、キャッシュ初期化のない復号器を残さないための保守的な設計です。その分、メソッド単位の取り消しより適用範囲が狭くなる場合があります。

文字列・数値・定数フィールド抽出・制御フロー・整数演算・呼び出し間接化が対象です。名前変更と VM 化は独自の処理を維持します。任意の `ProtectionRuntime` API を保証するグローバルな補完パスも、クラス単位の本体予算の対象外です。独自の変換は `Transformer.isolatedBodyFeature` を宣言すると、同じ分離・予算・診断に参加できます。その契約では、一つの候補クラスの変更と補助クラスの追加、依存クラスの読み取りを許可し、リソースの変更・依存クラスの変更・クラスの削除を禁止します。グローバルな操作が必要な独自パスはこの宣言を省略してください。`skipReason` には、乱数を消費せず変更もしない診断を実装できます。

**修正済み:** 標準の `Obfuscator`/`StandardPackage` ファサードを通した場合、仮想化対象メソッドの本体が入力JAR自身のクラス以外のクラス(実質的にほぼ任意のJDK API呼び出し — `Integer.valueOf`、配列型、例外型など)を参照していると、`BridgeRegistry`から不明瞭な`NoSuchMethodError`/`NoSuchFileException`で難読化そのものが失敗していました。`BridgeRegistry`がそのようなクラスを解決するために使うクラスパスのリストは`context.classpath + context.input`として組み立てられていましたが、`java.nio.file.Path`は`Iterable<Path>`を実装しているため、Kotlinはこの`+`を`Iterable`版オーバーロードとして解決し、単一の入力JARパスをそのまま追加する代わりに、暗黙的にファイルシステムの各セグメントへ分解してしまっていました(`/tmp/x/in.jar` → `["tmp", "x", "in.jar"]`)。そのため、このパスを経由する解決はクラスローダーへのフォールバックに到達する前にすべて失敗していました。`StandardPackage`で単一要素リストのオーバーロードを強制する(`context.classpath + listOf(context.input)`)ことで修正しました。既存の`Virtual*Test`単体テストがこれを検出できなかったのは、`VirtualizationTransformer`を独自の`classpath`で直接構築して`StandardPackage`自体を経由しないか、`virtualizationAnalyzeOnly`を使ってtransformerが実行される前にリターンしていたためです。[`VirtualizationExternalClasspathTest`](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/VirtualizationExternalClasspathTest.kt) は、実際の`--virtualize-method`利用者と同様に、JDK標準ライブラリを呼び出すメソッドでフルファサードを検証します。

ビルダーには `integerArithmetic(...)` と `callIndirection(...)` を追加しています。`transformers { ... }` はリストを作るだけなので、メイン README の方法で明示的に登録・指定してください。

## 整数演算の変形

`integerArithmetic = true` / `--integer-arithmetic` で、int/long の加算・減算・XOR を鍵付きの等価な演算式に置き換え、さらに 6 種のシフト演算子（int/long の `<<`・`>>`・`>>>`）のシフト量に JVM のシフトマスク幅の倍数（int シフトは 32、long シフトは 64）を加算して多様化します。シフトはこの量をマスクで落とす（`count & 0x1f` / `count & 0x3f`）ため結果は不変です。JVM のオーバーフロー、マスク後のシフト結果、オペランドの評価順、副作用を保持し、オペランドを複製しません。浮動小数点・乗算・除算・剰余は変更しません。コンストラクタ・初期化子・synthetic メソッドは対象外です。

インタープリタ、ボックス化、追加のメソッド呼び出しは使いません。ただし命令の増加が JIT や実行性能に影響する可能性があります。JIT による整理と解析による式の復元も可能です。

## 呼び出し先の明示的な事前解決

`callIndirection` と合わせて `prelinkCalls = true` / `--prelink-calls` を有効にします。API を呼ぶアプリケーションは、小さな Java 8・外部依存なしのモジュールに対してコンパイルできます。

```kotlin
dependencies {
  compileOnly("com.peco2282.obfaryn:obfaryn-runtime:<使用するバージョン>")
}
```

有効時は API を難読化 JAR に埋め込み、難読化エンジンの実行時依存は不要です。生成リンカーのキャッシュには `ClassValue` を使い、親側リンカーのグローバルな Map が子ローダーのクラスを保持し続ける構造を避けています。

```kotlin
import com.peco2282.obfaryn.runtime.ProtectionRuntime

// tick の外など、利用側が明示的に選んだ起動時点で実行
var offset = 0
while (true) {
  val prepared = ProtectionRuntime.prelink(Physics::class.java, offset, 32)
  if (prepared == 0) break
  offset += prepared
}
```

`prelink(caller, startSite, maxSites)` は、その安定した範囲で処理した件数を返します。二引数の `prelink(caller, maxSites)` は位置 0 からです。内部でカーソルを進めないので、分割する場合は戻り値だけ位置を進めてください。負の引数は拒否します。生成入口のないクラスは 0 を返します。

prelink は組み込みの呼び出し間接化方式のみを対象とします（`prelinkCalls` は `callIndirection` を必要とします）。生成される準備用エントリと `ProtectionRuntime` API は対になっており、`ProtectionRuntime.prelink` を呼ぶプログラムは、エンジンが API を出力に埋め込むとしても、コンパイル時に `obfaryn-runtime` への依存を持ちます。呼び出しサイトのリンク方式そのものを（Obfaryn 組み込みの間接化を拡張するのではなく）置き換えるレシピは、この prelink と併用できません。そうしたレシピは自前の準備処理を（あるいは準備なしを）代わりに提供します。

**対象メソッドの本体は実行しません。** 対象クラスを初期化せずにロードし、元の呼び出し元の lookup でハンドルを解決して、固定 CallSite をキャッシュします。一方、生成された static 入口を呼ぶため、**指定した呼び出し元クラス自身の初期化は起こります**。安全な実行時点を明示的に選んでください。

依存関係・メンバー・アクセス権が足りなければ、まだ通らないコードの呼び出し先でも解決に失敗する場合があります。失敗を隠さず伝えます。1 件で依存クラスのロードが発生する可能性があり、件数制限は時間制限ではありません。

最初の実行で行う復号・検索は減らせますが、実際の `invokedynamic` の JVM リンクと JIT は初回利用時に残ります。初回負荷ゼロの保証ではありません。生成入口は小分けにして巨大なメソッドを避けます。自動のクラス走査・初期化や、Paper のライフサイクルの横取りはしません。

## 適用・除外レポート

`--transformation-report PATH` は schema version 2 の JSON を出力します。同じメソッド行を `ObfuscationResult.transformerReports[*].methods` から取得できます。実行されたパスだけが含まれ、詳細なメソッド行はクラス単位で分離できる通常の本体変換が対象です。

各行には元の識別子、`applied` / `skipped` / `rejected`、理由、入出力の命令数・分岐命令数・最大コード byte 数を記録します。アノテーション、機能単位の制限、入力予算、クラス全体の取り消し、非対応形状、生成補助メソッドを区別します。除外クラスも skipped として記録し、取り消した新規補助メソッドの出力サイズは 0 です。元の名前を含むため、配布物には含めないでください。

schema version 2 では各行に 2 つのフィールドを追加します。`growthPercent` は `outputInstructions * 100 / inputInstructions` で、成長元の入力本体が無い場合（生成補助メソッドや初期化子）は `-1` です。`appliedConstraints` はそのメソッドに実際に適用された構造予算（`maxInputInstructions`、`maxInputBranches`、`maxAddedInstructions`、`maxGrowthPercent`、`growthAllowanceInstructions`、`maxOutputCodeBytes`。未設定の任意上限は `null`）で、本体予算を持たないパスでは `null` です。version 2 は後方互換の追加で、version 1 の各フィールドは名称も意味も不変のため、それらだけを読む利用側は影響を受けません。`growthPercent` と `appliedConstraints` を拒否理由と併せて使うことで、予算解決を再構築せずに各メソッドが上限へどれだけ近づいたかを定量化できます。

各行とは別に、実行された各パスは `metrics` マップを持ちます。virtualization パスではこれに `selectorMatched`(`--virtualize-method` セレクタが適格判定の前に一致させたメソッド数)と `selectorEligible`(そのうち実際に仮想化可能だった数)が含まれ、一致数が非ゼロのときだけ現れます。これにより、ビルドログを賑やかにすることなく「セレクタが N 件に一致、うち M 件が適格」という形でセレクタが意図したメソッドに届いたかを確認できます。一致ゼロの場合は既に警告として表出します。

### 生成ヘルパーと出力先の検査

予算管理されたパスが別クラスとして注入した補助メソッドも、詳細レポートに
`generated-helper-class` として含まれます。拒否時は入力・出力サイズとも 0 で、
原因となった上限を含む `class-rollback` 理由を記録します。

core は入力を読み込む前に、JAR・マッピング（既定出力先も含む）・メソッドレポート・
VM解析レポートの出力先が、互いに重複しないことと、入力・依存パス・整合性署名鍵を
上書きしないことを検査します。CLI のサマリーレポートも同じ検査を使います。ハードリンクやシンボリックリンク、未作成の出力先の別名も
検査し、衝突時は出力を書き込まず失敗します。複数成果物の書き込み全体が一つの
トランザクションになるわけではありません。


CLI の予算指定は `--max-input-instructions`、`--max-input-branches`、`--max-added-instructions`、`--max-growth-percent`、`--growth-allowance-instructions`、`--max-output-code-bytes`、`--arithmetic-operations` です。

`scripts/report-summary.py` は schema version 2 の変換レポートを保護適用サマリに集計します。パスごとの applied/skipped/rejected 数、拒否・適用理由のヒストグラム(新規に注入されたメソッド/ヘルパークラスの行数を示す `generatedHelpers` を含む。BudgetedPass が既存メソッドをその場で変更した行とは区別されます)、総命令増加率、構造上限の閾値近くまで到達した確定メソッド数を出力します。`near_limit` は `growthPercent` だけでなく `BudgetedPass.kt` 自身の拒否規則を正確に反映します: 実際の成長上限は `max(base * maxGrowthPercent / 100, base + growthAllowanceInstructions)` であり、小さなメソッドではこの allowance 項が支配的になって実際の上限を設定パーセンテージよりはるかに高く引き上げるため(これを省くと、まさに保護対象である小さなメソッドで「上限近く」を過剰報告してしまいます)、この判定と `maxAddedInstructions` はいずれも、このパスに入ってきた時点のサイズではなく、レポート全体の全パスを通して追跡したメソッドの*累積*パイプライン開始時サイズと比較します。`--report` サマリ JSON(上位の保護カウント)や入出力 JAR サイズも任意で取り込み、機械可読の `--json` と自己完結の `--html` レポートを生成できます。これは保護の「適用状況」を測るもので、解析困難性と同一ではありません。確定メソッドが逆解析に強いことは証明されず、スキップされたメソッドは意図的な keep/除外のこともあります。入力レポートは元の名前を含むため、レポートおよび派生サマリは配布物に含めないでください。`--self-test` は、上記 `near_limit` の式の境界値ケースを含む内蔵チェックを、レポート無しで実行します。

`scripts/analyze-recoverable-structure.py` は上記が対象外とする残存情報のギャップを埋めます: クラス/メソッド/フィールド名、文字列・数値リテラル、分岐構造をあらかじめ既知にした小さな fixture を構築し、代表的な strong プロファイル(リネーム、文字列暗号化、数値難読化、軽量制御フロー、呼び出し間接化、明示的に仮想化した1メソッド)で難読化したうえで、両JARのクラスファイルを特定のサードパーティ逆コンパイラではなくJDK自身の`javap`で直接比較し、元のどの名前・文字列リテラル・数値リテラルが出力にそのまま残っているか、およびバイトコードレベルの指標(分岐数、`invokedynamic`呼び出しサイト、VM仮想化インタプリタのディスパッチ形状)がどれだけ見えるかを報告します。`javap`は有効なバイトコードを無条件に逆アセンブルするため、`javap`が完全に表示できるメソッドは弱い保護の証拠にはならず、逆に特定の逆コンパイラがうまく表示できないメソッドもそれ単独では強い保護の証拠にはなりません。本スクリプトの数値はまさにその理由で逆コンパイラに依存せず、解析困難性やセキュリティ強度のスコアではなく、残存可能な構造の棚卸しです。 2つ目の節では、実際の逆コンパイラ(CFR。Maven Centralからダウンロードしチェックサムを検証、初回実行後はキャッシュ。オフライン時は失敗ではなく節が省略されます)を両JARに対して実行し、同じリテラルを再構築されたソーステキスト上で確認するとともに、呼び出し間接化と仮想化が触れる2メソッドの逆コンパイル後の文字数を比較します — これは逆コンパイラ一般についての主張ではなく、そのCFRバージョン固有の証拠です。

`scripts/residual-leak-scan.py` は、同じ「出力にそのまま残っているか」という検査を内蔵 fixture ではなく*任意*の元JAR/難読化済みJARの組に対して実行できるため、自分のビルド出力にそのまま使えます。`--original`・`--obfuscated` と難読化器の `--mapping` を与えると、リネームされたはずの名前が出力クラスファイルにそのまま残っているもの(リネーマが書き換えなかった参照や Kotlin `@Metadata` に埋め込まれた名前)、文字列暗号化を生き残った元の `CONSTANT_String` リテラル、そして参考値として両JARに存在する `CONSTANT_Integer` 定数を報告します。名前リーク検出はマッピング駆動で、マッピングがリネームしたと記録した名前のみを検査するため、keep された名前は正しく報告されず、`--mapping` が無い場合は名前の節を推測せずスキップします。`--fail-on-leak` で名前・文字列リークがあれば非ゼロ終了し(CIゲート用)、`--self-test` は(Gradle も難読化器も使わず)`javac` のみで自前の fixture を構築し、クリーンな組はクリーンに、リークのある組はリークとして報告されることを確認します。CIでは `report-summary.py --self-test` の隣に配線済みです。`--release-set manifest.json` モードは、1つのリリースに含まれる複数アーティファクトをまとめて検査します(マッピング相対パスの `{name?, original, obfuscated, mapping?}` を並べた JSON 配列、または `{"artifacts": [...]}`)。アーティファクト横断でリークした名前を分類し、リネームした*すべての*アーティファクトで残った名前は `uniform`(リネーマが一貫して扱っている＝意図的に keep/共有された参照でありバグではない)、一部のアーティファクトでは正しく書き換えたのに他では残った名前は `partial`(アーティファクト固有の本物のリーク)として報告します。`--release-set` 下の `--fail-on-leak` は partial の名前リーク(uniform は対象外)と生き残った文字列で非ゼロ終了します。上記のツール同様、これは解析困難性ではなくそのまま復元できるものを測るもので、入出力は元の名前を含むため配布物には含めないでください。

`scripts/decompiler-resilience.py` は、上記の `javap`／そのまま残存の視点を*構造化逆コンパイラ*の観点で補完します: CFR・Vineflower・Procyon のそれぞれが、プログラムをどれだけ**再コンパイル可能な Java** に戻せるかを測ります。`--original`(未難読化)と `--obfuscated` の JAR を与えると、各ツールで両方を逆コンパイルし、復元された各ソースを解析対象 JAR をクラスパスに載せて1ファイルずつコンパイルし(ファイル単位なので、逆コンパイラが構文崩壊させた1クラスがバッチ全体を中断させて他を過少計上することがありません)、逆コンパイラごとに、各 JAR 自身のトップレベルクラスのうち再コンパイルできた割合と、ベースラインから難読化後への*低下量*を報告します。難読化後の数値単独ではなく低下量こそが指標です。ベースラインは 1.0 未満だからです(特に Procyon は通常のコードでも汚いベースラインを残します)。逆コンパイラ JAR はバージョン固定＋チェックサム検証で初回実行後はキャッシュされ、上の CFR の節と同様に各ツールは独立して degrade します(オフラインやチェックサム不一致ではその行は失敗ではなく null として報告)。測るのは*構造化*逆コンパイラのみで、バイトコード直読系(例: Krakatau)は測定対象外であり打ち負かしたとも主張しません。また報告はその固定バージョン固有の証拠であって逆コンパイラ一般の主張ではありません。`--include`／`--obf-include` は各 JAR で計上対象を絞るバイナリクラス名の正規表現(難読化後の名前は `--flatten-packages` 後などで異なり得ます)、`--json` は逆コンパイラ別マトリクスと差分を出力し、`--self-test` はスコープ・マーカー・再コンパイル計数のロジックを `javac` のみでオフライン検査します(逆コンパイラもネットワークも不要)。上記のツール同様、解析困難性ではなく復元できるものを測るもので、[`docs/strength-evaluation.md`](strength-evaluation.ja.md) の構造化逆コンパイラ復元コストの証拠として与えてください。単独の強度スコアにはしないこと。

`obfaryn diagnose` は、ビルドのマッピングと変換レポートを(再実行せず)突き合わせ、ある元名または難読化後の名前のクラス/メソッドについて、どの報告対象パスがどう触れたか(`applied`/`rejected`/`skipped`)と理由を説明します。さらに各検出結果について、その決定の provenance（`applied` のパスは難読化後に出た不具合の容疑、予算で `rejected` になったパスはそのクラス/パスでの候補が破棄されており、その変更は出力メソッドに存在しない(ただし先行パスが確定した変更は残る)ため原因ではない、等）と、変更すべき具体的なレバー（そのパス自身の `--disable-feature`／`--exclude-virtualization` をクラスにアンカー付き正規表現で絞ったもの、`--control-flow-mode none`、該当する予算レバー、スキップ要因のアノテーション/機能ポリシーの解除）を提示します。`--jar` はマッピングの provenance を出力と照合し、ビルド違いを検出します。`--json` では `suggestions` 配列を含む機械可読出力。メソッド別行を出さないパス(リネーム)は列挙されず、そのメンバーのリネーム結果はマッピングから表示します。`obfaryn diagnose-set --artifact REPORT=MAPPING ... TARGET` はその N アーティファクト版で、1 つの元名クラス/メソッドについてリリースセット各アーティファクトの扱い(`applied`/`rejected`/`skipped`/`absent`)を並べ、メンバーを含むアーティファクト間で状態が揃わないパスを `DIVERGENT` と印付けします(`residual-leak-scan --release-set` の uniform/partial 判定のアーティファクト別版)。`--fail-on-divergence` は CI 用に非ゼロ終了、`--json` はアーティファクト別セルを出力します。`obfaryn abi-diff --old PREVIOUS.jar CURRENT.jar` は2つの出力JARの public/protected 表面を比較し、旧JARに対してコンパイルした利用者が解決できなくなるメンバー(リネーム・削除・可視性低下・JVMディスクリプタ変更)を破壊的(CI用に非ゼロ終了)、追加を互換として報告します(`--json` 対応)。`--consumer JAR`(繰り返し可)を足すと、表面差分をもう一段先の**推移的影響**へ広げます: 各 consumer JAR 自身の参照を走査し、削除された/ディスクリプタが変わったメンバー(コンパイル時の旧キーで照合)や丸ごと消えたクラスに当たる参照を、呼び出し元の consumer メソッド付きで破壊的な呼び出し箇所として報告します(どれにも触れない consumer はバイナリ互換と報告)。`--consumer` はレポートを精緻化するだけで、終了コードは producer 表面だけで判定します。`abi-diff` は2つの出力JARだけを比較し、そこに現れる(難読化後の)メンバー名で報告します。マッピングは取りません。元名をマッピングから読むのは `diagnose` の方なので、その入力(マッピングと変換レポート)を配布物に含めないでください。

`--verify-output`(または `strong`)が出力クラスを拒否した場合、未解決の型(フレーム再計算時に顕在化する `--classpath` 不足=環境側の欠落で、不正な出力ではない)と、真に不正なバイトコード(フレーム再計算時は、JVM の検証器が拒否する型の参照も含む。解決できないクラスを必要とするメソッドはこの検査の対象外)を区別し、対象クラスを名指しし、実行中の非標準(拡張/プラットフォーム)パスを産出元の候補として列挙します。マルチアーティファクトのアセンブリ経路も、単一アーティファクト経路と同じ候補パスを報告します。

- `./gradlew test`：整数オーバーフロー・浮動小数点への非干渉・副作用順・設定継承・元名ルール・累積予算・クラス単位の取り消し・事前解決の範囲分割と並行実行・Kotlin 形式の enum 配列 clone などを回帰検証します。
- `python3 scripts/compatibility/run.py`：`corpus.json` に固定した公開 commit を取得して元のソースからビルドし、元と同じコンパイル済みテストを難読化後の JAR へ向けて実行します。元の production 出力ディレクトリと元 JAR を差し替え用 classpath から除き、誤って元コードを検証することを防ぎます。ライブラリとしての public API 名は保持し、JVM の検証を有効にしています。上流のアルゴリズムは変更しません。`--skip-build` は一致する既存ビルドを再利用するローカル用で、fresh CI には使いません。
- `python3 scripts/performance/run.py`：tick 相当の合成ループを、別 JVM・交互の実行順で比較します。最低時間のウォームアップを行ってから入力をリセットし、測定時の処理と入力を揃えます。初回実行、明示的な事前解決時間、ウォーム後の p50/p95/p99/最大値、スレッドの割り当て量、結果のビット一致を記録します。`@HotPath` の対照群も含みます。`--max-p99-ratio` と `--max-extra-bytes-per-tick` で、利用環境に応じた退行判定を指定できます。共有マシンの時間は揺らぎ、Minecraft サーバーの TPS 測定ではありません。

GitHub のワークフローは、push/PR 時に単体・統合テスト(固定件数の小規模な `FuzzDifferentialTest` 実行を含む)を実行します。公開プロジェクト検証、合成/VMベンチマーク、より大きい(200件の)fuzz実行、JDK 8/17/21/25 実行マトリクス(`scripts/verify-jdk-matrix.py`)は週次・手動で実行し、手動実行では `fuzz_cases` 入力で意図的にさらに長時間のfuzz実行も指定できます。Obfaryn自身は常にJDK 21でビルドします(AGENTS.md参照)。JDKマトリクスはObfaryn自身のビルド要件ではなく、生成したJARが他のJDKでも正しく実行できることのみを検証し、ランナーにインストールされているJDKのみが対象です(現時点ではJDK 11はマトリクスに含まれていません)。ログとJSONを成果物として保存し、fuzzが失敗した場合は最小化・再現可能なソースもアップロードします。これらは品質を判断する証拠を増やすもので、全フレームワークとの互換性・性能不変・商用品質の保証ではありません。実際のサーバー起動、負荷の末尾分布、メモリ・GC、利用する環境の組み合わせも確認が必要です。

API の既定フックは JVM の default メソッドと Kotlin の `DefaultImpls` 互換ブリッジを生成します。旧インターフェース相当でコンパイルした実装を新 API でロードする回帰テストを用意しています。設定の根拠は [Kotlin のコンパイラ設定](https://kotlinlang.org/docs/gradle-compiler-options.html) を参照してください。

事前解決 API の埋め込みは classpath の JAR で検証しています。module path(名前付きモジュール)での動作は別途検証していません。`--flatten-packages`使用時、`module-info.class`の`exports`/`opens`/隠しパッケージは実際にクラスが移動した先に追従して書き換えられます。`uses`/`provides`/モジュールのmainクラスは、flatten-packagesの有無に関わらず、同じ仕組みで既に改名後のクラスへ追従します。`requires`ディレクティブとモジュール自身の宣言名は意図的に書き換えません——それぞれ他のモジュールとこのモジュール自身の識別子を指し、このエンジンが改名する対象ではないためです。最小の名前付きモジュールのケースについては、obfuscate・パッケージflatten済みのモジュールをmodule path上で実行し、書き換え後のディスクリプタ経由で`uses`/`provides`のサービスプロバイダをロードする回帰テストを用意しており、書き換え後の`provides`/`uses`/`exports`の整合性を検証しています。より広範なmodule pathのシナリオは別途検証していません。独自の改名パスが使う`packageMapping`の契約については[組み立て](assembly.ja.md)を参照してください。static ハンドル検索と初期化の仕様は [MethodHandles.Lookup](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/lang/invoke/MethodHandles.Lookup.html#findStatic(java.lang.Class,java.lang.String,java.lang.invoke.MethodType)) を参照してください。

`ReflectionScanner`(`obfaryn-standard`)は、文字列定数によるリフレクション参照だけで到達されている名前を保護し、改名パスがそれを静かに壊さないようにします。対象は、リテラルのクラス名を伴う `Class.forName`/`ClassLoader.loadClass`、リテラルのメンバー名と静的に解決可能な受け取り型を伴う `Class.getMethod`/`getDeclaredMethod`/`getField`/`getDeclaredField`、および `(Class refc, String name, ...)` の組がリテラルである `MethodHandles.Lookup.findStatic`/`findVirtual`/`findSpecial`/`findGetter`/`findSetter`/`findStaticGetter`/`findStaticSetter`/`findVarHandle`/`findStaticVarHandle` です。`findConstructor(Class refc, MethodType type)` は名前引数を持たず、リテラルの受け取りクラスのみで照合し、そのクラスのコンストラクタを保護します。各呼び出しは解決できた正確なクラス/メンバーのみを保護します。`findVirtual`/`findGetter`/`findSetter` は仮想ディスパッチに合わせて、宣言済みのスーパークラス/インターフェース連鎖上の同名メンバーも保護します。`Lookup.findClass`、配列クラス名(`"[Lapp.Item;"`)、`AtomicIntegerFieldUpdater`/`AtomicLongFieldUpdater`/`AtomicReferenceFieldUpdater.newUpdater` に渡すフィールド名、`ResourceBundle.getBundle` の基底名として使われるクラス(ロケール別クラスを含む)、シリアライズ可能なラムダが名前で記録するメンバーと型も同様に保護します。マルチアーティファクトのアセンブリでは、対象が兄弟アーティファクトにあっても構いません。受け取り型やメンバー名を静的に解決できない場合(非定数式、動的に算出される所有者など)、スキャナーは推測せず警告のみを出し、そのメンバーは呼び出し側が与える明示的な keep ルールに委ねられます——解決できない呼び出しから keep 対象を広げることはありません。オプトインの `--experimental-reflection-scan` はさらに一歩踏み込み、`Class.forName`/`ClassLoader.loadClass` の名前が*動的に組み立てられ*つつアプリのパッケージに一致する定数断片を含む場合に、助言的な警告を出します(何も keep しません)——動的参照はリネーム後のクラスと実行時に一致しないため、少なくとも可視化します。偽陽性があり得るヒューリスティックなので既定では無効で、単独で keep を広げることはありません。直線的な窓を走査するのではなく名前引数のデータフローを辿るため、javac が連結を `StringBuilder` チェーン(Java 8)にコンパイルしたか `makeConcatWithConstants` サイト(Java 9+、定数は LDC ではなくブートストラップ引数にある)にしたか、`static final String` から読んだかに関わらず断片を検出し、呼び出し引数に流れ込まず近くにあるだけのアプリパッケージ由来リテラルは無視します。別途、`META-INF/services` 登録がアプリのプロバイダクラスを pin している場合(`ServiceLoader` が解決し続けられるよう未リネームで保持)、難読化は警告を出し、リソース・pin されたクラス・対処(そのリソースを除外すればリネーム可能)を名指しします。`MethodHandles.Lookup.unreflect*`(すでに取得済みの `Method`/`Field`/`Constructor` から出発するもの)や、定数でない文字列経由のリフレクション呼び出しは、同じ理由で対象外です。それらはスキャナーが別の到達点ですでに保護しているリフレクティブオブジェクトを経由するか、スキャナーが静的に読み取れる名前を持ちません。[JavaAdvancedConstructsDifferentialTest](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/JavaAdvancedConstructsDifferentialTest.kt) は、`MethodHandle`/`VarHandle` の経路をフルパイプライン(改名、文字列/数値難読化、制御フロー、呼び出し間接化)を通して検証し、併せてシールドインターフェースのレコードパターン `switch`、`invokedynamic` によるラムダ/メソッド参照、`ServiceLoader`(同梱した `META-INF/services` プロバイダファイルを含む)、try-with-resources の抑制例外順序、`volatile`/`Atomic*` 状態も検証します。[KotlinAdvancedConstructsDifferentialTest](../obfaryn-standard/src/test/kotlin/com/peco2282/obfaryn/core/KotlinAdvancedConstructsDifferentialTest.kt) は同様に、sealed クラス、`object` シングルトン、companion object のファクトリと状態、インライン関数、順序を入れ替えた名前付き引数を伴う拡張関数、`enum.entries` を検証します。
