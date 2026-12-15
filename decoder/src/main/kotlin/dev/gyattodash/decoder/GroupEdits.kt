package dev.gyattodash.decoder

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * The dash-level group edits the gauge editor makes (issue #60).
 *
 * A group owns one channel binding and the ascending threshold set; each
 * member decides what it looks like in the five states (its `state_style`).
 * Membership has two halves and both are written: the group's `members` list
 * (authoritative) and the instance's `group` field (the hint). A disagreement
 * between them is a validator error, so every write here keeps them in step.
 *
 * **An empty group is deleted.** The validator only warns on it, but a group
 * with no members evaluates nothing and lingers as an orphan in the export;
 * the editor's call is to prune it as soon as its last member leaves. The same
 * applies when a member joins another group: the group it left is pruned when
 * that was its last member.
 *
 * The model has no group `name` beyond its id: the editor asks for a name,
 * slugs it into a unique id, and shows that id. The group also has no fade
 * slot — the zone fade is per-member motion (`motion_overrides.elements.zone.fade_ms`)
 * — so "the group's fade" is written to every member's instance motion in the
 * same atomic dash write.
 */
object GroupEdits {

    /** One placement a group decides the state of. */
    data class Member(val pageId: String, val gaugeRef: String)

    /** One group as the editor reads it. */
    data class Facts(
        val id: String,
        val channel: String,
        val thresholds: Thresholds.Values,
        /** Per-boundary hysteresis; an absent key means the model's 1% default. */
        val jitter: Map<String, Double?>,
        /** The fade this group's members share, when one is authored. */
        val fadeMs: Double?,
        val members: List<Member>,
    ) {
        val memberCount: Int get() = members.size
    }

    /** The group facts and colours one placement's editor needs. */
    data class Section(
        /** The group the placement and the membership list agree on, if any. */
        val group: Facts?,
        /**
         * The placement's `group` field names a group that does not list it.
         * The editor says so and offers the repairs (join or leave).
         */
        val dangling: String?,
        /** Every group in the dashboard, for the join list. */
        val groups: List<Facts>,
        /** The placement's own per-state colours (`state_style`), by token. */
        val stateColours: Map<String, String>,
    )

    /**
     * What one write did: the dash document as it now stands, or why not.
     *
     * [Written] carries the immutable `JsonObject` so a buffered session can
     * keep its structural sharing (a group edit reuses every untouched subtree
     * by reference); [text] is rendered lazily for the no-session commit path
     * and the host push, never reparsed back into a fresh object graph.
     */
    sealed interface Outcome {
        data class Written(val dash: JsonObject) : Outcome {
            val text: String by lazy(LazyThreadSafetyMode.NONE) { dash.toString() }
        }

        data class Refused(val message: String) : Outcome
    }

    /** The editor's view of one placement's group membership. */
    fun section(dash: JsonObject, pageId: String, gaugeRef: String): Section {
        val groups = groupsOf(dash).map { facts(dash, it) }
        val instance = instance(dash, pageId, gaugeRef)
        val field = instance?.text("group")
        val agreed = field?.let { id ->
            groups.firstOrNull { group ->
                group.id == id &&
                    group.members.any { it.pageId == pageId && it.gaugeRef == gaugeRef }
            }
        }
        return Section(
            group = agreed,
            dangling = field?.takeIf { agreed == null },
            groups = groups,
            stateColours = instance?.let(::stateColours) ?: emptyMap(),
        )
    }

    /**
     * A new group around this placement: one atomic dash write that adds the
     * group, lists the placement as its member, sets the instance's `group`
     * hint and applies the group's fade to that member.
     */
    fun create(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        name: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ): Outcome {
        val id = slug(name) ?: return Outcome.Refused("A group needs a name.")
        val channelName = channel.trim()
        if (channelName.isEmpty()) return Outcome.Refused("A group needs a channel.")
        validation(thresholds, jitter, fadeMs)?.let { return Outcome.Refused(it) }
        if (groupsOf(dash).any { it.text("id") == id }) {
            return Outcome.Refused("A group named \"$id\" is already here — join it instead.")
        }
        if (instance(dash, pageId, gaugeRef) == null) {
            return Outcome.Refused("This gauge is not placed on that page any more.")
        }

        val group = JsonObject(
            buildMap {
                put("id", JsonPrimitive(id))
                put("channel", JsonPrimitive(channelName))
                for (boundary in Thresholds.BOUNDARIES) {
                    thresholds.get(boundary)?.let { put(boundary, JsonPrimitive(it)) }
                }
                jitterObject(jitter)?.let { put("jitter", it) }
                put(
                    "members",
                    JsonArray(listOf(memberJson(Member(pageId, gaugeRef)))),
                )
            },
        )
        var next = withGroups(dash, groupsOf(dash) + group)
        next = withMembership(next, pageId, gaugeRef, id)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        next = withInstanceFade(next, pageId, gaugeRef, fadeMs)
        return Outcome.Written(next)
    }

    /** Joins [groupId], leaving any previous group; its last member's group is pruned. */
    fun join(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        groupId: String,
    ): Outcome {
        val target = groupsOf(dash).firstOrNull { it.text("id") == groupId }
            ?: return Outcome.Refused("That group is no longer in this dashboard.")
        val next = withMembership(dash, pageId, gaugeRef, groupId)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        // The group's fade is authored on its members; a newcomer adopts it.
        val fade = fadeOf(dash, facts(dash, target))
        return Outcome.Written(
            if (fade == null) next
            else withInstanceFade(next, pageId, gaugeRef, fade),
        )
    }

    /**
     * Leaves this placement's group. The member ref and the instance hint are
     * both removed; a group whose last member left is deleted, not left empty.
     */
    fun leave(dash: JsonObject, pageId: String, gaugeRef: String): Outcome {
        if (instance(dash, pageId, gaugeRef) == null) {
            return Outcome.Refused("This gauge is not placed on that page any more.")
        }
        val claimed = groupsOf(dash).any { group ->
            membersOf(group).any { it.pageId == pageId && it.gaugeRef == gaugeRef }
        }
        val hinted = instance(dash, pageId, gaugeRef)?.text("group") != null
        if (!claimed && !hinted) return Outcome.Refused("This gauge is not in a group.")
        val next = withMembership(dash, pageId, gaugeRef, null)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        return Outcome.Written(next)
    }

    /**
     * Rewrites one group's thresholds, per-boundary jitter and the fade its
     * members share. The fade is the only part stored per member (the model
     * has no group fade slot), so it lands on every member instance in the
     * same atomic write.
     */
    fun update(
        dash: JsonObject,
        groupId: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ): Outcome {
        validation(thresholds, jitter, fadeMs)?.let { return Outcome.Refused(it) }
        val groups = groupsOf(dash)
        val target = groups.firstOrNull { it.text("id") == groupId }
            ?: return Outcome.Refused("That group is no longer in this dashboard.")

        val members = membersOf(target)
        val jitterJson = jitterObject(jitter)
        val nextGroup = JsonObject(
            buildMap {
                putAll(target)
                for (boundary in Thresholds.BOUNDARIES) {
                    val value = thresholds.get(boundary)
                    if (value == null) remove(boundary) else put(boundary, JsonPrimitive(value))
                }
                if (jitterJson == null) remove("jitter") else put("jitter", jitterJson)
            },
        )
        var next = withGroups(
            dash,
            groups.map { group -> if (group.text("id") == groupId) nextGroup else group },
        )
        for (member in members) {
            next = withInstanceFade(next, member.pageId, member.gaugeRef, fadeMs)
        }
        return Outcome.Written(next)
    }

    /**
     * Stores one state colour on a member placement: the cascade's most
     * specific layer (`state_style.<state>.style.palette.<token>`). A blank
     * colour removes the override and prunes empty shells so the write never
     * leaves an entry that overrides nothing.
     */
    fun withStateColour(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        state: String,
        colour: String?,
    ): Outcome {
        StateColours.problem(state, colour)?.let { return Outcome.Refused(it) }
        val value = colour?.trim()?.takeIf { it.isNotEmpty() }
        val (next, found) = mapInstance(dash, pageId, gaugeRef) { item ->
            val states = (item["state_style"] as? JsonObject) ?: JsonObject(emptyMap())
            val entry = (states[state] as? JsonObject) ?: JsonObject(emptyMap())
            val style = (entry["style"] as? JsonObject) ?: JsonObject(emptyMap())
            val palette = (style["palette"] as? JsonObject) ?: JsonObject(emptyMap())

            val nextPalette = if (value == null) JsonObject(palette - state)
            else JsonObject(palette + (state to JsonPrimitive(value)))
            val nextStyle = if (nextPalette.isEmpty()) JsonObject(style - "palette")
            else JsonObject(style + ("palette" to nextPalette))
            val nextEntry = if (nextStyle.isEmpty()) JsonObject(entry - "style")
            else JsonObject(entry + ("style" to nextStyle))
            val nextStates = if (nextEntry.isEmpty()) JsonObject(states - state)
            else JsonObject(states + (state to nextEntry))
            if (nextStates.isEmpty()) JsonObject(item - "state_style")
            else JsonObject(item + ("state_style" to nextStates))
        }
        if (!found) return Outcome.Refused("This gauge is not placed on that page any more.")
        return Outcome.Written(next)
    }

    // -- shared rules -----------------------------------------------------------

    /** The ordering/margin/fade refusal shared by create and update. */
    private fun validation(
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fadeMs: Double?,
    ): String? {
        Thresholds.problem(thresholds)?.let { return it }
        for (boundary in Thresholds.BOUNDARIES) {
            Thresholds.marginProblem(jitter[boundary], "$boundary jitter")?.let { return it }
        }
        return Thresholds.fadeProblem(fadeMs)
    }

    private fun fadeOf(dash: JsonObject, group: Facts): Double? {
        val first = group.members.firstOrNull() ?: return null
        val instance = instance(dash, first.pageId, first.gaugeRef) ?: return null
        return (instance["motion_overrides"] as? JsonObject)
            ?.let { it["elements"] as? JsonObject }
            ?.let { it["zone"] as? JsonObject }
            ?.let { (it["fade_ms"] as? JsonPrimitive)?.doubleOrNull }
    }

    private fun stateColours(instance: JsonObject): Map<String, String> {
        val states = instance["state_style"] as? JsonObject ?: return emptyMap()
        return StateColours.TOKENS.mapNotNull { token ->
            val entry = states[token] as? JsonObject ?: return@mapNotNull null
            val palette = (entry["style"] as? JsonObject)?.get("palette") as? JsonObject
                ?: return@mapNotNull null
            (palette[token] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?.let { token to it }
        }.toMap()
    }

    /** The instance-side `motion_overrides.elements.zone.fade_ms`, merged in. */
    private fun withInstanceFade(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        fadeMs: Double?,
    ): JsonObject {
        val (next, _) = mapInstance(dash, pageId, gaugeRef) { item ->
            val motion = (item["motion_overrides"] as? JsonObject) ?: JsonObject(emptyMap())
            val elements = (motion["elements"] as? JsonObject) ?: JsonObject(emptyMap())
            val zone = (elements["zone"] as? JsonObject) ?: JsonObject(emptyMap())
            val nextZone = if (fadeMs == null) JsonObject(zone - "fade_ms")
            else JsonObject(zone + ("fade_ms" to JsonPrimitive(fadeMs)))
            val nextElements = if (nextZone.isEmpty()) JsonObject(elements - "zone")
            else JsonObject(elements + ("zone" to nextZone))
            val nextMotion = if (nextElements.isEmpty()) JsonObject(motion - "elements")
            else JsonObject(motion + ("elements" to nextElements))
            if (nextMotion.isEmpty()) JsonObject(item - "motion_overrides")
            else JsonObject(item + ("motion_overrides" to nextMotion))
        }
        return next
    }

    // -- JSON plumbing ----------------------------------------------------------

    private fun groupsOf(dash: JsonObject): List<JsonObject> =
        (dash["groups"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()

    private fun withGroups(dash: JsonObject, groups: List<JsonObject>): JsonObject =
        if (groups.isEmpty()) JsonObject(dash - "groups")
        else JsonObject(dash + ("groups" to JsonArray(groups)))

    private fun membersOf(group: JsonObject): List<Member> =
        (group["members"] as? JsonArray)?.mapNotNull { element ->
            val member = element as? JsonObject ?: return@mapNotNull null
            val pageId = member.text("page_id") ?: return@mapNotNull null
            val gaugeRef = member.text("gauge_ref") ?: return@mapNotNull null
            Member(pageId, gaugeRef)
        } ?: emptyList()

    private fun memberJson(member: Member): JsonObject = JsonObject(
        mapOf(
            "page_id" to JsonPrimitive(member.pageId),
            "gauge_ref" to JsonPrimitive(member.gaugeRef),
        ),
    )

    private fun withMembers(group: JsonObject, members: List<Member>): JsonObject =
        JsonObject(group + ("members" to JsonArray(members.map(::memberJson))))

    private fun jitterObject(jitter: Map<String, Double?>): JsonObject? {
        val entries = Thresholds.BOUNDARIES.mapNotNull { boundary ->
            jitter[boundary]?.let { boundary to JsonPrimitive(it) }
        }
        return if (entries.isEmpty()) null else JsonObject(entries.toMap())
    }

    private fun instance(dash: JsonObject, pageId: String, gaugeRef: String): JsonObject? {
        val pages = dash["pages"] as? JsonArray ?: return null
        for (element in pages) {
            val page = element as? JsonObject ?: continue
            if (page.text("id") != pageId) continue
            val items = page["items"] as? JsonArray ?: continue
            return items.mapNotNull { it as? JsonObject }
                .firstOrNull { it.text("gauge_ref") == gaugeRef }
        }
        return null
    }

    /** Applies [edit] to one placement; the boolean says whether it was found. */
    private fun mapInstance(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        edit: (JsonObject) -> JsonObject,
    ): Pair<JsonObject, Boolean> {
        val pages = dash["pages"] as? JsonArray ?: return dash to false
        var found = false
        val nextPages = pages.map pageLoop@{ element ->
            val page = element as? JsonObject ?: return@pageLoop element
            if (page.text("id") != pageId) return@pageLoop page
            val items = page["items"] as? JsonArray ?: return@pageLoop page
            val nextItems = items.map itemLoop@{ itemElement ->
                val item = itemElement as? JsonObject ?: return@itemLoop itemElement
                if (item.text("gauge_ref") != gaugeRef) return@itemLoop item
                found = true
                edit(item)
            }
            JsonObject(page + ("items" to JsonArray(nextItems)))
        }
        return JsonObject(dash + ("pages" to JsonArray(nextPages))) to found
    }

    /**
     * Re-points one placement at [target] (null = no group), removing it from
     * every group that claimed it before. A group left with no members is
     * dropped from `groups`.
     */
    private fun withMembership(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        target: String?,
    ): JsonObject? {
        val groups = groupsOf(dash)
        if (target != null && groups.none { it.text("id") == target }) return null
        val nextGroups = ArrayList<JsonObject>()
        for (group in groups) {
            val id = group.text("id")
            val members = membersOf(group)
            val claims = members.any { it.pageId == pageId && it.gaugeRef == gaugeRef }
            when {
                id == target -> {
                    val nextMembers = if (claims) members else members + Member(pageId, gaugeRef)
                    nextGroups += withMembers(group, nextMembers)
                }
                claims -> {
                    val remaining = members.filterNot {
                        it.pageId == pageId && it.gaugeRef == gaugeRef
                    }
                    // The last member left: the group is deleted, never kept empty.
                    if (remaining.isNotEmpty()) nextGroups += withMembers(group, remaining)
                }
                else -> nextGroups += group
            }
        }
        val withGroups = withGroups(dash, nextGroups)
        val (next, found) = mapInstance(withGroups, pageId, gaugeRef) { item ->
            if (target == null) JsonObject(item - "group")
            else JsonObject(item + ("group" to JsonPrimitive(target)))
        }
        return if (found) next else null
    }

    /** A display name as a unique-ish group id: `Coolant Loop` → `coolant-loop`. */
    private fun slug(name: String): String? {
        val trimmed = name.trim().lowercase()
        if (trimmed.isEmpty()) return null
        val slug = trimmed.map { character ->
            if (character.isLetterOrDigit()) character else '-'
        }.joinToString("")
            .replace(Regex("-+"), "-")
            .trim('-')
        return slug.ifEmpty { null }
    }

    private fun facts(dash: JsonObject, group: JsonObject): Facts {
        val jitter = (group["jitter"] as? JsonObject)?.let { entries ->
            Thresholds.BOUNDARIES.associateWith { boundary ->
                (entries[boundary] as? JsonPrimitive)?.doubleOrNull
            }
        } ?: emptyMap()
        val facts = Facts(
            id = group.text("id") ?: "",
            channel = group.text("channel") ?: "",
            thresholds = Thresholds.of(group),
            jitter = jitter,
            fadeMs = null,
            members = membersOf(group),
        )
        return facts.copy(fadeMs = fadeOf(dash, facts))
    }

    private fun JsonObject.text(key: String): String? = Thresholds.text(this, key)
}
