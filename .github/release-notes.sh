#!/usr/bin/env bash
# Prints the release page text. Highlights come from release-notes.md;
# edit that file for each release. Usage: release-notes.sh TAG BUILD [PREVIOUS_TAG]
set -euo pipefail
TAG="$1" BUILD="$2" PREV="${3:-}"
REPO_URL="https://github.com/${GITHUB_REPOSITORY:-rzzzrrx/vert-dl}"
DIST="${DIST:-dist}"
size() { awk -v b="$(stat -c %s "$DIST/$1")" 'BEGIN { printf "%.0f MB", b / 1048576 }'; }
link() { echo "[\`$1\`]($REPO_URL/releases/download/$TAG/$1)"; }

cat "$(dirname "$0")/release-notes.md"
cat <<NOTES

## 📥 Download

| File | Use it for | Size |
| :--- | :--- | ---: |
| $(link vert-dl-release.apk) | **Everyday use (recommended)** | $(size vert-dl-release.apk) |
| $(link vert-dl-debug.apk) | Testing and troubleshooting. Installs as a separate app | $(size vert-dl-debug.apk) |

**Requires** Android 8.0 or newer · \`arm64-v8a\`, \`armeabi-v7a\` or \`x86_64\`

**To install:** download the release APK, open it, and allow installs from your browser or file manager if Android asks.

## 🌐 Supported sources

YouTube and Shorts · TikTok · Instagram · Facebook · Bilibili · Pixeldrain · MEGA · GoFile · Google Drive · HLS / DASH streams · direct HTTP and FTP links

<details>
<summary><b>🔒 SHA-256 checksums</b></summary>

\`\`\`
$(cd "$DIST" && sha256sum vert-dl-release.apk vert-dl-debug.apk)
\`\`\`

</details>

---

Build ${BUILD} · [README]($REPO_URL#readme) · [Report an issue]($REPO_URL/issues)${PREV:+ · [Full changelog]($REPO_URL/compare/$PREV...$TAG)}
NOTES
