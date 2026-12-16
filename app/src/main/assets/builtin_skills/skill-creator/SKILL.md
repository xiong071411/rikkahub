---
name: skill-creator
description: >-
  Create new Agent Skills or update existing ones directly in the app. Use when the user wants
  to make a skill, turn a workflow, prompt, or set of instructions into a reusable skill, or
  inspect, improve, or delete an existing skill.
---

# Skill Creator

A skill is a directory with a `SKILL.md` file (YAML frontmatter + Markdown instructions) and optional supporting files (`references/`, `scripts/`, `assets/`). Only the `name` and `description` of enabled skills are in context; the body is loaded on demand with `use_skill`, and supporting files are loaded only when needed.

## Skill management tools

You have built-in skill management tools that work directly in the app **without requiring a workspace**:

- `skill_list`: list all installed user and built-in skills (or inspect one skill's metadata and file list).
- `skill_read`: read the full raw `SKILL.md` (including YAML frontmatter) or any supporting file of any installed skill.
- `skill_save`: create a new user skill or update an existing one atomically.
  - Pass `name`, `description`, `body` (Markdown instructions without YAML frontmatter), optional `compatibility`, and optional `files` (`{ "relative/path": "UTF-8 content" }`).
  - YAML frontmatter and validation are handled automatically; updating an existing skill preserves untouched supporting files.
  - Creating a brand-new skill runs directly and automatically enables it for the current assistant (`enable: true` by default), so you can test it immediately with `use_skill` and new conversations will also include it.
  - Updating an existing user skill or overriding a built-in skill triggers a user approval prompt before writing.
- `skill_delete`: delete a user skill or a single supporting file (always requires user approval). Built-in skills are read-only; deleting a user skill that overrode a built-in skill restores the built-in version.

## Workflow

1. **Understand the use cases.** Figure out what the skill should do, when it should trigger, and what good output looks like. If the conversation already shows the workflow (e.g. "turn what we just did into a skill"), extract it instead of asking. Ask only about what you cannot infer, and keep questions few.
2. **Plan the contents.** Decide what goes in `SKILL.md`, what belongs in `references/` or `assets/`, and whether any script is needed. Only add executable scripts when a workspace is actually required and available.
3. **Check for conflicts.** Call `skill_list`. If a skill with the target name already exists, read it first with `skill_read` and explain what you plan to change before calling `skill_save`.
4. **Save the skill.** Call `skill_save` with clean `name`, `description`, `body`, and any supporting `files`.
5. **Verify.** Review the checklist below. If executable scripts were added and a local workspace is attached, test them in `/skills/<name>/scripts/...`.
6. **Report.** Summarize the skill name, files created/updated, confirm that it has been enabled for the current assistant (ready to use immediately via `use_skill` and automatically active in new chats), and suggest a prompt to try it.

## SKILL.md rules

- `name` (required): lowercase letters, digits, and hyphens, at most 64 characters. Never use `/` or `\`, never start with `.`, and no leading/trailing spaces.
- `description` (required): at most 1024 characters (longer text is truncated). This is the only part the model sees before loading the skill, so write it in third person and state both what the skill does and when to use it, including keywords the user is likely to say.
- `compatibility` (optional): environment requirements, e.g. `Requires a workspace with python3`.
- `body` (required for new skills): imperative, focused Markdown instructions (do not include YAML `---` frontmatter when passing `body` to `skill_save`). Keep it under ~500 lines and move long details into `references/`.

## Supporting files

Use this layout inside `files`:

```
references/   # detailed docs, loaded on demand
scripts/      # executable helpers (only when a workspace is used)
assets/       # text templates and snippets used in output
```

- **References**: link each file from `SKILL.md` with a relative Markdown link, e.g. `[API reference](references/api.md)`. The `use_skill` tool only loads files whose paths appear in such links. State when each file should be read, keep references one level deep, and do not chain references to other references.
- **Scripts**:
  - Scripts only run when the assistant has a local workspace (`/skills/<name>/scripts/...`).
  - Start each script with a shebang (e.g. `#!/usr/bin/env python3`); `skill_save` marks shebang scripts executable automatically.
  - Refer to scripts by absolute path (`/skills/<name>/scripts/<file>`) in `SKILL.md`, document arguments and output, and declare runtime requirements in `compatibility`.
- **Assets**: `skill_save` and `use_skill` handle UTF-8 text files. Binary files require a local workspace or `.zip` import.

Do not add README, CHANGELOG, or other files that do not help the model do the task.

## Writing guidelines

- Be concise. The model is already capable, so only include knowledge it would not have: domain rules, conventions, exact formats, pitfalls, and preferences.
- Prefer concrete examples over abstract rules. Show input/output pairs when the format matters.
- Match the level of detail to how fragile the task is. Give exact steps or a script for error-prone operations; give guidance and let the model decide for open-ended tasks.
- Give output templates when the result must follow a fixed structure.
- For a multi-step process, use a numbered checklist the model can follow.

## Validation checklist

- [ ] `name` uses lowercase letters, digits, and hyphens, at most 64 characters.
- [ ] `description` clearly says what the skill does and when to use it, in at most 1024 characters.
- [ ] Every file linked from `SKILL.md` is included in `files` (or already exists in the skill) at that exact relative path.
- [ ] If scripts are included, each has a shebang and its runtime requirements are listed in `compatibility`.
- [ ] Checked `skill_list` so nothing unintentionally duplicates or conflicts with an existing skill.
