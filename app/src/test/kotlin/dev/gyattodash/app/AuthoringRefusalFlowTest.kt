package dev.gyattodash.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure wiring helpers for Spec #172's **Ask AI to fix** (issue #174): repair
 * turns and draft preservation, save-sheet classification, staging refusal
 * classification and card re-validation refusal recovery.
 */
class AuthoringRefusalFlowTest {

    private val photo = PreparedPhoto(bytes = byteArrayOf(1, 2, 3), name = "ref.jpg")
    private val gaugeRefusal = ConversationRefusal("warn must be <= 100", ConversationTargetKind.GAUGE)
    private val dashboardRefusal =
        ConversationRefusal("missing channels", ConversationTargetKind.DASHBOARD)

    @Test
    fun `ask AI to fix label and busy notice match the spec words`() {
        assertEquals("Ask AI to fix", AuthoringRepair.ASK_AI_TO_FIX_LABEL)
        assertEquals(
            "AI authoring is already in progress in another chat.",
            AuthoringRepair.BUSY_NOTICE,
        )
    }

    @Test
    fun `repair turn sends the kind-specific repair prompt with no photos and keeps the composer draft`() {
        val draft = AuthoringRepair.Draft(input = "unsent note", photos = listOf(photo))
        val turn = AuthoringRepair.repairTurn(gaugeRefusal)
        assertEquals(
            "The gauge design was refused by validation: warn must be <= 100\n\n" +
                "Fix the design and return the complete corrected JSON document only.",
            turn.text,
        )
        assertTrue(turn.photos.isEmpty())

        val dashboardTurn = AuthoringRepair.repairTurn(dashboardRefusal)
        assertEquals(
            "The dashboard design was refused by validation: missing channels\n\n" +
                "Fix the design and return the complete corrected JSON document only.",
            dashboardTurn.text,
        )
        assertTrue(dashboardTurn.photos.isEmpty())

        // A repair turn never clears or replaces unsent text/photos, whether
        // the run starts or the manager reports Busy.
        val started = AuthoringRepair.composerAfterStart(
            before = draft,
            turn = turn,
            clearsComposer = false,
            started = true,
        )
        assertEquals(draft, started)
        val busy = AuthoringRepair.composerAfterStart(
            before = draft,
            turn = turn,
            clearsComposer = false,
            started = false,
        )
        assertEquals(draft, busy)
    }

    @Test
    fun `normal send trims and clears the composer while a busy start restores the draft and photos`() {
        val turn = AuthoringRepair.normalTurn("  Make it red  ", listOf(photo))!!
        assertEquals("Make it red", turn.text)
        assertEquals(listOf(photo), turn.photos)
        assertNull(AuthoringRepair.normalTurn("   ", listOf(photo)))

        val before = AuthoringRepair.Draft(input = "  Make it red  ", photos = listOf(photo))
        val started = AuthoringRepair.composerAfterStart(before, turn, clearsComposer = true, started = true)
        assertEquals(AuthoringRepair.Draft(input = "", photos = emptyList()), started)

        val busy = AuthoringRepair.composerAfterStart(before, turn, clearsComposer = true, started = false)
        assertEquals(AuthoringRepair.Draft(input = "Make it red", photos = listOf(photo)), busy)
    }

