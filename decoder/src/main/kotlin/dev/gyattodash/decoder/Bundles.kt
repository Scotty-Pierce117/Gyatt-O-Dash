package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What the library screen needs to show without rendering anything. */
data class DashboardSummary(
    val name: String,
    val pages: Int,
    val instances: Int,
    val gauges: Int,
)

/**
 * Bundle-level checks that decide whether a file can be installed at all.
 *
 * These live here rather than in the app so the decoder's JVM tests cover them:
 * a phone that imports a dashboard with holes is worse than one that says no,
 * and this is where "no" is decided.
 */
object Bundles {

    private val json = Json { ignoreUnknownKeys = true }

    fun summary(bundle: Bundle): DashboardSummary {
        val dash = dashObject(bundle)
        val pages = pagesOf(dash)
        val name = (dash["name"] as? JsonPrimitive)?.content ?: "Untitled"
        return DashboardSummary(
            name = name,
            pages = pages.size,
            instances = pages.sumOf { (it as? JsonObject)?.items()?.size ?: 0 },
            gauges = bundle.gaugesJson.size,
        )
    }

    /**
     * Every `gauge_ref` must resolve inside the same bundle. Refusals name the
     * offending page and reference, because "invalid bundle" alone is useless
     * to someone holding a file a friend sent them.
     *
     * A bundle with **no gauges** is legal: a phone-authored dashboard starts
     * as one empty page (ADR 0004), and zero gauges reach nothing. Only a
     * reference that cannot be resolved is a hole.
     */
    fun validateReferences(bundle: Bundle) {
        val known = bundle.gaugesJson
            .mapNotNull { (json.parseToJsonElement(it) as? JsonObject)?.get("id")?.content() }
            .toSet()

        for (page in pagesOf(dashObject(bundle))) {
            val pageObj = page as? JsonObject ?: continue
            val pageName = pageObj.getString("name") ?: "?"
            for (item in pageObj.items()) {
                val ref = (item as? JsonObject)?.getString("gauge_ref")
                    ?: throw BundleException("page '$pageName' has an instance with no gauge_ref")
                if (ref !in known) {
                    throw BundleException(
                        "page '$pageName' references gauge '$ref', which the bundle does not carry",
                    )
                }
            }
        }
    }

    /** Every channel name the gauges can ask for, in a stable order. */
    fun channels(bundle: Bundle): List<String> {
        val out = LinkedHashSet<String>()
        for (gaugeJson in bundle.gaugesJson) {
            val data = (json.parseToJsonElement(gaugeJson) as? JsonObject)
                ?.get("data") as? JsonObject ?: continue
            data.getString("channel")?.takeIf { it.isNotBlank() }?.let(out::add)
            (data["fallbacks"] as? JsonArray)?.forEach { fallback ->
                (fallback as? JsonPrimitive)?.content?.let(out::add)
            }
        }
        return out.toList()
    }

    private fun dashObject(bundle: Bundle): JsonObject =
        bundle.dashJson?.let { json.parseToJsonElement(it) as? JsonObject }
            ?: throw BundleException("bundle has no dashboard")

    private fun pagesOf(dash: JsonObject): List<kotlinx.serialization.json.JsonElement> =
        (dash["pages"] as? JsonArray)
            ?: throw BundleException("dashboard has no pages")

    private fun JsonObject.items(): List<kotlinx.serialization.json.JsonElement> =
        (this["items"] as? JsonArray) ?: emptyList()

    private fun JsonObject.getString(key: String): String? = (this[key] as? JsonPrimitive)?.content

    private fun kotlinx.serialization.json.JsonElement.content(): String? =
        (this as? JsonPrimitive)?.content
}
