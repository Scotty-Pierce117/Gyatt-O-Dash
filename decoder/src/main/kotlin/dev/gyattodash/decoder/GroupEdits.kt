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
 * same atomic dash write. The member-only look (`state_style`) and the shared
 * fade are cleared when a placement leaves or is ungrouped; joining adopts the
 * target group's fade, clearing any pre-existing member fade when that group
 * has none.
 */
object GroupEdits {

    /** One placement a group decides the state of. */
    data class Member(val pageId: String, val gaugeRef: String)

    /** A group's optional display range (`range.min < range.max`). */
    data class Range(val min: Double, val max: Double)

    /** One group as the editor reads it. */
    data class Facts(
        val id: String,
        val channel: String,
        val thresholds: Thresholds.Values,
        /** Per-boundary hysteresis; an absent key means the model's 1% default. */
        val jitter: Map<String, Double?>,
        /**
         * The authored zone fade override in ms, or null when none is set.
         * The model has no group-wide fade slot: writes store it on every
         * member placement. On a group-list `Facts` this is read from the
         * group's first member; on `Section.group` it is the edited
         * placement's own override (so a mixed hand-authored group previews
         * and edits the placement on screen). Null falls back to the gauge
         * document's own fade.
         */
        val fadeMs: Double?,
        val members: List<Member>,
        /** Alternate channel names accepted at bind time. */
        val fallbacks: List<String> = emptyList(),
        /** Optional range the thresholds are judged against. */
        val range: Range? = null,
    ) {
        val memberCount: Int get() = members.size
    }

    /**
     * The Selection page's view of Group/Ungroup: whether Group is enabled,
     * whether Ungroup has anything to clear, the anchor's agreed group when
     * all selected gauges can join it, and the mismatch hint when Group is
     * refused.
     */
    data class SelectionState(
        val canGroup: Boolean,
        val canUngroup: Boolean,
        /** The anchor's agreed group when Group would join it; otherwise null. */
        val anchorGroupId: String? = null,
        /** Why Group is disabled (a mismatch hint), or null when enabled. */
        val hint: String? = null,
    )

    /** What a multi-selection Group command did: the joined/created group id or why not. */
    sealed interface SelectionOutcome {
        data class Written(val dash: JsonObject, val groupId: String) : SelectionOutcome

        data class Refused(val message: String) : SelectionOutcome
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
        /** The placement's member-only per-state colours (`state_style`), by token; empty when not a member. */
        val stateColours: Map<String, String>,
        /** The placement gauge's fallback channel names, for filtering join candidates. */
        val fallbacks: List<String> = emptyList(),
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
    fun section(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        gauge: JsonObject? = null,
    ): Section {
        val groups = groupsOf(dash).map { facts(dash, it) }
        val instance = instance(dash, pageId, gaugeRef)
        val field = instance?.text("group")
        val agreed = field?.let { id ->
            groups.firstOrNull { group ->
                group.id == id &&
                    group.members.any { it.pageId == pageId && it.gaugeRef == gaugeRef }
            }
        }
        // The placement's own member-style colours are member-only: a stale
        // `state_style` left on a standalone placement must not leak into the
        // standalone State colours view or the live preview. The member's
        // effective fade is its own placement override, not a sibling's.
        val memberGroup = agreed?.copy(fadeMs = instance?.let(::instanceFadeMs))
        val gaugeFallbacks = gauge
            ?.let { it["data"] as? JsonObject }
            ?.let(::fallbacksOf)
            .orEmpty()
        return Section(
            group = memberGroup,
            dangling = field?.takeIf { agreed == null },
            groups = groups,
            stateColours = if (agreed == null) emptyMap() else instance?.let(::stateColours) ?: emptyMap(),
            fallbacks = gaugeFallbacks,
        )
    }

