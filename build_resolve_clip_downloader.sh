#!/bin/zsh
set -e

swiftc -framework AppKit \
  ResolveClipDownloader.swift \
  -o ResolveClipDownloader

chmod +x ResolveClipDownloader
mkdir -p "YouTube Insight Builder.app/Contents/MacOS"
mkdir -p "YouTube Insight Builder.app/Contents/Resources"
cp ResolveClipDownloader "YouTube Insight Builder.app/Contents/MacOS/ResolveClipDownloader"
cp Info.plist "YouTube Insight Builder.app/Contents/Info.plist"
xattr -cr "YouTube Insight Builder.app"
codesign --force --deep --sign - "YouTube Insight Builder.app"

echo "Built ./ResolveClipDownloader"
echo "Built ./YouTube Insight Builder.app"
