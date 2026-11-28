#!/usr/bin/env bash
# Prepare a versioned release locally:
#   scripts/release.sh 1.0.1
#
# Moves CHANGELOG.md [Unreleased] entries to [1.0.1], increments APP_VERSION_CODE and sets
# APP_VERSION_NAME in gradle.properties, runs scripts/check.sh --fix, commits, and tags v1.0.1.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [[ $# -ne 1 ]]; then
    echo "Usage: scripts/release.sh <semver>   (e.g. 1.0.1)" >&2
    exit 2
fi

if [[ -n "$(git status --porcelain)" ]]; then
    echo "ERROR: working tree must be clean before preparing a release." >&2
    exit 1
fi

VERSION="$(python3 -c 'import sys; from pathlib import Path; sys.path.insert(0, "scripts"); import changelog; print(changelog.normalize_version(sys.argv[1]))' "$1")"
TAG="v${VERSION}"

if git rev-parse -q --verify "refs/tags/${TAG}" >/dev/null; then
    echo "ERROR: git tag ${TAG} already exists." >&2
    exit 1
fi

python3 "$ROOT/scripts/changelog.py" prepare "$VERSION" --bump-code
"$ROOT/scripts/check.sh" --fix

git add CHANGELOG.md gradle.properties
git commit -m "Release ${TAG}"
git tag -a "$TAG" -m "BullSkanr ${TAG}"

echo "Created commit and annotated tag ${TAG}."
echo "Review with 'git show HEAD', then push to trigger the GitHub Release workflow:"
echo "  git push origin HEAD ${TAG}"
