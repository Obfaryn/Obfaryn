# クロスアーティファクト整合性チェック仕様書

既にビルドされた複数のartifact（JAR＋そのmapping.txtの組）を、**再ビルドせずに後から突き合わせて**、
リネームの食い違い・古いmappingの取り違え・未宣言の依存参照を検出する診断専用の仕組みの設計をまとめます。

## 読み方

| 目的 | 読む節 |
| --- | --- |
| 対象になる構成・既存チェックとの違いを判断する | [1. 目的とスコープ](#1-目的とスコープ) |
| 3種のチェックの内容を理解する | [3. アーキテクチャ](#3-アーキテクチャ三種のチェック) |
| 既存部品との対応を確認する | [付録 A: 既存コードとの対応](#付録-a-既存コードとの対応) |
| 失敗条件や限界を確認する | [7. 不変条件・エラー処理](#7-不変条件エラー処理) |

ステータス: **implemented（v1, `obfaryn consistency-check`）**
実装メモ（v1 で確定した §8 の方針）:
- **入力の与え方**（§8-1）: 繰り返し可能な `--artifact JAR=MAPPING`。whole-program アセンブリ（1 mapping＋N JAR, §8-3）は、
  各 JAR を同一 mapping と組にして複数回 `--artifact` に渡すことで表現する（専用入力形は設けない）。
- **チェック2（参照整合）のスキャン範囲**（§8-2）: v1 は全参照をスキャンする（識別子絞り込みの最適化は未実装）。
  偽陽性を避けるため**保守的に解決**する: 参照先 owner がセット内の別 artifact が供給するクラスで、かつその
  メンバがスーパークラス/インタフェース鎖（セット内）で見つからない場合のみ不一致として報告する。鎖が
  `java/lang/Object` 以外の**セット外（JDK/外部ライブラリ）型に到達した場合は判定保留**（報告しない）。
  `java/lang/Object` は既知の空ルートとして扱い、その自前メソッド（`toString` 等）は除外する。
- CLI 終了コード: 一致=0／不一致=1（CI ゲート）／入力不正=2。`--json` で機械可読出力。`MISMATCH` のみが失敗、
  provenance 欠落やセット外 source は `ADVISORY`（失敗にしない）。
- 対応テスト: `obfaryn-cli` の `ConsistencyCheckCliTest`（実 apply-mapping パイプラインの一致、依存再ビルドの
  stale 検出、手組み JAR による参照解決＝有効/外部/継承は非報告・未定義は報告、JSON、入力不正）。
対象読者: Obfaryn 開発者
関連: [apply-mapping.md](apply-mapping.md)（逐次難読化の2者間provenance検証）、
[multi-artifact-assembly.md](multi-artifact-assembly.md)（whole-program集約の構造的一貫性）、
[protection.md](protection.md)（`diagnose`/`abi-diff`の既存診断ライン）

> **命名方針**: 本書は[apply-mapping.md](apply-mapping.md)・[multi-artifact-assembly.md](multi-artifact-assembly.md)と同じく、
> **新規に作成する型・メンバ・フラグ・タスクの名前を規定しない**。すべて役割で記述する。
> 文中で参照の便宜上つける**仮ラベルは `〈 〉` で囲む**（例: 〈参照抽出器〉）。実際の名前は実装時に決める。
> 一方、`NameMapping`・`MappingDigest`・`MemberKey`のような**通常表記は既存コードの実在物**への参照で、これは確定した名前である。

---

## 1. 目的とスコープ

### 1.1 目的

[apply-mapping.md](apply-mapping.md)の〈ソースエントリ〉digest照合と[multi-artifact-assembly.md](multi-artifact-assembly.md)の単一`RenameTransformer`パスは、
**そのビルド1回の中でしか**整合性を保証しない。配布後に以下が起きると、どちらの既存チェックも効かない。

1. A→Bをapply-mappingで難読化した後、Aを再難読化（mapping差し替え）したがBを再ビルドし忘れる。
2. C→B1→A、C→B2→Aのダイヤモンド依存で、B1とB2が異なる時点のAのmappingを前提に別々にビルドされる。
3. CI/配布パイプラインでJARとmapping.txtの組み合わせが取り違えられる。
4. mapping.txtやJARがビルド外で（手編集・パイプラインの不具合などで）書き換わる。

本機能は、**すでに存在する複数artifactのファイル一式を入力に取り、再ビルドなしで**この4種のズレを検出する。

### 1.2 前提（適用条件）

- 入力は、各artifactの出力JARと、そのJARに対応する`.mapping.txt`（[apply-mapping.md](apply-mapping.md) §4の順引きフォーマット、
  `MappingSource`付き）の組を複数個。
- whole-program assembly（[multi-artifact-assembly.md](multi-artifact-assembly.md)）の出力一式（1本のmapping＋複数出力JAR、
  出力ごとの`MappingSource`）も同じ形で入力できる。
- mapping.txtはoriginal名を含むため、配布物には含まれない。本機能はビルド担当者が手元で（CIのリリースゲート等として）
  実行する想定。

### 1.3 非目標（Non-goals）

- ビルド中の強制（それは既存の`RenameTransformer.verifyAppliedSources`等が担う。本仕様は**ビルド後の事後監査**）。
- ファイルシステムロック・複数artifactの読み取りトランザクション（ある時点のスナップショット検査）。
- 文字列経由のリフレクション参照・invokedynamicのbootstrap引数内の動的生成名の追跡（既存`ReflectionScanner`の役割分担。
  本仕様は定数プールに現れる静的参照のみを対象にする）。
- 複数artifactの自動再ビルドや修復（検出のみ。対処は利用者が行う）。

### 1.4 位置づけ

[apply-mapping.md](apply-mapping.md)・[multi-artifact-assembly.md](multi-artifact-assembly.md)が「ビルド時に整合性を作る・守る」仕組みなのに対し、
本仕様は「作られた結果が本当に整合しているかを後から確かめる」仕組み。既存の`diagnose`/`abi-diff`と同じ診断ラインに属し、
それらの単一artifact入力をN artifact入力へ一般化する延長線にある。

---

## 2. 既存チェックとの関係（何が今は無いか）

| 既存チェック | 検証タイミング | 検証範囲 |
| --- | --- | --- |
| `RenameTransformer`のstale digest照合（[apply-mapping.md](apply-mapping.md) §8.2） | ビルド中 | そのビルドが読む〈適用ソース〉群のみ |
| `RenameTransformer`の複数適用ソース値不一致拒否（同 §13.3） | ビルド中 | そのビルドに渡された複数mappingの間のみ |
| whole-program集約の単一`RenameTransformer`パス（[multi-artifact-assembly.md](multi-artifact-assembly.md) §6.3） | ビルド中 | そのセッションの全モジュール間（構造的に保証） |
| `diagnose --jar`（[protection.md](protection.md)）のmapping-出力JAR provenance照合 | 事後・単一artifact | 1 mapping対1 JAR |
| `abi-diff`（同上） | 事後・単一artifact | 新旧2バージョンの公開面 |

**無いもの**: 複数の、別々の時点・別々のビルドで作られたartifact一式を集めて、相互の整合性を事後に検証する経路。
本仕様はこれを埋める。

---

## 3. アーキテクチャ（三種のチェック）

入力: artifactの集合（各々 {出力JAR, mapping.txt} の組、または1 assembly mapping＋N出力JARの組）。

### 3.1 チェック1: Provenance digest照合の事後一般化

各artifactのmapping本体が持つ〈ソースエントリ〉配列（`MappingSource(identifier, digest)`）について、
入力集合の中から`identifier`が一致するJARを探し、そのJARの実際のdigest（`MappingDigest.of`）と記録digestを比較する。

- 不一致 → 「このmappingはこのJARに対して作られたものではない」として報告（シナリオ1・3を検出）。
- `RenameTransformer.verifyAppliedSources`と同じ比較ロジックを、ビルドを経由せず**ファイル集合に対して直接**適用するだけで、
  新しい照合アルゴリズムは不要。

### 3.2 チェック2: クロスアーティファクト参照整合（新規実装が必要な中核）

digest照合は「mappingが正しいAを指しているか」しか見ず、「**Bの実際のバイトコードが、記録されたAのmapping通りの名前を
本当に使っているか**」は見ていない。digest照合をすり抜けるケース（手編集、ツール自体のバグ、mappingのマージミス）を
独立した経路で検出するため、バイトコードを直接読む。

1. 各artifactのJARを〈参照抽出器〉（ASMの`ClassVisitor`。`visitMethodInsn`/`visitFieldInsn`/`visitTypeInsn`等で
   owner/name/descを収集する——既存の`ReflectionScanner`/`ResourceReferenceScanner`と同種の走査）で読み、
   **他artifact由来と推定されるクラス/メンバへの参照**を抽出する。
2. 抽出した参照の`owner`が、別のartifactのmapping本体に載っているoriginal identity（`MemberKey`と同じキー形）と一致する場合、
   そのmappingが記録するoriginal→obfuscated名と、**今読んでいるバイトコードに実際に書かれている名前**を比較する。
   - 一致 → 問題なし。
   - 不一致 → 「このartifactは参照先の別版/別mappingを前提にビルドされている」という直接証拠（シナリオ2・4を検出）。
3. 参照先ownerの元クラスが**どの入力artifactのmappingにも載っていない**場合は「宣言されていない依存」として警告のみ
   （apply-mapping宣言漏れか、単なる無関係な外部ライブラリかはここでは判別できないため、拒否はしない）。

この経路はdigest照合と独立した実装なので、**apply-mapping機構自体の実装バグも検出できる**という利点がある。

### 3.3 チェック3: 同一symbolの多重定義整合

入力集合内の全artifactのmapping本体を集め、**同一original identity（`MemberKey`/クラス名/パッケージ）が
複数artifactに現れる場合**、obfuscated名が全て一致しているかを確認する。

既存の「複数適用ソースの値不一致拒否」（同一キー→同じ値はマージ、違う値は拒否）という**1ビルド内のルール**を、
artifactの集合全体に拡張するだけ。チェック2よりバイトコードを読まず軽量な一次フィルタとして機能し、
ダイヤモンド依存の不一致（シナリオ2）をmapping本体だけで素早く検出できる。

---

## 4. 公開契約（役割）

> 型名・メンバ名は規定しない。既存の単一artifact向け`diagnose`/`abi-diff`は挙動不変であること。

### 4.1 入力記述 契約

複数artifactの集合を表現できること。必要な情報:

- 各artifactの出力JARの位置、対応するmapping.txtの位置。
- whole-program assembly出力（1 mapping＋N JAR）も同じ契約で表現できること（`MappingSource`が出力ごとに1件ずつ
  付与される既存仕様と整合）。

### 4.2 検査結果 契約

3種のチェックそれぞれの結果を、既存`diagnose`の出力スタイル（original identity・関与artifact・不一致の種類・
対処レバー）に揃えて表現できること。`--json`相当の機械可読出力を持てること。

---

## 5. データモデル

新規のモデルは基本的に不要で、既存の以下をそのまま読み取り専用で使う。

| 役割 | 既存の実在物 |
| --- | --- |
| mappingのパース | `MappingFormat.parse` → `NameMapping`（`classes`/`methods`/`fields`/`packages`/`sources`） |
| digest算出 | `MappingDigest.of`（SHA-256） |
| identity比較キー | `MemberKey`（owner＋name＋desc） |
| 複数ソースの比較ロジック | `RenameTransformer.verifyAppliedSources`相当の比較（読み取り専用の再利用） |

〈参照抽出器〉（§3.2）のみが新規実装で、ASMの標準的な`ClassVisitor`訪問から
owner/name/descを収集する薄い層として位置づく。

---

## 6. 処理フロー

```
入力: artifactの集合 {JAR, mapping.txt} × N （または 1 mapping ＋ N JAR）

Step 1（チェック1）: 各artifactの〈ソースエントリ〉を、集合内の同名JARの実digestと照合。
Step 2（チェック3）: 全artifactのmapping本体を集約し、同一identityの多重定義で値一致を確認。
Step 3（チェック2）: 各artifactのJARをバイトコードスキャンし、他artifactのmapping本体と
                     参照名の実際の一致を確認（最も重い処理なので最後に置く）。

出力: original identityごとの検査結果（チェック1/2/3のどれで検出されたか・関与artifact・対処の方向）。
```

Step順は軽い処理から重い処理への並びで、早期に大半の問題（stale・多重定義）を安く検出し、
バイトコードスキャン（チェック2）は残った疑いに絞って行う設計も可能（最適化の余地、§8参照）。

---

## 7. 不変条件・エラー処理

- **スナップショット検査であり、ロックや複数artifactトランザクションは提供しない**（[AGENTS.md]の既存不変条件と同様）。
  入力集合を読んだ瞬間の状態に対する結果である。
- original名を含むmappingを読むため、**この診断自体の入出力も配布物に含めない**（既存の`diagnose`/`abi-diff`/
  `residual-leak-scan`と同じ扱い）。
- チェック2は**定数プールに現れる静的参照のみ**対象。文字列経由のリフレクション参照は`ReflectionScanner`の役割であり、
  本チェックは重複実装せずそれと役割分担する。
- 検出は**事後報告のみ**で、ビルドやCIを失敗させる・成果物を書き換える副作用は持たない（既存`abi-diff`の
  非ゼロ終了によるCI gate化と同じ姿勢で、利用側がCIに組み込む判断をする）。

---

## 8. 未決事項（実装前に決める）

1. **入力の与え方**: ディレクトリ一括指定 vs 1組ずつの繰り返しフラグ（既存`--apply-mapping FILE`の繰り返し可能な
   流儀に合わせるのが自然）。
2. **チェック2のスキャン範囲最適化**: 全参照を毎回スキャンするか、チェック1/3で問題が出たidentityに絞るか
   （実行コストと検出網羅性のトレードオフ）。
3. **whole-program assembly出力の扱い**: 1 mapping＋N JARの形を、{JAR, mapping}の組N個として内部的に展開するか、
   専用の入力形として扱うか。
4. **新規の型・メンバ・フラグ・コマンド名**: 本書は規定しない。実装着手時に決める。

---

## 9. 検証（着手時の方針）

[AGENTS.md]のテスト指針に従う（JUnit Jupiter、temp dir、bytecode妥当性＋実行時）。

- **チェック1**: A→B（apply-mapping v1）→Aをv2に再難読化→Bは再ビルドせず→staleとして検出されること。
- **チェック3**: A→B1、A→B2（同じAを別々にapply-mappingしたがB2は古いv1のまま）→値不一致が検出されること。
- **チェック2**: Bの出力JARをバイト編集してAへの参照名を手動で古い名前に書き換え→digest照合（チェック1）は
  通過するがチェック2で不一致が検出されること（改ざん・ツール実装バグのシミュレーション）。
- **whole-program assembly**: 1 mapping＋複数出力JARに対して、各出力の`MappingSource`digestとの照合
  （チェック1の特殊ケース）が効くこと。
- 検証スコープの但し書き（live Paper・全JVM/OS・CI非保証）を明記。

---

## 付録 A: 既存コードとの対応

> 以下は**実在する名前**。新規追加の命名ではない。

- mappingフォーマット単一権威: `MappingFormat`（`render`/`parse`）（[NameMapping.kt](../obfaryn-api/src/main/kotlin/com/peco2282/obfaryn/api/transformer/NameMapping.kt)）。
- 順引きモデル: `NameMapping`（`classes`/`methods`/`fields`/`packages`/`sources`）。
- 〈ソースエントリ〉: `MappingSource`（`identifier`/`digest`）。
- digest算出: `MappingDigest.of`（[MappingDigest.kt](../obfaryn-standard/src/main/kotlin/com/peco2282/obfaryn/core/mapping/MappingDigest.kt)、SHA-256）。
- 元identityキー: `MemberKey`。
- 複数ソース比較・stale判定の既存ロジック: `RenameTransformer`（`loadAppliedMappings`/`verifyAppliedSources`、
  [RenameTransformer.kt](../obfaryn-standard/src/main/kotlin/com/peco2282/obfaryn/core/rename/RenameTransformer.kt)）。
- 類似のバイトコード走査の足場: `ReflectionScanner`・`ResourceReferenceScanner`。
- 既存の事後診断ライン: `obfaryn diagnose`・`obfaryn abi-diff`（[protection.md](protection.md)）。
- whole-program集約側のprovenance: `AssemblyResult.mapping`（出力ごとの`MappingSource`、[multi-artifact-assembly.md](multi-artifact-assembly.md) §8.3）。
