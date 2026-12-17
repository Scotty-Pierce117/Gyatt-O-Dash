package dev.gyattodash.decoder

import java.io.File
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.io.TempDir

/**
 * The fixed design frame (ADR 0005, decision #32).
 *
 * The aspect is a per-entry fact: `viewport.aspect` from the imported Baseline
 * or a phone-authored entry's cloned `manifest.json`, with the orientation's
 * panel shape only as a fallback. Nothing here may depend on the items.
 */
class FrameTest {

    @TempDir
    lateinit var tmp: File

    private fun fixtureText(): String =
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText()

    private fun newStore(): DocumentStore = DocumentStore(tmp.resolve("library"))

    private fun fixtureRoot(): JsonObject =
        Json.parseToJsonElement(fixtureText()).jsonObject

    private fun near(expected: Double, actual: Double) {
        assertTrue(
            abs(expected - actual) < 1e-9,
            "expected $expected but was $actual",
        )
    }

    /** The fixture with its viewport replaced (or dropped) and its hint set. */
    private fun variant(orientation: String?, viewport: JsonObject?): String {
        val fields = fixtureRoot().toMutableMap()
        if (viewport == null) fields.remove("viewport") else fields["viewport"] = viewport
        if (orientation == null) fields.remove("orientation") else {
            fields["orientation"] = JsonPrimitive(orientation)
        }
        return JsonObject(fields).toString()
    }

    private fun thaw(store: DocumentStore, text: String): String {
        val bundle = Bundle.parse(text)
        store.thaw(bundle, text.toByteArray(Charsets.UTF_8), patchesJson = null)
        return bundle.dashboardId
    }

    private fun viewport(aspect: kotlinx.serialization.json.JsonElement): JsonObject =
        JsonObject(mapOf("aspect" to aspect))

    private fun activeDefinition(): EcuDefinition {
        val bundle = Bundle.parse(fixtureText())
        return EcuDefinition(
            id = "bundled-demo",
            family = EcuFamily.RUSEFI,
            name = "demo",
            signature = bundle.iniSignature!!,
            channels = bundle.channels,
        )
    }

    // -- extraction --------------------------------------------------------------

    @Test
    fun `the Baseline's viewport aspect is the frame`() {
        val store = newStore()
        val id = thaw(store, fixtureText())

        near(2.1667, store.frameAspect(id))
    }

    @Test
    fun `an authored entry takes its frame from the cloned manifest`() {
        val store = newStore()
        val authored = store.createAuthored("My Phone Dash", activeDefinition())

        // A definition carries no dashboard viewport; a fresh authored entry
        // starts sensor and derives the reference landscape frame.
        near(Frames.LANDSCAPE, store.frameAspect(authored.id))

        // The manifest is the authored entry's own record, not a pointer: a
        // changed aspect is read from it without any definition.
        val manifest = Json.parseToJsonElement(store.manifestFile(authored.id).readText())
            .jsonObject
        val rewritten = JsonObject(
            manifest.toMutableMap().apply { put("viewport", viewport(JsonPrimitive(1.5))) },
        )
        store.manifestFile(authored.id).writeText(rewritten.toString())

        near(1.5, store.frameAspect(authored.id))
    }

    // -- fallbacks ---------------------------------------------------------------

    @Test
    fun `a landscape bundle without an aspect is 19 point 5 by 9`() {
        val store = newStore()
        val id = thaw(store, variant(orientation = "landscape", viewport = null))

        near(Frames.LANDSCAPE, store.frameAspect(id))
        near(2.1666666666666665, store.frameAspect(id))
    }

    @Test
    fun `a portrait bundle without an aspect is 9 by 19 point 5`() {
        val store = newStore()
        val id = thaw(store, variant(orientation = "portrait", viewport = null))

        near(Frames.PORTRAIT, store.frameAspect(id))
        near(1.0 / 2.1666666666666665, store.frameAspect(id))
    }

    @Test
    fun `an entry with no recorded hint falls back to landscape`() {
        val store = newStore()
        val id = thaw(store, variant(orientation = null, viewport = null))

        near(Frames.LANDSCAPE, store.frameAspect(id))
    }

    @Test
    fun `a malformed aspect is ignored`() {
        val store = newStore()

        val zero = thaw(store, variant("portrait", viewport(JsonPrimitive(0))))
        near(Frames.PORTRAIT, store.frameAspect(zero))

        val text = variant("portrait", viewport(JsonPrimitive("wide")))
        val id = Bundle.parse(text).dashboardId
        store.writeBaseline(id, text.toByteArray(Charsets.UTF_8))
        near(Frames.PORTRAIT, store.frameAspect(id))
    }

    @Test
    fun `the phone's orientation setting is the fallback key, not an override of a recorded frame`() {
        val store = newStore()
        val noAspect = thaw(store, variant(orientation = "landscape", viewport = null))

        // No recorded frame: the phone's current orientation decides.
        near(Frames.PORTRAIT, store.frameAspect(noAspect, orientationHint = "portrait"))
        near(Frames.LANDSCAPE, store.frameAspect(noAspect, orientationHint = "sensor"))

        // A recorded frame is the design contract; changing the phone's
        // orientation cannot reshape it.
        val recorded = thaw(store, fixtureText())
        near(2.1667, store.frameAspect(recorded, orientationHint = "portrait"))
    }

    @Test
    fun `an authored entry without a viewport derives from its stored orientation`() {
        val store = newStore()
        val authored = store.createAuthored("Phone Dash", activeDefinition())

        near(Frames.LANDSCAPE, store.frameAspect(authored.id))
        near(Frames.PORTRAIT, store.frameAspect(authored.id, orientationHint = "portrait"))
    }
}
