# groupId 移行 設計（`com.peco2282.obfaryn` → `com.obfaryn`）— groupId のみ

> ローカル作業用・未コミット（TODO.md と同じ扱い）。B は `[undecided]`。これは「やると決めたら」の手順書。
> 最終更新: 2026-12-07

## 0. スコープと非スコープ
- **スコープ**: Maven の **groupId のみ**を `com.peco2282.obfaryn` → `com.obfaryn` に。artifactId（`obfaryn-api`/`obfaryn-core`/…）は**不変**。
- **非スコープ（重要）**: Java/Kotlin の**パッケージ名** `com.peco2282.obfaryn.*` は**変えない**。パッケージ改名は
  ソースレベルの破壊的変更＝SPI 全崩壊で、別次元の重さ。ここでは一切触らない（将来の別判断）。
- 目的: 公式サイト/org/Pro 階層が揃った今、表に出る座標を所有ドメイン `obfaryn.com` 由来に揃え「個人色」を外す。
  API は非破壊（座標だけが変わる）。

## 1. 前提（Sonatype 側）
- `com.obfaryn` 名前空間を Central で取得（`obfaryn.com` を DNS TXT で検証）。審査リードタイムあり。
- 旧 `com.peco2282`（検証済）は**維持**。relocation POM を旧座標で publish するため必要。

## 2. 変える物
- ビルドの `group`（現 `com.peco2282.obfaryn`）→ `com.obfaryn`。新座標: `com.obfaryn:obfaryn-api:<v>` 等。
- 以降のリリースは新 groupId で publish。
- **relocation POM**: 旧座標 `com.peco2282.obfaryn:<artifact>` に、まだ publish していない**新しい版**を1つ予約し、
  その版として Maven の `<distributionManagement><relocation>` POM を publish する（Central の既存版 POM は
  差し替え不能なため、既存の最終版を上書きすることはできない）。新規に旧座標を引く利用者はこの relocation 版へ
  誘導される（警告＋リダイレクト）。旧版にピン留めした利用者は自動では追従しないため、この relocation 版の番号か
  新座標のいずれを指定すべきかを明示して告知する。

## 3. 変えない物
- パッケージ名 `com.peco2282.obfaryn.*`（§0 の非スコープ）。
- `META-INF/services/…` の ServiceLoader 登録（中身は**パッケージ名**であり groupId ではない）→ 不変。
- artifactId・モジュール構成・公開 API シグネチャ。

## 4. 波及更新（座標を参照している箇所の一括置換）
- **OSS**: README / README.ja の導入スニペット、Maven Central バッジ座標、docs Quickstart と Gradle 設定例、
  `install.sh`/`install.ps1`（座標参照があれば）、検証スクリプトの既定座標
  （`scripts/verify-published-artifacts.py` の default coords、`scripts/verify-api-compatibility.py` の対象モジュール）。
- **Gradle plugin**: plugin id（`plugins { id "…" }`）を動かすかは**別判断**（利用者の `plugins {}` を壊す）。
  推奨: **plugin id は据え置き**、または同一リリースで plugin marker も relocation。→ 未決（§8）。
- **Pro（Obfaryn-Pro）**: groupId `com.peco2282.obfaryn.pro` → `com.obfaryn.pro` に追従。
  公開ミラー `maven.obfaryn.com` の 404 ブロックパス `com/peco2282/obfaryn/pro` → `com/obfaryn/pro`、
  `docs/pro-distribution-design.md` の consume/publish スニペットも更新。

## 5. リリース手段
- **単独の意図的リリースで一括実施**。API は互換だが座標変更を明示するため **メジャー（例 2.0.0）** を推奨
  （relocation を「イベント」として分かりやすく）。
- 手順: 新 groupId 発行 → 新座標で 2.0.0 を publish → 旧座標 `com.peco2282.obfaryn:*` に予約した新しい版（既存版の上書きではない）として relocation POM を publish → 波及更新を同一リリースに含める。

## 6. 検証
- `verify-published-artifacts.py --version 2.0.0`（新座標）で解決できる。
- **旧座標の relocation 版**（予約した新しい版番号）を引いて relocation 警告＋新座標へのリダイレクトが効くことを確認。
- `abi-diff` は緑のまま（API 不変、座標のみ差）。
- Pro: 新 groupId で publish → `repo.obfaryn.com` 認証 200 / `maven.obfaryn.com` 新パス 404 を再確認。

## 7. リスク / 注意
- Central 名前空間検証のリードタイム（先に着手）。
- 旧・新 2 名前空間の併存保守（旧は relocation 専用）。
- 既公開版は取り下げ不可だが**旧座標は動き続ける**ので実害は小さい。
- バッジ/検索に新旧 2 座標が出る（旧は relocated 表示）。

## 8. 未決事項
- 最終 groupId 文字列（`com.obfaryn` で確定か、他案 `io.obfaryn` 等）。
- **Gradle plugin id を動かすか**（動かすと `plugins {}` が破壊的 → 慎重に）。
- 目標バージョン番号（2.0.0 を充てるか）。
- パッケージ名改名は**本設計の対象外**。やるなら更に別の大型設計。

## 9. やらない判断でも可
`com.peco2282.obfaryn` 継続は正当な選択（個人 groupId の成功 OSS は多数）。本書は「移行すると決めた場合」の最小手順。
採用規模スナップショット（2026-12 Central: unique sources ~354 / 推定組織 ~数十、ただし CI/プロキシ/クラウド込みの上限）は
「今が比較的安い」裏付けだが、移行はもう無コストではない点に留意。