    @Test
    fun `stage refusal classification separates validation missing definition and local failures`() {
        val validation = StageResult.Refused(
            "Gauge 1 \"Coolant\" is not a gauge document",
            StageResult.RefusalReason.Validation,
        )
        assertEquals(
            StageRefusalSurface.Refusal(
                ConversationRefusal("Gauge 1 \"Coolant\" is not a gauge document", ConversationTargetKind.DASHBOARD),
            ),
            AuthoringRefusalFlow.classifyStageRefusal(validation),
        )
        assertEquals(
            StageRefusalSurface.Refusal(
                ConversationRefusal("bad dashboard", ConversationTargetKind.DASHBOARD),
            ),
            AuthoringRefusalFlow.classifyStageRefusal(
                StageResult.Refused("bad dashboard", StageResult.RefusalReason.Validation),
            ),
        )

        val missing = StageResult.Refused(
            ActiveDefinition.NONE_MESSAGE,
            StageResult.RefusalReason.MissingDefinition,
        )
        assertEquals(
            StageRefusalSurface.DefinitionPrompt(ActiveDefinition.NONE_MESSAGE),
            AuthoringRefusalFlow.classifyStageRefusal(missing),
        )
        // RefusalReason is the single source of truth: the message string does
        // not override an explicit Validation or MissingDefinition reason.
        assertEquals(
            StageRefusalSurface.DefinitionPrompt("custom missing definition"),
            AuthoringRefusalFlow.classifyStageRefusal(
                StageResult.Refused("custom missing definition", StageResult.RefusalReason.MissingDefinition),
            ),
        )
        assertEquals(
            StageRefusalSurface.Refusal(
                ConversationRefusal(ActiveDefinition.NONE_MESSAGE, ConversationTargetKind.DASHBOARD),
            ),
            AuthoringRefusalFlow.classifyStageRefusal(
                StageResult.Refused(ActiveDefinition.NONE_MESSAGE, StageResult.RefusalReason.Validation),
            ),
        )

        val localStorage = StageResult.Refused(
            "The dashboard could not be staged: disk full",
            StageResult.RefusalReason.LocalFailure,
        )
        assertEquals(
            StageRefusalSurface.PlainNotice("The dashboard could not be staged: disk full"),
            AuthoringRefusalFlow.classifyStageRefusal(localStorage),
        )
    }

    @Test
    fun `save sheet validation refusal uses uniform text and carries refusal while local errors stay plain`() {
        val document = DesignDocument(ConversationTargetKind.GAUGE, "{}", "Oil Pressure")
        val sheet = DesignSaveSheetState(
            document = document,
            request = DesignSaveRequest.Gauge(document, "Oil Pressure"),
            enteredName = "Oil Pressure",
        )
        assertNull(sheet.refusal)

        val failed = DesignSaveSheetLogic.afterFailure(
            DesignSaveSheetLogic.started(sheet),
            DesignSaveSheetLogic.gaugeValidation("range max must be finite"),
        )
        assertEquals("The design was refused: range max must be finite", failed.message)
        assertEquals(
            ConversationRefusal("range max must be finite", ConversationTargetKind.GAUGE),
            failed.refusal,
        )
        assertTrue(failed.messageIsError)
        assertFalse(failed.busy)

        // A local import/storage failure after validation succeeded is plain
        // text and clears any earlier refusal.
        val local = DesignSaveSheetLogic.afterFailure(
            DesignSaveSheetLogic.started(failed),
            DesignSaveFailure.Local("The gauge could not be imported: disk full"),
        )
        assertEquals("The gauge could not be imported: disk full", local.message)
        assertNull(local.refusal)

        val dashboardDocument = DesignDocument(ConversationTargetKind.DASHBOARD, "{}", "Track Dash")
        val dashboardSheet = DesignSaveSheetState(
            document = dashboardDocument,
            request = DesignSaveRequest.Dashboard(dashboardDocument, "Track Dash"),
            enteredName = "Track Dash",
        )
        val dashboardValidation = DesignSaveSheetLogic.afterFailure(
            DesignSaveSheetLogic.started(dashboardSheet),
            DesignSaveSheetLogic.dashboardStageRefusal(
                StageResult.Refused("bad dashboard", StageResult.RefusalReason.Validation),
            ),
        )
        assertEquals("The design was refused: bad dashboard", dashboardValidation.message)
        assertEquals(
            ConversationRefusal("bad dashboard", ConversationTargetKind.DASHBOARD),
            dashboardValidation.refusal,
        )
        val dashboardLocal = DesignSaveSheetLogic.afterFailure(
            DesignSaveSheetLogic.started(dashboardSheet),
            DesignSaveSheetLogic.dashboardStageRefusal(
                StageResult.Refused(
                    "The dashboard could not be staged: disk full",
                    StageResult.RefusalReason.LocalFailure,
                ),
            ),
        )
        assertNull(dashboardLocal.refusal)
        assertEquals("The dashboard could not be staged: disk full", dashboardLocal.message)

        // Accept/name failures after validation are local inline errors.
        val acceptFailure = DesignSaveSheetLogic.afterFailure(
            DesignSaveSheetLogic.started(dashboardValidation),
            DesignSaveFailure.Local("Names are limited to 64 characters."),
        )
        assertNull(acceptFailure.refusal)
        assertEquals("Names are limited to 64 characters.", acceptFailure.message)

        // Editing the name or starting a new confirm clears the refusal.
        val edited = DesignSaveSheetLogic.nameChanged(dashboardValidation, "Better Name")
        assertEquals("Better Name", edited.enteredName)
        assertNull(edited.message)
        assertNull(edited.refusal)
        val restarted = DesignSaveSheetLogic.started(dashboardValidation)
        assertTrue(restarted.busy)
        assertNull(restarted.message)
        assertNull(restarted.refusal)
    }

