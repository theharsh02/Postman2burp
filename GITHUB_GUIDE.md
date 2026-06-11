# GitHub Guide — what was actually done

A plain, step-by-step record of every Git/GitHub action performed to ship the
**editable request inspector** change and release it as **v1.2.1**. Each command
is shown with a simple explanation of what it does and why.

---

## Step 1 — Check where we are

```bash
git remote -v            # show which GitHub repo we push to
git status --short       # show which files changed
git branch --show-current # show the current branch
```

**Why:** Before changing anything, confirm the changes are the ones we expect and
that we know which branch we're on. We were on `main` with two changed files
(`CLAUDE.md` and `RequestInspectorPanel.java`).

---

## Step 2 — Make a new branch for the work

```bash
git checkout -b feature/editable-inspector
```

**What it does:** Creates a new branch named `feature/editable-inspector` and
switches to it. Work happens here instead of directly on `main`, so `main` stays
clean until the change is ready.

---

## Step 3 — Stage and commit the changes

```bash
git add CLAUDE.md src/main/java/com/burpext/postmantoburp/ui/RequestInspectorPanel.java
git commit -m "feat(ui): make request inspector fully editable with consistent tab layout"
```

**What it does:** `git add` selects the files to save; `git commit` saves them as
one labelled snapshot. The message starts with `feat(ui):` to say "this is a new
feature in the UI."

---

## Step 4 — Push the branch to GitHub

```bash
git push -u origin feature/editable-inspector
```

**What it does:** Uploads the branch to GitHub. The `-u` links your local branch
to the GitHub copy so future `git push` needs no arguments.

**Result:** GitHub Actions automatically started the **Build & Package** job for
this branch (the workflow runs on every branch). The JAR became downloadable as a
build *artifact*.

---

## Step 5 — Bump the version number

The previous release was `v1.2`, so the new release needs a higher number. We
edited `pom.xml` from `1.2` to `1.2.1`, then committed it:

```bash
git add pom.xml CLAUDE.md
git commit -m "chore: bump version to 1.2.1"
```

**Why:** The version in `pom.xml` decides the built JAR's name and identifies the
release. `chore:` means "housekeeping, not a feature or a fix."

---

## Step 6 — Merge the branch into `main`

```bash
git checkout main                                  # switch back to the main branch
git merge --no-ff feature/editable-inspector       # bring the branch's commits into main
```

**What it does:** `git checkout main` moves to the main branch; `git merge`
combines the feature branch's work into it. `--no-ff` keeps a single clear "merge"
commit so the history shows the feature was added as one unit.

---

## Step 7 — Push `main` to GitHub

```bash
git push origin main
```

**What it does:** Uploads the updated `main` branch (now containing the feature
and the version bump) to GitHub.

---

## Step 8 — Tag the release and push the tag

```bash
git tag -a v1.2.1 -m "Postman2Burp v1.2.1 — editable request inspector"
git push origin v1.2.1
```

**What it does:** `git tag -a v1.2.1` marks this exact commit as version 1.2.1.
`git push origin v1.2.1` uploads that tag.

**Result:** Pushing a tag that starts with `v` is the trigger for the **Create
GitHub Release** job. GitHub Actions built the JAR again and published it on the
[Releases page](../../releases) as `Postman2Burp.jar`.

---

## How the GitHub Actions jobs reacted

The workflow in `.github/workflows/build.yml` has two jobs:

| Job | When it runs | What you saw |
| --- | --- | --- |
| **Build & Package** | every branch push, every PR, every `v*` tag | Ran in Steps 4, 7, and 8 — produced the JAR. |
| **Create GitHub Release** | **only** on a `v*` tag | **Skipped** on the branch push (Step 4) — that "skipped" message was expected, not an error. It **ran** in Step 8 and created the release. |

So: a branch push gives you a downloadable *artifact*; a `v*` tag gives you a
public *release*.

---

## The whole thing in order

```bash
# 1. branch
git checkout -b feature/editable-inspector
# 2. commit the code
git add <files> && git commit -m "feat(ui): ..."
# 3. push the branch (CI builds an artifact)
git push -u origin feature/editable-inspector
# 4. bump version, commit
git add pom.xml && git commit -m "chore: bump version to 1.2.1"
# 5. merge into main
git checkout main && git merge --no-ff feature/editable-inspector
# 6. push main
git push origin main
# 7. tag + push tag (CI builds AND publishes the release)
git tag -a v1.2.1 -m "Postman2Burp v1.2.1 — editable request inspector"
git push origin v1.2.1
```
