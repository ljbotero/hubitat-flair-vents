# Beta releases

The **Gradle tests** job checks the next beta's manifest, version constants, and ZIP before running the suite. Prepare the candidate in the PR before it is merged: update the app and all four bundled driver version constants, HPM beta manifest fields, changelog, and the next beta ZIP. The PR check verifies these against the exact base commit and refuses to build or bump anything after merge. Add a changelog section with the next version, a date, and a description:

```markdown
## [0.243] - YYYY-MM-DD (Beta / Early Release channel)

> Describe what changed for users.
```

Build the ZIP with `python3 tools/build_bundle.py --version 0.243`, then run `python3 tools/release_beta.py verify-bundle --version 0.243 bundles/flair-vents.v0.243.zip`. The Gradle tests job also checks the candidate ZIP against the source files and confirms that stable HPM metadata and every existing bundle remain unchanged. Stable releases are managed manually.

HPM reads the manifest and bundle from `main` as soon as a prepared beta merges. Protect `main` by requiring a pull request, requiring the **Gradle tests** check, requiring branches to be up to date before merge, and disallowing bypasses. This repository does not use a merge queue, so GitHub branch protection must ensure the passing check belongs to the latest `main` base at merge time; the workflow cannot close a check-to-merge race by itself.

After the prepared PR merges, the publishing job tags that tested commit and creates the GitHub prerelease with the exact ZIP already on `main`. It does not create or push a release commit. If a later merge advances `main` while an earlier publish job runs, the earlier prepared commit can still be tagged if it remains in `main` history. If tag creation succeeds but GitHub prerelease creation fails, rerun the failed job; it validates the existing tag and completes or repairs the prerelease publication.

To get a distinct beta for every merge, prepare each PR against the latest beta version on `main` and keep it up to date through merge. Publishing jobs run one at a time. Each push event validates its prepared commit against the previous main commit and publishes only the matching next version; a stale candidate fails validation and must be rebased/reprepared.
