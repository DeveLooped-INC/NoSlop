# Testing: what lives where

Everything a release's checks produce is in this folder, so the check list's run file points only
inside the repository.

```
docs/testing/
  CHECKLIST.md                         every check a release goes through (the Manual Test Check List)
  runs/<version>.md                    a version's run of it: results, who or what decided, notes;
                                       made and filled in by scripts/checklist.py, committed
  reports/<version>[-HUB][-Clearnet]/  what the scripts wrote for that version, one folder per build:
                                       <version> mesh only, -HUB, -Clearnet, -HUB-Clearnet (release.sh;
                                       before 0.8.9-alpha: <version> and <version>-mesh-only)
    device-checks/<time>-<kind>/       scripts/device_checks.sh: report.txt, logcat.txt, crash.txt,
                                       screens (ui-*.xml, dms-tab.png), taps.txt, pids.txt
    device-checks/<time>-both-*.log    release.sh's step-through: both APKs side by side
    ui-checks/<time>-<suite>-<apk>[-reuse]/
                                       scripts/ui_checks.sh: report.txt, logcat-<device>.txt (each
                                       device's log for the whole run), <step>.log, <step>.xml and
                                       Maestro's screenshots in <step>/, language-<code>/ screenshots
  reports/<version>-mixed/             the mixed rounds: a different build on each emulator, in
                                       ui-checks/<time>-round<N>-release/; A's and B's one-device
                                       steps are in one-device-A/ and -B/ there
```

**In git.** Only each run's `report.txt` is tracked (`.gitignore`): it is the evidence the run file
lists, a few KB each. Logs, screenshots and Maestro output stay on the computer that ran the checks.
The owner's `release.sh` commits the run file together with the new `report.txt` files, and never
publishes `reports/` to the public repository (it is always in `NOSLOP_EXCLUDES`).

**Where the scripts write.** Both scripts write here by default: `device_checks.sh` under the version
installed on the phone, `ui_checks.sh` under the version the repository builds (`-Clearnet` with
`--clearnet yes`; neither script can tell a HUB build). `release.sh` passes `--out` with the build's whole
flavour, `<version>[-HUB][-Clearnet]`. `scripts/checklist.py auto VERSION` reads `reports/` by default,
keeps each build's reports apart (a FAIL in one build fails the check, until a newer run of that build replaces it, and is named first in the notes; each line of a mixed round's report
ends with its device, build and suite, `[B: HUB, pair]`, and counts for that build), and warns when a run file would
point outside the repository.

**Older reports.** Reports from before 2026-12-16 were in the release folder
(`~/releases/NoSlop/<version>/device-checks|ui-checks/`) or in `device-checks/` and `ui-checks/` at
the repository root. `noslop_move_test_reports.py` (given with the change, run from the repository
root, `--dry-run` first) moves them here and rewrites the paths in `runs/`.
