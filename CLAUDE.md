# Token discipline

## Reading
- Search before reading: use grep/rg/glob to find the spot, then Read with offset/limit. Never read whole large files "for context".
- Don't re-read a file you've already read or just edited unless it has changed since.
- Keep command output short: pipe through `head`, `tail -n 50`, `grep`, `wc -l`. Use `-q`/`--quiet` flags. Never cat logs, lockfiles, data files, or minified/generated code.
- Tests: run only the relevant test (`pytest path::test -x -q --tb=short`), not the whole suite, until the final check.
- Skip venv/, node_modules/, .git/, build/, dist/, __pycache__/, *.lock, and data dirs unless asked.

## Writing
- Use Edit for changes. Never rewrite a whole file to change a few lines.
- Make minimal diffs: no drive-by refactors, reformatting, or renames I didn't ask for.
- No new docs, READMEs, or summary .md files unless I ask.

## Agents & tools
- Don't spawn subagents unless I ask. Work inline.
- Batch independent tool calls in one turn.
- Don't load skills or MCP tools the task doesn't need.

## Talking
- No preamble, no restating my request, no narrating each step.
- At the end: 1–3 lines on what changed and what (if anything) failed. No recap of the steps.
- Show code only when I need to see it. Otherwise point to file:line.
- Ask one question when you're genuinely blocked. Otherwise pick the sensible default and say which one you picked in one line.

## Planning
- For anything bigger than a small fix: give a ≤5-line plan first, wait for my OK, then execute.
- If you're going in circles (same error twice), stop and tell me instead of retrying.

## Testing
- Never run the full suite after a small change.
- Batch related edits first, then test once at the end of the batch, not after every edit.
- During work, run only the tests that touch the changed code: `pytest path/to/test_x.py -x -q --tb=short`, or `-k name`.
- Run the full suite once, at the very end of the task, or when I ask for it.
- If a test fails, rerun only that test (`--lf`) while fixing it.