    @Test
    fun `card revalidation recovers the exact validation refusal for stored dashboard and gauge cards`() {
        val dashboardMessage = ConversationMessage(
            id = "m1",
            role = ConversationRole.ASSISTANT,
            content = "Here:\n```json\n{\"kind\":\"gdash\"}\n```",
            candidate = ConversationCandidate(ConversationTargetKind.DASHBOARD, "Track Dash"),
        )
        assertEquals(
            ConversationRefusal("missing `format_version`", ConversationTargetKind.DASHBOARD),
            AuthoringRefusalFlow.cardRevalidationRefusal(dashboardMessage),
        )

        val gaugeMessage = ConversationMessage(
            id = "m2",
            role = ConversationRole.ASSISTANT,
            content = "```json\n{\"schema_version\":3,\"id\":\"g1\",\"name\":\"Oil\"}\n```",
            candidate = ConversationCandidate(ConversationTargetKind.GAUGE, "Oil"),
        )
        assertEquals(
            ConversationRefusal(
                "That file is not a gauge document: `schema_version` is not 2.",
                ConversationTargetKind.GAUGE,
            ),
            AuthoringRefusalFlow.cardRevalidationRefusal(gaugeMessage),
        )

        // Valid documents and messages without design cards have no refusal.
        val validGauge = ConversationMessage(
            id = "m3",
            role = ConversationRole.ASSISTANT,
            content = """
                ```json
                {"schema_version":2,"id":"g1","name":"Oil Pressure","data":{"channel":"oilPressure",
                "range":{"min":0,"max":120}},"renderer":{"id":"analog-dial"}}
                ```
            """.trimIndent(),
            candidate = ConversationCandidate(ConversationTargetKind.GAUGE, "Oil Pressure"),
        )
        assertNull(AuthoringRefusalFlow.cardRevalidationRefusal(validGauge))
        assertNull(
            AuthoringRefusalFlow.cardRevalidationRefusal(
                ConversationMessage("m4", ConversationRole.ASSISTANT, "Just prose."),
            ),
        )
    }

    @Test
    fun `restoreDraft guard keeps an existing draft and restores the repair prompt only when blank`() {
        val repair = AuthoringRefusal.repairPrompt(gaugeRefusal.error, gaugeRefusal.kind)
        val restored = AuthoringRepair.restoredDraft(
            input = "",
            photos = emptyList(),
            sentText = repair,
            sentPhotos = emptyList(),
        )
        assertEquals(repair, restored.input)
        assertTrue(restored.photos.isEmpty())

        val kept = AuthoringRepair.restoredDraft(
            input = "my unsent draft",
            photos = listOf(photo),
            sentText = repair,
            sentPhotos = listOf(photo),
        )
        assertEquals("my unsent draft", kept.input)
        assertEquals(listOf(photo), kept.photos)

        val blankPhotos = AuthoringRepair.restoredDraft(
            input = "   ",
            photos = emptyList(),
            sentText = "sent text",
            sentPhotos = listOf(photo),
        )
        assertEquals("sent text", blankPhotos.input)
        assertEquals(listOf(photo), blankPhotos.photos)
    }
}
