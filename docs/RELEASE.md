# リリース手順（GitHub Releases）

## 1. 署名鍵の作成（依頼者が一度だけ、Mac で実施）
```sh
keytool -genkeypair -v -keystore ~/coderoam-release.jks -alias coderoam \
  -keyalg RSA -keysize 4096 -validity 10000
```
- パスワードはパスワードマネージャに保存。**鍵ファイルとパスワードをリポジトリに入れない**（`.gitignore` で `*.jks` 除外済み）。
- 鍵を失うと同じアプリとして更新できなくなるため、`~/coderoam-release.jks` を安全な場所にバックアップする。

## 2. GitHub Secrets 登録（Settings → Secrets and variables → Actions）
| 名前 | 値 |
|---|---|
| `CODEROAM_KEYSTORE_BASE64` | `base64 -i ~/coderoam-release.jks \| pbcopy` で得た文字列 |
| `CODEROAM_KEYSTORE_PASSWORD` | キーストアのパスワード |
| `CODEROAM_KEY_ALIAS` | `coderoam` |
| `CODEROAM_KEY_PASSWORD` | 鍵のパスワード |

## 3. 公開
`git tag v0.1.0 && git push origin v0.1.0` → `release.yml`（P5-1 で作成）が署名済み APK を Releases に添付する。
versionCode = X*10000 + Y*100 + Z（`vX.Y.Z`）。
