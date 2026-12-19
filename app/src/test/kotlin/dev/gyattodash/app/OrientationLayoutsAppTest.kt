package dev.gyattodash.app

import android.content.pm.ActivityInfo
import androidx.compose.runtime.saveable.SaverScope
import dev.gyattodash.decoder.Bundle
import dev.gyattodash.decoder.DefinitionConversion
import dev.gyattodash.decoder.DocumentException
import dev.gyattodash.decoder.DocumentStore
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.OrientationLayouts
import java.io.File
import kotlin.math.abs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The app-facing per-orientation layout rules (Spec #112, Ticket B / issue
 * #114): durable overrides and alternate layout, index rebuild, re-import,
 * duplicate, conversion, thumbnail facts, and the pure target/orientation
 * decisions.
 */
class OrientationLayoutsAppTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var library: File
    private val fixtureId = "format-fixture"
    private val fixtureSignature = "rusEFI 2025062409.2025.06.26.epicECU.2089451084"
    private val baselineAspect = 2.1667

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): LibraryStore {
        library = tmp.newFolder("library")
        return LibraryStore(library)
    }

    private fun near(expected: Double, actual: Double, tolerance: Double = 1e-5) {
        assertTrue(
            "expected $expected but was $actual",
            abs(expected - actual) <= tolerance,
        )
    }

    private fun fixtureRoot(): JsonObject = Json.parseToJsonElement(fixtureText()).jsonObject

    private fun variant(orientation: String?, viewportAspect: Double?): String {
        val fields = fixtureRoot().toMutableMap()
        if (orientation == null) {
            fields.remove("orientation")
        } else {
            fields["orientation"] = JsonPrimitive(orientation)
        }
        if (viewportAspect == null) {
            fields.remove("viewport")
        } else {
            fields["viewport"] = JsonObject(mapOf("aspect" to JsonPrimitive(viewportAspect)))
        }
        return JsonObject(fields).toString()
    }

    private fun installDefinition(
        store: LibraryStore,
        signature: String,
        body: String,
    ): dev.gyattodash.decoder.EcuDefinition {
        val ini = """
            [MegaTune]
                signature = "$signature"

            [OutputChannels]
                ochBlockSize = 64
                endianness = "little"
                $body
        """.trimIndent()
        val result = store.definitions.importIni(ini, fileName = "definition.ini")
        assertTrue("expected install, got $result", result is EcuDefinitionsStore.InstallResult.Ok)
        return (result as EcuDefinitionsStore.InstallResult.Ok).definition
    }

    private fun layoutPatch(gaugeRef: String, x: Double): String = JsonObject(
        mapOf(
            "pages" to JsonObject(
                mapOf(
                    "page-main" to JsonObject(
                        mapOf(
                            gaugeRef to JsonObject(
                                mapOf(
                                    "layout" to OrientationLayouts.rectJson(x, 0.1, 0.2, 0.2),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    ).toString()

    private fun rectX(store: LibraryStore, id: String, orientation: String, gaugeRef: String): Double {
        val entry = store.entry(id)!!
        val resolved = store.resolvedLayout(entry, orientation)!!
        val item = DocumentStore.instanceOf(resolved.dash, "page-main", gaugeRef)!!
        return item["layout"]!!.jsonObject["x"]!!.jsonPrimitive.doubleOrNull!!
    }

    // -- pure app decisions -----------------------------------------------------

    @Test
    fun `window orientation and layout target labels follow the window shape`() {
        assertEquals("portrait", windowOrientationOf(411, 891))
        assertEquals("landscape", windowOrientationOf(891, 411))
        assertEquals("portrait", windowOrientationOf(500, 500))
        assertEquals("Portrait", layoutTargetLabel("portrait"))
        assertEquals("Landscape", layoutTargetLabel("landscape"))
    }

    @Test
    fun `a dirty target switch prompts and its three answers switch save discard or stay`() {
        assertFalse(targetSwitchNeedsPrompt("portrait", "landscape", dirty = false))
        assertFalse(targetSwitchNeedsPrompt("portrait", "portrait", dirty = true))
        assertTrue(targetSwitchNeedsPrompt("portrait", "landscape", dirty = true))

        // Explicit target tap: Save / Discard switch and lock the window there.
        val saveTap = resolveTargetSwitch(
            TargetSwitchChoice.Save,
            currentTarget = "portrait",
            pendingTarget = "landscape",
            explicit = true,
        )
        assertEquals("landscape", saveTap.target)
        assertEquals("landscape", saveTap.orientationLock)
        assertTrue(saveTap.commitCurrent)
        assertFalse(saveTap.discardCurrent)

        val discardTap = resolveTargetSwitch(
            TargetSwitchChoice.Discard,
            currentTarget = "portrait",
            pendingTarget = "landscape",
            explicit = true,
        )
        assertEquals("landscape", discardTap.target)
        assertEquals("landscape", discardTap.orientationLock)
        assertFalse(discardTap.commitCurrent)
        assertTrue(discardTap.discardCurrent)

        // Sensor rotation: switching keeps following the sensor, no lock.
        val saveSensor = resolveTargetSwitch(
            TargetSwitchChoice.Save,
            currentTarget = "portrait",
            pendingTarget = "landscape",
            explicit = false,
        )
        assertEquals("landscape", saveSensor.target)
        assertNull(saveSensor.orientationLock)
        assertTrue(saveSensor.commitCurrent)

        // Stay cancels: target stays and the window locks back to it.
        val stay = resolveTargetSwitch(
            TargetSwitchChoice.Stay,
            currentTarget = "portrait",
            pendingTarget = "landscape",
            explicit = false,
        )
        assertEquals("portrait", stay.target)
        assertEquals("portrait", stay.orientationLock)
        assertFalse(stay.commitCurrent)
        assertFalse(stay.discardCurrent)

        // A clean switch needs no prompt.
        val clean = cleanTargetSwitch("landscape", explicit = true)
        assertEquals("landscape", clean.target)
        assertEquals("landscape", clean.orientationLock)
        assertFalse(clean.commitCurrent)
        assertFalse(clean.discardCurrent)
        assertNull(cleanTargetSwitch("landscape", explicit = false).orientationLock)
    }

    @Test
    fun `rotating back to the current target cancels a sensor-driven switch prompt`() {
        // The window rotated to the other orientation: request that target.
        assertEquals(
            SensorSwitchAction.RequestSwitch,
            sensorTargetSwitchAction("portrait", "landscape", null),
        )
        // Already prompting for that rotation: leave the prompt open.
        val sensorPrompt = TargetSwitchRequest(target = "portrait", explicit = false)
        assertEquals(
            SensorSwitchAction.None,
            sensorTargetSwitchAction("portrait", "landscape", sensorPrompt),
        )
        // Rotating back to the current target cancels the sensor prompt.
        assertEquals(
            SensorSwitchAction.CancelPrompt,
            sensorTargetSwitchAction("landscape", "landscape", sensorPrompt),
        )
        // An explicit Portrait | Landscape tap's prompt is not cancelled by the
        // window staying on the current target (or rotating away and back).
        val explicitPrompt = TargetSwitchRequest(target = "portrait", explicit = true)
        assertEquals(
            SensorSwitchAction.None,
            sensorTargetSwitchAction("landscape", "landscape", explicitPrompt),
        )
        assertEquals(
            SensorSwitchAction.None,
            sensorTargetSwitchAction("portrait", "landscape", explicitPrompt),
        )
        // Window already at the current target with no prompt: nothing to do.
        assertEquals(
            SensorSwitchAction.None,
            sensorTargetSwitchAction("landscape", "landscape", null),
        )
        // Garbage orientations never move the session.
        assertEquals(
            SensorSwitchAction.None,
            sensorTargetSwitchAction("sensor", "landscape", sensorPrompt),
        )
    }

    @Test
    fun `edit mode releases the viewing lock and honours an explicit target lock`() {
        // Sensor in edit mode: the window follows the device.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            requestedOrientationFor(OrientationSurface.EditMode, "portrait"),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            requestedOrientationFor(OrientationSurface.EditMode, "landscape"),
        )
        // An explicit target (or Stay) locks the window to that orientation,
        // even when the viewing setting or auto-rotate says otherwise.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            requestedOrientationFor(OrientationSurface.EditMode, "portrait", "landscape"),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            requestedOrientationFor(OrientationSurface.EditMode, "landscape", "portrait"),
        )
        // Leaving edit drops the edit lock and re-applies the viewing setting.
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
            requestedOrientationFor(OrientationSurface.DashboardViewer, "portrait", "landscape"),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            requestedOrientationFor(OrientationSurface.EditMode, "sensor", "sideways"),
        )
    }

    @Test
    fun `the dashboard session saves and normalizes the edit target and lock`() {
        val live = DashboardSession(
            editMode = true,
            selectedKeys = listOf("page-main::fixture-tach"),
            editTarget = "portrait",
            editOrientationLock = "portrait",
        )
        assertEquals(live, live.normalized())
        val saved = with(DashboardSession.Saver) {
            with(object : SaverScope {
                override fun canBeSaved(value: Any): Boolean = true
            }) { save(live) }
        }
        assertEquals(live, DashboardSession.Saver.restore(saved!!))

        // Leaving edit drops the target and lock; invalid values normalize away.
        val left = DashboardSession(
            editMode = false,
            editTarget = "portrait",
            editOrientationLock = "portrait",
        ).normalized()
        assertEquals(DashboardSession.EMPTY, left)
        val invalid = DashboardSession(
            editMode = true,
            editTarget = "sensor",
            editOrientationLock = "portrait",
        ).normalized()
        assertNull(invalid.editTarget)
        assertEquals("portrait", invalid.editOrientationLock)
    }

    @Test
    fun `frame aspect labels make clear which orientation layout is being edited`() {
        assertEquals("Portrait layout", orientationLayoutName("portrait"))
        assertEquals("Landscape layout", orientationLayoutName("landscape"))
        assertEquals("Frame aspect · Portrait layout", frameAspectRowTitle("portrait"))
        assertEquals(
            "Landscape layout · Aspect: match · tap to change.",
            frameAspectRowSupport("landscape", null, baselineAspect, isDocumentLayout = true),
        )
        assertEquals(
            "Portrait layout · Default · 9:19.5 · tap to change.",
            frameAspectRowSupport(
                "portrait",
                null,
                1.0 / baselineAspect,
                isDocumentLayout = false,
            ),
        )
        assertEquals(
            "Portrait layout · Aspect: 16:9 · tap to change.",
            frameAspectRowSupport("portrait", 16.0 / 9.0, 1.0 / baselineAspect, false),
        )
        assertEquals(
            "Frame aspect — Landscape layout",
            frameAspectDialogTitle("landscape"),
        )
        assertEquals("Match Baseline · 19.5:9", frameAspectDefaultLabel(true, baselineAspect))
        assertEquals("Default · 9:19.5", frameAspectDefaultLabel(false, 1.0 / baselineAspect))
    }

    // -- orientation ownership and defaults ------------------------------------

    @Test
    fun `document orientation ownership follows the recorded hint or the frame shape`() {
        val store = newStore()
        val imported = (store.importText(fixtureText()) as ImportResult.Ok).entry
        assertEquals("landscape", store.documentOrientation(imported))
        assertEquals("portrait", store.alternateOrientation(imported))
        near(baselineAspect, store.orientationAspectDefault(imported, "landscape"), 1e-9)
        near(1.0 / baselineAspect, store.orientationAspectDefault(imported, "portrait"), 1e-9)
        assertNull(store.orientationAspectOverride(imported, "landscape"))
        assertNull(store.orientationAspectOverride(imported, "portrait"))

        // A portrait hint owns the document layout even with a wide viewport.
        val portraitHint = (store.importText(
            variant("portrait", 2.1667).replace("\"format-fixture\"", "\"portrait-hint\""),
        ) as ImportResult.Ok).entry
        assertEquals("portrait", store.documentOrientation(portraitHint))

        // A sensor/missing hint takes its ownership from the frame shape.
        val sensorPortrait = (store.importText(
            variant("sensor", 0.5).replace("\"format-fixture\"", "\"sensor-portrait\""),
        ) as ImportResult.Ok).entry
        assertEquals("portrait", store.documentOrientation(sensorPortrait))
        assertEquals("landscape", store.alternateOrientation(sensorPortrait))

        val sensorWide = (store.importText(
            variant(null, 16.0 / 9.0).replace("\"format-fixture\"", "\"sensor-wide\""),
        ) as ImportResult.Ok).entry
        assertEquals("landscape", store.documentOrientation(sensorWide))

        val noFrame = (store.importText(
            variant("sensor", null).replace("\"format-fixture\"", "\"sensor-default\""),
        ) as ImportResult.Ok).entry
        assertEquals("landscape", store.documentOrientation(noFrame))
        near(19.5 / 9.0, store.orientationAspectDefault(noFrame, "landscape"), 1e-9)
    }

    @Test
    fun `orientation aspect overrides are per layout durable and reset to their defaults`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry

        store.setOrientationAspect(entry.id, "landscape", 16.0 / 9.0)
        val overriddenDoc = store.entry(entry.id)!!
        near(16.0 / 9.0, overriddenDoc.aspect!!, 1e-9)
        val docLayout = store.resolvedLayout(overriddenDoc, "landscape")!!
        near(16.0 / 9.0, docLayout.frameAspect, 1e-9)
        near(baselineAspect, docLayout.frameAspectDefault, 1e-9)
        near(16.0 / 9.0, docLayout.frameAspectOverride!!, 1e-9)
        // Documents and baseline viewport are untouched by the phone override.
        assertEquals("landscape", Bundle.parse(store.exportText(entry.id).text).orientation)
        near(
            baselineAspect,
            Json.parseToJsonElement(store.exportText(entry.id).text)
                .jsonObject["viewport"]!!.jsonObject["aspect"]!!.jsonPrimitive.content.toDouble(),
            1e-9,
        )

        // Alternate override seeds the alternate layout and is stored beside it.
        store.setOrientationAspect(entry.id, "portrait", 0.75)
        val stored = store.storedLayouts(store.entry(entry.id)!!)
        assertNotNull(stored.alternate)
        near(0.75, stored.alternate!!.frameAspect!!, 1e-9)
        val altLayout = store.resolvedLayout(store.entry(entry.id)!!, "portrait")!!
        assertTrue(altLayout.edited)
        near(0.75, altLayout.frameAspect, 1e-9)
        near(1.0 / baselineAspect, altLayout.frameAspectDefault, 1e-9)

        // Clearing returns each to its default; the document override clears
        // from the index too.
        store.setOrientationAspect(entry.id, "portrait", null)
        assertNull(store.orientationAspectOverride(store.entry(entry.id)!!, "portrait"))
        near(1.0 / baselineAspect, store.resolvedLayout(store.entry(entry.id)!!, "portrait")!!.frameAspect, 1e-9)
        store.setOrientationAspect(entry.id, "landscape", null)
        assertNull(store.entry(entry.id)!!.aspect)
        assertNull(store.orientationAspectOverride(store.entry(entry.id)!!, "landscape"))

        // A value that cannot describe a frame is refused.
        store.setOrientationAspect(entry.id, "portrait", Double.NaN)
        assertNull(store.orientationAspectOverride(store.entry(entry.id)!!, "portrait"))
    }

    // -- durability and thumbnail ----------------------------------------------

    @Test
    fun `the alternate layout survives an index rebuild while the thumbnail stays document-layout`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(entry.id, "landscape", 1.5)
        val beforeThumb = store.thumbnailDocument(store.entry(entry.id)!!)!!

        store.openEditSession(entry.id, "portrait")!!
        store.patchDash(entry.id, layoutPatch("fixture-tach", 0.42))
        assertTrue(store.saveEditSession(entry.id))
        store.discardEditSession(entry.id)

        // Only the alternate layout moved: the thumbnail fingerprint (document
        // layout + document frame) is unchanged and its source is the document.
        val afterThumb = store.thumbnailDocument(store.entry(entry.id)!!)!!
        assertEquals(beforeThumb.fingerprint, afterThumb.fingerprint)
        near(1.5, afterThumb.aspect, 1e-9)
        val thumbDash = Json.parseToJsonElement(afterThumb.bundleJson).jsonObject["dash"]!!.jsonObject
        val thumbTach = DocumentStore.instanceOf(thumbDash, "page-main", "fixture-tach")!!
        assertTrue(thumbTach["layout"]!!.jsonObject["x"]!!.jsonPrimitive.content != "0.42")

        // A torn index is rebuilt from the documents; the durable layout file
        // keeps both the document override and the alternate layout.
        library.resolve("index.json").writeText("{ torn")
        val reopened = LibraryStore(library)
        val recovered = reopened.entry(entry.id)!!
        near(1.5, recovered.aspect!!, 1e-9)
        val layouts = reopened.storedLayouts(recovered)
        near(1.5, layouts.documentFrameAspect!!, 1e-9)
        assertNotNull(layouts.alternate)
        near(0.42, rectX(reopened, entry.id, "portrait", "fixture-tach"), 1e-6)
        assertTrue(reopened.resolvedLayout(recovered, "portrait")!!.edited)
        // The document orientation is still the untouched document layout.
        assertTrue(reopened.resolvedLayout(recovered, "landscape")!!.isDocumentLayout)
        assertTrue(rectX(reopened, entry.id, "landscape", "fixture-tach") != 0.42)
        // Export stays document-layout-only.
        val exported = reopened.exportText(entry.id).text
        assertTrue(exported.contains("\"orientation\":\"landscape\""))
        assertFalse(exported.contains("orientation-layouts"))
        assertFalse(exported.contains("0.42"))
    }

    @Test
    fun `session reset and save keep the index aspect in step with the durable override`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(entry.id, "landscape", 1.5)
        near(1.5, store.entry(entry.id)!!.aspect!!, 1e-9)

        store.openEditSession(entry.id, "landscape")!!
        store.patchDash(entry.id, layoutPatch("fixture-tach", 0.42))
        store.patchDash(entry.id, """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""")
        assertTrue(store.resetToBaseline(entry.id))
        // Reset is buffered until Save; the committed override is still there.
        near(1.5, store.entry(entry.id)!!.aspect!!, 1e-9)
        assertTrue(store.saveEditSession(entry.id))
        assertNull(store.entry(entry.id)!!.aspect)
        assertNull(store.storedLayouts(store.entry(entry.id)!!).documentFrameAspect)
        store.discardEditSession(entry.id)

        // A no-session reset also clears the document override.
        store.setOrientationAspect(entry.id, "landscape", 1.25)
        near(1.25, store.entry(entry.id)!!.aspect!!, 1e-9)
        assertTrue(store.resetToBaseline(entry.id))
        assertNull(store.entry(entry.id)!!.aspect)
        assertNull(store.storedLayouts(store.entry(entry.id)!!).documentFrameAspect)
    }

    // -- re-import / duplicate / conversion ------------------------------------

    @Test
    fun `re-import treats the alternative layout as an edit`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(entry.id, "landscape", 1.25)
        store.setOrientationAspect(entry.id, "portrait", 0.75)

        // KeepEdits keeps the alternate layout and the document override.
        val keepPending = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        near(1.25, keepPending.existing!!.aspect!!, 1e-9)
        val kept = store.resolve(keepPending, ReimportChoice.KeepEdits) as ImportResult.Ok
        near(1.25, store.entry(kept.entry.id)!!.aspect!!, 1e-9)
        val keptLayouts = store.storedLayouts(store.entry(kept.entry.id)!!)
        near(1.25, keptLayouts.documentFrameAspect!!, 1e-9)
        assertNotNull(keptLayouts.alternate)
        near(0.75, keptLayouts.alternate!!.frameAspect!!, 1e-9)

        // KeepBoth's new entry starts without an alternate layout or override.
        val bothPending = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        val split = store.resolve(bothPending, ReimportChoice.KeepBoth) as ImportResult.Ok
        assertNull(store.entry(split.entry.id)!!.aspect)
        val splitLayouts = store.storedLayouts(store.entry(split.entry.id)!!)
        assertTrue(splitLayouts.isEmpty)
        assertFalse(store.resolvedLayout(store.entry(split.entry.id)!!, "portrait")!!.edited)
        // The original keeps its layout.
        near(0.75, store.storedLayouts(store.entry(kept.entry.id)!!).alternate!!.frameAspect!!, 1e-9)

        // Adopt drops the alternate layout (back to the unedited fit fallback)
        // while the document override survives as before.
        val adoptPending = (store.importText(fixtureText()) as ImportResult.NeedsDecision).pending
        val adopted = store.resolve(adoptPending, ReimportChoice.Adopt) as ImportResult.Ok
        near(1.25, store.entry(adopted.entry.id)!!.aspect!!, 1e-9)
        val adoptedLayouts = store.storedLayouts(store.entry(adopted.entry.id)!!)
        near(1.25, adoptedLayouts.documentFrameAspect!!, 1e-9)
        assertNull(adoptedLayouts.alternate)
        assertFalse(store.resolvedLayout(store.entry(adopted.entry.id)!!, "portrait")!!.edited)
    }

    @Test
    fun `duplicate copies the alternate layout and both overrides independently`() {
        val store = newStore()
        val source = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(source.id, "landscape", 1.25)
        store.setOrientationAspect(source.id, "portrait", 0.75)
        store.openEditSession(source.id, "portrait")!!
        store.patchDash(source.id, layoutPatch("fixture-tach", 0.42))
        assertTrue(store.saveEditSession(source.id))
        store.discardEditSession(source.id)

        val copy = (store.duplicate(source.id) as DuplicateResult.Ok).entry
        near(1.25, copy.aspect!!, 1e-9)
        assertEquals(
            store.storedLayouts(store.entry(source.id)!!),
            store.storedLayouts(store.entry(copy.id)!!),
        )
        near(0.42, rectX(store, copy.id, "portrait", "fixture-tach"), 1e-6)

        // Editing the copy's alternate layout leaves the source alone.
        store.openEditSession(copy.id, "portrait")!!
        store.patchDash(copy.id, layoutPatch("fixture-tach", 0.9))
        assertTrue(store.saveEditSession(copy.id))
        store.discardEditSession(copy.id)
        near(0.9, rectX(store, copy.id, "portrait", "fixture-tach"), 1e-6)
        near(0.42, rectX(store, source.id, "portrait", "fixture-tach"), 1e-6)
    }

    @Test
    fun `definition conversion copies the alternate layout with rects pruned to the converted dash`() {
        val store = newStore()
        installDefinition(store, fixtureSignature, "rpm = scalar, U16, 0, \"RPM\", 1, 0")
        val imported = store.importText(fixtureText()) as ImportResult.Ok
        val sourceId = imported.entry.id
        store.setOrientationAspect(sourceId, "landscape", 1.25)
        store.setOrientationAspect(sourceId, "portrait", 0.75)
        val target = installDefinition(
            store,
            "rusEFI 2026.target.board.1",
            listOf(
                "coolant = scalar, S16, 12, \"deg C\", 0.01, 0",
                "rpmvalue = scalar, U16, 4, \"RPM\", 1, 0",
                "MAPValue = scalar, U16, 30, \"kPa\", 0.02, 0",
                "VETrim = scalar, U16, 40, \"%\", 1, 0",
                "clt = scalar, S16, 44, \"deg C\", 0.1, 0",
            ).joinToString("\n"),
        )

        val result = store.convert(
            sourceId,
            target.id,
            mapOf(
                // Delete the boost gauge: its placement and alternate rect go too.
                "MAPValue" to DefinitionConversion.ConversionChoice.DeletedGauges,
                "egoCorrectionForVeAnalyze" to
                    DefinitionConversion.ConversionChoice.Mapped("VETrim"),
                "sd_present" to DefinitionConversion.ConversionChoice.Skipped,
                "wbo0_hasFault" to DefinitionConversion.ConversionChoice.LeftUnmapped,
            ),
        )
        assertTrue("got $result", result is ConvertResult.Ok)
        val converted = (result as ConvertResult.Ok).entry
        near(1.25, converted.aspect!!, 1e-9)
        val layouts = store.storedLayouts(store.entry(converted.id)!!)
        near(1.25, layouts.documentFrameAspect!!, 1e-9)
        val alternate = layouts.alternate!!
        near(0.75, alternate.frameAspect!!, 1e-9)
        assertEquals("portrait", alternate.orientation)
        val pageRects = alternate.pages["page-main"]!!.jsonObject
        assertFalse(
            "the deleted boost gauge's alternate rect is pruned",
            pageRects.containsKey("fixture-boost"),
        )
        assertTrue(pageRects.containsKey("fixture-tach"))
        // The converted document layout also lacks the deleted placement.
        val convertedDash = Json.parseToJsonElement(store.dashJson(converted.id)!!).jsonObject
        assertNull(DocumentStore.instanceOf(convertedDash, "page-main", "fixture-boost"))
        // The source entry keeps its layout untouched.
        assertNotNull(store.storedLayouts(store.entry(sourceId)!!).alternate!!.pages["page-main"]!!.jsonObject["fixture-tach"])
        assertEquals("landscape", store.documentOrientation(store.entry(converted.id)!!))
    }

    // -- legacy index aspect and torn layout files -----------------------------

    @Test
    fun `a legacy index aspect override is shared by viewer and editor and migrated on save`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setAspect(entry.id, 1.5)
        // Simulate the pre-#114 state: the index carries the override and no
        // durable layout file exists yet.
        val layoutsFile = File(library, "${entry.id}/orientation-layouts.json")
        assertTrue(layoutsFile.delete())
        val legacy = store.entry(entry.id)!!
        near(1.5, legacy.aspect!!, 1e-9)

        val viewer = store.resolvedLayout(legacy, "landscape")!!
        near(1.5, viewer.frameAspect, 1e-9)
        near(1.5, viewer.frameAspectOverride!!, 1e-9)

        val opened = store.openEditSession(entry.id, "landscape")!!
        near(1.5, opened.frameAspect, 1e-9)
        near(1.5, opened.frameAspectOverride!!, 1e-9)

        store.patchDash(entry.id, """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""")
        assertTrue(store.saveEditSession(entry.id))
        near(1.5, store.entry(entry.id)!!.aspect!!, 1e-9)
        val migrated = store.storedLayouts(store.entry(entry.id)!!)
        near(1.5, migrated.documentFrameAspect!!, 1e-9)
        assertTrue(layoutsFile.isFile)

        // Reset clears the override; Save clears both the file and the index.
        assertTrue(store.resetToBaseline(entry.id))
        assertNull(store.editSessionState(entry.id)!!.frameAspectOverride)
        assertTrue(store.saveEditSession(entry.id))
        assertNull(store.entry(entry.id)!!.aspect)
        assertNull(store.storedLayouts(store.entry(entry.id)!!).documentFrameAspect)
        near(baselineAspect, store.resolvedLayout(store.entry(entry.id)!!, "landscape")!!.frameAspect, 1e-9)
    }

    @Test
    fun `setting an alternate override on a legacy aspect entry migrates the document override`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setAspect(entry.id, 1.5)
        val layoutsFile = File(library, "${entry.id}/orientation-layouts.json")
        assertTrue(layoutsFile.delete())

        store.setOrientationAspect(entry.id, "portrait", 0.75)
        val stored = store.storedLayouts(store.entry(entry.id)!!)
        near(1.5, stored.documentFrameAspect!!, 1e-9)
        near(0.75, stored.alternate!!.frameAspect!!, 1e-9)
        near(1.5, store.resolvedLayout(store.entry(entry.id)!!, "landscape")!!.frameAspect, 1e-9)
    }

    @Test
    fun `a torn layout file is surfaced by the viewer and refuses conversion and duplicate`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(entry.id, "landscape", 1.5)
        val layoutsFile = File(library, "${entry.id}/orientation-layouts.json")
        layoutsFile.writeText("{ not a layout file")

        val opened = store.open(entry.id)
        assertTrue("expected unreadable, got $opened", opened is OpenResult.Unreadable)
        assertNotNull((opened as OpenResult.Unreadable).message)

        val thrown = runCatching { store.storedLayouts(store.entry(entry.id)!!) }.exceptionOrNull()
        assertTrue("expected DocumentException, got $thrown", thrown is DocumentException)

        assertTrue(store.duplicate(entry.id) is DuplicateResult.Failed)

        installDefinition(store, fixtureSignature, "rpm = scalar, U16, 0, \"RPM\", 1, 0")
        val target = installDefinition(
            store,
            "rusEFI 2026.target.board.1",
            "coolant = scalar, S16, 12, \"deg C\", 0.01, 0",
        )
        assertTrue(store.conversionPlan(entry.id, target.id) is ConversionPlanResult.Refused)
        assertTrue(
            store.convert(
                entry.id,
                target.id,
                mapOf("rpm" to DefinitionConversion.ConversionChoice.Mapped("coolant")),
            ) is ConvertResult.Failed,
        )

        // Export and the thumbnail render the document layout and stay coherent.
        assertTrue(store.exportText(entry.id).text.isNotBlank())
        assertNotNull(store.thumbnailDocument(store.entry(entry.id)!!))
    }

    @Test
    fun `save and sync never clear the index aspect because the layout file is unreadable`() {
        val store = newStore()
        val entry = (store.importText(fixtureText()) as ImportResult.Ok).entry
        store.setOrientationAspect(entry.id, "landscape", 1.5)
        store.openEditSession(entry.id, "landscape")!!
        store.patchDash(entry.id, """{"pages":{"page-main":{"fixture-tach":{"channel":"fuelTankLevel"}}}}""")
        // Corrupt the layout file while the session is open; the buffer has no
        // layout change, so Save writes only the dash and then syncs the index.
        File(library, "${entry.id}/orientation-layouts.json").writeText("{ not a layout file")
        assertTrue(store.saveEditSession(entry.id))
        near(1.5, store.entry(entry.id)!!.aspect!!, 1e-9)
    }
}
