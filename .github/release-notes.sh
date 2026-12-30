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

### 👉 $(link vert-dl-release.apk) · $(size vert-dl-release.apk)

Open the file to install it, and allow installs from your browser or file manager if Android asks. It updates an older vert-dl and keeps your downloads and settings.

**Requires** Android 8.0 or newer · \`arm64-v8a\`, \`armeabi-v7a\` or \`x86_64\`

<details>
<summary><b>🌐 Supported sources</b></summary>

YouTube and Shorts · TikTok · Instagram · Facebook · Bilibili · Pixeldrain · MEGA · GoFile · Google Drive · HLS / DASH streams · direct HTTP and FTP links

</details>

<details>
<summary><b>🛠️ Debug build and SHA-256 checksums</b></summary>

$(link vert-dl-debug.apk) · $(size vert-dl-debug.apk) · for testing and troubleshooting, installs as a separate app

\`\`\`
$(cd "$DIST" && sha256sum vert-dl-release.apk vert-dl-debug.apk)
\`\`\`

</details>

---

Build ${BUILD} · [README]($REPO_URL#readme) · [Report an issue]($REPO_URL/issues)${PREV:+ · [Full changelog]($REPO_URL/compare/$PREV...$TAG)}
NOTES
