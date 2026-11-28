#!/bin/bash
# Code Roam VM setup script (Phase 0 draft — 実機未検証)
#
# Code Roam アプリがコピーした準備コマンドから実行される。利用者がターミナルから
# アプリへ何かをコピーし返す必要はない（v0.7 ペアリング方式, DECISIONS ADR-20）。
#
# ローカル（Android標準ターミナルのDebian VM）:
#   - Code Roam 専用sshdを専用設定・専用PIDで起動。既存の sshd_config / 既存sshdには触れない。
#   - 公開鍵認証のみ、rootログイン禁止、実行ユーザーのみ許可。
#   - 認証前バナーに公開情報 `CODEROAM1|<user>|<port>` を出す（アプリがユーザー名を知るため）。
#   - Claude Code を公式ネイティブインストーラで導入する（未導入時のみ、失敗しても接続準備は完了扱い。ADR-37）。
#     ログインは導入とは別に、利用者が `claude` を起動して行う。
# 外部SSH（--external）:
#   - sshd・パッケージには触れず、公開鍵の登録とペアリング証明の作成のみ行う。sudo不要。
# 共通:
#   - ~/.coderoam/hostkey-proof に各ホスト鍵指紋のペアリング証明を書く（600）。
#     proof = sha256("CODEROAM1-HOSTKEY\n<SHA256指紋>\n<pair-token>\n")
#
# 使い方:
#   bash setup.sh --pubkey '<ssh-ed25519 ...>' --pair-token <43文字> [--port 2222] [--listen 127.0.0.1] [--skip-claude]
#   bash setup.sh --external --pubkey '<ssh-ed25519 ...>' --pair-token <43文字>
#   bash setup.sh --start [--listen 0.0.0.0] | --status | --uninstall
#
# 冪等: 何度実行しても同じ状態になる。秘密鍵・パスワードは扱わない。

set -euo pipefail

VERSION=1
PORT=2222
LISTEN="127.0.0.1"; LISTEN_SET=0   # P0-02（Pixel 8a）で 127.0.0.1 待受が転送されることを確認済み（ADR-17）。0.0.0.0 は検証目的でのみ指定する。
PUBKEY=""
TOKEN=""
MODE="install"
INSTALL_CLAUDE=1
CLAUDE_INSTALLER_URL="https://claude.ai/install.sh"   # 公式手順 https://code.claude.com/docs/en/setup

CONF=/etc/ssh/sshd_config.coderoam
BANNER=/etc/ssh/coderoam_banner
PIDFILE=/run/coderoam-sshd.pid
HOSTKEY=/etc/ssh/ssh_host_ed25519_key
STATE_DIR="$HOME/.coderoam"
PROOF="$STATE_DIR/hostkey-proof"
MARK="coderoam-managed"

die()  { echo "[error] $*" >&2; exit 1; }
info() { echo "[ok] $*"; }

while [ $# -gt 0 ]; do
  case "$1" in
    --pubkey)     PUBKEY="${2:-}"; shift 2 ;;
    --pair-token) TOKEN="${2:-}"; shift 2 ;;
    --port)       PORT="${2:-}"; shift 2 ;;
    --listen)     LISTEN="${2:-}"; LISTEN_SET=1; shift 2 ;;
    --external)   MODE="external"; shift ;;
    --skip-claude) INSTALL_CLAUDE=0; shift ;;
    --start)      MODE="start"; shift ;;
    --status)     MODE="status"; shift ;;
    --uninstall)  MODE="uninstall"; shift ;;
    *) die "unknown option: $1" ;;
  esac
done

# ---- 1. 事前検査 ----------------------------------------------------------
[ "$(id -u)" -ne 0 ] || die "rootではなく通常ユーザーで実行してください"
USER_NAME="$(id -un)"
[[ "$USER_NAME" =~ ^[a-z_][a-z0-9_-]{0,31}$ ]] || die "unsupported user name: $USER_NAME"

pid_running() { [ -f "$PIDFILE" ] && sudo kill -0 "$(sudo cat "$PIDFILE")" 2>/dev/null; }

