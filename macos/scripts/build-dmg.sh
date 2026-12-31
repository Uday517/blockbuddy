#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
CORE_DIR="$ROOT_DIR/core"
MACOS_DIR="$ROOT_DIR/macos"
DIST_DIR="$MACOS_DIR/dist"
APP_BUNDLE="$DIST_DIR/BlockBuddy.app"
DMG_PATH="$DIST_DIR/BlockBuddy-macOS.dmg"

echo "==> 1. Building zero-dependency Rust core (release, size-optimized)..."
(cd "$CORE_DIR" && cargo build --release)

echo "==> 2. Building native Swift macOS app statically linked with Rust core..."
(cd "$MACOS_DIR" && swift build -c release --disable-sandbox --product BlockBuddy)

BINARY_PATH="$MACOS_DIR/.build/release/BlockBuddy"
if [[ ! -f "$BINARY_PATH" ]]; then
  echo "Error: Release binary not found at $BINARY_PATH" >&2
  exit 1
fi

echo "==> 3. Creating BlockBuddy.app bundle..."
rm -rf "$DIST_DIR"
mkdir -p "$APP_BUNDLE/Contents/MacOS" "$APP_BUNDLE/Contents/Resources"
cp "$BINARY_PATH" "$APP_BUNDLE/Contents/MacOS/BlockBuddy"
chmod +x "$APP_BUNDLE/Contents/MacOS/BlockBuddy"

echo "==> 4. Generating native vector AppIcon.icns..."
swift "$MACOS_DIR/scripts/generate-icon.swift" "$APP_BUNDLE/Contents/Resources/AppIcon.icns"

cat > "$APP_BUNDLE/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>en</string>
    <key>CFBundleDisplayName</key>
    <string>BlockBuddy</string>
    <key>CFBundleExecutable</key>
    <string>BlockBuddy</string>
    <key>CFBundleIconFile</key>
    <string>AppIcon</string>
    <key>CFBundleIdentifier</key>
    <string>com.blockbuddy.macos</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>BlockBuddy</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>1.0.0</string>
    <key>CFBundleVersion</key>
    <string>1</string>
    <key>LSMinimumSystemVersion</key>
    <string>13.0</string>
    <key>NSHighResolutionCapable</key>
    <true/>
    <key>NSAppleEventsUsageDescription</key>
    <string>BlockBuddy inspects the active browser tab URL to enforce Safe Browsing and focus schedules.</string>
    <key>CFBundleURLTypes</key>
    <array>
        <dict>
            <key>CFBundleURLName</key>
            <string>com.blockbuddy.muse</string>
            <key>CFBundleURLSchemes</key>
            <array>
                <string>blockbuddy</string>
            </array>
        </dict>
    </array>
</dict>
</plist>
PLIST

echo "==> 5. Ad-hoc signing BlockBuddy.app..."
codesign --force --deep --sign - "$APP_BUNDLE"

echo "==> 6. Creating drag-and-drop BlockBuddy-macOS.dmg..."
DMG_STAGE="$DIST_DIR/dmg_stage"
mkdir -p "$DMG_STAGE"
cp -R "$APP_BUNDLE" "$DMG_STAGE/"
ln -s /Applications "$DMG_STAGE/Applications"

hdiutil create \
  -volname "BlockBuddy" \
  -srcfolder "$DMG_STAGE" \
  -ov -format UDZO \
  "$DMG_PATH"

rm -rf "$DMG_STAGE"

echo ""
echo "✅ Done!"
echo "   App bundle: $APP_BUNDLE ($(du -sh "$APP_BUNDLE" | awk '{print $1}'))"
echo "   Installer:  $DMG_PATH ($(du -sh "$DMG_PATH" | awk '{print $1}'))"
echo "   Binary:     $(ls -lh "$APP_BUNDLE/Contents/MacOS/BlockBuddy" | awk '{print $5}')"
