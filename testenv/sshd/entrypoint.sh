#!/bin/bash
# アプリと同じ準備スクリプトを実行する。公開鍵とペアリングトークンは環境変数で渡す。
# コンテナでは Docker のポート公開のため 0.0.0.0 で待ち受ける（Mac側は 127.0.0.1 のみに公開）。
set -euo pipefail
: "${CODEROAM_PUBKEY:?CODEROAM_PUBKEY is required}"
: "${CODEROAM_PAIR_TOKEN:?CODEROAM_PAIR_TOKEN is required}"
bash /opt/coderoam/coderoam-setup.sh --listen 0.0.0.0 \
  --pubkey "$CODEROAM_PUBKEY" --pair-token "$CODEROAM_PAIR_TOKEN"
exec sleep infinity
