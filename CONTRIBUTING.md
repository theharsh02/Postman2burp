# Contributing & GitHub Guide

This guide covers building Postman2Burp from source, the branch/commit workflow, how CI works, and how to cut a release. For the architecture and design rationale, see [CLAUDE.md](CLAUDE.md).

## Prerequisites

- **JDK 17+** (the project targets Java 17)
- **Maven 3.6+**
- **Burp Suite** (Community or Professional) to load and test the built extension

There is no `mvnw` wrapper — Maven must be installed and on your `PATH`.

## Building

```bash
mvn clean package -DskipTests
```

Output: `target/postmantoburp-<version>.jar` — a fat JAR that bundles every dependency (montoya-api + Jackson) via the Maven Shade Plugin. Load that single JAR into Burp; no extra dependencies are required.

### Compile-only check without Maven

If Maven isn't on your `PATH` but the dependencies are already in `~/.m2`, you can verify compilation with `javac`. All five transitive Jackson jars must be present or `OpenApiParser`/`EnvironmentManager` fail with "cannot access" errors:

```powershell
$m2 = "$env:USERPROFILE\.m2\repository"
$cp = "$m2\com\fasterxml\jackson\core\jackson-databind\2.15.2\jackson-databind-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\core\jackson-core\2.15.2\jackson-core-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\core\jackson-annotations\2.15.2\jackson-annotations-2.15.2.jar;" +
      "$m2\com\fasterxml\jackson\dataformat\jackson-dataformat-yaml\2.15.2\jackson-dataformat-yaml-2.15.2.jar;" +
      "$m2\org\yaml\snakeyaml\2.0\snakeyaml-2.0.jar;" +
      "$m2\net\portswigger\burp\extensions\montoya-api\2024.7\montoya-api-2024.7.jar"
javac --release 17 -cp $cp -d target\classes-check (Get-ChildItem -Recurse src\main\java -Filter *.java).FullName
```

## Loading into Burp Suite

1. Burp Suite → **Extensions** → **Installed** → **Add**
2. *Extension Type* → **Java**
3. Browse to `target/postmantoburp-<version>.jar` (or the released `Postman2Burp.jar`) → **Next**
4. A **Postman2Burp** tab appears in the top bar

## Branch & commit workflow

- `main` is the default branch and the base for releases. Don't commit directly to `main` for feature work.
- Branch from `main` for any change:

  ```bash
  git checkout main && git pull
  git checkout -b feature/<short-description>
  ```

- Use [Conventional Commits](https://www.conventionalcommits.org/) prefixes, matching the existing history:
  - `feat(scope): …` — new behavior
  - `fix(scope): …` — bug fix
  - `chore: …` — version bumps, tooling, housekeeping
  - `docs: …` — documentation only

- Open a pull request against `main`. Every push and PR runs the build (see below), so a green check means it compiles and packages.

## Continuous integration

[.github/workflows/build.yml](.github/workflows/build.yml) defines two jobs:

| Job | Trigger | What it does |
| --- | --- | --- |
| **Build & Package** | every push to any branch + every PR + every `v*` tag | Runs `mvn clean package -DskipTests`, copies the shaded JAR to `dist/Postman2Burp.jar`, and uploads it as a workflow **artifact** (retained 30 days). |
| **Create GitHub Release** | **only** when a `v*` tag is pushed (`if: startsWith(github.ref, 'refs/tags/v')`) | Downloads the built JAR and publishes a GitHub Release with `Postman2Burp.jar` attached. |

**To get a JAR from a normal branch/PR** (no release): open the run in the [Actions tab](../../actions), scroll to **Artifacts**, and download `Postman2Burp-jar`. The release job being "skipped" on branch pushes is expected — it only fires on tags.

## Cutting a release

Releases are produced by pushing a `v*` tag. Do this from `main` after your change is merged:

1. **Bump the version** in [pom.xml](pom.xml) (`<version>`). Follow semver: `feat` → minor bump, `fix` → patch bump.
2. Commit the bump (`chore: bump version to X.Y.Z`) and get it onto `main` (merge your PR).
3. Tag and push:

   ```bash
   git checkout main && git pull
   git tag -a vX.Y.Z -m "Postman2Burp vX.Y.Z — <summary>"
   git push origin vX.Y.Z
   ```

4. The tagged run builds **and** publishes the release. The release notes are generated inline in the workflow (there is no separate changelog file). The JAR lands on the [Releases page](../../releases) as `Postman2Burp.jar`.

> The release JAR is always named `Postman2Burp.jar` regardless of the pom version — the workflow copies `target/postmantoburp-*.jar` with a wildcard, so a version mismatch in the filename never breaks the release.

## Notes

- `dependency-reduced-pom.xml` in the repo root is **auto-generated** by the Maven Shade Plugin. Don't hand-edit it.
- When adding a new cURL flag to `CurlParser`, classify it as boolean **or** value-taking — never both. See the "CurlParser flag classification" note in [CLAUDE.md](CLAUDE.md) for the bug this prevents.