    /**
     * The groups this placement's effective channel and fallbacks can join.
     * Mirrors [join]'s channel-compatibility guard so the UI never offers a
     * candidate the write would refuse.
     */
    fun compatibleGroups(
        groups: List<Facts>,
        channel: String?,
        fallbacks: List<String>,
    ): List<Facts> =
        groups.filter { group ->
            channelCompatible(channel, fallbacks, group.channel, group.fallbacks)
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
        gauge: JsonObject,
        fallbacks: List<String> = emptyList(),
        range: Range? = null,
    ): Outcome {
        val id = slug(name) ?: return Outcome.Refused("A group needs a name.")
        val channelName = channel.trim()
        if (channelName.isEmpty()) return Outcome.Refused("A group needs a channel.")
        validation(thresholds, jitter, fadeMs)?.let { return Outcome.Refused(it) }
        rangeProblem(range)?.let { return Outcome.Refused(it) }
        if (groupsOf(dash).any { it.text("id") == id }) {
            return Outcome.Refused("A group named \"$id\" is already here — join it instead.")
        }
        val instance = instance(dash, pageId, gaugeRef)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        val gaugeBinding = gaugeChannel(gauge, instance)
        val groupFallbacks = cleanFallbacks(
            fallbacks.ifEmpty { gaugeBinding.fallbacks },
        )
        channelJoinProblem(gaugeBinding, ChannelRef(channelName, groupFallbacks))?.let {
            return Outcome.Refused(it)
        }
        val data = gauge["data"] as? JsonObject
        val groupRange = range ?: data?.let(::rangeOf)

        val group = newGroupJson(
            id = id,
            channel = channelName,
            thresholds = thresholds,
            jitter = jitter,
            fallbacks = groupFallbacks,
            range = groupRange,
            members = listOf(Member(pageId, gaugeRef)),
        )
        var next = withGroups(dash, groupsOf(dash) + group)
        next = withMembership(next, pageId, gaugeRef, id)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        next = withInstanceFade(next, pageId, gaugeRef, fadeMs)
        return Outcome.Written(next)
    }

    /**
     * Joins [groupId], leaving any previous group; its last member's group is
     * pruned. The placement's effective channel must be compatible with the
     * group's channel (case/fallback aware), and the newcomer adopts the
     * group's fade — clearing any pre-existing placement fade when the group
     * has none.
     */
    fun join(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        groupId: String,
        gauge: JsonObject,
    ): Outcome {
        val target = groupsOf(dash).firstOrNull { it.text("id") == groupId }
            ?: return Outcome.Refused("That group is no longer in this dashboard.")
        val instance = instance(dash, pageId, gaugeRef)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        channelJoinProblem(gaugeChannel(gauge, instance), groupChannel(target))?.let {
            return Outcome.Refused(it)
        }
        val next = withMembership(dash, pageId, gaugeRef, groupId)
            ?: return Outcome.Refused("This gauge is not placed on that page any more.")
        // The group's fade is authored on its members; a newcomer adopts it, and
        // a group with no fade clears any stale placement fade.
        val fade = fadeOf(dash, facts(dash, target))
        return Outcome.Written(withInstanceFade(next, pageId, gaugeRef, fade))
    }

    /**
     * Leaves this placement's group. The member ref and the instance hint are
     * both removed; the member-only state style and the shared fade override
     * are cleared, and a group whose last member left is deleted, not left empty.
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
        val (cleared, _) = mapInstance(next, pageId, gaugeRef) { item ->
            clearMemberOverrides(item)
        }
        return Outcome.Written(cleared)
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
        fallbacks: List<String>? = null,
        range: Range? = null,
        clearRange: Boolean = false,
    ): Outcome {
        validation(thresholds, jitter, fadeMs)?.let { return Outcome.Refused(it) }
        if (!clearRange) rangeProblem(range)?.let { return Outcome.Refused(it) }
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
                if (fallbacks != null) {
                    val cleaned = cleanFallbacks(fallbacks)
                    if (cleaned.isEmpty()) {
                        remove("fallbacks")
                    } else {
                        put("fallbacks", JsonArray(cleaned.map { JsonPrimitive(it) }))
                    }
                }
                if (clearRange) {
                    remove("range")
                } else if (range != null) {
                    put("range", rangeJson(range))
                }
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

    // -- multi-selection Group / Ungroup ----------------------------------------

    /**
     * Case/fallback-aware channel compatibility: two gauges (or a gauge and a
     * group) are compatible when their trimmed, lowercased primary channels
     * match, or either primary appears in the other's fallbacks.
     */
    fun channelCompatible(
        channelA: String?,
        fallbacksA: List<String>,
        channelB: String?,
        fallbacksB: List<String>,
    ): Boolean {
        val primaryA = normalizeChannel(channelA) ?: return false
        val primaryB = normalizeChannel(channelB) ?: return false
        if (primaryA == primaryB) return true
        val setA = fallbacksA.mapNotNull(::normalizeChannel).toSet()
        val setB = fallbacksB.mapNotNull(::normalizeChannel).toSet()
        return primaryA in setB || primaryB in setA
    }

