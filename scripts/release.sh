#!/usr/bin/env bash
# Publishes a release of Shizuku-wanam on GitHub, which the app's update check finds.
#
#   SHIZUKU_KS_FILE=/path/key.jks SHIZUKU_KS_ALIAS=alias scripts/release.sh [notes file]
#
# Raises wanam_release in gradle.properties in a commit of its own, builds and signs the APK from
# it, tags it v<version>, pushes master and the tag, and publishes the release with the APK and
# its SHA-256. The key's password is asked for, or taken from SHIZUKU_KS_PASS; it is never written
# anywhere. The release is published with gh when it is installed and signed in, otherwise with
# the GitHub API and a token in GITHUB_TOKEN (a fine-grained one, with Contents: write on the
# repository).
set -euo pipefail

REPO=wanam/Shizuku
# The certificate releases are signed with: one signed with any other could not update the app.
CERT_SHA256=5e67ee955bcd2388c67b7dd2a60e6f9459b48ad48b6baea42b5d1c331d051a16

cd "$(dirname "$0")/.."
die() { echo "release: $*" >&2; exit 1; }

notes_file=${1:-}
[[ -z $notes_file || -r $notes_file ]] || die "can't read $notes_file"
[[ -n ${SHIZUKU_KS_FILE:-} && -r $SHIZUKU_KS_FILE ]] || die "set SHIZUKU_KS_FILE to the keystore"
[[ -n ${SHIZUKU_KS_ALIAS:-} ]] || die "set SHIZUKU_KS_ALIAS to the key's alias"
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
if command -v gh >/dev/null && gh auth status >/dev/null 2>&1; then
    use_gh=1
else
    use_gh=0
    [[ -n ${GITHUB_TOKEN:-} ]] || die "install and sign in to gh, or set GITHUB_TOKEN"
fi

# From what is on GitHub: master as pushed, with nothing more here and nothing changed.
[[ $(git symbolic-ref --short HEAD) == master ]] || die "not on master"
[[ -z $(git status --porcelain --untracked-files=no) ]] || die "uncommitted changes"
[[ -z $(git -C api status --porcelain --untracked-files=no) ]] || die "uncommitted changes in api"
git fetch -q origin master
[[ $(git rev-parse HEAD) == $(git rev-parse origin/master) ]] || die "master differs from origin/master: push or pull first"

major=$(sed -n 's/^ *api_version_major *= *\([0-9]*\).*/\1/p' api/manifest.gradle)
current=$(sed -n 's/^wanam_release=\([0-9]*\)$/\1/p' gradle.properties)
[[ -n $major && -n $current ]] || die "can't read the version"
next=$((current + 1))
version="$major.6.0-wanam.$next"
tag="v$version"
if git rev-parse -q --verify "refs/tags/$tag" >/dev/null || [[ -n $(git ls-remote --tags origin "refs/tags/$tag") ]]; then
    die "$tag exists already"
fi

if [[ -z ${SHIZUKU_KS_PASS:-} ]]; then
    read -rsp "Password of $SHIZUKU_KS_FILE: " SHIZUKU_KS_PASS
    echo
fi
export SHIZUKU_KS_PASS

dist=$(mktemp -d)
release_commit=
pushed=0
cleanup() {
    rm -rf "$dist"
    # Stopped before anything reached GitHub: the release commit and tag are taken back.
    if [[ -n $release_commit && $pushed == 0 && $(git rev-parse HEAD) == "$release_commit" ]]; then
        git tag -d "$tag" >/dev/null 2>&1 || true
        git reset -q --soft HEAD~1 && git restore --staged --worktree gradle.properties
        echo "release: stopped; took back the release commit" >&2
    fi
}
trap cleanup EXIT

echo "Releasing Shizuku-wanam $version"
sed -i "s/^wanam_release=$current\$/wanam_release=$next/" gradle.properties
git commit -q -m "release: Shizuku-wanam $version" -- gradle.properties
release_commit=$(git rev-parse HEAD)

./gradlew --no-daemon --no-configuration-cache -q :manager:clean :manager:assembleRelease
apk=manager/build/outputs/apk/release/shizuku-v$version-release.apk
[[ -f $apk ]] || die "no $apk"
build_tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)
cert=$("$build_tools/apksigner" verify --print-certs "$apk" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[[ $cert == "$CERT_SHA256" ]] || die "$apk is signed with ${cert:-no certificate}, not the release key"

asset="Shizuku-wanam-$version.apk"
cp "$apk" "$dist/$asset"
(cd "$dist" && sha256sum "$asset" > "$asset.sha256")
{
    [[ -n $notes_file ]] && { cat "$notes_file"; echo; }
    echo "Shizuku-wanam $version, signed with the certificate SHA-256 \`$CERT_SHA256\`."
    echo
    echo "Installs over an earlier Shizuku-wanam. Official Shizuku is signed with another key: uninstall it first."
} > "$dist/notes.md"

git tag -a "$tag" -m "Shizuku-wanam $version"
# Both or neither: a failed push leaves nothing on GitHub, and the commit is taken back.
git push -q --atomic origin master "refs/tags/$tag"
pushed=1

if [[ $use_gh == 1 ]]; then
    gh release create "$tag" --repo "$REPO" --title "Shizuku-wanam $version" --notes-file "$dist/notes.md" \
        --verify-tag "$dist/$asset" "$dist/$asset.sha256"
else
    api() { curl -fsS -H @<(printf 'Authorization: Bearer %s\n' "$GITHUB_TOKEN") \
        -H "Accept: application/vnd.github+json" -H "X-GitHub-Api-Version: 2022-11-28" "$@"; }
    body=$(python3 -I -c 'import json,sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[2], "body": open(sys.argv[3]).read()}))' \
        "$tag" "Shizuku-wanam $version" "$dist/notes.md")
    release_id=$(api -X POST "https://api.github.com/repos/$REPO/releases" --data-binary "$body" \
        | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["id"])')
    for f in "$asset" "$asset.sha256"; do
        api -X POST -H "Content-Type: application/octet-stream" --data-binary "@$dist/$f" \
            "https://uploads.github.com/repos/$REPO/releases/$release_id/assets?name=$f" >/dev/null
    done
fi
echo "Published https://github.com/$REPO/releases/tag/$tag"
