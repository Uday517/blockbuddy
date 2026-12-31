#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
echo "==> Building zero-dependency BlockBuddy Linux binary..."
(cd "$ROOT_DIR/desktop" && cargo build --release)

BIN="$ROOT_DIR/desktop/target/release/blockbuddy"
echo "==> Installing to /usr/local/bin/blockbuddy (requires sudo)..."
sudo install -m 755 "$BIN" /usr/local/bin/blockbuddy

echo "==> Installing systemd user service..."
/usr/local/bin/blockbuddy install-service

echo "==> Syncing Always-On Safe Browsing to /etc/hosts..."
sudo /usr/local/bin/blockbuddy sync-hosts

echo ""
echo "✅ BlockBuddy installed on Linux!"
echo "   Dashboard: http://127.0.0.1:48271"
echo "   CLI:       blockbuddy status"
