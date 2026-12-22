# 保護強度の評価

新しい保護強度機能をリリースする前に、それが本当に価値を持つかを判断するためのフレームワークです。
「複雑に見える」ことは強度の証拠ではありません。手の込んだ変換でもすぐに復元され得るし、一見安価でも実際に
解析コストを上げることがあります。このフレームワークは、その問いを 2 つの軸の証拠で答えることを強制します
— 機能が課す**コスト**(実測)と、解析者に課す**復元コスト**(構造的かつ正直に記述)です。そして、強度機能の
マージの前提として、記入済みの評価レコードを必須にします。

単一の「強度スコア」は作りません。各軸は異なるワークロードで異なるものを測るため、1 つの数値に潰すと、この
フレームワークが防ごうとしているまさにその近道を再現してしまいます。判断は両軸を合わせて読みます。ツールは
証拠を並べ、それが揃っているかを確認するだけです。

スコープと限界は [performance.md](performance.ja.md) と同じ姿勢です。コスト軸は合成的でホスト依存(1 台の
マシンでの相対的・再現可能な数値であり、絶対的な保証ではない)、復元コスト軸は解析者の手間の構造的で正直な
記述であり、**捏造した攻撃者の時間/コストのベンチマークではありません**。どちらの軸も、実際の Paper /
Spring Boot の挙動、すべての JVM/OS の組み合わせ、商用準備性を立証しません。これが一般化する前例は
[experiments/limited-vm-recovery-evaluation.md](experiments/limited-vm-recovery-evaluation.md) で、
まさにこの姿勢を適用し、ある機能が実用的な耐性を与えないと結論して採用を見送りました。

## 2 つの軸

### コスト軸(実測)

[`scripts/performance/`](../scripts/performance) の既存ツールを再利用します。各ツールは異なるコストの問いに
答えます(実行方法は [performance.md](performance.ja.md))。いずれかが当てはまる場合、新しい計測機構を作らない
でください。

| コストの問い | ツール | 数値 |
| --- | --- | --- |
| 1 パスの定常 per-call オーバーヘッド | `obfaryn-benchmarks`(JMH) | 同一の非難読化メソッドに対する JIT ウォーム済み per-call ns |
| ワークロード全体のレイテンシ＋アロケーション＋初回 cold ＋出力サイズ | `scripts/performance/run.py` | 複数フォークの p50/p95/p99 と cold 比、bytes/tick、ケース別 JAR サイズ |
| 単独の VM ディスパッチコスト | `scripts/performance/virtualization.py` | 仮想化版 vs 平文の複数フォーク percentile と per-call アロケーション |
| エンジンのプロセスフットプリント(変換時) | `scripts/performance/process.py` | wall/CPU 時間、peak RSS、GC 活動、出力バイト数 |

`run.py` は **cold-start を独立した比**として報告します(ウォーム percentile とは別)。リンク済み
`invokedynamic` サイトの定常コストと、その 1 回限りの cold-link コストは別の軸であり、[AGENTS.md] と
[performance.md](performance.ja.md) のとおり `--prelink-calls` は初回利用のリンク/JIT コストを**排除しません**。
また**ケースごとの出力 JAR サイズ**を、レイテンシ数値と同じビルド上で記録するため、1 つの機能についてサイズと
速度が一緒に動きます。

[`scripts/strength-cost-card.py`](../scripts/strength-cost-card.py) は、これらツールが既に書いた
`results.json` から機能のコスト軸を 1 枚のカードに合成します(ベンチマークは実行しません)。定常レイテンシ、
cold-start、アロケーション、出力サイズ、エンジンプロセスコストを 1 つのビューに正規化し、各数値のソースツール
と host/commit の来歴を保ち、裏付けファイルのない軸は推測せず**ギャップ**として報告し、合成スコアは決して
出しません:

```bash
python3 scripts/strength-cost-card.py --feature my-feature \
  --claim "算術中心のメソッドの復元コストを上げる" \
  --record docs/experiments/my-feature-evaluation.md \
  --results build/performance/results.json \
  --results build/performance-process/results.json
```

### 復元コスト軸(構造的・正直)

この軸は意図的に**捏造した攻撃者ベンチマークではありません** — 「攻撃者なら N 時間かかる」といった捏造の
wall-clock は作りません。前例の方法に倣います:

- **事前登録した読解率ルーブリック**: 各対象の観測可能な挙動(条件、戻り値、状態への副作用)を評価前に固定して
  列挙し、何項目復元されたか(`N/N 項目`)を採点します。
- 機能が強いる解析ステップ(どのラッパー/デコーダを見つけ、どの変換を逆算し、何を追跡する必要があるか)と、
  JAR に**何が残るか**の**構造的な記述**。