    /**
     * The Selection page's enablement and hint state. [refs] is ordered with
     * the first-held anchor first. Pure, so the UI can call it directly or
     * through the store's buffer-aware wrapper.
     */
    fun selectionState(
        dash: JsonObject,
        gauges: Map<String, JsonObject>,
        pageId: String,
        refs: List<String>,
    ): SelectionState {
        val ordered = refs.distinct()
        val anyGrouped = ordered.any { ref ->
            val item = instance(dash, pageId, ref) ?: return@any false
            val claimed = groupsOf(dash).any { group ->
                membersOf(group).any { it.pageId == pageId && it.gaugeRef == ref }
            }
            claimed || item["group"] != null
        }
        if (ordered.size < 2) {
            return SelectionState(
                canGroup = false,
                canUngroup = anyGrouped,
                hint = "Select at least two gauges to group.",
            )
        }
        val instances = LinkedHashMap<String, JsonObject>()
        for (ref in ordered) {
            instances[ref] = instance(dash, pageId, ref)
                ?: return SelectionState(false, anyGrouped, hint = "A selected gauge is no longer on this page.")
        }
        val docs = LinkedHashMap<String, JsonObject>()
        for (ref in ordered) {
            docs[ref] = gauges[ref]
                ?: return SelectionState(false, anyGrouped, hint = "A selected gauge document is missing.")
        }
        val anchor = ordered.first()
        val anchorChannel = gaugeChannel(docs.getValue(anchor), instances.getValue(anchor))
        if (normalizeChannel(anchorChannel.channel) == null) {
            return SelectionState(false, anyGrouped, hint = "The anchor gauge has no channel to group by.")
        }
        val allCompatible = ordered.all { ref ->
            val channel = gaugeChannel(docs.getValue(ref), instances.getValue(ref))
            channelCompatible(channel.channel, channel.fallbacks, anchorChannel.channel, anchorChannel.fallbacks)
        }
        if (!allCompatible) {
            return SelectionState(
                canGroup = false,
                canUngroup = anyGrouped,
                hint = "All selected gauges must share the anchor's channel.",
            )
        }
        val agreed = agreedGroup(dash, pageId, anchor, instances.getValue(anchor))
        val joinable = agreed?.takeIf { group ->
            val groupChannel = groupChannel(group)
            ordered.all { ref ->
                val channel = gaugeChannel(docs.getValue(ref), instances.getValue(ref))
                channelCompatible(channel.channel, channel.fallbacks, groupChannel.channel, groupChannel.fallbacks)
            }
        }
        return SelectionState(
            canGroup = true,
            canUngroup = anyGrouped,
            anchorGroupId = joinable?.text("id"),
            hint = null,
        )
    }

