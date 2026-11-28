# Code Roam 開発用テストSSHサーバー（標準ターミナルVMの代替。実機の代わりにはならない）
# 標準ターミナルVMに合わせ Debian bookworm・ユーザー droid・パスワード無し sudo を再現する。
FROM debian:bookworm-slim

RUN apt-get update \
 && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      sudo openssh-server git tmux curl ca-certificates python3 procps \
 && rm -rf /var/lib/apt/lists/* \
 && useradd -m -s /bin/bash droid \
 && echo 'droid ALL=(ALL) NOPASSWD:ALL' > /etc/sudoers.d/droid \
 && chmod 440 /etc/sudoers.d/droid

COPY --chmod=755 entrypoint.sh /usr/local/bin/entrypoint.sh
USER droid
WORKDIR /home/droid
ENTRYPOINT ["/usr/local/bin/entrypoint.sh"]
