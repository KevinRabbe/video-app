# Project instructions — Offline Video

## Authority and responsibilities

Kevin is the product owner. ChatGPT manages requirements, roadmap, acceptance criteria, project status and documentation on his behalf. Codex is the implementation agent.

**Read [docs/PROJECT_CONTROL.md](docs/PROJECT_CONTROL.md) before starting or resuming work.** It is the authoritative current goal, ordered work queue and acceptance criteria. Historical implementation notes are reference material, not competing plans.

- All Markdown files are management-owned and read-only for Codex. Do not create, edit, rename, delete or regenerate any .md file, including AGENTS.md, README and PROJECT_CONTROL.md. Do not edit the PR description, redefine goals, relabel milestones as complete or create alternative roadmaps.
- Codex may modify application code, tests and necessary build/test configuration within the approved queue. Report proposed documentation changes and verification evidence in PR comments or execution reports; management reviews and updates the documents.
- Only an explicit owner instruction overrides these responsibilities.

## Continuous execution

1. Inspect the actual remote PR head and local worktree first. Preserve dirty or divergent local changes; never reset, force-push, discard or overwrite them. Use a clean worktree or safely reconciled branch if necessary.
2. Execute the highest-priority actionable task in PROJECT_CONTROL.md. Inspect existing implementation before modifying it. Do not redo completed milestones or substitute unrelated work for a blocked requirement.
3. Implement, run relevant tests, commit and push meaningful checkpoints. Report task ID, commit SHA, CI run URL, result, skips and limitations in a PR comment. Run full regressions for coherent changed-code checkpoints, not repeatedly for unchanged code.
4. Proceed automatically to the next independent task. A task with sufficient new evidence need not be repeated just because management has not updated its status yet. If CI runs, work on independent tasks without cancelling important in-flight tests.
5. Record exact external blockers and attempted alternatives; move on. Do not endlessly retry the same failing approach. Do not weaken assertions, hide skipped tests or claim unverified behavior.
6. No routine fresh-chat handoff, restart prompt or voluntary pause at milestone boundaries. Finish only when all actionable approved tasks are satisfied, every remaining task requires owner/third-party intervention, or an unavoidable execution limit prevents continuing. In the last case, report the exact limit and unfinished work. Never claim background execution after the session ends.
7. Keep draft PR #2 open and unmerged. No destructive git operations or merge without explicit owner approval.

## Engineering autonomy and debugging

Management defines product requirements and acceptance criteria; Codex chooses technical implementation, test design and temporary debugging plans. Keep AGENTS.md stable; new product goals belong in PROJECT_CONTROL.md. An owner-approved task can be split into independently actionable pieces.

- Check arithmetic, fixture assumptions, thread/lifecycle state, coordinate systems and expected values before costly emulator runs.
- Prefer deterministic JVM tests for pure logic, Android integration tests for framework behavior, and end-to-end tests for actual user journeys. Use targeted instrumentation during diagnosis and restore full regression coverage before acceptance.
- After repeated unsuccessful fixes, isolate the failure and record a testable root-cause hypothesis before changing production code. Do not confuse direct detector injection with real screen input. When a remaining check genuinely requires a physical device or external access, report it and proceed with independent authorized tasks.
- Do not invent new tasks to keep running after the authorized work queue is exhausted. An owner-acceptance phase is a valid stopping condition.

## Product constraints

- Personal-use Android app, not a commercial product or demo. Native Kotlin/Media3; minSdk 26. Current startup performance is sufficient: no speculative optimization or unnecessary architectural rewrites.
- Persistent offline media and resume data. Never delete existing media to upgrade or migrate. Optional watched cleanup remains off by default and respects individual protection.
- No ads, accounts, analytics, mandatory cloud services, embedded browser or custom brightness/volume controls. Offline playback must remain independent of source failures.
- Download only media the owner is authorized to save via permitted interfaces. No DRM circumvention, authentication/access-control bypass or unauthorized extraction. Verify specific permitted media before claiming live source support; skipped tests do not count.
- Keep the ten-entry source information view. No unrelated sources, features or dependencies solely to fill time; consult management about scope changes.
- Preserve verified behavior, run relevant unit tests and assemble a debug APK; verify affected Android behavior through emulator tests. Never commit signing keys or credentials. Physical-phone behavior and private signing remain owner-dependent until actually tested.
