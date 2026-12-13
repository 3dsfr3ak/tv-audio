#!/usr/bin/env bash
set -euo pipefail

project=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
upstream=https://github.com/seancheung/airplayer.git
revision=374f2545fbb0927c566921e76a03c68827dc93a1

if [[ $# != 2 ]]; then
    echo "Usage: $0 /path/to/tv-audio-debug.keystore /path/to/tv-audio-video.apk" >&2
    exit 2
fi
keystore=$(realpath -- "$1")
output=$(realpath -m -- "$2")
scratch=$(mktemp -d)
container=
cleanup() {
    if [[ -n "$container" ]]; then podman rm "$container" >/dev/null || true; fi
    rm -rf -- "$scratch"
}
trap cleanup EXIT

git init -q "$scratch/source"
git -C "$scratch/source" fetch --quiet --depth=1 "$upstream" "$revision"
git -C "$scratch/source" checkout --quiet --detach FETCH_HEAD
git -C "$scratch/source" submodule update --init --recursive --depth=1 --jobs=4
git -C "$scratch/source" apply --check "$project/video/airplayer.patch"
git -C "$scratch/source" apply "$project/video/airplayer.patch"

# The advertised model decides what the sender offers. macOS only offers "use as a
# separate display" for a receiver that claims to be an Apple TV, so the value can be
# overridden for experiments without touching the pinned sources.
if [[ -n "${VIDEO_MODEL:-}" ]]; then
    sed -i "s/#define GLOBAL_MODEL    \"AppleTV3,2\"/#define GLOBAL_MODEL    \"${VIDEO_MODEL}\"/" \
        "$scratch/source/app/src/main/cpp/third_party/UxPlay/lib/global.h"
    grep -q "GLOBAL_MODEL    \"${VIDEO_MODEL}\"" \
        "$scratch/source/app/src/main/cpp/third_party/UxPlay/lib/global.h"
fi

awk '/^FROM sdk AS apk/{exit} {print}' "$project/Dockerfile" > "$scratch/Containerfile"
cat "$project/video/Dockerfile.stage" >> "$scratch/Containerfile"
podman build --network=host --jobs=1 --secret "id=debug_keystore,src=$keystore" \
    --target video-apk --iidfile "$scratch/image-id" --file "$scratch/Containerfile" "$scratch/source"
container=$(podman create "$(cat "$scratch/image-id")")
podman cp "$container:/work/app/build/outputs/apk/release/app-release.apk" "$output"