register_key() {
  mkdir -p "$HOME/.ssh" && chmod 700 "$HOME/.ssh"
  touch "$HOME/.ssh/authorized_keys" && chmod 600 "$HOME/.ssh/authorized_keys"
  local key_body comment
  key_body="$(echo "$PUBKEY" | awk '{print $1" "$2}')"
  comment="$(echo "$PUBKEY" | awk '{print $3}')"
  if grep -qF "$key_body" "$HOME/.ssh/authorized_keys"; then
    info "public key already registered"
  else
    echo "$key_body ${MARK}-${comment}" >> "$HOME/.ssh/authorized_keys"
    info "public key registered"
  fi
}

# 引数のホスト公開鍵それぞれについて証明を1行ずつ書く（外部SSHはどの鍵が提示されるか不明なため全鍵）
write_proof() {
  mkdir -p "$STATE_DIR" && chmod 700 "$STATE_DIR"
  local tmp; tmp="$(mktemp "$STATE_DIR/proof.XXXXXX")"
  local n=0 pub fp
  for pub in "$@"; do
    [ -r "$pub" ] || continue
    fp="$(ssh-keygen -lf "$pub" | awk '{print $2}')"
    [[ "$fp" =~ ^SHA256:[A-Za-z0-9+/]{43}$ ]] || continue
    printf 'CODEROAM1-HOSTKEY\n%s\n%s\n' "$fp" "$TOKEN" | sha256sum | awk '{print $1}' >> "$tmp"
    n=$((n + 1))
  done
  [ "$n" -gt 0 ] || { rm -f "$tmp"; die "ホスト公開鍵を読めません"; }
  chmod 600 "$tmp" && mv "$tmp" "$PROOF"
  info "pairing proof written ($n host key(s))"
}

require_key_and_token() {
  [[ "$PUBKEY" =~ ^ssh-ed25519\ [A-Za-z0-9+/]{68}\ [A-Za-z0-9._@-]{1,64}$ ]] \
    || die "--pubkey は 'ssh-ed25519 <base64> <comment>' 形式で指定してください"
  [[ "$TOKEN" =~ ^[A-Za-z0-9_-]{43}$ ]] || die "--pair-token の形式が不正です"
}

UNIT=/etc/systemd/system/coderoam-sshd.service

# systemd が動いていれば（標準ターミナルVMは systemd あり）専用ユニットで常駐させ、VM起動時に自動起動する。
# コンテナ等 systemd が無い環境では直接起動する。
has_systemd() { [ -d /run/systemd/system ] && command -v systemctl >/dev/null; }

start_sshd() {
  local sshd; sshd="$(command -v sshd || echo /usr/sbin/sshd)"
  sudo mkdir -p /run/sshd
  sudo "$sshd" -t -f "$CONF" || die "sshd -t failed（設定検査エラー）"
  if has_systemd; then
    local tmpu; tmpu="$(mktemp)"
    cat > "$tmpu" <<EOF
# Managed by Code Roam setup. Separate from Debian's ssh.service, which is left untouched.
[Unit]
Description=Code Roam dedicated sshd
After=network.target

[Service]
ExecStartPre=/usr/bin/mkdir -p /run/sshd
ExecStartPre=${sshd} -t -f ${CONF}
ExecStart=${sshd} -D -f ${CONF}
Restart=on-failure

[Install]
WantedBy=multi-user.target
EOF
    sudo install -m 644 -o root -g root "$tmpu" "$UNIT"
    rm -f "$tmpu"
    sudo systemctl daemon-reload
    sudo systemctl enable coderoam-sshd.service >/dev/null 2>&1 || true
    sudo systemctl restart coderoam-sshd.service || die "coderoam-sshd の起動に失敗しました（ポート競合の可能性: $PORT）"
    sleep 1
    systemctl is-active --quiet coderoam-sshd.service || die "coderoam-sshd が起動直後に終了しました"
    info "coderoam sshd (systemd, auto-start) listening on $LISTEN:$PORT"
    return
  fi
  if pid_running; then
    sudo kill "$(sudo cat "$PIDFILE")" || true
    sleep 1
  fi
  sudo "$sshd" -f "$CONF" || die "sshd の起動に失敗しました（ポート競合の可能性: $PORT）"
  sleep 1
  pid_running || die "sshd が起動直後に終了しました"
  info "coderoam sshd listening on $LISTEN:$PORT"
}

