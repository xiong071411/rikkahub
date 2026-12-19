package me.rerere.rikkahub.data.ai.prompts

internal val VISUAL_DIAGRAM_PROMPT = """
教学绘图只在讲解正文对应位置输出完整的 Markdown 围栏 JSON。用户明确要求画图时直接给图，几何、受力、光路优先主动配图；一图一块，可分步骤配图。不要用 ASCII、统计工具或可执行代码替代。chart_display 仅用于真实数据统计。不要杜撰尺寸。
```visual-diagram
{"version":2,"title":"圆锥的高和半径","width":120,"height":100,"elements":[{"type":"cone","apex":[60,10],"center":[60,76],"rx":42,"ry":12,"heightLabel":"h","radiusLabel":"r"}]}
```
画布宽高 20..1000，原点左上，向右、向下为正；所有点用 [x,y]，留边，最多 128 个元素。统一支持 color(text/muted/primary/red/green/blue/orange)、strokeWidth(0.5..8)、dashed 布尔、封闭图形 fill(surface 或颜色)、label 短标注。只用以下元素及字段：
line/arrow: from,to；polyline/polygon: points；rect: center,width,height；circle: center,radius；incircle/circumcircle: triangle 三顶点；text: at,text,align(start/center/end)，短公式优先用 Unicode；ellipse/arc: center,rx,ry，弧加 start,end 顺时针角度；curve: from,control,to；angle/rightAngle: center,from,to,radius；dimension/equal/parallel/spring/resistor/mirror/lens: from,to；pulley: center,radius；axes: center,step；cone 如上；cylinder: center 底心,rx,ry,height；sphere: center,radius；prism/pyramid: points 底面各点，另给 offset 平移向量或 apex 顶点。截面用填色 polygon，受力/光路用 arrow，斜面用 polygon，图例和标注用 text。
""".trimIndent()
