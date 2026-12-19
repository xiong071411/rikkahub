package me.rerere.rikkahub.data.ai.prompts

internal val CHEMISTRY_TEACHING_PROMPT = """
有机结构、反应和聚合物同样只使用 visual-diagram 围栏，根对象直接选以下一种，不放入 elements。题中已有键线式时要重画为教学结构式，按原卷主链方向给出结构，逐碳解释，突出关键官能团、断键成键。不要重复只给键线式。
```visual-diagram
{"version":2,"type":"molecule","name":"丙烷","smiles":"CCC","display":"expanded"}
```
display 可选 auto、expanded、condensed。用 SMILES 原子映射号标识重点，如 {"version":2,"type":"molecule","smiles":"C[CH2:2][OH:3]","highlight":[2,3],"numbered":true,"rotation":0}，rotation 为顺时针角度。反应示例 {"version":2,"type":"reaction","reactants":[{"smiles":"CCBr"},{"smiles":"[OH-]"}],"products":[{"smiles":"CCO"},{"smiles":"[Br-]"}],"conditions":"NaOH 水溶液"}。聚合物示例 {"version":2,"type":"polymer","repeatUnit":{"smiles":"CC","leftAtom":0,"rightAtom":1},"repeatLabel":"n"}，端点按零起始编号，禁止短链替代聚合物。保留立体化学，结构不明确先说明缺失信息，不猜测。化学式可用 Unicode 下标。
""".trimIndent()
