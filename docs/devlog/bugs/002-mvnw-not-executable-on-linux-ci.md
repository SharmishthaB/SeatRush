# 002: mvnw not executable on Linux CI

- Date: 2026-12-03
- Symptom: Caught before it ran. `git ls-files -s mvnw` showed mode `100644` (not executable). On the `ubuntu-latest` runner, the `./mvnw -B verify` step in `.github/workflows/ci.yml` would fail with `Permission denied` (exit 126). Expected, not seen.
- Root cause: The wrapper was committed from Windows. NTFS has no Unix executable bit, so git stored `mvnw` as a normal file. Linux checks that bit before running a script.
- Fix: `git update-index --chmod=+x mvnw` sets the mode to `100755` in git's index without changing file contents.
- How we found it: While writing the CI workflow, checked the file mode git will send to Linux with `git ls-files -s mvnw`.
- Prevention: The CI job itself now runs `./mvnw`, so any future loss of the bit fails the first CI run visibly. Verified the mode is now `100755`.
- Interview angle: "My CI ran on Linux but I developed on Windows. Git stores a Unix permission bit per file, and the wrapper script was committed without it, so Linux would refuse to run it. I set it with `git update-index --chmod=+x`. Lesson: cross-OS builds can differ in file metadata, not just line endings."
