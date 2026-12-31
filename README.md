# BlockBuddy — Ultra-Low-Battery Local Android App & Website Blocker

**BlockBuddy** is a 100% local, native Kotlin Android focus & digital-wellbeing blocker engineered for **near-zero battery drain**, **always-on Safe Browsing content protection**, and **AI-gated unlocks (Muse)** during active schedules and focus timers.

---

## Core Guarantees

1. **Lowest Possible Battery Consumption (Native Kotlin, Zero Polling)**
   - **Event-Driven Accessibility Service (`BlockBuddyAccessibilityService`)**: Zero background loops, zero `Handler.postDelayed` polling, zero wake locks. Ignores `TYPE_WINDOW_CONTENT_CHANGED` for all non-browser apps (0 ms overhead). Multi-window / split-screen aware. Reads policy from an `AtomicReference<BlockPolicySnapshot>` with zero disk I/O on the hot path.
   - **Dual-Stack IPv4 + IPv6 DNS-Only Local VPN (`BlockBuddyVpnService`)**: Routes **only** the virtual DNS IPs (`10.215.173.2/32` and `fd00:1:fd00:1:fd00:1:fd00:2/128`) through TUN — **never** `0.0.0.0/0` or `::/0`. Normal HTTPS, video, messaging, and app traffic bypasses the VPN at native kernel speed with 0% proxy battery drain. Includes a **512-entry LRU DNS cache** (0 radio wakeup for repeat lookups) and **DoH canary/bootstrap blocking** (`use-application-dns.net`, `dns.google`, etc.) so browsers respect the local DNS shield.
   - **Single-Shot Re-Lock Alarm (`UnlockExpiryReceiver`)**: Zero timers when idle; schedules a single exact `AlarmManager` wakeup only when a temporary Muse unlock is actively counting down.

2. **Always-On Safe Browsing & Content Safety Shield**
   - Indefinite 24/7 enforcement with **no schedule, no toggle, and no AI unlock override**.
   - Four defense-in-depth layers across **all installed browsers** (dynamically discovered via `PackageManager` + 30+ explicit view-ID profiles):
     1. Curated built-in restricted-domain suffix blocklist (Aho-Corasick O(n) matcher + percent-decoding & zero-width char stripping to defeat URL obfuscation).
     2. Restricted-category TLD filtering.
     3. Browser address-bar URL & query heuristics across Chrome, Brave, Firefox, Edge, Samsung Internet, Opera, Vivaldi, DuckDuckGo, Kiwi, Cromite, and newly installed browsers.
     4. Self-healing **AdGuard Family Private DNS** (`family.adguard-dns.com`, zero VPN icon, auto-fallback on captive/public Wi-Fi) or optional dual-stack local DNS-only VPN (`94.140.14.15` / `94.140.15.16`).

3. **Tamper-Locked Schedules, Timers & Anti-Tamper**
   - Supports same-day (e.g. `08:00 – 23:00`), 24-hour, and overnight schedules (e.g. `22:00 – 06:00`) with 1-tap presets and quick website chips.
   - Active schedules and running Focus Timers **cannot be edited, disabled, or deleted** from the UI while enforcing.
   - **Device Admin** uninstall protection, **Quick Settings Tile**, and **Anti-Tamper Settings Guard** (blocks Force Stop, Clear Storage/Data, Accessibility/VPN disable, Private DNS, Date & Time clock tampering, and `chrome://flags` / `about:config`).

4. **Muse AI-Only Unlocks (100% Local — 3 Local Channels)**
   - **Built-in Local Muse Gatekeeper**: Strict Socratic offline engine with **anti-jailbreak detection**, **60–90s denial cooldowns**, and **daily unlock budgets** — or optionally wired to a local on-device LLM on `http://127.0.0.1:<port>` (Ollama / llama.cpp / Termux) with a built-in connection tester.
   - **Localhost HTTP/JSON Bridge (`http://127.0.0.1:48271`, 0% idle CPU)**: HMAC-SHA256 authenticated `GET /v1/status`, `POST /v1/unlock`, and `POST /v1/lock` (so Muse can also proactively lock you in!).
   - **External AI Assistant Broadcast IPC (`com.blockbuddy.action.MUSE_UNLOCK`) & Deep Link (`blockbuddy://muse/unlock`)** with ±120s timestamp window and single-use nonce replay protection.

---

## External AI Assistant (Muse) Integration

Copy your generated **Shared Secret** from the **Muse AI** tab in BlockBuddy.

### Signature Formula

```text
payload   = "<lowercase_target>|<duration_minutes>|<unix_timestamp_sec>|<unique_nonce>"
signature = HMAC_SHA256_HEX(shared_secret_hex, payload)
```

### Trigger via Android Broadcast Intent (Termux / Tasker / External Muse App)

