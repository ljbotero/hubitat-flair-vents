# Beta releases

A pull request targeting `main` runs the Gradle suite. A push to `main`, including a merge, checks the next beta release before testing and publishing it. Before merging, add a changelog section with the next version, a date, and a description, for example:

```markdown
## [0.243] - YYYY-MM-DD (Beta / Early Release channel)

> Describe what changed for users.
```

If the branch keeps the current beta version, the workflow updates the app and all four bundled drivers to the next version, updates the HPM beta manifest fields, and builds the ZIP. If the branch already prepares that next beta, the workflow validates its version constants and ZIP and publishes that same version. Stable releases are managed manually.

The publishing job writes the beta release commit and tag to `main` with the repository's GitHub token. A prepared beta needs only a tag. A GitHub prerelease uses the matching changelog section and includes the exact ZIP from the tagged source. Repository branch and tag rules must allow the workflow token to push these refs.

If `main` advances during an earlier run, the earlier run stops before publishing an obsolete candidate. Review the newest run and its changelog. If the git push succeeded but creating the GitHub prerelease failed, rerun the failed job to finish publishing the verified tag.
