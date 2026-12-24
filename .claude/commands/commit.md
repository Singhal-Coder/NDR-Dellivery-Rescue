---
description: Stage and commit all current work on the active branch without running git diff
---

Stage and commit all current changes on the **current branch**.

Rules:
1. Do NOT switch, create, or push branches.
2. Do NOT run `git diff` (use your memory of the work completed in this session; check `git status` only if needed to confirm files).
3. Stage everything with `git add -A` (never stage `.env` or secrets—stop and warn if `git status` shows one).
4. Commit message format:
   - Heading: `Achieving milestone <N> - <short summary>` for milestone completions, OR a crisp imperative sentence for smaller updates (e.g., `Log opt-out edge case and thinking-token accounting decisions`).
   - Blank line, followed by concise bullet points (`- ...`) summarizing the key changes.
5. Do not bypass pre-commit hooks. Report the commit hash and heading once done.