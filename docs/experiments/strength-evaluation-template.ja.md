# <機能> 強度評価(テンプレート)

このファイルを `docs/experiments/<feature>-evaluation.md` にコピーし、すべての `TODO` を埋めてください。
`<!-- eval:... -->` マーカーは残してください。これらは言語非依存で、
[`scripts/strength-evaluation-check.py`](../../scripts/strength-evaluation-check.py) が完成度の確認に使います。
この段落は削除してください。方法とゲートは [strength-evaluation.md](../strength-evaluation.ja.md) を参照。

## 機能と主張

<!-- eval:feature-and-claim -->
TODO — 機能が何をするか、そして行う強度/耐性の主張を正確に(例: 「算術中心のメソッドの復元コストを上げる」、
あるいは「装飾のみ、耐性の主張はしない」)。

## 主張の強さ

<!-- eval:claim-strength -->
TODO — 次のいずれか: `informational`、`moderate`、`strong`。`strong` 主張は下の blind-recovery セクションの
記入も必須です。

## 対象と対照

<!-- eval:target-and-control -->
TODO — テスト対象の正確なメソッド/単位と、その対照(通常は機能を無効にした同一ビルドが対照)。選択から外した
メソッドがあればその理由も。

## コスト軸(実測)

<!-- eval:cost-axis -->
TODO — 実測コストを来歴つきで。該当する `scripts/performance/` ツールを実行し、カードを合成する:

```bash
python3 scripts/strength-cost-card.py --feature <feature> --record docs/experiments/<feature>-evaluation.md \
  --results build/performance/results.json
```

定常レイテンシ比、cold-start 比、アロケーション差、出力サイズ比、必要ならエンジンプロセスコストを、各々ソース
ツールと host/commit つきで記録する。計測しなかった軸は 0 ではなく明示的なギャップとして記す。

## 復元コスト(構造的・正直)

<!-- eval:recovery-cost -->
TODO — 構造的な復元コストの記述。次を含める:

- **事前登録した読解率ルーブリック**: 各対象の観測可能な挙動(条件、戻り値、状態への副作用)を評価前に固定し、
  復元率(`N/N 項目`、`M/M メソッド`);
- 機能が強いた解析ステップと、JAR に**何が残るか**の**構造的記述**;
- **明示的な「採点しない」リスト**: 解析者の wall-clock/工数、元の名前と意図、一般化は率に含めない。

攻撃者の wall-clock/コストのベンチマークを**捏造しないこと**。

## ブラインド復元(`strong` 主張の場合のみ必須)

<!-- eval:blind-recovery -->
TODO(主張の強さが `strong` なら必須。そうでなければ「N/A — strong 主張ではない」と記す) — ブラインド JAR
単体手動復元: 出力 JAR のみを渡された独立評価役(名前・mapping・ソース・テスト条件・他評価役の結果は渡さない)。
プロトコルと復元率を記録する。

## 判断

<!-- eval:decision -->
TODO — 採用 / 見送り / スコープ指針つきで採用。上の両軸(復元コストに対して秤にかけたコスト)に基づき、変換が
どれほど複雑に見えるかではなく決める。正直な限界(この評価が立証しなかったこと)を記す。
