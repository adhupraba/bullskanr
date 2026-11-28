@AGENTS.md

If `docs/HANDOFF.md` exists, read it before starting: it says where the last session stopped and what is next.

## Claude Code specifics

- A PostToolUse hook (`.claude/settings.json` → `scripts/format-hook.sh`) formats each `.kt`/`.kts` file after
  Write/Edit. If an Edit's `old_string` targets a region the formatter changed, Read the file again first.
- Before saying a change is done, run `scripts/check.sh`; for UI or pipeline changes also install with
  `scripts/install.sh` and check it on the phone.
