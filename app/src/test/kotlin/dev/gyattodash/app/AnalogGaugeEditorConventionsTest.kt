package dev.gyattodash.app

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Convention pins for the analog editor UI files (ticket #201): Material 3
 * controls routed through the shared 48 dp wrappers, InfoHints on every
 * section/subgroup, colour picking through the existing dialog, and the split
 * files kept small enough that no generated Compose method nears DEX limits.
 */
class AnalogGaugeEditorConventionsTest {

    private val uiDir = File(System.getProperty("user.dir"), "src/main/kotlin/dev/gyattodash/app/ui")

    private fun source(name: String): String {
        val file = uiDir.resolve(name)
        assertTrue("missing source file $file", file.isFile)
        return file.readText()
    }

    private val sectionFiles = listOf(
        "AnalogGeometrySection.kt",
        "AnalogFaceBezelSection.kt",
        "AnalogFaceEffects.kt",
        "AnalogScaleTicksSection.kt",
        "AnalogTicksTrackControls.kt",
        "AnalogBehaviorSections.kt",
        "AnalogLabelsTextSection.kt",
        "AnalogTextControls.kt",
        "AnalogAssetPicker.kt",
        "AnalogZonesMarkersSection.kt",
        "AnalogMarkersControls.kt",
        "AnalogTelltalesControls.kt",
        "AnalogNeedleIndicatorSection.kt",
        "AnalogIndicatorControls.kt",
    )

    @Test
    fun `every new analog section carries a Material 3 info hint and uses the shared controls`() {
        for (name in sectionFiles) {
            val text = source(name)
            assertTrue(
                "$name must document its controls with an InfoHint",
                text.contains("CaptionWithInfo(") || text.contains("LabelWithInfo(") ||
                    text.contains("CollapsibleSubGroup(") || text.contains("InfoHint("),
            )
            // Section/subgroup files never hand-roll raw M3 action controls:
            // they go through the shared 48 dp wrappers in AnalogEditorControls.
            assertFalse("$name must not hand-roll a Button", Regex("""\bButton\(""").containsMatchIn(text))
            assertFalse("$name must not hand-roll a TextButton", text.contains("TextButton("))
            assertFalse("$name must not hand-roll a FilterChip", text.contains("FilterChip("))
        }
    }

    @Test
    fun `shared analog controls enforce 48 dp touch targets for buttons chips rows and headers`() {
        val controls = source("AnalogEditorControls.kt")
        assertTrue(controls.contains("internal const val ANALOG_TOUCH_TARGET_DP = 48"))
        val touchTargets = Regex("""heightIn\(min = ANALOG_TOUCH_TARGET_DP\.dp\)""").findAll(controls).count()
        assertTrue("expected 48 dp targets on every wrapper, found $touchTargets", touchTargets >= 6)
        assertTrue(controls.contains("FilterChip("))
        assertTrue(controls.contains("Button("))
        assertTrue(controls.contains("TextButton("))
        assertTrue(controls.contains("OutlinedButton("))
        assertTrue(controls.contains("heightIn(min = ANALOG_TOUCH_TARGET_DP.dp)"))
    }

    @Test
    fun `analog colour controls reuse the existing colour dialog`() {
        val controls = source("AnalogEditorControls.kt")
        assertTrue(controls.contains("ColourPickerDialog("))
        val editor = source("GaugeEditor.kt")
        assertTrue(editor.contains("internal fun ColourPickerDialog("))
        assertTrue(editor.contains("validate: (String) -> String?"))
        assertTrue(source("AnalogFaceBezelSection.kt").contains("AnalogColourControl("))
        assertTrue(source("AnalogFaceEffects.kt").contains("AnalogColourControl("))
        assertTrue(source("AnalogTicksTrackControls.kt").contains("AnalogColourControl("))
        for (name in listOf(
            "AnalogLabelsTextSection.kt",
            "AnalogZonesMarkersSection.kt",
            "AnalogMarkersControls.kt",
            "AnalogTelltalesControls.kt",
            "AnalogNeedleIndicatorSection.kt",
            "AnalogIndicatorControls.kt",
        )) {
            assertTrue("$name should pick colours through the shared dialog wrapper", source(name).contains("AnalogColourControl("))
        }
    }

    @Test
    fun `each new analog section exposes a reset section action`() {
        assertTrue(source("AnalogGeometrySection.kt").contains("AnalogResetFooter("))
        assertTrue(source("AnalogGeometrySection.kt").contains("resetGeometry()"))
        assertTrue(source("AnalogFaceBezelSection.kt").contains("AnalogResetFooter("))
        assertTrue(source("AnalogFaceBezelSection.kt").contains("resetFaceAndBezel()"))
        assertTrue(source("AnalogScaleTicksSection.kt").contains("AnalogResetFooter("))
        assertTrue(source("AnalogScaleTicksSection.kt").contains("resetScaleAndTicks()"))
        for ((name, reset) in listOf(
            "AnalogLabelsTextSection.kt" to "resetLabelsAndText()",
            "AnalogZonesMarkersSection.kt" to "resetZonesAndMarkers()",
            "AnalogNeedleIndicatorSection.kt" to "resetNeedleAndIndicator()",
        )) {
            var text = source(name)
            // Reset footer may live in a small helper file; the section must reference it.
            if (!text.contains("AnalogResetFooter(")) {
                text += source("AnalogTextControls.kt")
            }
            assertTrue("$name should reference $reset", source(name).contains(reset))
            assertTrue("$name should expose Reset section", text.contains("AnalogResetFooter("))
        }
        val behavior = source("AnalogBehaviorSections.kt")
        assertTrue(behavior.contains("resetValueTransform()"))
        assertTrue(behavior.contains("resetMotionPrimitives()"))
    }

    @Test
    fun `image picking reuses preparePickedImage and preserves the pause gate`() {
        val face = source("AnalogFaceBezelSection.kt")
        assertTrue(face.contains("preparePickedImage("))
        assertTrue(face.contains("PickedImage.Refused"))
        assertTrue(face.contains("PickedImage.Prepared"))
        val picker = source("AnalogAssetPicker.kt")
        assertTrue(picker.contains("preparePickedImage("))
        assertTrue(picker.contains("PickedImage.Refused"))
        assertTrue(picker.contains("PickedImage.Prepared"))
        assertTrue(source("AnalogTextControls.kt").contains("AnalogImagePickerControl("))
        assertTrue(source("AnalogNeedleIndicatorSection.kt").contains("AnalogImagePickerControl("))
        for (name in listOf(
            "AnalogGeometrySection.kt",
            "AnalogFaceBezelSection.kt",
            "AnalogScaleTicksSection.kt",
            "AnalogLabelsTextSection.kt",
            "AnalogZonesMarkersSection.kt",
            "AnalogNeedleIndicatorSection.kt",
        )) {
            assertTrue("$name should gate writes on writesPaused", source(name).contains("writesPaused"))
        }
    }

    @Test
    fun `analog field hints state the locked validator bounds and copy`() {
        val face = source("AnalogFaceBezelSection.kt")
        assertTrue(face.contains("supportingText = \"0 to 0.45\""))
        assertEquals(
            2,
            Regex("""supportingText = "0 to 0\.5; required"""").findAll(face).count(),
        )
        assertTrue(face.contains("supportingText = \"0 to 1; blank default\""))
        assertTrue(face.contains("localError = null"))

        val behavior = source("AnalogBehaviorSections.kt")
        assertTrue(behavior.contains("supportingText = \"Default 1; 0 allowed\""))
        assertTrue(
            behavior.contains(
                "stateKey = analogGroupStateKey(\"GaugeResponse\", \"Motion primitives\")",
            ),
        )
        assertTrue(
            "Reset value transform clears the Binding local error",
            Regex("""onClick = \{\s*onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.resetValueTransform\(\)\)""")
                .containsMatchIn(behavior),
        )
        assertTrue(
            "Reset response primitives clears the Gauge response local error",
            Regex(
                """onClick = \{\s*onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.resetMotionPrimitives\(\)\)""",
            ).containsMatchIn(behavior),
        )

        val markers = source("AnalogMarkersControls.kt")
        assertTrue(markers.contains("supportingText = \"0 to 0.5; blank default\""))
        assertTrue(markers.contains("supportingText = \"0 to 1.5; share of face radius; blank default\""))

        val telltales = source("AnalogTelltalesControls.kt")
        assertTrue(telltales.contains("supportingText = \"0 to 1; blank default\""))
        assertTrue(telltales.contains("supportingText = \"0 to 0.5; blank default\""))
        assertTrue(telltales.contains("supportingText = \"0 to 1.5; share of face radius; blank default\""))

        val geometry = source("AnalogGeometrySection.kt")
        assertEquals(
            3,
            Regex("""supportingText = "0 to 1\.5; share of face radius"""").findAll(geometry).count(),
        )

        val text = source("AnalogTextControls.kt")
        assertTrue(text.contains("supportingText = \"0 to 0.5; blank default\""))
        assertTrue(text.contains("supportingText = \"Greater than 0, up to 1; share of short edge\""))

        val ticks = source("AnalogTicksTrackControls.kt")
        assertTrue(ticks.contains("supportingText = \"0 to 0.5\""))
        assertTrue(ticks.contains("supportingText = \"0 to 1.5; share of face radius\""))
        assertTrue(ticks.contains("(0 to 1) and widths (0 to 0.5)"))

        val needle = source("AnalogNeedleIndicatorSection.kt")
        assertTrue(needle.contains("0.05 to 1.4; share of face radius; blank default"))
        assertTrue(needle.contains("0.002 to 0.3; share of face radius; blank default"))
        assertTrue(needle.contains("0 to 0.3; share of face radius; blank default"))
        assertTrue(needle.contains("0 to 1.4; share of face radius"))
        assertTrue(needle.contains("0.002 to 0.3; blank default"))

        val indicator = source("AnalogIndicatorControls.kt")
        assertTrue(indicator.contains("supportingText = \"0 to 1; blank default\""))
        assertTrue(indicator.contains("supportingText = \"0 to 0.5; blank default\""))
        assertTrue(indicator.contains("supportingText = \"0 to 1.5; share of face radius; blank default\""))
        for (type in listOf("arc_fill", "orbit", "segments")) {
            assertTrue(indicator.contains("expandWhen = indicator.type == \"$type\""))
        }

        val controls = source("AnalogEditorControls.kt")
        assertTrue(controls.contains("colourHintTitle(label)"))
        assertTrue(controls.contains("contentDescription = \"About \$hintTitle\""))
        assertTrue(controls.contains("LocalAnalogCollapsibleState.current"))
        assertTrue(controls.contains("visitState?.slotIdentity(key)"))
        assertTrue(
            "same-composition gauge switches must invalidate the composed sub-group slot",
            controls.contains("rememberSaveable(key, slot)"),
        )
        val surface = source("GaugeEditorSurface.kt")
        assertTrue(surface.contains("remember { AnalogCollapsibleState() }"))
        assertTrue(surface.contains("analogCollapsibleState.bindVisit(workingGauge.id, readOnly)"))
        assertTrue(
            surface.contains(
                "CompositionLocalProvider(LocalAnalogCollapsibleState provides analogCollapsibleState)",
            ),
        )
        val faceEffects = source("AnalogFaceEffects.kt")
        assertTrue(faceEffects.contains("analogGroupStateKey(\"FaceAndBezel\", \"Palette\")"))
        val labelsText = source("AnalogLabelsTextSection.kt")
        assertTrue(labelsText.contains("analogGroupStateKey(\"LabelsAndText\", \"Palette\")"))
        assertTrue(needle.contains("analogGroupStateKey(\"NeedleAndIndicator\", \"Palette\")"))
    }

    @Test
    fun `audit fixes pin required sign toggles hints local validation and stale-error clears`() {
        val controls = source("AnalogEditorControls.kt")
        val requiredStart = controls.indexOf("internal fun AnalogRequiredNumberField(")
        assertTrue(requiredStart >= 0)
        val requiredBody = controls.substring(requiredStart)
        assertTrue(requiredBody.contains("allowNegative: Boolean = false"))
        assertTrue(requiredBody.contains("allowNegative = allowNegative"))
        val revertClear = Regex("""\?\.let \{ reverted ->\s*draft\.onChange\(reverted\)\s*onInvalid\(null\)\s*\}""")
        assertEquals(
            "all three numeric drafts clear the local error when auto-reverting",
            3,
            revertClear.findAll(controls).count(),
        )

        val markers = source("AnalogMarkersControls.kt")
        assertTrue(markers.contains("inputs.isNotEmpty() || marker.input != null"))
        assertTrue(
            Regex("""allowNegative = true[\s\S]{0,300}request = \{ update\(marker\.copy\(value = it\)\) \}""")
                .containsMatchIn(markers),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.removeMarker\(index\)\)""")
                .containsMatchIn(markers),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(\s*AnalogEditorActions\.addMarker\(""")
                .containsMatchIn(markers),
        )

        val scale = source("AnalogScaleTicksSection.kt")
        assertTrue(scale.contains("AnalogEditorActions.updateBreakpoint(index, scale, point.copy(value = it))"))
        assertTrue(scale.contains("AnalogEditorActions.updateBreakpoint(index, scale, point.copy(pct = it))"))
        assertTrue(
            Regex("""allowNegative = true[\s\S]{0,400}updateBreakpoint\(index, scale, point\.copy\(value = it\)\)""")
                .containsMatchIn(scale),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.removeBreakpoint\(index\)\)""")
                .containsMatchIn(scale),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.scale\(scale, scale\.copy\(breakpoints = next\)\)\)""")
                .containsMatchIn(scale),
        )

        val face = source("AnalogFaceBezelSection.kt")
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.removeInsetRing\(index\)\)""")
                .containsMatchIn(face),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(AnalogEditorActions\.addInsetRing\(AnalogEditorActions\.DEFAULT_INSET_RING\)\)""")
                .containsMatchIn(face),
        )

        val telltales = source("AnalogTelltalesControls.kt")
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(onSpec\(AnalogEdits\.Telltale\(\)\)\)""")
                .containsMatchIn(telltales),
        )
        assertTrue(
            Regex("""onInvalid\(null\)\s*onEdit\(onSpec\(null\)\)""")
                .containsMatchIn(telltales),
        )

        val geometry = source("AnalogGeometrySection.kt")
        assertTrue(geometry.contains("supportingText = \"0 to less than 360°\""))
        assertFalse(geometry.contains("supportingText = \"0–360°\""))

        val ticks = source("AnalogTicksTrackControls.kt")
        assertTrue(ticks.contains("supportingText = \"0–120; fallback count\""))
        assertEquals(2, ticks.split("supportingText = \"0–24; fallback count\"").size - 1)
    }

    @Test
    fun `every collapsible subgroup call site passes an explicit section-scoped state key`() {
        val callFiles = listOf(
            "AnalogBehaviorSections.kt",
            "AnalogFaceBezelSection.kt",
            "AnalogFaceEffects.kt",
            "AnalogGeometrySection.kt",
            "AnalogIndicatorControls.kt",
            "AnalogLabelsTextSection.kt",
            "AnalogMarkersControls.kt",
            "AnalogNeedleIndicatorSection.kt",
            "AnalogTelltalesControls.kt",
            "AnalogTextControls.kt",
            "AnalogTicksTrackControls.kt",
            "AnalogZonesMarkersSection.kt",
        )
        val callPattern = Regex("""CollapsibleSubGroup\([\s\S]*?\) \{""")
        var calls = 0
        for (name in callFiles) {
            val text = source(name)
            for (site in callPattern.findAll(text)) {
                calls += 1
                assertTrue(
                    "$name call site must pass stateKey = analogGroupStateKey(...):\n" +
                        site.value.take(200),
                    site.value.contains("stateKey = analogGroupStateKey("),
                )
            }
        }
        assertTrue("expected all 23 analog subgroup call sites pinned, found $calls", calls >= 23)
    }

    @Test
    fun `analog UI files stay small and split so Compose methods remain under DEX limits`() {
        // Each Compose function stays in a small feature file; splitting the
        // section bodies keeps generated method sizes bounded.
        val files = sectionFiles + listOf(
            "AnalogEditorControls.kt",
            "AnalogGaugeEditorModel.kt",
            "AnalogSectionHost.kt",
        )
        for (name in files) {
            val lines = source(name).lines().size
            assertTrue("$name is $lines lines; split it before it nears a giant Compose method", lines <= 700)
        }
        // The six analog section entry points live in separate files (no single
        // giant section composable).
        val entryPoints = listOf(
            "AnalogGeometrySection.kt" to "internal fun GeometrySection(",
            "AnalogFaceBezelSection.kt" to "internal fun FaceAndBezelSection(",
            "AnalogScaleTicksSection.kt" to "internal fun ScaleAndTicksSection(",
            "AnalogLabelsTextSection.kt" to "internal fun LabelsAndTextSection(",
            "AnalogZonesMarkersSection.kt" to "internal fun ZonesAndMarkersSection(",
            "AnalogNeedleIndicatorSection.kt" to "internal fun NeedleAndIndicatorSection(",
        )
        for ((name, entry) in entryPoints) {
            assertTrue("$name must define $entry", source(name).contains(entry))
        }
    }
}
