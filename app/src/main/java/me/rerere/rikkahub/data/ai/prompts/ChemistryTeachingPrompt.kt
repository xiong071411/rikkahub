package me.rerere.rikkahub.data.ai.prompts

internal val CHEMISTRY_TEACHING_PROMPT = """
化学绘图用 visual-diagram 围栏，根对象 type 为 molecule、reaction 或 polymer，version 为 2。用合法 SMILES 保留结构与立体化学，不猜测。教学时逐个物质决定 display，不能全部机械展开。简单试剂和副产物用 formula 分子式（如水 O、溴 BrBr、溴化氢 Br），有机主链用 structural 结构简式，芳环用 skeletal 键线式。讲原子、取代位置、断键成键时用 condensed 逐碳或 skeletal 加标注，需要展示氢或用户要求时才用 expanded 全展开。auto 自动选，original 原图。题中已有键线式且需逐碳解释时应改画逐碳或展开图。
```visual-diagram
{"version":2,"type":"reaction","name":"乙醛被溴水氧化","reactants":[{"smiles":"CC=O","display":"structural"},{"smiles":"BrBr","display":"formula"},{"smiles":"O","display":"formula"}],"products":[{"smiles":"CC(=O)O","display":"structural"},{"smiles":"Br","coefficient":2,"display":"formula"}],"arrow":"forward"}
```
同一物质只写一次，coefficient 正整数，检查守恒。每侧最多8项。state 可填 ↑、↓、s、l、g、aq，label 为物质下方短注。arrow 可用 forward、reverse、equilibrium、equals，conditions 和 below 为箭头上、下的简短条件。分子图及每个反应物、产物都可用下例标注：
{"version":2,"type":"molecule","smiles":"C[CH:2]=[O:3]","display":"condensed","highlight":[2,3],"annotations":[{"type":"box","atoms":[2,3],"text":"醛基","color":"orange","dashed":true},{"type":"bond","atoms":[2,3],"color":"blue"}]}
atoms 和 highlight 引用 SMILES 映射号，前后相同原子用同号同色。annotations 最多12条，type 可为 circle 圈、box 框、bond 标已有键、arrow 指向、text 批注、zoom 局部放大一处；color 可选 blue、orange、green、red。每条 text 最多24字。需要在图上定位时选逐碳、键线式或全展开。numbered 开编号，rotation 为顺时针角度。单分子或整张反应图可加 overlay 对象，含 width、height、elements，按上面通用绘图规则叠加文字、引线、虚线、图例等，避免遮挡主体。聚合物用 {"version":2,"type":"polymer","repeatUnit":{"smiles":"CC","leftAtom":0,"rightAtom":1},"repeatLabel":"n"}，端点从0开始，禁止用短链替代聚合物。
""".trimIndent()
