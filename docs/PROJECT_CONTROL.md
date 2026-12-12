# Project control — Offline Video

**Product owner:** Kevin. **Management:** ChatGPT. **Implementation:** Codex.
**Branch:** codex/issue-1-url-downloads. **Draft PR:** [#2](https://github.com/KevinRabbe/video-app/pull/2). No merge authorized.
**Reviewed:** 2026-12-12. **Verified application checkpoint:** `e3f15195020ad66395d44764826f0f4e9cc059e6`.

**Current phase: PROJECT ON HOLD — core use case not delivered.**

## Owner's mandatory go/no-go gate (2026-12-12)

The owner has explicitly rejected all further secondary development until at least ONE of the three originally requested sources — YouTube, AniWorld, or SerienStream (S.to) — works for the intended offline viewing use case. Current result: **0/3**. Prior implementation and test results do not satisfy this gate.

- Freeze application improvements, UI changes, performance work, additional regression tests, signing work, and unrelated source adapters. Do not spend more development time on Wikipedia/Commons, Internet Archive, media.ccc.de, PeerTube or substitute sources.
- The only possible next goal is demonstrating a permitted, authorized route for an actual video page from one of the three named sources, resulting in a locally saved playable video with audio and video that the owner can verify offline on the phone.
- A generic direct-file fixture, a mock adapter, successful compilation, a passing test count, a new support-list entry, or use of a separate service's official offline app is not evidence that this project's gate has been met.
- No DRM or access-control circumvention or unauthorized copying. If a permitted route cannot be established, leave the project on hold and report that blocker. Do not fill the gap with unrelated work.
- Only minimal implementation and verification directly necessary to establish the core source gate may be considered after a concrete authorized route is identified. Do not restart ordinary development until the owner confirms the source works for the intended use case and authorizes continuation.
- Preserve the existing repository as-is; no deletion, merge or destructive operation has been authorized.

This gate supersedes every historical task, acceptance-testing plan and continuation instruction below. The repository is not a successful delivery of the owner's requested app.

This document is the authoritative execution plan. The earlier six milestones are a coverage map, not six tasks to repeat. AGENTS.md defines execution rules and documentation ownership. Codex reports new evidence in PR comments; management alone changes this document.

## Goal

Deliver a reliable personal offline video utility: share or paste a permitted link, choose a downloadable video, queue it, watch it offline, organize episodes, and retain data across updates. No commercial release work or speculative performance optimization. The owner's requested sources matter; unrelated source additions do not substitute for them.

## Verified application checkpoint

[Build #169](https://github.com/KevinRabbe/video-app/actions/runs/48958252397) passed at the exact application checkpoint. [Emulator #148](https://github.com/KevinRabbe/video-app/actions/runs/48958252479) passed 38/38 instrumented tests, zero skipped and zero failed, plus two separate forced-process-stop recovery checks and the disposable same-key upgrade check. [Live-source #48](https://github.com/KevinRabbe/video-app/actions/runs/48958248178) passed its reachable cases; PeerTube was explicitly skipped. [Debug APK ZIP](https://github.com/KevinRabbe/video-app/actions/runs/48958252397/artifacts/16610406892). [Codex evidence](https://github.com/KevinRabbe/video-app/pull/2#issuecomment-7649405826).

| Milestone | Management assessment |
| --- | --- |
| M1 Website-to-offline | Internet Archive, Commons and media.ccc.de verified for permitted samples. PeerTube live unverified; three originally requested sites unsupported. |
| M2 Queue/storage/export | Verified automated behavior including real process recovery; native picker remains a phone check. |
| M3 Library | Legacy library/queue migration, series reassignment, metadata, retention and thumbnail tests present and passing. |
| M4 Playback | Targeted audio/speed, embedded subtitle and external VTT cues, detector seek behavior, timer and episode transition verified. Real touch routing, SRT-specific rendering and actual picker interaction remain unverified. |
| M5 Batch/cleanup | Mixed supported page and direct links, review/quality selection, cancellation, partial failure, duplicates, series metadata, persistent queue-wide progress and local playback tested. Automatic source collection enumeration not implemented. |
| M6 Installation | Disposable same-key upgrade passed. Owner-key configuration and actual phone acceptance remain pending. |

Historical evidence: [implementation](IMPLEMENTATION.md), [source decisions](SOURCE_ADAPTERS.md), [installation](INSTALLATION.md). Earlier task descriptions are preserved below for traceability, not as instructions to redo work.

## Acceptance dispositions — December 12

- **T01: automated acceptance passed with explicit limitations.** Direct detector injection verifies seek behavior, not Android window touch delivery. Embedded and VTT cues tested; external SRT-specific playback and picker interaction still need a device check. No repeated emulator injection experiments without new evidence.
- **T02: implemented and verified for user-supplied mixed links.** Aggregate progress is queue-wide, not a persistent historical batch ledger. Source collection/episode-list enumeration was not implemented or independently shown to be impossible; management defers it pending actual user need and a permitted source/interface. Do not equate pasted page batches with one-click series discovery.
- **T03: verified.** Legacy media bytes, positions, durations, queue ID and metadata preserved by migration tests; series moves preserve bytes, retention protection survives reopening.
- **T04: automated failure handling verified; PeerTube live externally blocked.** Multiple hosts attempted, latest live skip at video.macver.org. No claim of live compatibility; retry only with a materially different reachable permitted fixture/environment.
- **T05: blocked.** Original requested sources remain unsupported pending an authorized interface or appropriately authorized media.
- **T06: automated gate passed.** Owner-key installation/update, real phone usage and document picker remain pending. This is a test candidate, not confirmation of the original use case.

## Historical owner acceptance plan (suspended by the core-source gate)

If the owner later lifts the hold, use the verified debug APK on a test installation with no valuable existing private media, or build a stable owner-signed APK before creating a persistent library. Do not uninstall an existing valuable library to force an update. Check real phone launch, permitted page sharing/download, airplane-mode playback and resume, physical double taps, audio/subtitle selection (including SRT), sleep timer, next episode, Home-to-PiP, mixed batch review, actual export/cancel and data-preserving signed update. Report specific defects with reproduction steps. Owner signing requires private owner-controlled configuration; no secrets in chat or source. No merge authorized.

## Historical acceptance criteria (not active work orders)

Status definitions: OPEN = actionable; PARTIAL = implemented but specified acceptance evidence missing; BLOCKED = external/owner dependency; VERIFIED = acceptance evidence sufficient. Inspect current code/tests and existing CI before adding anything. A task proven by existing evidence does not require code churn. These are the original criteria; the acceptance dispositions above supersede the old status labels. Do not restart the historical queue.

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

## Original completion gate (historical)

Automated development is complete when T01–T04 and T06 have sufficient evidence for all technically achievable criteria, regressions pass on a final checkpoint, a usable APK exists and all remaining genuinely blocked/manual items are listed individually. T05 stays blocked unless new authorization is available. Do not label the full original user experience complete while those requested sources or phone checks remain unresolved.

For newly authorized fixes, report task ID, result, commit, test URLs, skips and limitations in PR comments. Management updates this document. Do not restart M1–M6.