- **明示的な「採点しない」リスト**: 解析者の wall-clock/工数、元の変数名と意図、他メソッドへの一般化は率に
  含めません。これを明記することが採点を正直に保ちます。

逆コンパイラを標的とする機能では、`scripts/decompiler-resilience.py` がこの軸へ再現可能・バージョン固定の
入力を1つ供給します: 元JAR/難読化JARの組に対する CFR・Vineflower・Procyon の再コンパイル復元の**低下量**
(ベースライン − 難読化後)。これは構造的記述を補完するものであって置き換えるものではなく、強度スコアでも
ありません。測るのは構造化逆コンパイラのみ(バイトコード直読系は対象外)なので、そこでの低下量はそれらの
ツールについての証拠であって、解析者を阻止した証明ではありません。

厳密さは**機能が行う主張によって段階化**します:

- **informational / moderate** の主張: 上記の構造的な復元コスト記述とルーブリックをすべての機能で必須とします。
- **strong** な耐性主張はさらに、前例と同様の**ブラインド JAR 単体手動復元**を必須とします — 出力 JAR のみを
  渡された独立評価役(名前・mapping・ソース・テスト条件・他評価役の結果は渡さない)。誰もブラインドで破ろうと
  していない strong 主張は証拠になりません。

## ゲート: 完成したレコードなしに強度機能はマージできない

すべての保護強度候補機能は、[experiments/strength-evaluation-template.ja.md](experiments/strength-evaluation-template.ja.md)
のテンプレートから書き起こした完成済み評価レコードを伴い、`docs/experiments/` にコミットされます。レコードは
両軸、計測の来歴、判断行(採用 / 見送り / スコープ指針つきで採用)を含みます。

レコードの必須セクションは言語非依存の `<!-- eval:... -->` マーカーで印づけされ、英語版と日本語版の両方で同じ
チェックが効きます。[`scripts/strength-evaluation-check.py`](../scripts/strength-evaluation-check.py) が
機械的ゲートです。レコードが存在し、各必須セクションが記入済み(空でも `TODO` プレースホルダでもない)こと、
`strong` 主張なら blind-recovery セクションも記入済みであることを検証します。判定するのは存在と完成であって、
機能が強いかどうか**ではありません**(それはレコードを読む人間の判断)。終了ステータスは `obfaryn abi-diff`
に倣い(0 完成、1 未完成でギャップを列挙)、終了コードでマージ前/CI チェックに組み込めます:

```bash
python3 scripts/strength-evaluation-check.py docs/experiments/my-feature-evaluation.md
```

**チェックリスト — 強度機能をマージする前に:**

1. 機能に合う `scripts/performance/` ツールでコスト軸を実測する。
2. コストカード(`strength-cost-card.py`)を合成し、その数値を来歴つきで評価レコードに記録する。
3. 復元コスト軸を記入する: ルーブリック、構造的記述、明示的な非採点リスト。機能が **strong** 主張をするなら、
   ブラインド JAR 単体手動復元を実施して記録する。
4. 両軸に基づいて判断行を書く(見かけの複雑さではない)。
5. レコードに対し `strength-evaluation-check.py` を実行する。終了コード 0 でなければならない。

低コストそれ自体は採用を正当化せず、高コストそれ自体は強度を証明しません。判断は、復元コストに対して秤にかけた
コストであり、記録されるものであって前提にするものではありません。

## 既存のデータ点をこのフレームワークで表す

Obfaryn が既に示している数値は上記のコスト軸で表現されます。各機能の復元コスト軸は、その機能自身の評価
レコードが持つ記述です。

| 機能 | コスト軸(実測) | 参照 |
| --- | --- | --- |
| 軽量制御フロー | 定常 per-call ~6ns → ~8ns(JMH) | [performance.md](performance.ja.md) |
| メソッド仮想化 | dispatch 支配の形で VM ディスパッチ ~14×、~40 B/call | [performance.md](performance.ja.md) |
| コール間接化 / prelink | サイトがリンクされれば定常オーバーヘッドは計測不能。cold-link と site 数バウンドの prelink コストは別軸で、prelink は初回利用のリンク/JIT コストを排除しない | [performance.md](performance.ja.md)、[AGENTS.md] |
| hardened number obfuscation(Pro) | occurrence あたり ~900×(roundtrip ~15ns → ~13.5µs/call)。per-occurrence コストが重いので、ホットパスから外してスコープする | 各機能のコストノートに正直に明記 |

これらはフレームワークが強制する点を示します。ほとんど定常コストを持たないものもあれば、occurrence あたり
~900× かかるものもあり、いずれの場合も、リリースする判断と、どこにスコープするかは、その実測コストを構造的な
復元コストの記述と秤にかけて決まるのであって、変換がどれほど凝って見えるかではありません。

[AGENTS.md]: ../AGENTS.md
