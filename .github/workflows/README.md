# Extension builds

Pull requests and manual checks build both RWML extension packs and the unified client extension
archives with per-module content-addressed fragments. Publishing a GitHub Release starts one
workflow run, attaches the thin base archives, transition tombstone, and manifest to that release,
uploads new content-addressed `rwpp-part-*.jar` fragments to `rwpp-runtimes`, and refreshes
Cloudflare R2 (`extensions/registry.json`).

The R2 step requires the repository secrets `R2_ENDPOINT`, `R2_ACCESS_KEY_ID` and
`R2_SECRET_ACCESS_KEY`. The optional repository variable `R2_BUCKET` defaults to `rwpp`.
Push the source commit before tagging a release, because CI builds from the tag and
cannot see an uncommitted working tree.

The build resolves `rwml-core` and `game-lib` at the version pinned in `gradle/libs.versions.toml`.

## GitHub Pages Maven Repository (`maven.rwpp-team.top`)

The `publish-maven` job runs for a published, stable GitHub Release and publishes `rwpp-api-bom`,
all 16 `rwpp-api-*` modules, and all 8 `rwpp-api-ui-*` modules (each at its independent version
declared in `gradle/module-versions.properties`) to a dedicated GitHub Pages repository served at
`https://maven.rwpp-team.top`.

- **Secrets & variables**:
  - `secrets.MAVEN_DEPLOY_KEY` (required): write-enabled SSH deploy key registered strictly on the
    target Maven repository (`RWPP-Team/maven`), so CI can push without any broad personal token.
  - `vars.MAVEN_REPOSITORY` (optional, default `RWPP-Team/maven`): target GitHub Pages repository.
  - `vars.MAVEN_BRANCH` (optional, default `main`): branch served by GitHub Pages.
  - `vars.MAVEN_DOMAIN` (optional, default `maven.rwpp-team.top`): written to `CNAME`.
  - `secrets.GPG_PRIVATE_KEY` / `secrets.GPG_PASSPHRASE` (optional): if set, Gradle also signs
    published artifacts with GPG; otherwise standard `md5`/`sha1`/`sha256`/`sha512` checksums and
    `maven-metadata.xml` are generated without GPG.
- **Latest-only size control**:
  - Each publish prunes all older versions of RWPP-managed artifacts (`rwpp-api*`, `rwpp-client*`),
    keeping only the latest version of every module while preserving any unrelated artifacts already
    hosted in the repository.
  - Deployment creates a single-commit orphan branch and force-pushes it so Git object history
    never accumulates superseded JAR/AAR files.
- **Manual reruns**:
  - Run `workflow_dispatch` from the default branch with `maven_tag` set to a published stable
    release tag to republish the Maven repository without rebuilding R2/GitHub Release assets.
  - Run with `release_tag` and `skip_maven=true` to rebuild GitHub Release and R2 assets only.
