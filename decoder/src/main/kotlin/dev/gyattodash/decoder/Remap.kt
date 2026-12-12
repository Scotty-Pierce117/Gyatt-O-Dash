package dev.gyattodash.decoder

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * A phone-side remap of one gauge's channel binding.
 *
 * Only the channel name travels: the overrides store and editor are a
 * separate issue. The gauge is identified by the ULID in its `id` field; a
 * name that the catalogue does not carry simply contributes no entry, which is
 * how an unresolved (device) channel stays out of the ECU map.
 */
data class ChannelOverride(val gauge: String, val channel: String)

private val json = Json { ignoreUnknownKeys = true }

/**
 * The channels the dashboard must actually decode and poll, given the
 * overrides the phone holds.
 *
 * With no overrides this is exactly `channels.entries` — the authored closure,
 * untouched. With an override, the affected gauge contributes its effective
 * binding instead of its authored primary, and the result is the closure of
 * those bindings drawn from the catalogue in its evaluation order. An
 * expression brings its inputs (transitively); its raw dependencies are what
 * the poll slices then cover.
 */
fun Bundle.effectiveEntries(
    overrides: Collection<ChannelOverride> = emptyList(),
): List<ChannelEntry> {
    if (overrides.isEmpty()) return channels.entries

    val remapped = HashMap<String, String>()
    for (override in overrides) {
        if (override.channel.isNotBlank()) remapped[override.gauge] = override.channel
    }

    // The catalogue is the dump; when a hand-trimmed bundle omits it, the
    // authored closure is still the only table available.
    val ordered = if (channels.catalogue.isNotEmpty()) channels.catalogue else channels.entries
    val byName = HashMap<String, ChannelEntry>(ordered.size)
    for (entry in ordered) byName.putIfAbsent(entry.name.lowercase(), entry)

    val needed = HashSet<String>()
    fun requireChannel(name: String?) {
        if (name.isNullOrBlank()) return
        val key = name.lowercase()
        if (!needed.add(key)) return
        val entry = byName[key] ?: return
        entry.expression?.let { expression ->
            for (variable in expressionVariables(expression)) requireChannel(variable)
        }
    }

    for (text in gaugesJson) {
        val gauge = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: continue
        val data = gauge["data"] as? JsonObject ?: continue
        val id = (gauge["id"] as? JsonPrimitive)?.contentOrNull
        val primary = id?.let { remapped[it] }
            ?: (data["channel"] as? JsonPrimitive)?.contentOrNull
        requireChannel(primary)

        (data["fallbacks"] as? JsonArray)?.forEach { fallback ->
            requireChannel((fallback as? JsonPrimitive)?.contentOrNull)
        }
        (data["inputs"] as? JsonObject)?.values?.forEach { input ->
            val inputObject = input as? JsonObject ?: return@forEach
            requireChannel((inputObject["channel"] as? JsonPrimitive)?.contentOrNull)
            (inputObject["fallbacks"] as? JsonArray)?.forEach { fallback ->
                requireChannel((fallback as? JsonPrimitive)?.contentOrNull)
            }
        }
    }

    return ordered.filter { it.name.lowercase() in needed }
}

/** Every channel an expression reads, in the order it reads them. */
internal fun expressionVariables(expr: Expr): Set<String> = when (expr) {
    is Expr.Num -> emptySet()
    is Expr.Var -> setOf(expr.name)
    is Expr.Un -> expressionVariables(expr.a)
    is Expr.Bin -> expressionVariables(expr.a) + expressionVariables(expr.b)
    is Expr.Tern -> expressionVariables(expr.c) + expressionVariables(expr.t) + expressionVariables(expr.f)
    is Expr.Call -> expr.args.flatMap { expressionVariables(it) }.toSet()
}