done_message() {
  echo
  echo "✅ 準備が完了しました。Code Roam に戻ってください。"
  echo "   ポート $1 の転送を許可するか尋ねられたら「許可」を選んでください。"
  echo "   通知が出ない場合は、ターミナル右上の ⚙ →「ポート管理」で $1 をオンにしてください。"
  echo "   （この画面から Code Roam へ何かをコピーする必要はありません）"
}

case "$MODE" in
  status)
    if has_systemd && [ -f "$UNIT" ]; then systemctl is-active coderoam-sshd.service || true; fi
    if pid_running; then info "running (pid $(sudo cat "$PIDFILE"))"; else echo "[--] not running"; fi
    [ -f "$CONF" ] && grep -E '^(Port|ListenAddress)' "$CONF"
    [ -f "$PROOF" ] && info "pairing proof present"
    exit 0 ;;
  uninstall)
    if has_systemd && [ -f "$UNIT" ]; then
      sudo systemctl disable --now coderoam-sshd.service >/dev/null 2>&1 || true
      sudo rm -f "$UNIT" && sudo systemctl daemon-reload
    fi
    if pid_running; then sudo kill "$(sudo cat "$PIDFILE")" || true; fi
    sudo rm -f "$CONF" "$BANNER" "$PIDFILE" 2>/dev/null || true
    if [ -f "$HOME/.ssh/authorized_keys" ]; then
      grep -v " ${MARK}-" "$HOME/.ssh/authorized_keys" > "$HOME/.ssh/authorized_keys.tmp" || true
      chmod 600 "$HOME/.ssh/authorized_keys.tmp"
      mv "$HOME/.ssh/authorized_keys.tmp" "$HOME/.ssh/authorized_keys"
    fi
    [ -f "$HOME/.bashrc" ] && sed -i '/# coderoam-managed$/d' "$HOME/.bashrc"
    rm -rf "$STATE_DIR"
    info "removed Code Roam sshd config, process, keys and proof (openssh-server package is kept)"
    exit 0 ;;
  start)
    [ -f "$CONF" ] && command -v sudo >/dev/null || die "未セットアップです。Code Roam の準備コマンドを実行してください"
    PORT="$(awk '/^Port /{print $2}' "$CONF")"
    if [ "$LISTEN_SET" -eq 1 ]; then
      case "$LISTEN" in 127.0.0.1|0.0.0.0|::1) ;; *) die "invalid listen address: $LISTEN" ;; esac
      sudo sed -i "s/^ListenAddress .*/ListenAddress ${LISTEN}/" "$CONF"
      info "ListenAddress -> $LISTEN"
    fi
    start_sshd
    done_message "$PORT"
    exit 0 ;;
  external)
    require_key_and_token
    command -v ssh-keygen >/dev/null || die "ssh-keygen がありません（OpenSSHが必要です）"
    command -v sha256sum >/dev/null || die "sha256sum がありません"
    register_key
    write_proof /etc/ssh/ssh_host_*_key.pub
    echo
    echo "✅ 登録が完了しました。Code Roam に戻ってください。"
    exit 0 ;;
esac

# ---- ローカル（標準ターミナルVM） ------------------------------------------
require_key_and_token
[[ "$PORT" =~ ^[0-9]+$ ]] && [ "$PORT" -ge 1024 ] && [ "$PORT" -le 65535 ] || die "invalid port: $PORT"
case "$LISTEN" in 127.0.0.1|0.0.0.0|::1) ;; *) die "invalid listen address: $LISTEN" ;; esac
grep -qi debian /etc/os-release 2>/dev/null || die "Debian以外は未対応です"
command -v sudo >/dev/null || die "sudo がありません"

