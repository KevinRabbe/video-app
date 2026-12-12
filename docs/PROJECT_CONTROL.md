# Project control — Offline Video

**Product owner:** Kevin. **Management:** ChatGPT. **Implementation:** Codex.
**Branch:** codex/issue-1-url-downloads. **Draft PR:** [#2](https://github.com/KevinRabbe/video-app/pull/2). No merge authorized.
**Reviewed:** 2026-12-11. **Verified starting checkpoint:** `9a6e87b242b0693331075e83d12c147886f763cb`.

This document is the authoritative execution plan. The earlier six milestones are a coverage map, not six tasks to repeat. AGENTS.md defines execution rules and documentation ownership. Codex reports new evidence in PR comments; management alone changes this document.

## Goal

Deliver a reliable personal offline video utility: share or paste a permitted link, choose a downloadable video, queue it, watch it offline, organize episodes, and retain data across updates. No commercial release work or speculative performance optimization. The owner's requested sources matter; unrelated source additions do not substitute for them.

## Verified baseline — do not reimplement

[Build #108](https://github.com/KevinRabbe/video-app/actions/runs/48877071451) and [emulator #85](https://github.com/KevinRabbe/video-app/actions/runs/48877071411) passed at the exact starting checkpoint. The emulator ran **25/25 tests, zero skipped and zero failed**, and verified that a same-key version 1-to-2 update preserved the library index and video data. [Debug APK](https://github.com/KevinRabbe/video-app/actions/runs/48877071451/artifacts/16570216710).

| Milestone | Current assessment |
| --- | --- |
| M1 Website-to-offline | Initial pipeline verified with permitted Internet Archive, Commons and media.ccc.de fixtures. PeerTube resolver tested; live case skipped due to DNS. YouTube, AniWorld and SerienStream unsupported after source-permission review. |
| M2 Queue/storage/export | Implemented and regression-verified. Persistent order, recovery, concurrency 1–3 (default 2), duplicate protection, retry/cancel, storage and export safety. Actual SAF picker manual check outstanding. |
| M3 Library | Implemented with unit/emulator evidence: series, episode metadata, filters/search/sort, Continue Watching, local thumbnails, group removal preserving media. Explicit legacy-data migration evidence still needs review. |
| M4 Playback | Implemented: subtitles, track selection, speed, seek gestures, sleep timer, next episode. Resume/PiP tested; individual interactive controls need direct evidence. |
| M5 Batch/cleanup | Direct-link batch (up to 50) and series metadata implemented; retention/protection tested. Website collection selection and batch UI/progress evidence outstanding. |
| M6 Installation | Disposable same-key upgrade passed. Owner-key signing, real phone installation/update and manual UI checks remain owner-dependent. |

Historical evidence: [implementation](IMPLEMENTATION.md), [source decisions](SOURCE_ADAPTERS.md), [installation](INSTALLATION.md). Prior milestone headings and older PR notes are not new instructions.

## Ordered remaining work

Status definitions: OPEN = actionable; PARTIAL = implemented but specified acceptance evidence missing; BLOCKED = external/owner dependency; VERIFIED = acceptance evidence sufficient. Inspect current code/tests and existing CI before adding anything. A task proven by existing evidence does not require code churn. Work through all actionable items in this order; continue automatically, skipping blockers.

### T01 — Playback interaction verification (OPEN, M4)

Add missing targeted Android tests for existing features, repairing only defects the tests reveal. Use local generated or permitted fixtures. Verify actual subtitle rendering/selection (external SRT/VTT and embedded text where available), audio selection with distinguishable tracks, speed changes, left/right double-tap seeking and persisted interval, sleep timer expiry/cancel/recreation, and real next-episode transition including final-episode stop and missing-file handling. Use controllable timing for timer tests; avoid lengthy sleeps. Confirm resume and automatic/manual PiP regressions. If a capability cannot be tested reliably in CI, record precisely what is manual and why. Do not claim merely compiling a menu proves interaction.

### T02 — Website batch and queue usability (PARTIAL, M5)

Keep existing direct-link batch behavior. Enable batch resolution/selection of multiple user-supplied supported page links, including per-item title/quality choices, series/episode metadata, partial failures, duplicates, explicit download confirmation and aggregate progress. Reuse existing queue and network/concurrency preferences. Where an existing permitted source exposes a documented authorized collection/episode-list API, verify it before offering optional collection selection; otherwise mark source collection enumeration blocked rather than scrape arbitrary playlists. No new unrelated sources. Tests: mixed direct/page inputs, unsupported/failed item isolation, duplicate handling, cancellation before enqueue, persistence and aggregate progress across restart, offline playback of resulting media. No automatic download without explicit confirmation.

### T03 — Library migration and integrated organization (PARTIAL, M3/M5)

Audit existing tests first. Cover old-format library/queue records migrating without lost media, metadata or resume positions; move videos between series, numeric ordering, protected cleanup and watched-state persistence. Add missing UI-level batch/library tests only where evidence is absent. Exercise deletion and cleanup against real local fixtures; never remove existing owner data. If already sufficiently covered, cite evidence and move on.

### T04 — Supported-source failure paths and live verification (PARTIAL, M1)

Audit missing source negative cases: no combined media, absent permissions/licence metadata where required, temporary metadata/network failure, retry and offline-library independence. Reuse fixtures; keep explicit user quality selection and permission checks. PeerTube live test skipped on Framatube and the project demo host due to CI DNS; attempt a materially different reachable, authorized fixture or execution environment if available. If still blocked, preserve unverified status and move on; do not loop or mark a skip as success. The previously verified three sources need regression checks only when affected.

### T05 — Requested sources (BLOCKED unless authorized interface identified, M1)

YouTube, AniWorld and SerienStream were explicitly reviewed in SOURCE_ADAPTERS.md; no permitted route matching the project requirements was identified. Keep them marked unsupported. Reopen only on concrete evidence of an authorized downloadable interface or owner-authorized permitted test media. Do not bypass platform restrictions, scrape protected third-party players, or add unrelated sources to replace this requirement. Do not claim this original user requirement complete.

### T06 — Final integrated acceptance and owner checks (PARTIAL, M6)

Once actionable work is done, run the full relevant regression suite on one final code checkpoint, including the permitted website smoke workflow where available. Record exact run URLs, passing counts, skipped cases and APK artifact. Review same-key upgrade, offline playback, data retention and export evidence. Verify any still-missing automated export cases without duplicating already-proven helper tests. Leave phone-only checks explicit: install and update with owner's stable key, actual document-picker export/cancel, real playback controls, Home gesture PiP, and real permitted-source usage. Do not generate or request private keys in chat. Do not uninstall a valuable library to force an upgrade.

## Completion gate

Automated development is complete when T01–T04 and T06 have sufficient evidence for all technically achievable criteria, regressions pass on a final checkpoint, a usable APK exists and all remaining genuinely blocked/manual items are listed individually. T05 stays blocked unless new authorization is available. Do not label the full original user experience complete while those requested sources or phone checks remain unresolved.

Report task ID, result, commit, tests/run URLs, skips, limitations and the next actionable task in PR comments. Management will review the actual repository and update this file. No routine handoff; do not restart M1–M6.
