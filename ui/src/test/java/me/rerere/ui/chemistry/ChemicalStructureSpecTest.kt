package me.rerere.ui.chemistry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChemicalStructureSpecTest {
    @Test
    fun teachingViewCountsEveryCarbonOfTheExamMolecule() {
        val spec = ChemicalMoleculeSpec("CCC1(C)OC1([H])CCC(CC)=C([H])CC([H])(C)C(C)=C([H])C(=O)OC", null)
        val graph = buildChemicalMoleculeDiagram(spec)
        assertEquals(32, graph.atoms.sumOf { it.hydrogens })
        assertEquals(mapOf("CH₃" to 6, "CH₂" to 5, "CH" to 4, "C" to 4),
            graph.atoms.filter { it.symbol == "C" }.groupingBy { it.shortLabel }.eachCount())
    }

    @Test
    fun teachingDiagramRestoresHydrogensAndCarbonLabels() {
        listOf("CCC" to 8, "CCO" to 6, "COC" to 6, "C=C" to 4, "C#C" to 2, "c1ccccc1" to 6,
            "[H]C([H])([H])C([H])([H])C([H])([H])[H]" to 8).forEach { (smiles, hydrogens) ->
            val source = buildChemicalMoleculeDiagram(ChemicalMoleculeSpec(smiles, null))
            val diagram = source.teachingView("auto", emptySet(), false, emptySet(), 0)
            assertEquals(hydrogens, diagram.atoms.count { it.label == "H" })
            assertEquals(source.bonds.size + hydrogens, diagram.bonds.size)
            assertEquals(0, diagram.atoms.count { it.label.isNullOrEmpty() })
            assertEquals(source, source.teachingView("original", emptySet(), false, emptySet(), 0))
        }
    }

    @Test
    fun `parses and lays out benzene with alternating bonds`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"molecule","name":"Benzene","smiles":"c1ccccc1"}""",
        )

        assertNotNull(spec)
        val diagram = buildChemicalMoleculeDiagram(spec!!.reactants.single())
        assertEquals(6, diagram.atoms.size)
        assertEquals(6, diagram.bonds.size)
        assertEquals(3, diagram.bonds.count { it.order == 2 })
        assertTrue(diagram.atoms.all { it.x.isFinite() && it.y.isFinite() })
    }

    @Test
    fun `renders a branched carbonyl molecule and marks hetero atoms`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"molecule","smiles":"CC(=O)O"}""",
        )

        val diagram = buildChemicalMoleculeDiagram(spec!!.reactants.single())
        assertEquals(4, diagram.atoms.size)
        assertEquals(3, diagram.bonds.size)
        assertEquals(2, diagram.atoms.count { it.label?.startsWith("O") == true })
    }

    @Test
    fun `preserves tetrahedral stereochemistry as a wedge bond`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"molecule","smiles":"C[C@H](O)C(=O)O"}""",
        )

        val diagram = buildChemicalMoleculeDiagram(spec!!.reactants.single())
        assertTrue(diagram.bonds.any { it.stereo == ChemicalBondStereo.UP || it.stereo == ChemicalBondStereo.DOWN })
    }

    @Test
    fun `omits CIP annotations while keeping stereochemical bonds`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"molecule","smiles":"C[C@H](O)C(=O)O"}""",
        )

        val diagram = buildChemicalMoleculeDiagram(spec!!.reactants.single())
        val labels = diagram.primitives.filterIsInstance<ChemicalDrawPrimitive.Text>().map { it.text }
        val labelPrimitives = diagram.primitives.filterIsInstance<ChemicalDrawPrimitive.Text>()
        assertTrue(labels.none { it in setOf("R", "S", "r", "s", "E", "Z", "P", "M") })
        assertTrue(labelPrimitives.all { it.color == 0xFF000000.toInt() })
        assertTrue(diagram.bonds.any { it.stereo == ChemicalBondStereo.UP || it.stereo == ChemicalBondStereo.DOWN })
    }

    @Test
    fun `suppresses stereo problem magenta or red highlights on unspecified chiral and alkene centers`() {
        val samples = listOf(
            // 未标立体构型的九肽催产素（多处未定手性碳）
            "CCC(C)C1C(=O)NC(C(=O)NC(C(=O)NC(CSSCC(C(=O)NC(C(=O)N1)CC2=CC=C(C=C2)O)N)C(=O)N3CCCC3C(=O)NC(CC(C)C)C(=O)NCC(=O)N)CC(=O)N)CCC(=O)N",
            // 未标手性磷的有机磷分子
            "CC(C)OP(=O)(C)F",
            // 未标顺反构型的双键
            "CC=CC",
        )
        samples.forEach { smiles ->
            val spec = ChemicalStructureSpec.fromJson("""{"version":1,"type":"molecule","smiles":"$smiles"}""")
            assertNotNull(spec)
            val diagram = buildChemicalMoleculeDiagram(spec!!.reactants.single())
            assertTrue(diagram.primitives.isNotEmpty())
            assertTrue(diagram.primitives.all { primitiveColor(it) == 0xFF000000.toInt() })
        }
    }

    @Test
    fun `fits tight content bounds for small molecules and keeps primitives inside canvas`() {
        val ethene = buildChemicalMoleculeDiagram(
            ChemicalStructureSpec.fromJson("""{"version":1,"type":"molecule","smiles":"C=C"}""")!!.reactants.single(),
        )
        val toluene = buildChemicalMoleculeDiagram(
            ChemicalStructureSpec.fromJson("""{"version":1,"type":"molecule","smiles":"Cc1ccccc1"}""")!!.reactants.single(),
        )

        assertTrue(ethene.width < 120f && ethene.height < 100f)
        assertTrue(toluene.width < 180f && toluene.height < 160f)
        listOf(ethene, toluene).forEach { diagram ->
            assertPrimitivesWithinBounds(diagram)
        }
    }

    @Test
    fun `keeps harmonious stroke weights and resolves complex bridged or macrocycle overlaps`() {
        val artemisinin = buildChemicalMoleculeDiagram(
            ChemicalStructureSpec.fromJson(
                """{"version":1,"type":"molecule","smiles":"C[C@@H]1CC[C@H]2[C@@H](C)C(=O)O[C@@H]3[C@@]24[C@@H]1CC[C@@](O3)(OO4)C"}""",
            )!!.reactants.single(),
        )
        val oxytocin = buildChemicalMoleculeDiagram(
            ChemicalStructureSpec.fromJson(
                """{"version":1,"type":"molecule","smiles":"CCC(C)C1C(=O)NC(C(=O)NC(C(=O)NC(CSSCC(C(=O)NC(C(=O)N1)CC2=CC=C(C=C2)O)N)C(=O)N3CCCC3C(=O)NC(CC(C)C)C(=O)NCC(=O)N)CC(=O)N)CCC(=O)N"}""",
            )!!.reactants.single(),
        )
        assertPrimitivesWithinBounds(artemisinin)
        assertPrimitivesWithinBounds(oxytocin)
        val maxStroke = artemisinin.primitives.filterIsInstance<ChemicalDrawPrimitive.Line>().maxOf { it.width }
        val maxFont = artemisinin.primitives.filterIsInstance<ChemicalDrawPrimitive.Text>().maxOf { it.size }
        assertTrue("Expected balanced line width <= 2.2f, got $maxStroke", maxStroke <= 2.2f)
        assertTrue("Expected balanced atom font <= 17f, got $maxFont", maxFont <= 17f)
        // 大环催产素横向展开后应利用横向空间且字体与线宽清晰可读
        assertTrue(oxytocin.width >= oxytocin.height)
    }

    @Test
    fun `parses simple reaction participants and conditions`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"reaction","reactants":[{"smiles":"CCBr"},{"smiles":"[OH-]"}],"products":[{"smiles":"CCO"},{"smiles":"[Br-]"}],"conditions":"NaOH"}""",
        )

        assertNotNull(spec)
        assertEquals(ChemicalStructureType.REACTION, spec!!.type)
        assertEquals(2, spec.reactants.size)
        assertEquals(2, spec.products.size)
        assertEquals("NaOH", spec.conditions)
        assertEquals(4, (spec.reactants + spec.products).map(::buildChemicalMoleculeDiagram).size)
    }

    @Test
    fun `parses and lays out a polymer repeat unit with continuation atoms`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"polymer","name":"Polyethylene","repeatUnit":{"smiles":"CC","leftAtom":0,"rightAtom":1}}""",
        )

        assertNotNull(spec)
        assertEquals(ChemicalStructureType.POLYMER, spec!!.type)
        assertEquals("n", spec.repeatLabel)
        val diagram = buildChemicalMoleculeDiagram(spec.reactants.single())
        assertNotNull(diagram.repeatBounds)
        assertTrue(diagram.primitives.isNotEmpty())
        assertPrimitivesWithinBounds(diagram)
        val repeatBounds = diagram.repeatBounds!!
        val leftX = minOf(repeatBounds.leftAtom.x, repeatBounds.rightAtom.x)
        val rightX = maxOf(repeatBounds.leftAtom.x, repeatBounds.rightAtom.x)
        assertTrue(leftX - 22f >= 0f)
        assertTrue(rightX + 22f <= diagram.width)
        assertTrue(repeatBounds.top >= 0f && repeatBounds.bottom <= diagram.height)
    }

    @Test
    fun `rejects polymer continuation atoms that are not terminal`() {
        val spec = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"polymer","repeatUnit":{"smiles":"C1CC1","leftAtom":0,"rightAtom":1}}""",
        )
        assertNotNull(spec)
        assertTrue(runCatching { buildChemicalMoleculeDiagram(spec!!.reactants.single()) }.isFailure)
    }

    @Test
    fun `rejects invalid or unbounded specifications and invalid smiles`() {
        assertNull(ChemicalStructureSpec.fromJson("""{"type":"molecule","smiles":"C"}"""))
        assertNull(ChemicalStructureSpec.fromJson("""{"version":1,"type":"molecule","smiles":"C C"}"""))
        assertNull(ChemicalStructureSpec.fromJson("""{"version":1,"type":"reaction","reactants":[],"products":[]}"""))
        assertNull(ChemicalStructureSpec.fromJson("x".repeat(8193)))
        val invalidSmiles = ChemicalStructureSpec.fromJson(
            """{"version":1,"type":"molecule","smiles":"C1CC"}""",
        )
        assertNotNull(invalidSmiles)
        assertTrue(runCatching { buildChemicalMoleculeDiagram(invalidSmiles!!.reactants.single()) }.isFailure)
    }

    @Test
    fun convertsCommonReagentsAndCarbonChainsWithoutExpandingHydrogens() {
        fun draw(s: String) = buildChemicalMoleculeDiagram(ChemicalMoleculeSpec(s, null))
        for ((input, value) in mapOf(
            "O" to "H₂O", "BrBr" to "Br₂", "Br" to "HBr", "CC(=O)O" to "C₂H₄O₂",
            "[OH-]" to "OH⁻", "[Na+]" to "Na⁺",
        )) {
            assertEquals(input, value, draw(input).molecularFormula())
        }
        for ((input, value) in mapOf(
            "CCO" to "CH₃CH₂OH", "CC=O" to "CH₃CHO", "CC(=O)O" to "CH₃COOH",
            "CC(C)(C)O" to "(CH₃)₃COH", "CCCCCC" to "CH₃(CH₂)₄CH₃",
            "C=C" to "CH₂=CH₂", "CC#C" to "CH₃C≡CH", "CC(=O)OC" to "CH₃COOCH₃",
        )) {
            assertEquals(input, value, draw(input).structuralFormula())
        }
        assertNull(draw("c1ccccc1").structuralFormula())
    }

    @Test
    fun oldBromineReactionCombinesOnlyIdenticalParticipantsAndKeepsRings() {
        val reaction = requireNotNull(ChemicalStructureSpec.fromJson(
            """{"version":2,"type":"reaction","reactants":[{"smiles":"Oc1ccccc1","display":"expanded"},{"smiles":"BrBr"},{"smiles":"BrBr"},{"smiles":"BrBr"}],"products":[{"smiles":"Oc1c(Br)cc(Br)cc1Br","display":"expanded"},{"smiles":"Br"},{"smiles":"Br"},{"smiles":"Br"}],"conditions":"浓溴水，取代反应"}""",
        ))
        assertEquals(listOf(1, 3), reaction.reactants.map { it.coefficient })
        assertEquals(listOf(1, 3), reaction.products.map { it.coefficient })
        assertEquals(listOf("expanded", "formula", "expanded", "formula"),
            (reaction.reactants + reaction.products).map {
                buildChemicalMoleculeDiagram(it).effectiveMode(it, "auto", true, false)
            })
        val phenol = reaction.reactants[0].copy(display = "auto")
        assertEquals("skeletal", buildChemicalMoleculeDiagram(phenol).effectiveMode(phenol, "auto", true, false))
    }

    @Test
    fun mapsAreLocalToEachParticipantAndAnnotationsFollowRotation() {
        val reaction = requireNotNull(ChemicalStructureSpec.fromJson(
            """{"version":2,"type":"reaction","reactants":[{"smiles":"C[CH:1]=[O:2]","display":"expanded","highlight":[1,2],"annotations":[{"type":"zoom","atoms":[1,2],"text":"醛基"},{"type":"bond","atoms":[1,2],"color":"orange"}]},{"smiles":"BrBr"},{"smiles":"O"}],"products":[{"smiles":"C[C:1](=[O:2])[OH:3]","display":"structural"},{"smiles":"Br","coefficient":2,"display":"formula"}],"arrow":"⇌","below":"条件"}""",
        ))
        assertEquals("equilibrium", reaction.arrow)
        assertEquals("条件", reaction.below)
        assertEquals("CH₃COOH", buildChemicalMoleculeDiagram(reaction.products[0]).formulaText("structural"))
        val source = reaction.reactants.first()
        val graph = buildChemicalMoleculeDiagram(source)
        assertEquals(setOf(1, 2), source.highlight)
        assertEquals(listOf(3, 1, 2), graph.atomIds())
        for (rotation in listOf(0, 90, 270)) {
            val view = graph.teachingView("condensed", emptySet(), false, source.highlight, rotation)
            val marked = view.annotated(source.annotations)
            val detail = requireNotNull(marked.detail)
            val selected = marked.diagram.atoms.filter { it.mapId in source.highlight }
            assertEquals(2, selected.size)
            assertTrue(selected.all { it.x in detail.x..(detail.x + detail.width) && it.y in detail.y..(detail.y + detail.height) })
            assertNotNull(marked.detailDiagram())
            assertTrue(marked.diagram.primitives.size > view.primitives.size)
            assertEquals(view, view.annotated(emptyList()).diagram)
        }
    }

    @Test
    fun preservesIndependentModesAndFreeDrawingOnTheChemistryCanvas() {
        val parsed = requireNotNull(ChemicalStructureSpec.fromJson(
            """{"version":2,"type":"reaction","reactants":[{"smiles":"[CH2:1]=[CH2:2]","display":"expanded","highlight":[1,2]},{"smiles":"[Br:3][Br:4]","display":"formula"}],"products":[{"smiles":"[Br:3][CH2:1][CH2:2][Br:4]","display":"condensed","highlight":[3,4],"state":"↓"}],"arrow":"=","overlay":{"width":120,"height":100,"elements":[{"type":"text","at":[30,10],"text":"加成"}]}}""",
        ))
        assertEquals("equals", parsed.arrow)
        assertEquals(1, parsed.overlay?.elements?.size)
        assertEquals("↓", parsed.products.single().state)
        assertEquals(setOf(3, 4), parsed.products.single().highlight)
        assertEquals("formula", parsed.reactants.last().display)
        assertNull(ChemicalStructureSpec.fromJson(
            """{"version":2,"type":"reaction","reactants":[{"smiles":"Br","coefficient":-1}],"products":[{"smiles":"O"}]}""",
        ))
    }

    @Test
    fun `annotations pack horizontally on nearest side and draw leader lines for circle and box`() {
        val spec = requireNotNull(
            ChemicalStructureSpec.fromJson(
                """{"version":2,"type":"molecule","smiles":"[CH2:1]=[CH:2][CH:3]=[C:4](C)C","display":"condensed","annotations":[
                    {"type":"circle","atoms":[1],"text":"CO₂","color":"orange"},
                    {"type":"box","atoms":[2,3],"text":"乙二酸","color":"blue"},
                    {"type":"circle","atoms":[4],"text":"丙酮","color":"green"}
                ]}""",
            )
        )
        val molecule = spec.reactants.single()
        val graph = buildChemicalMoleculeDiagram(molecule)
        val view = graph.teachingView("condensed", emptySet(), false, emptySet(), 0)
        val marked = view.annotated(molecule.annotations).diagram
        assertPrimitivesWithinBounds(marked)
        val noteTexts = marked.primitives.filterIsInstance<ChemicalDrawPrimitive.Text>()
            .filter { it.text in setOf("CO₂", "乙二酸", "丙酮") }
        assertEquals(3, noteTexts.size)
        // 所有水平分散的短标注应紧贴分子首行（最多上下各 1 层，不叠加出远距离第 2 层）
        assertTrue(noteTexts.map { kotlin.math.round(it.y) }.distinct().size <= 2)
        // circle / box 标注与目标拉开超过 8f 时自动补轻细虚线引线（贴近首层 4f 处不画短桩线）
        val leaderLines = marked.primitives.filterIsInstance<ChemicalDrawPrimitive.Line>()
            .filter { it.dashed && it.width in 1.1f..1.5f }
        assertTrue(leaderLines.isNotEmpty())
    }

    @Test
    fun `single top annotation does not inflate bottom canvas padding`() {
        val spec = requireNotNull(
            ChemicalStructureSpec.fromJson(
                """{"version":2,"type":"molecule","smiles":"N[CH2:1]C(=O)O","display":"condensed","annotations":[
                    {"type":"circle","atoms":[1],"text":"α碳","color":"blue"}
                ]}""",
            )
        )
        val molecule = spec.reactants.single()
        val view = buildChemicalMoleculeDiagram(molecule).teachingView("condensed", emptySet(), false, emptySet(), 0)
        val marked = view.annotated(molecule.annotations).diagram
        assertPrimitivesWithinBounds(marked)
        val noteText = marked.primitives.filterIsInstance<ChemicalDrawPrimitive.Text>().single { it.text == "α碳" }
        val molBottom = marked.atoms.maxOf { it.y }
        // 只有上方标注时底部留白应显著小于上方标注区域，不会对称撑开顶远物质标签
        val bottomSpace = marked.height - molBottom
        val topSpace = marked.atoms.minOf { it.y }
        assertTrue("Expected top ($topSpace) > bottom ($bottomSpace) or compact bottom", bottomSpace <= 40f || noteText.y > molBottom)
    }

    private fun primitiveColor(primitive: ChemicalDrawPrimitive): Int = when (primitive) {
        is ChemicalDrawPrimitive.Line -> primitive.color
        is ChemicalDrawPrimitive.Polygon -> primitive.color
        is ChemicalDrawPrimitive.Circle -> primitive.color
        is ChemicalDrawPrimitive.Text -> primitive.color
    }

    private fun assertPrimitivesWithinBounds(diagram: ChemicalMoleculeDiagram) {
        diagram.primitives.forEach { primitive ->
            when (primitive) {
                is ChemicalDrawPrimitive.Line -> {
                    assertTrue(primitive.x1 in 0f..diagram.width && primitive.x2 in 0f..diagram.width)
                    assertTrue(primitive.y1 in 0f..diagram.height && primitive.y2 in 0f..diagram.height)
                }

                is ChemicalDrawPrimitive.Polygon -> primitive.points.forEach { point ->
                    assertTrue(point.x in 0f..diagram.width && point.y in 0f..diagram.height)
                }

                is ChemicalDrawPrimitive.Circle -> {
                    assertTrue(primitive.x in 0f..diagram.width && primitive.y in 0f..diagram.height)
                }

                is ChemicalDrawPrimitive.Text -> {
                    assertTrue(primitive.x in 0f..diagram.width && primitive.y in 0f..diagram.height)
                }
            }
        }
    }
}