avail_kb="$(df -Pk "$HOME" | awk 'NR==2{print $4}')"
[ "${avail_kb:-0}" -ge 524288 ] || die "空き容量が512MiB未満です"

# ---- 2. 最小パッケージ --------------------------------------------------
# 注: openssh-server 導入で Debian 標準の ssh.service（22番）も起動しうるが、触れない（ADR-22）。
missing=()
for p in openssh-server git tmux curl ca-certificates; do dpkg -s "$p" >/dev/null 2>&1 || missing+=("$p"); done
if [ ${#missing[@]} -gt 0 ]; then
  info "installing: ${missing[*]}（sudo の承認が必要です）"
  sudo apt-get update
  sudo DEBIAN_FRONTEND=noninteractive apt-get install -y "${missing[@]}"
fi
[ -f "$HOSTKEY" ] || sudo ssh-keygen -q -t ed25519 -N "" -f "$HOSTKEY"

# ---- 3. 公開鍵登録（既存鍵は削除しない・重複追加しない） ----------------
register_key

# ---- 4. 専用sshd設定（既存の sshd_config は読み込まない） ----------------
tmp="$(mktemp)"
printf 'CODEROAM%s|%s|%s\n' "$VERSION" "$USER_NAME" "$PORT" > "$tmp"
sudo install -m 644 -o root -g root "$tmp" "$BANNER"
cat > "$tmp" <<EOF
# Managed by Code Roam setup v${VERSION}. Do not edit; rerun setup.sh instead.
Port ${PORT}
ListenAddress ${LISTEN}
HostKey ${HOSTKEY}
PidFile ${PIDFILE}
Banner ${BANNER}
PermitRootLogin no
PubkeyAuthentication yes
PasswordAuthentication no
KbdInteractiveAuthentication no
AuthenticationMethods publickey
AllowUsers ${USER_NAME}
UsePAM yes
X11Forwarding no
AllowAgentForwarding no
AllowTcpForwarding local
PermitTunnel no
GatewayPorts no
ClientAliveInterval 30
ClientAliveCountMax 4
Subsystem sftp internal-sftp
EOF
sudo install -m 644 -o root -g root "$tmp" "$CONF"
rm -f "$tmp"

# ---- 5. ペアリング証明（専用sshdが提示するホスト鍵のみ） ------------------
write_proof "$HOSTKEY.pub"

start_sshd

# ---- 6. Claude Code（任意。失敗しても接続準備は完了扱い） ------------------
ensure_local_bin_path
claude_found() { command -v claude >/dev/null 2>&1 || [ -x "$HOME/.local/bin/claude" ]; }
# ~/.local/bin を対話シェルの PATH に載せる（Debian の ~/.profile はログイン時に存在した場合のみ追加するため）。冪等。
ensure_local_bin_path() {
  local line='case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) export PATH="$HOME/.local/bin:$PATH" ;; esac  # coderoam-managed'
  touch "$HOME/.bashrc"
  grep -qF '# coderoam-managed' "$HOME/.bashrc" || printf '\n%s\n' "$line" >> "$HOME/.bashrc"
}
if [ "$INSTALL_CLAUDE" -eq 1 ]; then
  if claude_found; then
    info "Claude Code: already installed"
  else
    info "installing Claude Code（公式インストーラ）"
    if curl -fsSL "$CLAUDE_INSTALLER_URL" | bash; then
      claude_found && info "Claude Code installed" || echo "[warn] Claude Code の導入を確認できませんでした（Code Roam から後で再試行できます）"
    else
      echo "[warn] Claude Code の導入に失敗しました（通信を確認し、準備コマンドを再実行してください）"
    fi
  fi
fi

done_message "$PORT"
if [ "$INSTALL_CLAUDE" -eq 1 ] && claude_found; then
  echo "   Claude Code のログインは Code Roam から接続後、または このターミナルで「claude」を実行して行えます。"
fi
