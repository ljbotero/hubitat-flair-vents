# Beta releases

The **Gradle tests** job checks the next beta's manifest, version constants, and ZIP before running the suite. It does this for the GitHub test merge commit on a pull request targeting `main` and again for the actual push to `main`. Add a changelog section with the next version, a date, and a description before merging:

```markdown
## [0.243] - YYYY-MM-DD (Beta / Early Release channel)

> Describe what changed for users.
```

If the branch keeps the current beta version, the workflow updates the app and all four bundled drivers to the next version, updates the HPM beta manifest fields, and builds the ZIP. If the branch already prepares that next beta, the workflow validates its version constants and ZIP and publishes that same version. Stable releases are managed manually.

HPM reads the manifest and bundle from `main` as soon as a prepared beta merges. Require **Gradle tests** on PRs with the branch up to date with `main`. During initial setup, manually verify the same check against the current base before merging a prepared beta if the rule is still being configured.

The publishing job writes an automatic beta release commit and tag with the repository's GitHub token. The release commit carries the tested merge's prepared files, but the new commit itself has no GitHub check because pushes from that token do not start another workflow. If branch protection requires checks on direct pushes, it needs to allow the authorized release publisher to write the generated commit. Where the rules cannot allow that exception, commit the prepared beta in the PR so the workflow only needs to push a tag. A GitHub prerelease uses the matching changelog section and includes the exact ZIP from the tagged source.

To get a distinct beta for every merge, let each automated version bump finish before merging the next PR. The publishing jobs run one at a time, but GitHub can merge another PR while an earlier job is testing. When `main` advances before an automatic bump lands, the older job stops and the newer merge supplies the next version and its changelog. A prepared beta already on `main` can still be tagged if a later merge has advanced the branch. If the git push succeeded but creating the GitHub prerelease failed, rerun the failed job to finish publishing the verified tag.
