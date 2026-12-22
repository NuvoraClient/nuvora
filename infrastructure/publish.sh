#!/usr/bin/env bash
# Run only in the approved publication job, after the artifact checks.
set -euo pipefail

test "$(bash infrastructure/check-version.sh release)" = "$VERSION"
test "$IMAGE" = ghcr.io/nuvoraclient/nuvora-server
tag="v$VERSION"
repo="repos/$GITHUB_REPOSITORY"
test "$(gh api "$repo" --jq .visibility)" = public

loginToContainerRegistry() {
  printf '%s' "$GH_TOKEN" | docker login ghcr.io -u "$GITHUB_ACTOR" --password-stdin
}

# GHCR can reject a manifest just after accepting the blobs it references.
# Retry the same upload only, never tag creation or the release itself.
pushWithBlobRetries() {
  local delay output status
  for delay in 5 10 20 0; do
    if output=$("$@" 2>&1); then
      printf '%s\n' "$output"
      return 0
    else
      status=$?
    fi
    printf '%s\n' "$output" >&2
    if (( delay == 0 )) || ! grep -Eiq 'unknown[ _-]blob|blob[ _-]unknown' <<<"$output"; then
      return "$status"
    fi
    echo "::warning::Registry reported a missing blob. Retrying this upload in ${delay}s." >&2
    sleep "$delay"
  done
}

loginToContainerRegistry
trap 'docker logout ghcr.io >/dev/null' EXIT
if docker buildx imagetools inspect "$IMAGE:$VERSION" >check.log 2>&1; then
  echo "Version already exists" >&2
  exit 1
fi
# Reject transport and authorization failures as well as existing versions.
if ! grep -Eiq 'manifest unknown|manifest_unknown|: not found$' check.log; then
  cat check.log >&2
  exit 1
fi
echo "Version $VERSION is available for publication."
for arch in amd64 arm64; do
  docker tag "nuvora-server:$arch" "$IMAGE:$GITHUB_SHA-$arch"
  pushWithBlobRetries docker push "$IMAGE:$GITHUB_SHA-$arch"
done
# New packages can be private until the owner changes visibility.
docker logout ghcr.io
for arch in amd64 arm64; do
  if ! docker buildx imagetools inspect "$IMAGE:$GITHUB_SHA-$arch"; then
    echo "::error::Anonymous access failed for $arch. Check package visibility in GHCR before retrying." >&2
    exit 1
  fi
done

# Create only. A concurrent tag creation fails instead of moving a release.
gh api --method POST "$repo/git/refs" -f ref="refs/tags/$tag" -f sha="$GITHUB_SHA"
test "$(gh api "$repo/git/ref/tags/$tag" --jq .object.sha)" = "$GITHUB_SHA"
loginToContainerRegistry
pushWithBlobRetries docker buildx imagetools create -t "$IMAGE:$VERSION" "$IMAGE:$GITHUB_SHA-amd64" "$IMAGE:$GITHUB_SHA-arm64"
docker logout ghcr.io
docker buildx imagetools inspect "$IMAGE:$VERSION" > images.txt
docker buildx imagetools inspect "$IMAGE:$VERSION" --raw | jq -e '
  [.manifests[].platform | select(.os=="linux") | .architecture] | sort == ["amd64","arm64"]'
for arch in amd64 arm64; do
  docker pull --platform "linux/$arch" "$IMAGE:$VERSION"
done
cp "Nuvora-$VERSION.apk" certificate.txt *.spdx.json notices-*.txt LICENSE images.txt docs/third-party.md docs/beta.md assets/
(cd assets && sha256sum * > SHA256SUMS && sha256sum -c SHA256SUMS)
gh release create "$tag" --verify-tag --prerelease --title "Nuvora $VERSION" --notes-file docs/beta.md assets/*

# Fetch as a public client before promoting this version to the rolling alias.
mkdir downloads
for file in assets/*; do
  name=${file##*/}
  curl -q --fail --silent --show-error --location --proto '=https' --retry 4 --retry-all-errors \
    --max-time 120 "https://github.com/$GITHUB_REPOSITORY/releases/download/$tag/$name" -o "downloads/$name"
done
cmp assets/SHA256SUMS downloads/SHA256SUMS
(cd downloads && sha256sum -c SHA256SUMS)
loginToContainerRegistry
pushWithBlobRetries docker buildx imagetools create -t "$IMAGE:beta" "$IMAGE:$VERSION"