    /**
     * Group/Ungroup plan for a selection: joins the anchor's agreed group when
     * all selected gauges are compatible with it, otherwise creates a new
     * group from the anchor's gauge binding (channel/fallbacks/range from its
     * data, thresholds from its data, zone jitter/fade from its motion). The
     * new group's id is a unique slug derived from the anchor's name/channel.
     */
    fun groupSelected(
        dash: JsonObject,
        gauges: Map<String, JsonObject>,
        pageId: String,
        refs: List<String>,
        anchorRef: String,
    ): SelectionOutcome {
        val ordered = refs.distinct()
        if (ordered.size < 2) {
            return SelectionOutcome.Refused("Select at least two gauges to group.")
        }
        if (anchorRef !in ordered) {
            return SelectionOutcome.Refused("The anchor gauge is not part of the selection.")
        }
        val instances = LinkedHashMap<String, JsonObject>()
        for (ref in ordered) {
            instances[ref] = instance(dash, pageId, ref)
                ?: return SelectionOutcome.Refused("This gauge is not placed on that page any more.")
        }
        val docs = LinkedHashMap<String, JsonObject>()
        for (ref in ordered) {
            docs[ref] = gauges[ref]
                ?: return SelectionOutcome.Refused("A selected gauge document is missing from this dashboard.")
        }
        val anchorChannel = gaugeChannel(docs.getValue(anchorRef), instances.getValue(anchorRef))
        if (normalizeChannel(anchorChannel.channel) == null) {
            return SelectionOutcome.Refused("The anchor gauge has no channel to group by.")
        }
        for (ref in ordered) {
            val channel = gaugeChannel(docs.getValue(ref), instances.getValue(ref))
            if (!channelCompatible(channel.channel, channel.fallbacks, anchorChannel.channel, anchorChannel.fallbacks)) {
                return SelectionOutcome.Refused("All selected gauges must share the anchor's channel.")
            }
        }

        val agreed = agreedGroup(dash, pageId, anchorRef, instances.getValue(anchorRef))
        if (agreed != null) {
            val groupId = agreed.text("id")!!
            val groupCh = groupChannel(agreed)
            val groupCompatible = ordered.all { ref ->
                val channel = gaugeChannel(docs.getValue(ref), instances.getValue(ref))
                channelCompatible(channel.channel, channel.fallbacks, groupCh.channel, groupCh.fallbacks)
            }
            if (groupCompatible) {
                var next = dash
                for (ref in ordered) {
                    next = withMembership(next, pageId, ref, groupId)
                        ?: return SelectionOutcome.Refused("This gauge is not placed on that page any more.")
                }
                val fade = groupsOf(next).firstOrNull { it.text("id") == groupId }
                    ?.let { group -> facts(next, group).fadeMs }
                for (ref in ordered) next = withInstanceFade(next, pageId, ref, fade)
                return SelectionOutcome.Written(next, groupId)
            }
        }

        val anchorGauge = docs.getValue(anchorRef)
        val data = anchorGauge["data"] as? JsonObject ?: JsonObject(emptyMap())
        val channelName = anchorChannel.channel?.trim().orEmpty()
        if (channelName.isEmpty()) return SelectionOutcome.Refused("The anchor gauge has no channel to group by.")
        val fallbacks = fallbacksOf(data)
        val range = rangeOf(data)
        val thresholds = Thresholds.of(data)
        val gaugeFacts = GaugeEdits.facts(anchorGauge)
        val zoneJitter = gaugeFacts.zoneJitter?.takeIf { it.isFinite() && it >= 0.0 }
        val jitter = if (zoneJitter == null) {
            emptyMap()
        } else {
            Thresholds.BOUNDARIES.associateWith { zoneJitter }
        }
        val fadeMs = gaugeFacts.zoneFadeMs
        validation(thresholds, jitter, fadeMs)?.let { return SelectionOutcome.Refused(it) }
        rangeProblem(range)?.let { return SelectionOutcome.Refused(it) }

        val existingIds = groupsOf(dash).mapNotNull { it.text("id") }.toSet()
        val baseSlug = slug(GaugeFiles.name(anchorGauge) ?: channelName) ?: slug(channelName) ?: "group"
        var groupId = baseSlug
        var n = 2
        while (groupId in existingIds) {
            groupId = "$baseSlug-$n"
            n++
        }
        val group = newGroupJson(
            id = groupId,
            channel = channelName,
            thresholds = thresholds,
            jitter = jitter,
            fallbacks = fallbacks,
            range = range,
            members = emptyList(),
        )
        var next = withGroups(dash, groupsOf(dash) + group)
        for (ref in ordered) {
            next = withMembership(next, pageId, ref, groupId)
                ?: return SelectionOutcome.Refused("This gauge is not placed on that page any more.")
        }
        for (ref in ordered) {
            next = withInstanceFade(next, pageId, ref, fadeMs)
        }
        return SelectionOutcome.Written(next, groupId)
    }

    /**
     * Removes every selected placement from its groups, prunes any group that
     * has no members left and clears the placements' `group` hints. No-op safe:
     * an untouched dash is returned by reference.
     */
    fun ungroupSelection(dash: JsonObject, pageId: String, refs: List<String>): Outcome =
        Outcome.Written(pruneMembership(dash, pageId, refs))

    /**
     * Removes memberships for placements that are being deleted (group members
     * are pruned, empty groups are dropped, and any surviving hint for those
     * refs is cleared).
     */
    fun removeMembers(dash: JsonObject, pageId: String, refs: Collection<String>): JsonObject =
        pruneMembership(dash, pageId, refs)