```bash
# Example Python snippet to trigger a 10-minute unlock for X (com.twitter.android)
python3 - <<'EOF'
import hashlib, hmac, subprocess, time, uuid

SECRET = "PASTE_YOUR_SHARED_SECRET_HEX"
TARGET = "com.twitter.android"   # or "x.com"
TYPE   = "APP"                   # or "DOMAIN"
MINS   = 10
TS     = int(time.time())
NONCE  = uuid.uuid4().hex[:12]
REASON = "Urgent client DM reply"

payload = f"{TARGET.lower()}|{MINS}|{TS}|{NONCE}".encode()
sig = hmac.new(SECRET.encode(), payload, hashlib.sha256).hexdigest()

subprocess.run([
    "am", "broadcast",
    "-a", "com.blockbuddy.action.MUSE_UNLOCK",
    "-n", "com.blockbuddy/.service.MuseBridgeReceiver",
    "--es", "target", TARGET,
    "--es", "target_type", TYPE,
    "--ei", "duration_minutes", str(MINS),
    "--el", "timestamp", str(TS),
    "--es", "nonce", NONCE,
    "--es", "signature", sig,
    "--es", "reason", REASON,
    "--es", "assistant_name", "Muse",
    "--ez", "launch_after", "true",
], check=True)
EOF
```

### Trigger via Deep Link

```text
blockbuddy://muse/unlock?target=x.com&type=DOMAIN&duration=10&ts=1735420000&nonce=abc12345&sig=<hmac_hex>&reason=Urgent+work+link
```

> **Note:** Even with a valid HMAC-SHA256 signature from Muse, any always-on Safe Browsing restricted domain or app is **hard-rejected**.

---

## Building & Installing

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Install via ADB
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### First-Time Device Setup (1 minute)
1. Open **BlockBuddy** → **Shield** tab.
2. Enable **App & Browser URL Shield** (Accessibility Service).
3. Tap **Start** on **Local DNS-Only VPN Shield**.
4. Tap **Activate** on **Uninstall Protection (Device Admin)** and **Allow** on **Battery Unrestricted**.
5. Configure your schedules (e.g. `08:00 – 23:00`) on the **Schedules** tab, then arm **Anti-Tamper Settings Guard**.

---

## Cross-Platform Rust Core (`core/`), macOS (`macos/`), Windows & Linux (`desktop/`)

BlockBuddy is architected around a **zero-dependency Rust core (`core/`, `blockbuddy-core`)** compiled with `opt-level = "z"` + LTO and exposed over a C ABI (`core/include/blockbuddy_core.h`) for **minimal RAM, 0% idle CPU, and true cross-platform reach**:

| Platform | Architecture | Footprint | Highlights |
| :--- | :--- | :--- | :--- |
| **Shared Core (`core/`)** | Pure Rust (`0` external crates) | **378 KB** `.dylib` | O(n) Aho-Corasick (`304` embedded Safe Browsing domains), FIPS 180-4 SHA-256 + HMAC-SHA256, schedule evaluator, offline Socratic Muse + `BB-XXXX` verdict parser, `/etc/hosts` merger |
| **macOS (`macos/`)** | Native SwiftUI + AppKit + static `libblockbuddy_core.a` | **2.3 MB** binary / **2.1 MB** `.dmg` | Zero-polling `NSWorkspace` app blocker, browser URL & Muse Web tab watcher, Anti-Tamper guard, floating Block Overlay, Menu Bar Extra, `LaunchAgent`, `blockbuddy://` deep links |
| **Linux & Windows (`desktop/`)** | Pure Rust daemon + CLI + embedded local Web UI | **445 KB** binary (~2–4 MB RAM) | Pure-Rust `/proc` (Linux) & `taskkill` (Windows) app blocker, OS hosts + DNS flush (`resolvectl` / `ipconfig`), `systemd` / Windows Scheduled Task installer, `http://127.0.0.1:48271` dashboard & HMAC API |
| **Android (`app/`)** | Native Kotlin + Accessibility + DNS-only Local VPN | **1.2 MB** release APK | Event-driven Accessibility shield, dual-stack DNS-only VPN, AdGuard Family Private DNS, Device Admin uninstall guard, Muse broadcast/HTTP/deep-link bridge |

### Building & Packaging

```bash
# 1. Rust core unit tests (0 external crates)
(cd core && cargo test)

# 2. macOS Native App + DMG installer
(cd macos && swift run --disable-sandbox BlockBuddySelfTest)
./macos/scripts/build-dmg.sh

# 3. Linux (builds 445 KB binary, installs systemd service & syncs /etc/hosts)
./desktop/scripts/install-linux.sh

# 4. Windows (PowerShell — builds blockbuddy.exe, installs ONLOGON task & syncs hosts)
.\desktop\scripts\install-windows.ps1
```

Automated CI builds for **Linux, Windows, macOS (DMG), and Android (APK)** run on every push via `.github/workflows/release.yml`.