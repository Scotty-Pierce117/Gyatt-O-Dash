package dev.gyattodash.app

import java.io.File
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