    /**
     * Shared membership pruning for Ungroup and Delete: removes the placements
     * from every group's `members`, drops emptied groups, and clears the
     * placements' `group` hints. No-op safe (same reference when untouched).
     */
    private fun pruneMembership(
        dash: JsonObject,
        pageId: String,
        refs: Collection<String>,
    ): JsonObject {
        val removed = refs.toSet()
        if (removed.isEmpty()) return dash
        val grouped = groupsOf(dash).asSequence()
            .flatMap { membersOf(it).asSequence() }
            .filter { it.pageId == pageId && it.gaugeRef in removed }
            .map { it.gaugeRef }
            .toMutableSet()
        var groupsChanged = false
        val keptGroups = ArrayList<JsonObject>()
        for (group in groupsOf(dash)) {
            val members = membersOf(group)
            val kept = members.filterNot { it.pageId == pageId && it.gaugeRef in removed }
            if (kept.size == members.size) {
                keptGroups += group
            } else {
                groupsChanged = true
                if (kept.isNotEmpty()) keptGroups += withMembers(group, kept)
            }
        }
        var next = if (groupsChanged) withGroups(dash, keptGroups) else dash
        val pages = next["pages"] as? JsonArray
        if (pages != null) {
            var placementsChanged = false
            val nextPages = pages.map { element ->
                val page = element as? JsonObject ?: return@map element
                if (page.text("id") != pageId) return@map page
                val items = page["items"] as? JsonArray ?: return@map page
                var pageChanged = false
                val nextItems = items.map { itemElement ->
                    val item = itemElement as? JsonObject ?: return@map itemElement
                    val ref = item.text("gauge_ref")
                    if (ref != null && ref in removed) {
                        val hinted = item["group"] != null
                        if (hinted) grouped += ref
                        val cleared = if (ref in grouped) clearMemberOverrides(item) else item
                        if (cleared != item) {
                            pageChanged = true
                            placementsChanged = true
                        }
                        cleared
                    } else {
                        item
                    }
                }
                if (pageChanged) JsonObject(page + ("items" to JsonArray(nextItems))) else page
            }
            if (placementsChanged) next = JsonObject(next + ("pages" to JsonArray(nextPages)))
        }
        return next
    }

    /**
     * Drops a placement's group-member-only overrides: the `group` hint, the
     * placement `state_style` look, and the shared zone fade override (leaving
     * any other motion_overrides such as a preset intact). Returns [item]
     * unchanged by reference/equality when it carries none of them.
     */
    private fun clearMemberOverrides(item: JsonObject): JsonObject {
        var next = item
        if (next.containsKey("state_style")) next = JsonObject(next - "state_style")
        if (next.containsKey("group")) next = JsonObject(next - "group")
        val motion = (next["motion_overrides"] as? JsonObject) ?: return next
        val elements = (motion["elements"] as? JsonObject) ?: return next
        val zone = (elements["zone"] as? JsonObject) ?: return next
        if (!zone.containsKey("fade_ms")) return next
        val nextZone = JsonObject(zone - "fade_ms")
        val nextElements = if (nextZone.isEmpty()) JsonObject(elements - "zone")
        else JsonObject(elements + ("zone" to nextZone))
        val nextMotion = if (nextElements.isEmpty()) JsonObject(motion - "elements")
        else JsonObject(motion + ("elements" to nextElements))
        return if (nextMotion.isEmpty()) JsonObject(next - "motion_overrides")
        else JsonObject(next + ("motion_overrides" to nextMotion))
    }

    // -- shared rules -----------------------------------------------------------

    private data class ChannelRef(val channel: String?, val fallbacks: List<String>)

    private fun channelJoinProblem(gauge: ChannelRef, group: ChannelRef): String? {
        if (normalizeChannel(group.channel) == null) {
            return "This group has no channel binding."
        }
        if (normalizeChannel(gauge.channel) == null) {
            return "This gauge has no channel to join the group with."
        }
        if (channelCompatible(gauge.channel, gauge.fallbacks, group.channel, group.fallbacks)) {
            return null
        }
        val gaugeName = gauge.channel?.trim().orEmpty()
        val groupName = group.channel?.trim().orEmpty()
        return "This gauge's channel \"$gaugeName\" does not match the group's channel \"$groupName\"."
    }

