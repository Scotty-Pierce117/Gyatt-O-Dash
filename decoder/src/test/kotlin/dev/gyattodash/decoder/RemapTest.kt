package dev.gyattodash.decoder

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A gauge may be placed more than once, and remaps are per instance (ADR
 * 0004's documents): editing one instance must not unhook the binding of the
 * other one on screen. The export path already collected bindings per
 * instance; the live decoder used to collapse them by gauge.
 */
class RemapTest {

    private fun fixture(): Bundle = Bundle.parse(
        File(System.getProperty("gdash.fixtures") ?: "../docs/spec/fixtures")
            .resolve("format-fixture.gdash")
            .readText(),
    )

    private fun instance(ref: String, channel: String? = null): JsonObject = JsonObject(
        buildMap {
            put("gauge_ref", JsonPrimitive(ref))
            if (channel != null) put("channel_override", JsonPrimitive(channel))
        },
    )

    private fun dash(vararg pages: Pair<String, List<JsonObject>>): JsonObject = JsonObject(
        mapOf(
            "pages" to JsonArray(
                pages.map { (id, items) ->
                    JsonObject(
                        mapOf(
                            "id" to JsonPrimitive(id),
                            "name" to JsonPrimitive(id),
                            "items" to JsonArray(items),
                        ),
                    )
                },
            ),
        ),
    )

    @Test
    fun `two instances of one gauge keep both bindings when one is remapped`() {
        val bundle = fixture()
        val overrides = DocumentStore.channelOverridesOf(
            dash(
                "page-main" to listOf(
                    instance("fixture-tach", "fuelTankLevel"),
                    instance("fixture-tach"),
                ),
            ),
        )

        // The edited instance carries its remap; the other instance of the
        // same gauge says "authored" — its page is part of its identity.
        assertEquals(
            listOf(
                ChannelOverride("fixture-tach", "fuelTankLevel", "page-main"),
                ChannelOverride("fixture-tach", "", "page-main"),
            ),
            overrides,
        )

        val effective = bundle.effectiveEntries(overrides).map { it.name.lowercase() }

        // The remapped instance's channel and the untouched instance's
        // authored one are both needed on screen.
        assertTrue("fueltanklevel" in effective, "the remap is not polled: $effective")
        assertTrue("rpmvalue" in effective, "the authored binding was dropped: $effective")
    }

    @Test
    fun `two remapped instances of one gauge poll both channels`() {
        val bundle = fixture()
        val overrides = DocumentStore.channelOverridesOf(
            dash(
                "page-main" to listOf(instance("fixture-tach", "fuelTankLevel")),
                "page-two" to listOf(instance("fixture-tach", "runningAirmass")),
            ),
        )

        assertEquals(
            listOf(
                ChannelOverride("fixture-tach", "fuelTankLevel", "page-main"),
                ChannelOverride("fixture-tach", "runningAirmass", "page-two"),
            ),
            overrides,
        )

        val effective = bundle.effectiveEntries(overrides).map { it.name.lowercase() }

        assertTrue("fueltanklevel" in effective, "$effective")
        assertTrue("runningairmass" in effective, "$effective")
        // Every instance is remapped, so the authored binding is not needed.
        assertFalse("rpmvalue" in effective, "$effective")
    }
}
