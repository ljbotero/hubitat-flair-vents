#!/usr/bin/env bash
# Called only by the publish job after the source commit passes CI.
set -euo pipefail

source_commit=$(git rev-parse HEAD)
if [[ "$source_commit" != "$GITHUB_SHA" ]]; then
  echo "Expected to publish tested commit $GITHUB_SHA, found $source_commit" >&2
  exit 1
fi
tag="v$VERSION"
bundle_name=${BUNDLE##*/}
tag_ref="refs/tags/$tag"

if [[ "$NEEDS_COMMIT" == true ]]; then
  git add -- packageManifest.json \
    src/hubitat-flair-vents-app.groovy \
    src/hubitat-flair-vents-driver.groovy \
    src/hubitat-flair-vents-pucks-driver.groovy \
    src/hubitat-flair-vents-room-diagnostics-driver.groovy \
    src/hubitat-flair-vents-zone-summary-driver.groovy \
    "$BUNDLE"
fi

git fetch --tags origin refs/heads/main:refs/remotes/origin/main
main_commit=$(git rev-parse refs/remotes/origin/main)
if git show-ref --verify --quiet "$tag_ref"; then
  # Recover if the branch/tag push succeeded but GitHub's release API did not.
  tagged_commit=$(git rev-parse "$tag_ref^{commit}")
  if ! git merge-base --is-ancestor "$tagged_commit" "$main_commit"; then
    echo "Existing $tag does not point to a commit on main" >&2
    exit 1
  fi
  if [[ "$NEEDS_COMMIT" == true ]]; then
    if [[ "$(git rev-parse "$tagged_commit^")" != "$source_commit" ]] ||
        ! git diff --cached --quiet "$tagged_commit" -- . ":(exclude)$BUNDLE"; then
      echo "Existing $tag does not match this merge's release commit" >&2
      exit 1
    fi
    # The archive timestamp can differ on a rerun. Always publish the exact
    # archive already committed to main, after checking its source contents.
    mkdir -p "$RUNNER_TEMP/tagged-beta"
    tagged_bundle="$RUNNER_TEMP/tagged-beta/$bundle_name"
    git cat-file blob "$tagged_commit:$BUNDLE" > "$tagged_bundle"
    python3 tools/release_beta.py verify-bundle --version "$VERSION" "$tagged_bundle"
    BUNDLE="$tagged_bundle"
  elif [[ "$tagged_commit" != "$source_commit" ]]; then
    echo "Existing $tag does not match this merge's prepared beta" >&2
    exit 1
  fi
else
  if [[ "$NEEDS_COMMIT" == true ]]; then
    if [[ "$main_commit" != "$source_commit" ]]; then
      echo "Main advanced from tested commit $source_commit to $main_commit. Publish the newer merge instead." >&2
      exit 1
    fi
    git -c user.name='github-actions[bot]' \
      -c user.email='41898282+github-actions[bot]@users.noreply.github.com' \
      commit -m "chore(release): publish beta $VERSION [skip ci]"
    git tag "$tag"
    # The version update and tag land together, or neither lands. The GitHub
    # token prevents the resulting push from triggering this workflow again.
    git push --atomic origin HEAD:refs/heads/main "$tag_ref"
  else
    # HPM already received this prepared bundle when the source landed on main.
    # Announce the same tested commit even if a later merge advanced main.
    if ! git merge-base --is-ancestor "$source_commit" "$main_commit"; then
      echo "Tested prepared beta commit $source_commit is no longer on main" >&2
      exit 1
    fi
    git tag "$tag"
    git push origin "$tag_ref"
  fi
fi

title="Flair Vents beta $VERSION"
notes="$RUNNER_TEMP/release-notes.md"
if gh release view "$tag" --json isDraft,isPrerelease,assets > "$RUNNER_TEMP/existing-release.json"; then
  release="$RUNNER_TEMP/existing-release.json"
  if ! jq -e '.isPrerelease' "$release" >/dev/null; then
    echo "Existing $tag release is not a prerelease" >&2
    exit 1
  fi
  if jq -e --arg bundle "$bundle_name" '.assets | any(.name == $bundle)' "$release" >/dev/null; then
    gh release download "$tag" --pattern "$bundle_name" --output "$RUNNER_TEMP/published-beta.zip"
    cmp "$BUNDLE" "$RUNNER_TEMP/published-beta.zip"
  elif jq -e '.isDraft' "$release" >/dev/null; then
    gh release upload "$tag" "$BUNDLE"
  else
    echo "Existing $tag prerelease is missing its bundle" >&2
    exit 1
  fi
  if jq -e '.isDraft' "$release" >/dev/null; then
    gh release edit "$tag" --draft=false --prerelease --latest=false
  fi
else
  gh release create "$tag" "$BUNDLE" --verify-tag --prerelease --latest=false \
    --title "$title" --notes-file "$notes"
fi