    private fun normalizeChannel(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    private fun fallbacksOf(data: JsonObject): List<String> =
        (data["fallbacks"] as? JsonArray)?.mapNotNull { element ->
            (element as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        } ?: emptyList()

    private fun fallbacksOfGroup(group: JsonObject): List<String> =
        (group["fallbacks"] as? JsonArray)?.mapNotNull { element ->
            (element as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        } ?: emptyList()

    private fun gaugeChannel(gauge: JsonObject, instance: JsonObject): ChannelRef {
        val data = gauge["data"] as? JsonObject
        val override = (instance["channel_override"] as? JsonPrimitive)?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val channel = override ?: data?.let { Thresholds.text(it, "channel") }
        return ChannelRef(channel, data?.let(::fallbacksOf) ?: emptyList())
    }

    private fun groupChannel(group: JsonObject): ChannelRef =
        ChannelRef(group.text("channel"), fallbacksOfGroup(group))

    private fun agreedGroup(
        dash: JsonObject,
        pageId: String,
        gaugeRef: String,
        instance: JsonObject,
    ): JsonObject? {
        val hint = instance.text("group") ?: return null
        return groupsOf(dash).firstOrNull { group ->
            group.text("id") == hint &&
                membersOf(group).any { it.pageId == pageId && it.gaugeRef == gaugeRef }
        }
    }

    private fun rangeOf(data: JsonObject): Range? {
        val range = data["range"] as? JsonObject ?: return null
        val min = (range["min"] as? JsonPrimitive)?.doubleOrNull ?: return null
        val max = (range["max"] as? JsonPrimitive)?.doubleOrNull ?: return null
        if (!min.isFinite() || !max.isFinite() || min >= max) return null
        return Range(min, max)
    }

    private fun rangeProblem(range: Range?): String? {
        if (range == null) return null
        if (!range.min.isFinite() || !range.max.isFinite()) {
            return "The group's range needs two finite numbers."
        }
        if (range.min >= range.max) {
            return "The group's range needs a minimum below its maximum."
        }
        return null
    }

    private fun rangeJson(range: Range): JsonObject = JsonObject(
        linkedMapOf("min" to JsonPrimitive(range.min), "max" to JsonPrimitive(range.max)),
    )

    private fun cleanFallbacks(fallbacks: List<String>): List<String> =
        fallbacks.mapNotNull { it.trim().takeIf { value -> value.isNotEmpty() } }.distinct()

    private fun newGroupJson(
        id: String,
        channel: String,
        thresholds: Thresholds.Values,
        jitter: Map<String, Double?>,
        fallbacks: List<String>,
        range: Range?,
        members: List<Member>,
    ): JsonObject = JsonObject(
        buildMap {
            put("id", JsonPrimitive(id))
            put("channel", JsonPrimitive(channel))
            val cleanedFallbacks = cleanFallbacks(fallbacks)
            if (cleanedFallbacks.isNotEmpty()) {
                put("fallbacks", JsonArray(cleanedFallbacks.map { JsonPrimitive(it) }))
            }
            range?.let { put("range", rangeJson(it)) }
            for (boundary in Thresholds.BOUNDARIES) {
                thresholds.get(boundary)?.let { put(boundary, JsonPrimitive(it)) }
            }
            jitterObject(jitter)?.let { put("jitter", it) }
            put("members", JsonArray(members.map(::memberJson)))
        },
    )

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
        return instanceFadeMs(instance(dash, first.pageId, first.gaugeRef))
    }

    /** The placement's `motion_overrides.elements.zone.fade_ms`, if authored. */
    private fun instanceFadeMs(instance: JsonObject?): Double? =
        instance
            ?.let { it["motion_overrides"] as? JsonObject }
            ?.let { it["elements"] as? JsonObject }
            ?.let { it["zone"] as? JsonObject }
            ?.let { (it["fade_ms"] as? JsonPrimitive)?.doubleOrNull }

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
        val range = (group["range"] as? JsonObject)?.let { rangeObj ->
            val min = (rangeObj["min"] as? JsonPrimitive)?.doubleOrNull
            val max = (rangeObj["max"] as? JsonPrimitive)?.doubleOrNull
            if (min != null && max != null) Range(min, max) else null
        }
        val facts = Facts(
            id = group.text("id") ?: "",
            channel = group.text("channel") ?: "",
            thresholds = Thresholds.of(group),
            jitter = jitter,
            fadeMs = null,
            members = membersOf(group),
            fallbacks = fallbacksOfGroup(group),
            range = range,
        )
        return facts.copy(fadeMs = fadeOf(dash, facts))
    }

    private fun JsonObject.text(key: String): String? = Thresholds.text(this, key)
}
