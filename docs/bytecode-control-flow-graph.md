# 制御フローグラフ (内部ユーティリティ) 設計書

`MethodNode` から制御フローグラフ (CFG) を構築する、Obfaryn 自身の変換パス用の**内部ユーティリティ**の
設計をまとめる。難読化や保護ポリシーは含まないが、**公開 API ではない**: `obfaryn-bytecode` の公開 SPI
には追加せず、利用側モジュール内に `internal` 可視性で置く。したがって公開 POM/ABI 互換ゲートの対象外で、
サードパーティ向けの解析ライブラリとしては提供しない（方針決定の背景は[7](#7-位置づけと今後)）。

ステータス: **実装済み（公開 API）** — Phase E で、当初の「内部限定」方針を改め、
`com.peco2282.obfaryn.api.cfg`（`obfaryn-api`）に最小の**公開・読み取り専用** API として実装した
（`ControlFlowGraph`・`BasicBlock`・`ControlFlowEdge`・`EdgeKind`）。理由は OSS/Pro で共有するため
（Pro は mavenLocal 解決で compile 時に参照する）。解析 API の公開は強度に中立（下記 [7](#7-位置づけと今後)）で、
abi-diff は追加のみ＝後方互換。型名は本書のまま。`index` はドキュメント順（決定的・安定）で付与する
（当初案の BFS 順を、不変条件「決定的」を満たしつつ単純化）。`of()` は JSR/RET を含むメソッドを拒否
（`IllegalArgumentException`）、`ofOrNull()` は `null` を返す。
対象読者: Obfaryn 開発者および拡張作者（公開 API）
関連: `ControlFlowTransformer`・`JvmToVirtualCompiler`（既存の個別フロー実装＝本 CFG の主な利用候補）、
[ClassHierarchy / BytecodeVerifier / MethodMetrics](../obfaryn-bytecode/)（別途ある解析補助）。

> **置き場所**: 当面の主利用者である `ControlFlowTransformer`（obfaryn-transformer）側に `internal` で置く。
> `JvmToVirtualCompiler`（obfaryn-standard）など他モジュールからも必要になった場合の共通化は、
> モジュール依存（transformer は core に依存しない等）を踏まえて実装時に判断する。`obfaryn-bytecode` の
> 公開型としては出さない。

## 読み方

| 目的 | 読む節 |
| --- | --- |
| 何を提供し、何を提供しないか | [1. 目的とスコープ](#1-目的とスコープ) |
| 公開 API の形を確認する | [2. 公開 API 案](#2-公開-api-案) |
| 構築アルゴリズムを理解する | [3. 構築アルゴリズム](#3-構築アルゴリズム) |
| 既存コードとの重複・将来の統合 | [4. 既存実装との関係](#4-既存実装との関係) |
| 失敗条件・不変条件・有効範囲 | [5. 境界条件と不変条件](#5-境界条件と不変条件) |
| テスト方針 | [6. テスト方針](#6-テスト方針) |

> **命名方針**: 本計画が既に確定している型名（`BasicBlock`・`ControlFlowGraph`・`ControlFlowEdge`・
> `EdgeKind`）はそのまま用いる。それ以外の補助的な型・メンバの名前は役割で記述し、実装時に確定する。
> 文中の仮ラベルは `〈 〉` で囲む。`MethodNode`・`AbstractInsnNode`・`TryCatchBlockNode`・`LabelNode` は
> ASM の実在型である。

---

## 1. 目的とスコープ

### 1.1 目的

1 メソッドの命令列を**基本ブロック**（分岐・合流で区切られた、先頭からしか入らず末尾からしか出ない命令の
連なり）に分割し、ブロック間の制御移動を**辺**として持つグラフを構築する。Obfaryn 自身の変換パス（制御
フロー平坦化・不透明述語挿入・デッドブロック検出・ブロック再配置・変換後の妥当性確認など）が、ASM の生の
命令列を直接走査せずに「どのブロックからどのブロックへ、どの理由で流れるか」を問い合わせられるようにする。
これは**生成側（難読化を“かける”側）の道具**であって、解析・復元のための公開機能ではない。

### 1.2 初期対象（この段階で扱う辺・ブロック種別）

- フォールスルー（分岐命令の次へそのまま流れる）
- 無条件分岐（`GOTO`）
- 条件分岐（`IFxx` / `IF_ICMPxx` / `IF_ACMPxx` / `IFNULL` / `IFNONNULL`）
- `TABLESWITCH` / `LOOKUPSWITCH`（各ケースおよび `default`）
- `RETURN` 系・`ATHROW`（メソッド脱出＝後続ブロックを持たない終端）
- 例外ハンドラ辺（`try` 範囲の各ブロックから `catch`/`finally` ハンドラ先頭へ）
- 到達不能ブロック（エントリから辿れないブロックの明示）

### 1.3 非目標（この段階では行わない）

- SSA 変換・値解析（データフローは後続段階。[3. 構築アルゴリズム](#3-構築アルゴリズム)の辺情報を土台にする）
- ループ解析・支配関係 (dominator) 解析（基礎の検証後に別途追加）
- `MethodNode` の書き換え（CFG 構築は**読み取りのみ**。[5.4](#54-有効範囲と無変更原則)参照）
- `JSR`/`RET`（旧サブルーチン）の正確なモデル化（ASM の Analyzer 同様スコープ外。検出して明示する）
- 例外辺の型による絞り込み（初期はハンドラ型を保持するが、到達可能性の型解析は行わない）

---

## 2. API 案（モジュール内部）

ASM の型をそのまま受け取り・保持する。**`internal` 可視性**で利用側モジュール内に置き、公開 API には
しない。グラフは不変（構築後に内容を変えない）。利用も実装も Kotlin（Obfaryn の変換パス）からなので、
Java 相互運用は目標にしない。

```kotlin
/** ブロック間の辺が表す制御移動の種類。RETURN/ATHROW は後続を持たない終端なので辺を生まない。 */
internal enum class EdgeKind { FALL_THROUGH, UNCONDITIONAL, CONDITIONAL, SWITCH, EXCEPTION }

/** from から to への、kind 種別の制御辺。例外辺のときハンドラの型（内部名、finally は null）を持つ。 */
internal class ControlFlowEdge(
  val from: BasicBlock,
  val to: BasicBlock,
  val kind: EdgeKind,
  val handlerType: String? = null, // EXCEPTION 辺のみ意味を持つ
)

/**
 * 基本ブロック。instructions はメソッドの命令への参照（コピーではない）で、文書順に並ぶ。
 * successors/predecessors は辺リスト。isExit は RETURN/ATHROW 終端または後続なし。
 */
internal class BasicBlock(
  val index: Int,                        // エントリから幅優先での安定順。辺の順序も安定にする
  val instructions: List<AbstractInsnNode>,
  val successors: List<ControlFlowEdge>,
  val predecessors: List<ControlFlowEdge>,
) {
  val first: AbstractInsnNode
  val last: AbstractInsnNode             // ブロックを終える実命令（ラベル等の擬似ノードは除く）
  val isEntry: Boolean
  val isExit: Boolean
  val isReachable: Boolean
}

/** 1 メソッドの制御フローグラフ。of() で構築し、以後不変。 */
internal class ControlFlowGraph private constructor(/* ... */) {
  val blocks: List<BasicBlock>           // index 昇順
  val entry: BasicBlock?                 // 命令が無いメソッドでは null
  val unreachable: List<BasicBlock>      // エントリから到達できないブロック

  /** 指定命令を含むブロック。命令がこのメソッドのものでなければ null。 */
  fun blockContaining(insn: AbstractInsnNode): BasicBlock?

  companion object {
    /** method を読み取り、CFG を構築する。method は変更しない。 */
    fun of(method: MethodNode): ControlFlowGraph
  }
}
```

## 3. 構築アルゴリズム

標準的な leader 法。`MethodNode.instructions` を 1 度走査して以下を leader（ブロック先頭）とする。

1. 最初の実命令。
2. 分岐命令（条件・無条件・switch）の**全ターゲット**ラベルの直後位置。
3. 分岐命令・`RETURN`系・`ATHROW` の**直後**の命令（フォールスルー境界）。
4. 各 `TryCatchBlockNode` の `start` / `end` / `handler`（例外境界。既存 `ControlFlowTransformer` と同じ扱い）。

leader で区切ってブロックを作り、各ブロック末尾の実命令から辺を張る。

- 条件分岐: ターゲットブロックへ `CONDITIONAL`、次ブロックへ `FALL_THROUGH`。
- 無条件分岐: ターゲットへ `UNCONDITIONAL`（フォールスルーなし）。
- switch: 各ケースと `default` へ `SWITCH`。
- `RETURN`系・`ATHROW`: 辺を張らない（`isExit = true`）。
- それ以外（通常命令で終わるブロック）: 次ブロックへ `FALL_THROUGH`。
- 例外: `[start, end)` に重なる各ブロックから、各 `handler` 先頭ブロックへ `EXCEPTION` 辺
  （`handlerType` に `TryCatchBlockNode.type`、`finally` は null）。

辺の列挙後、エントリから前方辺（例外辺を含む）を辿って到達集合を求め、含まれないブロックを
`unreachable` とする。擬似ノード（`LabelNode`・`LineNumberNode`・`FrameNode`）はブロックに含めるが
leader 判定・終端判定では実命令（`opcode >= 0`）のみを見る。

## 4. 既存実装との関係

同等のブロック分割を**個別に**行っている箇所が既にある。本 API はそれらの共通基盤になりうるが、
この段階では新規に独立実装するのみで、既存コードの移行は行わない（段階分離の原則）。

- `ControlFlowTransformer`（obfaryn-transformer）: leader 集合（0・分岐ターゲット・分岐直後・
  例外境界）を自前算出している。本 CFG の leader 法と同一の考え方で、将来この算出を CFG に委譲できる。
- `JvmToVirtualCompiler`（obfaryn-standard）: 分岐ターゲット集合と保護領域を自前算出している。同上。
- `FeaturePolicy.branches` / `MethodMetrics.branchCount`（分岐**数**の計数）: 本 CFG はその上位で、
  数だけでなく辺の**構造**を提供する。計数ロジックは重複しないよう branchCount を再利用してよい。
- ASM `Analyzer`: フレーム計算の内部で暗黙に CFG を辿るが、ブロック構造を公開しない。本 API は
  データフローと独立に「構造だけ」を軽量に得る用途を埋める（[6](#6-テスト方針)でフレームと突き合わせ検証）。

将来的な既存コードの CFG への移行可否は、基礎実装とテストが揃ってから別単位で判断する。

## 5. 境界条件と不変条件

### 5.1 退化ケース

- 命令が無い（抽象・ネイティブ、または空）メソッド: `blocks` 空、`entry = null`。例外を投げない。
- 分岐も例外ハンドラも無いメソッド: 単一ブロック（全命令が 1 ブロック、`isExit` は末尾が
  `RETURN`/`ATHROW` かで決まる）。

### 5.2 switch・例外・終端

- `TABLESWITCH`/`LOOKUPSWITCH`: 重複ターゲット（複数ケースが同一ラベル）は同一後続ブロックへの
  複数辺として保持（ケースごとの辺を失わない）。`default` も 1 辺。
- 例外 `[start, end)` が複数ブロックに跨る場合、重なる各ブロックから handler へ辺を張る。
  ネストした `try` は `TryCatchBlockNode` の宣言順を保持する（ハンドラ探索順＝宣言順）。
- `RETURN`系・`ATHROW` 終端は後続を持たない。到達可能でも `successors` は空。

### 5.3 JSR/RET とフレーム

- `JSR`/`RET` を含むメソッドは正確にモデル化しない。検出時は〈構築不可を示す結果〉を返すか、
  該当辺を保守的に扱う（実装時に決定。既定は「構築不可として明示」）。いずれにせよ黙って誤った
  グラフを返さない。

### 5.4 有効範囲と無変更原則

- `of()` は `MethodNode` を**変更しない**。ブロックの `instructions` は元ノードへの**参照**で、
  グラフは構築時点のスナップショット。構築後に命令列を編集したら、そのグラフは無効
  （再構築が必要）。この有効範囲を KDoc に明記する。
- ブロック・辺の順序は決定的（`index` 昇順、辺は文書順）。同一入力で同一グラフを返す。

## 6. テスト方針

CFG を置くモジュールの単体テストとして、Kotlin から構築・走査する（`internal` なので同一モジュール内）。

- 直線（分岐なし）: 単一ブロック・`isExit`。
- `if`/`if-else`: `CONDITIONAL` + `FALL_THROUGH`、合流ブロックの `predecessors` 複数。
- ループ: 後方辺（`UNCONDITIONAL`/`CONDITIONAL` が先行ブロックへ戻る）を確認。
- `TABLESWITCH`/`LOOKUPSWITCH`: ケース数 + `default` ぶんの `SWITCH` 辺、重複ターゲット保持。
- `try`/`catch`（単純・ネスト）: `EXCEPTION` 辺と `handlerType`、`finally` は null。
- 到達不能コード（`GOTO` の後ろに残る命令）: `unreachable` に入ることを確認。
- `ATHROW`/`RETURN` 終端: 後続なし。
- 退化（空メソッド・分岐なし）。
- 相互検証: ASM `Analyzer` でフレームが計算できるメソッドについて、CFG の到達可能ブロック集合が
  Analyzer の到達フレーム集合と矛盾しないことを確認（構造の妥当性チェック）。
- JVM 実行: CFG 構築後の `MethodNode` が未変更であること（無変更原則）を、構築前後の命令列同一性で確認。

## 7. 位置づけと今後

本 CFG は後続のデータフロー解析（スタック/ローカル状態、定数伝播、def-use）の土台になる。まず本設計の
基礎（ブロック・辺・到達可能性）を独立した変更単位で実装・検証し、その後にループ/支配関係、既存
実装の移行、データフローへと段階的に広げる。

### 公開範囲の方針（決定）

CFG/データフロー（当初計画の Phase 2〜4）は **Obfaryn 内部に留め、`obfaryn-bytecode` の公開 API としては
出さない**。理由:

- **用途は生成側**。復元・解析のための機能ではなく、変換パスを安全に行うための内部道具。
- **公開しても防御は強まらない／弱まらない**。CFG 構築は枯れた基礎技術で、同等物（ASM の `Analyzer`、
  Soot、CFR/Vineflower 等）が既に自由に入手でき、Obfaryn 自体 OSS でソースも公開されている。強度は
  「解析ツールの希少性」ではなく「復元に要する実測コスト」で測る（strength-evaluation の方針）。
- **公開面を絞る**。拡張作者が今必要とするのは生成・編集（計画 Phase 5）であり、解析 API を公開すると
  保守対象と dual-use の見え方が増えるだけ。公開 `obfaryn-bytecode` は生成・編集＋軽い補助に絞る。

将来サードパーティに解析機能を出す必要が生じた場合は、その時点で改めて（必要なら Pro 側で）判断する。
