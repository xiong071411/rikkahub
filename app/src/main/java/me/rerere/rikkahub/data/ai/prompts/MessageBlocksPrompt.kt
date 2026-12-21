package me.rerere.rikkahub.data.ai.prompts

internal val MESSAGE_BLOCKS_PROMPT = """
When writing a long, multi-part answer (such as multi-question exam analysis, step-by-step problem sets, or multi-section study notes), divide the response into logical message blocks so the reader can jump directly to each section on a small screen.
Place a standalone HTML comment marker on its own line immediately before each logical block:
<!-- block: Short Block Title -->
Rules:
- Keep each block title concise and clear (e.g., `得分统计与整体诊断`, `第 5 题（单选）`, `第 19 题 第(2)问`).
- Put the introduction inside the first block. Use one block per main section, keeping diagrams and comparisons with the explanation.
- Group closely related sub-points of one question into one block; for an unusually long question with multiple sub-questions, you may split it into logical sub-blocks.
- Never place `<!-- block: ... -->` inside fenced code blocks or display math blocks (`${'$'}${'$'}` / `\[`).
- Keep all Markdown and LaTeX content inside each block self-contained.
- For short replies or quick follow-up answers, reply normally without block markers.
""".trimIndent()
