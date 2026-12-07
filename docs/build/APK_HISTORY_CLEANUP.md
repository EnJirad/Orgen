# Removing generated APKs from Git history

## Why this document exists

Until the CI change in this branch, `.github/workflows/android-build.yml` committed the signed
APK back into `main` after every successful build. Each build added roughly 50 MB, and the
repository tracked two copies of it (`debug.apk` and `apk/debug.apk`).

Measured on the repository at the time of writing:

| Measurement | Value |
|---|---|
| `.git` directory size | 305 MB |
| Commits that touched `*.apk` | 85 |
| APK blobs reachable in history | 158 |
| APKs tracked in the working tree | `debug.apk` (52,019,488 B), `apk/debug.apk` (51,810,592 B) |

Every `git fetch`, `git pull --rebase` and `git clone` inside the agent workspace had to talk
about that history. That is the root cause of the "AI hangs on Git Fetch / Pull / Rebase / Push"
report: the transfer was large, the CI step also pushed to `main` concurrently, and none of the
git process calls had a timeout, so a slow transfer simply never returned.

## What is already fixed (no history rewrite needed)

1. The workflow no longer commits anything. It publishes a GitHub Release per run
   (`orqen-ci-<run>-<short-sha>`) and uploads a workflow artifact.
2. The APKs are removed from the index (`.gitignore` no longer re-includes them).
3. Every git process now has a bounded ceiling and a per-workspace mutex
   (`GitSyncPolicy.kt`), so a slow fetch fails with a real error instead of hanging.
4. New clones are shallow, single-branch and blob-filtered, so they no longer download
   historical binaries at all.

**These four changes alone stop the bleeding.** History still carries the old blobs, but nothing
downloads them any more: a fresh agent workspace clones with `--depth 1 --filter=blob:none
--single-branch`, which never touches a historical APK.

## Whether to rewrite history

Rewriting is optional. It shrinks the repository for *other* consumers (a developer cloning by
hand, a backup, GitHub's storage quota), but it changes every commit SHA.

**Do not run this without the repository owner's explicit approval.** It rewrites `main`, which
breaks:

- every open pull request,
- any other clone or fork that has the old history,
- CI run URLs that reference old SHAs.

## Procedure (owner-approved only)

Prerequisites: `git-filter-repo` installed, a clean working tree, and a verified backup.

```bash
# 1. Back up first. The bundle is the rollback if anything goes wrong.
git clone --mirror https://github.com/EnJirad/Orgen.git orqen-backup.git
git bundle create orqen-history-backup.bundle --all

# 2. Work on a mirror clone, never on the working copy.
git clone --mirror https://github.com/EnJirad/Orgen.git orqen-rewrite.git
cd orqen-rewrite

# 3. Remove the generated APKs and their checksums from every commit.
git filter-repo \
  --path debug.apk \
  --path debug.apk.sha256 \
  --path apk/ \
  --path docs/build/build-info.json \
  --path orqen-debug.apk \
  --path orqen-debug.apk.sha256 \
  --invert-paths

# 4. Verify the blobs are gone before pushing anything.
git count-objects -vH
git log --oneline --all -- '*.apk' | wc -l     # must print 0
git rev-list --objects --all | grep -iE '\.apk' # must print nothing

# 5. Inspect the damage: compare commit counts and the newest commit message.
git log --oneline -5

# 6. Force-push to a temporary branch first, never straight to main.
git push origin refs/heads/main:refs/heads/history-cleanup-dryrun --force

# 7. Only after the owner confirms step 6:
git push origin --force --all
git push origin --force --tags
```

Then, on GitHub:

1. Ask **every** collaborator to re-clone rather than pull.
2. Contact GitHub Support to run garbage collection on the fork network; unreferenced blobs
   stay in the repository until they do, so the size reduction is not immediate.

## Rollback

If anything is wrong before step 7, delete the mirror clone. After step 7, restore from the
bundle:

```bash
git clone orqen-history-backup.bundle orqen-restore.git
cd orqen-restore && git push origin --force --all
```

## Recommendation

Do the rewrite only when the repository has no open pull requests and no collaborator is
mid-work. It is a one-way change for every existing clone, and it is **not** required to fix the
hanging-fetch bug — the shallow, blob-filtered clone plus the bounded git calls already do that.
