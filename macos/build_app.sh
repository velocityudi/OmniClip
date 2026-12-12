#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$SCRIPT_DIR"

swift build -c release
BIN_DIR="$(swift build -c release --show-bin-path)"
EXECUTABLE="$BIN_DIR/OmniClip"

APP_DIR="$SCRIPT_DIR/build/OmniClip.app"
rm -rf "$APP_DIR"
mkdir -p "$APP_DIR/Contents/MacOS" "$APP_DIR/Contents/Resources" "$APP_DIR/Contents/Frameworks"

cp "$EXECUTABLE" "$APP_DIR/Contents/MacOS/OmniClip"
cp "$SCRIPT_DIR/Resources/Info.plist" "$APP_DIR/Contents/Info.plist"
chmod +x "$APP_DIR/Contents/MacOS/OmniClip"

WEBRTC_FRAMEWORK=""
if [ -d "$BIN_DIR/WebRTC.framework" ]; then
    WEBRTC_FRAMEWORK="$BIN_DIR/WebRTC.framework"
elif [ -d "$SCRIPT_DIR/.build/artifacts/webrtc/WebRTC/WebRTC.xcframework/macos-arm64_x86_64/WebRTC.framework" ]; then
    WEBRTC_FRAMEWORK="$SCRIPT_DIR/.build/artifacts/webrtc/WebRTC/WebRTC.xcframework/macos-arm64_x86_64/WebRTC.framework"
fi

if [ -n "$WEBRTC_FRAMEWORK" ]; then
    cp -R "$WEBRTC_FRAMEWORK" "$APP_DIR/Contents/Frameworks/WebRTC.framework"
    if ! otool -l "$APP_DIR/Contents/MacOS/OmniClip" | grep -q "@executable_path/../Frameworks"; then
        install_name_tool -add_rpath "@executable_path/../Frameworks" "$APP_DIR/Contents/MacOS/OmniClip"
    fi
    codesign --force --deep --sign - "$APP_DIR/Contents/Frameworks/WebRTC.framework"
fi

codesign --force --deep --sign - "$APP_DIR"
echo "Built $APP_DIR"
