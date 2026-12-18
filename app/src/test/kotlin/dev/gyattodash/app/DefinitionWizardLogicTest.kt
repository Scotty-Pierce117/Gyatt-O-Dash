package dev.gyattodash.app

import dev.gyattodash.decoder.DefinitionAcquisition
import dev.gyattodash.decoder.DefinitionCatalogue
import dev.gyattodash.decoder.DefinitionMatching
import dev.gyattodash.decoder.DefinitionProvenance
import dev.gyattodash.decoder.EcuDefinition
import dev.gyattodash.decoder.EcuDefinitionsStore
import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.ImportReview
import dev.gyattodash.decoder.ImportReviewResult
import dev.gyattodash.decoder.IniDefinitionParser
import dev.gyattodash.decoder.MegaSquirtModel
import dev.gyattodash.decoder.MegaSquirtPackages
import dev.gyattodash.decoder.MegaSquirtRelease
import dev.gyattodash.decoder.PackageIniCandidate
import dev.gyattodash.decoder.ChannelManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Issue #110 pure definition wizard seams: model/release gating, connected
 * signature prefill, expected-ini helper, navigation/back chain, storage
 * shortcut, package auto-selection, overrides/mismatch finish and saveable
 * state round-trip.
 */
class DefinitionWizardLogicTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val rusefiSignature = "rusEFI master.2026.12.16.proteus_f4.3987388026"
    private val fomeSignature = "rusEFI (fome) master.2026.12.16.proteus_f4.3987388026"
    private val speeduinoSignature = "speeduino 202501"

    private fun iniText(signature: String, blockSize: Int = 16): String = """
        [MegaTune]
            signature = "$signature"

        [OutputChannels]
            ochBlockSize = $blockSize
            rpm = scalar, U16, 0, "RPM", 1, 0
    """.trimIndent()

    private fun storedDefinition(
        id: String,
        signature: String,
        family: EcuFamily = EcuFamily.RUSEFI,
        revision: Int = 1,
        provenance: DefinitionProvenance = DefinitionProvenance.DOWNLOADED,
        hidden: Boolean = false,
    ): EcuDefinition = EcuDefinition(
        id = id,
        family = family,
        name = id,
        signature = signature,
        revision = revision,
        provenance = provenance,
        sourceUrl = "https://example.com/$id.ini",
        licence = DefinitionAcquisition.LICENCE_RUSEFI,
        channels = ChannelManifest(blockSize = 16, entries = emptyList()),
        channelCount = 1,
        addedAt = "2026-12-18T00:00:00Z",
        hidden = hidden,
    )

    private fun supportedPair(): Pair<MegaSquirtModel, MegaSquirtRelease> {
        for (release in MegaSquirtPackages.releases) {
            val model = MegaSquirtPackages.models.firstOrNull { release.supports(it) } ?: continue
            return model to release
        }
        error("The curated catalogue must contain at least one compatible model/release pair.")
    }

    private fun expectedPair(): Pair<MegaSquirtModel, MegaSquirtRelease> {
        for (release in MegaSquirtPackages.releases) {
            for (model in MegaSquirtPackages.models) {
                if (!release.supports(model)) continue
                if (MegaSquirtPackages.expectedIniNames(release.key, model).isNotEmpty()) {
                    return model to release
                }
            }
        }
        error("The curated catalogue must contain an expected .ini mapping.")
    }

    private fun candidate(
        fileName: String,
        entryPath: String = "package/$fileName",
        signature: String? = "MS3 Format 0601.16P",
        family: EcuFamily? = EcuFamily.MS3,
        error: String? = null,
    ): PackageIniCandidate = PackageIniCandidate(
        entryPath = entryPath,
        fileName = fileName,
        signature = signature,
        family = family,
        error = error,
    )

    private fun review(
        signature: String,
        family: EcuFamily? = EcuFamily.MS3,
        expected: String? = null,
    ): ImportReview = ImportReview(
        signature = signature,
        detectedFamily = family,
        channelCount = 42,
        blockSize = 96,
        existingRevisions = emptyList(),
        existingCount = 0,
        suggestedRevision = 1,
        expectedSignature = expected,
    )

    @Test
    fun `next requires compatible model and release and model change clears incompatible release`() {
        assertFalse(
            "an empty wizard cannot advance",
            DefinitionWizardLogic.canGoNext(DefinitionWizardState.EMPTY),
        )
        val (model, release) = supportedPair()
        val modelOnly = DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model)
        assertFalse("a model without a release cannot advance", DefinitionWizardLogic.canGoNext(modelOnly))
        val ready = DefinitionWizardLogic.selectRelease(modelOnly, release.key)
        assertEquals(release.key, ready.releaseKey)
        assertTrue(DefinitionWizardLogic.canGoNext(ready))

        val incompatible = MegaSquirtPackages.releases
            .asSequence()
            .flatMap { candidateRelease ->
                MegaSquirtPackages.models.asSequence()
                    .filterNot(candidateRelease::supports)
                    .map { candidateRelease to it }
            }
            .firstOrNull()
        assertNotNull("curated releases must hide at least one unsupported model", incompatible)
        val (badRelease, badModel) = incompatible!!

        val rejected = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, badModel),
            badRelease.key,
        )
        assertNull("an unsupported model/release pair is never stored", rejected.releaseKey)

        val (m1, r1) = supportedPair()
        val withRelease = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, m1),
            r1.key,
        )
        val otherModel = MegaSquirtPackages.models.firstOrNull { it != m1 && !r1.supports(it) }
        assertNotNull("a release must have an incompatible other model", otherModel)
        val changed = DefinitionWizardLogic.selectModel(withRelease, otherModel!!)
        assertNull("changing to an incompatible model clears the release", changed.releaseKey)
        assertFalse(DefinitionWizardLogic.canGoNext(changed))

        // Changing to a compatible model keeps the release but clears a stale package choice.
        val compatibleOther = MegaSquirtPackages.models.firstOrNull {
            it != m1 && r1.supports(it)
        }
        if (compatibleOther != null) {
            val kept = DefinitionWizardLogic.selectModel(withRelease, compatibleOther)
            assertEquals(r1.key, kept.releaseKey)
        }
    }

    @Test
    fun `release list hides unsupported model and release pairs`() {
        assertTrue(MegaSquirtPackages.models.isNotEmpty())
        for (model in MegaSquirtPackages.models) {
            val listed = MegaSquirtPackages.releasesFor(model)
            assertEquals(
                "releases for $model must be exactly the supported ones",
                MegaSquirtPackages.releases.filter { it.supports(model) }.map { it.key }.toSet(),
                listed.map { it.key }.toSet(),
            )
            assertTrue("every listed release supports $model", listed.all { it.supports(model) })
        }
        assertTrue(
            "no release is offered before a model is chosen",
            MegaSquirtPackages.releasesFor(null).isEmpty(),
        )
    }

    @Test
    fun `connected prefill sets release and model only when named while unknown signature keeps choices`() {
        val signatures = MegaSquirtPackages.releases.flatMap { release ->
            release.signatures.map { release to it }
        }
        assertTrue("curated releases must expose known signatures", signatures.isNotEmpty())
        for ((release, signature) in signatures) {
            val prefill = MegaSquirtPackages.prefillForConnectedSignature(signature) ?: continue
            val state = DefinitionWizardLogic.applyConnectedSignature(
                DefinitionWizardState.EMPTY,
                signature,
            )
            assertEquals(signature, state.connectedSignature)
            assertEquals(prefill.release.key, state.releaseKey)
            assertEquals(prefill.release.family, prefill.family)
            assertEquals(
                "model is prefilled only when the prefill names one",
                prefill.model,
                state.model,
            )
            if (prefill.model != null) {
                assertTrue(prefill.release.supports(prefill.model!!))
            }
        }
        assertEquals(
            "an unknown MS3 signature still tells the caller the known family",
            EcuFamily.MS3,
            DefinitionWizardLogic.knownFamily("MS3 Format 0601.16P"),
        )
        assertEquals(
            EcuFamily.MS2,
            DefinitionWizardLogic.knownFamily("MS2/Extra 3.4.4 release"),
        )
        assertEquals(
            "the generalized wizard recognizes open families too",
            EcuFamily.RUSEFI,
            DefinitionWizardLogic.knownFamily("rusEFI master.2026.12.16.proteus_f4.1"),
        )
        assertEquals(EcuFamily.FOME, DefinitionWizardLogic.knownFamily("rusEFI (fome) master.2026.12.16.proteus_f4.1"))
        assertEquals(EcuFamily.SPEEDUINO, DefinitionWizardLogic.knownFamily("speeduino 202501"))
        assertNull(DefinitionWizardLogic.knownFamily("unrecognized 9.9.9"))

        val (model, release) = supportedPair()
        val manual = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        val unknown = DefinitionWizardLogic.applyConnectedSignature(manual, "unrecognized 9.9.9")
        assertEquals("unrecognized 9.9.9", unknown.connectedSignature)
        assertEquals(model, unknown.model)
        assertEquals(release.key, unknown.releaseKey)
        assertEquals(
            "an empty signature read is ignored",
            manual,
            DefinitionWizardLogic.applyConnectedSignature(manual, "   "),
        )
    }

    @Test
    fun `expected ini helper follows curated mapping and shortcut context has none`() {
        val (model, release) = expectedPair()
        val names = MegaSquirtPackages.expectedIniNames(release.key, model)
        assertTrue(names.isNotEmpty())
        assertEquals(
            MegaSquirtPackages.expectedIniNames(release.key, model),
            names,
        )
        val guided = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        assertEquals(names, DefinitionWizardLogic.expectedIniNames(guided))
        assertTrue(
            DefinitionWizardLogic.expectedIniNames(guided.copy(storageShortcut = true)).isEmpty(),
        )
        val hint = DefinitionWizardLogic.packageHint(release)
        assertTrue(hint.isNotBlank())
        release.packageName?.let { packageName ->
            assertTrue("package hint uses the curated package filename", hint.contains(packageName))
        }
    }

    @Test
    fun `guided navigation back chain walks review definition package controller then exit`() {
        val (model, release) = expectedPair()
        val expected = MegaSquirtPackages.expectedIniNames(release.key, model).first()
        var state = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        assertTrue(DefinitionWizardLogic.canGoNext(state))
        state = DefinitionWizardLogic.next(state)
        assertEquals(DefinitionWizardStep.PACKAGE, state.step)
        assertFalse("package step advances by picking a file", DefinitionWizardLogic.canGoNext(state))
        assertEquals(
            DefinitionWizardStep.CONTROLLER,
            (DefinitionWizardLogic.back(state) as DefinitionWizardBack.Moved).state.step,
        )
        assertEquals(
            DefinitionWizardBack.Exit,
            DefinitionWizardLogic.back(state.copy(step = DefinitionWizardStep.CONTROLLER)),
        )

        val picked = DefinitionWizardLogic.applyPickedZip(
            state,
            fileName = "package.zip",
            uri = "content://package",
            candidates = listOf(candidate(expected)),
        )
        assertEquals(DefinitionWizardStep.DEFINITION, picked.step)
        assertFalse("a picked package never marks a shortcut", picked.storageShortcut)
        assertEquals("package/$expected", picked.selectedEntryPath)
        assertTrue(DefinitionWizardLogic.canGoNext(picked))
        val reviewStep = DefinitionWizardLogic.next(picked)
        assertEquals(DefinitionWizardStep.REVIEW, reviewStep.step)
        assertEquals("review does not advance with Next", reviewStep, DefinitionWizardLogic.next(reviewStep))

        val back1 = DefinitionWizardLogic.back(reviewStep) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.DEFINITION, back1.state.step)
        assertEquals(picked.selectedEntryPath, back1.state.selectedEntryPath)
        val back2 = DefinitionWizardLogic.back(back1.state) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.PACKAGE, back2.state.step)
        val back3 = DefinitionWizardLogic.back(back2.state) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, back3.state.step)
        assertEquals(DefinitionWizardBack.Exit, DefinitionWizardLogic.back(back3.state))
    }

    @Test
    fun `definition step cannot advance without a candidate selection`() {
        val (model, release) = expectedPair()
        val expected = MegaSquirtPackages.expectedIniNames(release.key, model).first()
        val base = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        val noMatch = DefinitionWizardLogic.applyPickedZip(
            base,
            "package.zip",
            "content://package",
            listOf(candidate("other.ini")),
        )
        assertNull(noMatch.selectedEntryPath)
        assertFalse(DefinitionWizardLogic.canGoNext(noMatch))
        assertEquals(noMatch, DefinitionWizardLogic.next(noMatch))
        val chosen = DefinitionWizardLogic.selectCandidate(noMatch, "package/other.ini")
        assertEquals("package/other.ini", chosen.selectedEntryPath)
        assertTrue(DefinitionWizardLogic.canGoNext(chosen))
        assertEquals(
            "an unknown candidate pick is ignored",
            chosen,
            DefinitionWizardLogic.selectCandidate(chosen, "package/missing.ini"),
        )
        assertEquals(
            DefinitionWizardStep.REVIEW,
            DefinitionWizardLogic.next(chosen).step,
        )
        assertTrue(DefinitionWizardLogic.hasSelection(chosen))
    }

    @Test
    fun `storage shortcut single ini skips to review and zip goes to definition both back to controller`() {
        val (model, release) = supportedPair()
        val guided = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        val single = DefinitionWizardLogic.applySingleIni(
            guided.copy(familyOverride = EcuFamily.MS2, mismatchConfirmed = true),
            fileName = "custom.ini",
            uri = "content://custom",
        )
        assertEquals(DefinitionWizardStep.REVIEW, single.step)
        assertTrue(single.storageShortcut)
        assertEquals(WizardPickKind.INI, single.pickedKind)
        assertEquals("custom.ini", single.pickedFileName)
        assertEquals("content://custom", single.pickedUri)
        assertTrue(single.candidates.isEmpty())
        assertTrue(DefinitionWizardLogic.hasSelection(single))
        assertNull("a new storage pick drops the family override", single.familyOverride)
        assertFalse("a new storage pick drops mismatch confirmation", single.mismatchConfirmed)
        val singleBack = DefinitionWizardLogic.back(single) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, singleBack.state.step)
        assertEquals(
            DefinitionWizardBack.Exit,
            DefinitionWizardLogic.back(singleBack.state),
        )

        val zipShortcut = DefinitionWizardLogic.applyPickedZip(
            DefinitionWizardState.EMPTY,
            fileName = "all.zip",
            uri = "content://all",
            candidates = listOf(candidate("one.ini", signature = "sig-1")),
            storageShortcut = true,
        )
        assertEquals(DefinitionWizardStep.DEFINITION, zipShortcut.step)
        assertTrue(zipShortcut.storageShortcut)
        assertEquals(WizardPickKind.ZIP, zipShortcut.pickedKind)
        assertNull("shortcut with no connected signature never silently picks", zipShortcut.selectedEntryPath)
        val zipBack = DefinitionWizardLogic.back(zipShortcut) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, zipBack.state.step)
        assertEquals(
            DefinitionWizardBack.Exit,
            DefinitionWizardLogic.back(zipBack.state),
        )
    }

    @Test
    fun `package auto-select preselects unique expected match and leaves zero or ambiguous matches unselected`() {
        val (model, release) = expectedPair()
        val expected = MegaSquirtPackages.expectedIniNames(release.key, model).first()
        val base = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )

        val unique = DefinitionWizardLogic.applyPickedZip(
            base.copy(familyOverride = EcuFamily.MS2, mismatchConfirmed = true),
            "pkg.zip",
            "content://pkg",
            listOf(candidate(expected), candidate("readme.ini")),
        )
        assertEquals("package/$expected", unique.selectedEntryPath)
        assertNull("picking a package resets the family override", unique.familyOverride)
        assertFalse("picking a package resets mismatch confirmation", unique.mismatchConfirmed)

        val zero = DefinitionWizardLogic.applyPickedZip(
            base,
            "pkg.zip",
            "content://pkg",
            listOf(candidate("ms2.ini"), candidate("other.ini")),
        )
        assertNull("zero expected matches leave no selection", zero.selectedEntryPath)
        assertFalse(DefinitionWizardLogic.canGoNext(zero))

        val ambiguous = DefinitionWizardLogic.applyPickedZip(
            base,
            "pkg.zip",
            "content://pkg",
            listOf(
                candidate(expected, entryPath = "a/$expected"),
                candidate(expected, entryPath = "b/$expected"),
            ),
        )
        assertNull("two expected matches are ambiguous and leave no selection", ambiguous.selectedEntryPath)
        assertFalse(DefinitionWizardLogic.canGoNext(ambiguous))
    }

    @Test
    fun `shortcut zip auto-selects only a unique connected signature match`() {
        val connected = "MS3 Format 0601.16P"
        fun zip(candidates: List<PackageIniCandidate>, signature: String?): DefinitionWizardState =
            DefinitionWizardLogic.applyPickedZip(
                DefinitionWizardState(connectedSignature = signature),
                "pkg.zip",
                "content://pkg",
                candidates,
                storageShortcut = true,
            )

        val unique = zip(
            listOf(
                candidate("a.ini", entryPath = "a.ini", signature = connected),
                candidate("b.ini", entryPath = "b.ini", signature = "other"),
            ),
            connected,
        )
        assertEquals("a.ini", unique.selectedEntryPath)

        val ambiguous = zip(
            listOf(
                candidate("a.ini", entryPath = "a.ini", signature = connected),
                candidate("b.ini", entryPath = "b.ini", signature = connected),
            ),
            connected,
        )
        assertNull("two signature matches are ambiguous", ambiguous.selectedEntryPath)

        val noSignature = zip(
            listOf(candidate("a.ini", entryPath = "a.ini", signature = connected)),
            signature = null,
        )
        assertNull("without a connected signature there is no silent pick", noSignature.selectedEntryPath)

        val mismatch = zip(
            listOf(candidate("a.ini", entryPath = "a.ini", signature = "something else")),
            connected,
        )
        assertNull("a non-matching signature is not preselected", mismatch.selectedEntryPath)

        // Shortcut context ignores any preserved model/release expected filenames.
        val (model, release) = expectedPair()
        val expected = MegaSquirtPackages.expectedIniNames(release.key, model).first()
        val shortcutWithContext = DefinitionWizardLogic.applyPickedZip(
            DefinitionWizardLogic.selectRelease(
                DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
                release.key,
            ),
            "pkg.zip",
            "content://pkg",
            listOf(candidate(expected, signature = "not-connected")),
            storageShortcut = true,
        )
        assertNull(shortcutWithContext.selectedEntryPath)
    }

    @Test
    fun `changing candidate or family resets family override and mismatch confirmation`() {
        val state = DefinitionWizardState(
            step = DefinitionWizardStep.REVIEW,
            candidates = listOf(
                candidate("a.ini", entryPath = "a.ini"),
                candidate("b.ini", entryPath = "b.ini"),
            ),
            selectedEntryPath = "a.ini",
            pickedKind = WizardPickKind.ZIP,
            connectedSignature = "connected",
            familyOverride = EcuFamily.MS3,
            mismatchConfirmed = true,
        )
        val same = DefinitionWizardLogic.selectCandidate(state, "a.ini")
        assertEquals("re-selecting the same candidate keeps confirmation", state, same)

        val changed = DefinitionWizardLogic.selectCandidate(state, "b.ini")
        assertEquals("b.ini", changed.selectedEntryPath)
        assertNull("changing candidate resets the family override", changed.familyOverride)
        assertFalse("changing candidate clears mismatch confirmation", changed.mismatchConfirmed)

        val sameFamily = DefinitionWizardLogic.selectFamily(state, EcuFamily.MS3)
        assertEquals("selecting the same family keeps confirmation", state, sameFamily)
        val otherFamily = DefinitionWizardLogic.selectFamily(state, EcuFamily.MS2)
        assertEquals(EcuFamily.MS2, otherFamily.familyOverride)
        assertFalse("changing family clears mismatch confirmation", otherFamily.mismatchConfirmed)
    }

    @Test
    fun `finish decision blocks without family or refused review and gates mismatch on confirmation`() {
        val state = DefinitionWizardState(
            step = DefinitionWizardStep.REVIEW,
            connectedSignature = "connected sig",
            pickedKind = WizardPickKind.INI,
        )
        assertEquals(
            DefinitionWizardFinish.Blocked,
            DefinitionWizardLogic.finishDecision(state, null),
        )
        assertEquals(
            DefinitionWizardFinish.Blocked,
            DefinitionWizardLogic.finishDecision(
                state,
                ImportReviewResult.Refused("The definition has no [MegaTune] signature line."),
            ),
        )
        assertEquals(
            "an undetected family without an override is blocked",
            DefinitionWizardFinish.Blocked,
            DefinitionWizardLogic.finishDecision(
                state,
                ImportReviewResult.Ok(review("some sig", family = null)),
            ),
        )
        assertEquals(
            "a family override makes an undetected family importable",
            DefinitionWizardFinish.Import(EcuFamily.MS2, allowMismatch = true),
            DefinitionWizardLogic.finishDecision(
                state.copy(familyOverride = EcuFamily.MS2, mismatchConfirmed = true),
                ImportReviewResult.Ok(review("some sig", family = null)),
            ),
        )

        val matching = state.copy(connectedSignature = "MS3 Format 0601.16P")
        assertEquals(
            DefinitionWizardFinish.Import(EcuFamily.MS3, allowMismatch = false),
            DefinitionWizardLogic.finishDecision(
                matching,
                ImportReviewResult.Ok(review("ms3 format 0601.16p", family = EcuFamily.MS3)),
            ),
        )

        val mismatchState = state.copy(
            connectedSignature = "connected sig",
            candidates = listOf(
                candidate("a.ini", entryPath = "a.ini"),
                candidate("b.ini", entryPath = "b.ini"),
            ),
            selectedEntryPath = "a.ini",
            pickedKind = WizardPickKind.ZIP,
        )
        val mismatchResult = ImportReviewResult.Ok(
            review("different sig", family = EcuFamily.MS3, expected = "connected sig"),
        )
        assertEquals(
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.finishDecision(mismatchState, mismatchResult),
        )
        val confirmed = DefinitionWizardLogic.confirmMismatch(mismatchState)
        assertTrue(confirmed.mismatchConfirmed)
        assertEquals(
            DefinitionWizardFinish.Import(EcuFamily.MS3, allowMismatch = true),
            DefinitionWizardLogic.finishDecision(confirmed, mismatchResult),
        )
        assertEquals(
            "changing candidate drops the confirmation",
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.finishDecision(
                DefinitionWizardLogic.selectCandidate(confirmed, "b.ini"),
                mismatchResult,
            ),
        )
        assertEquals(
            "changing family drops the confirmation",
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.finishDecision(
                DefinitionWizardLogic.selectFamily(confirmed, EcuFamily.MS2),
                mismatchResult,
            ),
        )
        assertEquals(
            "overriding the family after confirmation imports under that family",
            DefinitionWizardFinish.Import(EcuFamily.MS2, allowMismatch = true),
            DefinitionWizardLogic.finishDecision(
                DefinitionWizardLogic.selectFamily(
                    DefinitionWizardLogic.confirmMismatch(mismatchState.copy(familyOverride = EcuFamily.MS2)),
                    EcuFamily.MS2,
                ),
                mismatchResult,
            ),
        )
    }

    @Test
    fun `wizard state round-trips through saveable form and tolerates malformed values`() {
        val (model, release) = supportedPair()
        val state = DefinitionWizardState(
            step = DefinitionWizardStep.REVIEW,
            model = model,
            releaseKey = release.key,
            connectedSignature = "MS3 Format 0601.16P",
            candidates = listOf(
                candidate("ms3.ini", entryPath = "pkg/ms3.ini"),
                PackageIniCandidate(
                    entryPath = "pkg/broken.ini",
                    fileName = "broken.ini",
                    signature = null,
                    family = null,
                    error = "The definition has no [MegaTune] signature line.",
                ),
                candidate("ms2.ini", entryPath = "pkg/ms2.ini", family = EcuFamily.MS2),
            ),
            selectedEntryPath = "pkg/ms3.ini",
            pickedKind = WizardPickKind.ZIP,
            pickedFileName = "ms3-release.zip",
            pickedUri = "content://downloads/ms3-release.zip",
            storageShortcut = true,
            familyOverride = EcuFamily.MS3,
            mismatchConfirmed = true,
        )
        val saved = state.saved()
        assertTrue(
            "saved values must be Bundle-friendly primitives",
            saved.values.all { it is Int || it is String || it is Boolean || it == null },
        )
        assertEquals(state, DefinitionWizardState.fromSaved(saved))

        assertEquals(DefinitionWizardState.EMPTY, DefinitionWizardState.fromSaved(emptyMap()))
        val malformed = DefinitionWizardState.fromSaved(
            mapOf(
                "step" to "NOT_A_STEP",
                "model" to "NOT_A_MODEL",
                "releaseKey" to 42,
                "connectedSignature" to true,
                "candidates" to "{not json",
                "selectedEntryPath" to "pkg/ghost.ini",
                "pickedKind" to "NOT_A_KIND",
                "pickedFileName" to listOf("a"),
                "pickedUri" to 7,
                "storageShortcut" to "yes",
                "familyOverride" to "Bogus",
                "mismatchConfirmed" to "maybe",
            ),
        )
        assertEquals(DefinitionWizardState.EMPTY, malformed)

        val partial = DefinitionWizardState.fromSaved(
            mapOf(
                "step" to "REVIEW",
                "model" to model.id,
                "releaseKey" to release.key,
                "candidates" to "[]",
                "selectedEntryPath" to "ghost.ini",
                "storageShortcut" to true,
            ),
        )
        assertEquals(DefinitionWizardStep.REVIEW, partial.step)
        assertEquals(model, partial.model)
        assertEquals(release.key, partial.releaseKey)
        assertTrue(partial.candidates.isEmpty())
        assertNull("dangling selected entry is dropped", partial.selectedEntryPath)
        assertTrue(partial.storageShortcut)
    }

    @Test
    fun `open family selection gates picks clears incompatible state and resolves curated sources`() {
        assertEquals(
            "non-open families cannot be selected through the open-family chooser",
            DefinitionWizardState.EMPTY,
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.MS3),
        )
        assertEquals(
            DefinitionWizardState.EMPTY,
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.DERIVED),
        )

        val rus = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        assertEquals(EcuFamily.RUSEFI, rus.openFamily)
        assertNull(rus.model)
        assertNull(rus.releaseKey)
        assertNull(rus.speeduinoSource)
        assertEquals(DefinitionWizardStep.CONTROLLER, rus.step)
        assertEquals(WizardReviewMode.FULL, rus.reviewMode)
        assertTrue(DefinitionWizardLogic.canGoNext(rus))
        val rusSource = rus.source!!
        assertEquals(EcuFamily.RUSEFI, rusSource.family)
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, rusSource.kind)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_URL, rusSource.url)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SIGNATURE, rusSource.expectedSignature)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SHA256, rusSource.sha256)
        assertEquals(1, rusSource.revision)
        assertEquals(DefinitionAcquisition.LICENCE_RUSEFI, rusSource.licence)
        assertTrue("curated source is clearly labelled", rusSource.label.contains("Curated"))
        assertTrue(rusSource.requiresFetch)
        assertFalse(rusSource.isBundled)
        assertFalse(rusSource.fromConnected)

        val fome = DefinitionWizardLogic.selectOpenFamily(rus, EcuFamily.FOME)
        val fomeSource = fome.source!!
        assertEquals(EcuFamily.FOME, fome.openFamily)
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, fomeSource.kind)
        assertEquals(DefinitionCatalogue.FOME_INI_URL, fomeSource.url)
        assertNull("curated FOME has no pinned signature", fomeSource.expectedSignature)
        assertNull("curated FOME has no pinned checksum", fomeSource.sha256)
        assertEquals(1, fomeSource.revision)
        assertEquals(DefinitionAcquisition.LICENCE_FOME, fomeSource.licence)
        assertTrue(fomeSource.label.contains("Curated"))

        // Switching selection drops any package/review context from the other family.
        val dirty = rus.copy(
            step = DefinitionWizardStep.REVIEW,
            reviewMode = WizardReviewMode.OPEN_FAMILY,
            candidates = listOf(candidate("ms3.ini")),
            selectedEntryPath = "package/ms3.ini",
            pickedKind = WizardPickKind.ZIP,
            pickedFileName = "ms3.zip",
            pickedUri = "content://ms3.zip",
            storageShortcut = true,
            familyOverride = EcuFamily.MS2,
            mismatchConfirmed = true,
        )
        val switched = DefinitionWizardLogic.selectOpenFamily(dirty, EcuFamily.FOME)
        assertEquals(DefinitionWizardStep.CONTROLLER, switched.step)
        assertEquals(WizardReviewMode.FULL, switched.reviewMode)
        assertTrue(switched.candidates.isEmpty())
        assertNull(switched.selectedEntryPath)
        assertNull(switched.pickedKind)
        assertNull(switched.pickedFileName)
        assertNull(switched.pickedUri)
        assertFalse(switched.storageShortcut)
        assertNull(switched.familyOverride)
        assertFalse(switched.mismatchConfirmed)

        // Picking a MegaSquirt model clears the open family and its source.
        val (model, release) = supportedPair()
        val withMs = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(switched, model),
            release.key,
        )
        assertNull(withMs.openFamily)
        assertNull(withMs.speeduinoSource)
        assertNull(withMs.source)
        assertEquals(release.key, withMs.releaseKey)
        val backToOpen = DefinitionWizardLogic.selectOpenFamily(withMs, EcuFamily.RUSEFI)
        assertNull(backToOpen.model)
        assertNull(backToOpen.releaseKey)
        assertEquals(EcuFamily.RUSEFI, backToOpen.openFamily)
        assertNotNull(backToOpen.source)
    }

    @Test
    fun `speeduino requires an explicit source choice and resolves bundled or curated upstream`() {
        val speed = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.SPEEDUINO)
        assertEquals(EcuFamily.SPEEDUINO, speed.openFamily)
        assertNull("no default Speeduino source selection", speed.speeduinoSource)
        assertNull(speed.source)
        assertFalse("Next disabled until a source is chosen", DefinitionWizardLogic.canGoNext(speed))
        assertEquals(speed, DefinitionWizardLogic.next(speed))
        assertEquals("cannot advance without a source", speed, DefinitionWizardLogic.openFetchSucceeded(speed))

        val bundled = DefinitionWizardLogic.selectSpeeduinoSource(speed, SpeeduinoSource.BUNDLED)
        assertEquals(SpeeduinoSource.BUNDLED, bundled.speeduinoSource)
        val bundledSource = bundled.source!!
        assertEquals(WizardSourceKind.BUNDLED, bundledSource.kind)
        assertEquals(EcuFamily.SPEEDUINO, bundledSource.family)
        assertTrue(bundledSource.isBundled)
        assertFalse(bundledSource.requiresFetch)
        assertNull(bundledSource.url)
        assertNull(bundledSource.expectedSignature)
        assertEquals(DefinitionAcquisition.LICENCE_SPEEDUINO, bundledSource.licence)
        assertEquals(1, bundledSource.revision)
        assertTrue(DefinitionWizardLogic.canGoNext(bundled))

        val latest = DefinitionWizardLogic.selectSpeeduinoSource(speed, SpeeduinoSource.LATEST_UPSTREAM)
        assertEquals(SpeeduinoSource.LATEST_UPSTREAM, latest.speeduinoSource)
        val latestSource = latest.source!!
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, latestSource.kind)
        assertEquals(DefinitionCatalogue.SPEEDUINO_INI_URL, latestSource.url)
        assertNull(latestSource.expectedSignature)
        assertNull(latestSource.sha256)
        assertEquals(DefinitionAcquisition.LICENCE_SPEEDUINO, latestSource.licence)
        assertTrue(latestSource.requiresFetch)
        assertTrue(DefinitionWizardLogic.canGoNext(latest))

        val confirmed = DefinitionWizardLogic.confirmMismatch(latest)
        assertTrue(confirmed.mismatchConfirmed)
        assertEquals(
            "re-selecting the same source keeps confirmation",
            confirmed,
            DefinitionWizardLogic.selectSpeeduinoSource(confirmed, SpeeduinoSource.LATEST_UPSTREAM),
        )
        val changed = DefinitionWizardLogic.selectSpeeduinoSource(confirmed, SpeeduinoSource.BUNDLED)
        assertFalse("changing source clears mismatch confirmation", changed.mismatchConfirmed)
        assertEquals(SpeeduinoSource.BUNDLED, changed.speeduinoSource)
    }

    @Test
    fun `connected prefill selects families sources and keeps overridable manual choices`() {
        val rus = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            rusefiSignature,
        )
        assertEquals(rusefiSignature, rus.connectedSignature)
        assertEquals(EcuFamily.RUSEFI, rus.openFamily)
        val derivedRus = DefinitionAcquisition.upstreamUrl(rusefiSignature)!!
        assertEquals(EcuFamily.RUSEFI, derivedRus.family)
        val rusSource = rus.source!!
        assertEquals(WizardSourceKind.CONNECTED_UPSTREAM, rusSource.kind)
        assertEquals(derivedRus.url, rusSource.url)
        assertEquals(rusefiSignature, rusSource.expectedSignature)
        assertEquals(DefinitionAcquisition.LICENCE_RUSEFI, rusSource.licence)
        assertEquals(1, rusSource.revision)
        assertNull(rusSource.sha256)
        assertTrue(rusSource.label.contains("connected", ignoreCase = true))
        assertTrue(DefinitionWizardLogic.canGoNext(rus))

        val fome = DefinitionWizardLogic.applyConnectedSignature(DefinitionWizardState.EMPTY, fomeSignature)
        assertEquals(EcuFamily.FOME, fome.openFamily)
        val derivedFome = DefinitionAcquisition.upstreamUrl(fomeSignature)!!
        assertEquals(EcuFamily.FOME, derivedFome.family)
        val fomeSource = fome.source!!
        assertEquals(WizardSourceKind.CONNECTED_UPSTREAM, fomeSource.kind)
        assertEquals(derivedFome.url, fomeSource.url)
        assertEquals(fomeSignature, fomeSource.expectedSignature)
        assertEquals(DefinitionAcquisition.LICENCE_FOME, fomeSource.licence)
        assertEquals(1, fomeSource.revision)
        assertNull(fomeSource.sha256)

        val speed = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            speeduinoSignature,
        )
        assertEquals(EcuFamily.SPEEDUINO, speed.openFamily)
        assertEquals(SpeeduinoSource.LATEST_UPSTREAM, speed.speeduinoSource)
        val derivedSpeed = DefinitionAcquisition.upstreamUrl(speeduinoSignature)!!
        assertEquals(EcuFamily.SPEEDUINO, derivedSpeed.family)
        val speedSource = speed.source!!
        assertEquals(WizardSourceKind.CONNECTED_UPSTREAM, speedSource.kind)
        assertEquals(derivedSpeed.url, speedSource.url)
        assertEquals(speeduinoSignature, speedSource.expectedSignature)
        assertEquals(DefinitionAcquisition.LICENCE_SPEEDUINO, speedSource.licence)
        assertTrue(DefinitionWizardLogic.canGoNext(speed))
        val switchedToBundled = DefinitionWizardLogic.selectSpeeduinoSource(speed, SpeeduinoSource.BUNDLED)
        assertEquals(SpeeduinoSource.BUNDLED, switchedToBundled.speeduinoSource)
        assertEquals(WizardSourceKind.BUNDLED, switchedToBundled.source?.kind)
        assertEquals("prefill stays overridable", speeduinoSignature, switchedToBundled.connectedSignature)
        val bundledStatus = DefinitionWizardLogic.connectedStatus(switchedToBundled).orEmpty()
        assertTrue(bundledStatus, bundledStatus.contains("bundled", ignoreCase = true))
        assertFalse(bundledStatus, bundledStatus.contains("curated", ignoreCase = true))

        // Malformed/unaddressable rusEFI signature falls back to the curated source but records it.
        val malformed = "rusEFI borked"
        assertNull(DefinitionAcquisition.upstreamUrl(malformed))
        val fallback = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            malformed,
        )
        assertEquals(malformed, fallback.connectedSignature)
        assertEquals(EcuFamily.RUSEFI, fallback.openFamily)
        val fallbackSource = fallback.source!!
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, fallbackSource.kind)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_URL, fallbackSource.url)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SIGNATURE, fallbackSource.expectedSignature)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SHA256, fallbackSource.sha256)
        assertTrue(DefinitionWizardLogic.isSignatureMismatch(fallback, DefinitionCatalogue.RUSEFI_INI_SIGNATURE))

        // An unaddressable speeduino signature selects the family with no source choice forced.
        val unaddressableSpeed = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            "speeduino",
        )
        assertEquals("speeduino", unaddressableSpeed.connectedSignature)
        assertEquals(EcuFamily.SPEEDUINO, unaddressableSpeed.openFamily)
        assertNull(unaddressableSpeed.speeduinoSource)
        assertNull(unaddressableSpeed.source)
        assertFalse(DefinitionWizardLogic.canGoNext(unaddressableSpeed))
        assertTrue(
            DefinitionWizardLogic.connectedStatus(unaddressableSpeed)
                ?.contains("Speeduino", ignoreCase = true) == true,
        )

        // Unknown signature keeps a manual open-family choice and records the signature.
        val manualFome = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.FOME)
        val unknown = DefinitionWizardLogic.applyConnectedSignature(manualFome, "unrecognized 9.9.9")
        assertEquals("unrecognized 9.9.9", unknown.connectedSignature)
        assertEquals(EcuFamily.FOME, unknown.openFamily)
        assertEquals(manualFome.source, unknown.source)
        val manualStatus = DefinitionWizardLogic.connectedStatus(unknown).orEmpty()
        assertTrue(manualStatus, manualStatus.contains("not recognized", ignoreCase = true))
        assertFalse(manualStatus, manualStatus.contains("Detected FOME", ignoreCase = true))

        // Re-reading an unaddressable/unknown signature must not leave a stale connected source.
        val staleRus = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            rusefiSignature,
        )
        assertEquals(WizardSourceKind.CONNECTED_UPSTREAM, staleRus.source?.kind)
        val clearedRus = DefinitionWizardLogic.applyConnectedSignature(staleRus, "unrecognized 9.9.9")
        assertEquals("unrecognized 9.9.9", clearedRus.connectedSignature)
        assertEquals(EcuFamily.RUSEFI, clearedRus.openFamily)
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, clearedRus.source?.kind)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_URL, clearedRus.source?.url)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SIGNATURE, clearedRus.source?.expectedSignature)
        assertEquals(DefinitionCatalogue.RUSEFI_INI_SHA256, clearedRus.source?.sha256)
        assertFalse(
            DefinitionWizardLogic.connectedStatus(clearedRus).orEmpty()
                .contains("Recognized:", ignoreCase = true),
        )

        val staleSpeed = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            speeduinoSignature,
        )
        assertEquals(WizardSourceKind.CONNECTED_UPSTREAM, staleSpeed.source?.kind)
        val unaddressableAgain = DefinitionWizardLogic.applyConnectedSignature(staleSpeed, "speeduino")
        assertEquals("speeduino", unaddressableAgain.connectedSignature)
        assertEquals(EcuFamily.SPEEDUINO, unaddressableAgain.openFamily)
        assertEquals(SpeeduinoSource.LATEST_UPSTREAM, unaddressableAgain.speeduinoSource)
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, unaddressableAgain.source?.kind)
        assertEquals(DefinitionCatalogue.SPEEDUINO_INI_URL, unaddressableAgain.source?.url)
        assertNull(unaddressableAgain.source?.expectedSignature)
        assertTrue(
            DefinitionWizardLogic.connectedStatus(unaddressableAgain).orEmpty()
                .contains("addressable", ignoreCase = true),
        )

        val otherFamilyStatus = DefinitionWizardLogic.connectedStatus(
            DefinitionWizardLogic.selectOpenFamily(
                DefinitionWizardLogic.applyConnectedSignature(DefinitionWizardState.EMPTY, fomeSignature),
                EcuFamily.RUSEFI,
            ),
        ).orEmpty()
        assertTrue(otherFamilyStatus, otherFamilyStatus.contains("Detected FOME", ignoreCase = true))
        assertTrue(
            otherFamilyStatus,
            otherFamilyStatus.contains("manually chosen rusEFI", ignoreCase = true),
        )

        // Applying an open signature over a MegaSquirt choice clears model/release; a
        // MegaSquirt signature clears the open family and source.
        val (model, release) = supportedPair()
        val ms = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        val openOverMs = DefinitionWizardLogic.applyConnectedSignature(ms, rusefiSignature)
        assertNull(openOverMs.model)
        assertNull(openOverMs.releaseKey)
        assertEquals(EcuFamily.RUSEFI, openOverMs.openFamily)
        val msOverOpen = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI),
            "MS3 Format 0601.16P",
        )
        assertNull(msOverOpen.openFamily)
        assertNull(msOverOpen.source)
        assertEquals("ms3-1.6.2", msOverOpen.releaseKey)
        assertEquals("MS3 Format 0601.16P", msOverOpen.connectedSignature)
    }

    @Test
    fun `adaptive progress titles and back chain follow the chosen family flow`() {
        val rus = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        assertEquals(2, DefinitionWizardLogic.totalSteps(rus))
        assertEquals(1, DefinitionWizardLogic.stepNumber(rus))
        assertEquals("Step 1 of 2", DefinitionWizardLogic.progressLabel(rus))
        assertEquals("ECU & source", DefinitionWizardLogic.stepTitle(rus))
        assertEquals(0.5f, DefinitionWizardLogic.progressFraction(rus), 0.0001f)

        // Next on an open-family controller step is host-driven: the fetch success transition advances.
        assertEquals(rus, DefinitionWizardLogic.next(rus))
        val failed = DefinitionWizardLogic.openFetchFailed(rus.copy(step = DefinitionWizardStep.REVIEW))
        assertEquals(DefinitionWizardStep.CONTROLLER, failed.step)
        assertEquals(WizardReviewMode.FULL, failed.reviewMode)

        val review = DefinitionWizardLogic.openFetchSucceeded(rus)
        assertEquals(DefinitionWizardStep.REVIEW, review.step)
        assertEquals(WizardReviewMode.OPEN_FAMILY, review.reviewMode)
        assertEquals(2, DefinitionWizardLogic.stepNumber(review))
        assertEquals("Step 2 of 2", DefinitionWizardLogic.progressLabel(review))
        assertEquals("Review & activate", DefinitionWizardLogic.stepTitle(review))
        assertEquals(1f, DefinitionWizardLogic.progressFraction(review), 0.0001f)
        assertEquals("review does not advance with Next", review, DefinitionWizardLogic.next(review))

        val back = DefinitionWizardLogic.back(review) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, back.state.step)
        assertEquals(WizardReviewMode.FULL, back.state.reviewMode)
        assertEquals(EcuFamily.RUSEFI, back.state.openFamily)
        assertEquals(DefinitionWizardBack.Exit, DefinitionWizardLogic.back(back.state))

        // Speeduino uses the same two-step flow once a source is picked.
        val bundled = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.SPEEDUINO),
            SpeeduinoSource.BUNDLED,
        )
        val speedReview = DefinitionWizardLogic.openFetchSucceeded(bundled)
        assertEquals(DefinitionWizardStep.REVIEW, speedReview.step)
        assertEquals("Step 2 of 2", DefinitionWizardLogic.progressLabel(speedReview))
        assertEquals(
            DefinitionWizardStep.CONTROLLER,
            (DefinitionWizardLogic.back(speedReview) as DefinitionWizardBack.Moved).state.step,
        )

        // MegaSquirt keeps its four steps and existing titles.
        val (model, release) = expectedPair()
        var ms = DefinitionWizardLogic.selectRelease(
            DefinitionWizardLogic.selectModel(DefinitionWizardState.EMPTY, model),
            release.key,
        )
        assertEquals(4, DefinitionWizardLogic.totalSteps(ms))
        assertEquals("Step 1 of 4", DefinitionWizardLogic.progressLabel(ms))
        assertEquals("Controller & firmware", DefinitionWizardLogic.stepTitle(ms))
        ms = DefinitionWizardLogic.next(ms)
        assertEquals("Step 2 of 4", DefinitionWizardLogic.progressLabel(ms))
        assertEquals("Firmware package", DefinitionWizardLogic.stepTitle(ms))
        assertNull(ms.openFamily)
        assertEquals(WizardReviewMode.FULL, ms.reviewMode)

        // Storage shortcuts clear any open-family selection and stay on the full review path.
        val openState = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        val single = DefinitionWizardLogic.applySingleIni(openState, "custom.ini", "content://custom")
        assertEquals(DefinitionWizardStep.REVIEW, single.step)
        assertEquals(WizardReviewMode.FULL, single.reviewMode)
        assertNull(single.openFamily)
        assertNull(single.source)
        assertTrue(single.storageShortcut)
        assertEquals("Step 4 of 4", DefinitionWizardLogic.progressLabel(single))
        val singleBack = DefinitionWizardLogic.back(single) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, singleBack.state.step)
        assertEquals(DefinitionWizardBack.Exit, DefinitionWizardLogic.back(singleBack.state))

        val zip = DefinitionWizardLogic.applyPickedZip(
            openState,
            "all.zip",
            "content://all",
            listOf(candidate("one.ini", signature = "sig-1")),
            storageShortcut = true,
        )
        assertEquals(DefinitionWizardStep.DEFINITION, zip.step)
        assertEquals(WizardReviewMode.FULL, zip.reviewMode)
        assertNull(zip.openFamily)
        assertNull(zip.source)
        assertTrue(zip.storageShortcut)
        assertEquals("Step 3 of 4", DefinitionWizardLogic.progressLabel(zip))
        val zipBack = DefinitionWizardLogic.back(zip) as DefinitionWizardBack.Moved
        assertEquals(DefinitionWizardStep.CONTROLLER, zipBack.state.step)
    }

    @Test
    fun `restore refetch helper accounts for loaded bytes and bundled sources`() {
        val rus = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        val reviewState = DefinitionWizardLogic.openFetchSucceeded(rus)
        assertTrue(DefinitionWizardLogic.restoreNeedsRefetch(reviewState))
        assertFalse(DefinitionWizardLogic.restoreNeedsRefetch(reviewState, hasBytes = true))
        val bundled = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.SPEEDUINO),
            SpeeduinoSource.BUNDLED,
        )
        assertFalse(
            DefinitionWizardLogic.restoreNeedsRefetch(
                DefinitionWizardLogic.openFetchSucceeded(bundled),
            ),
        )
    }

    @Test
    fun `open fetched review builds facts status and finish decisions for new existing and bundled`() {
        val rus = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        val review = DefinitionWizardLogic.buildOpenFetchedReview(
            state = rus,
            signature = rusefiSignature,
            channelCount = 12,
            blockSize = 48,
            definitions = emptyList(),
            finalSourceUrl = "https://final.example/rusefi.ini",
        )!!
        assertEquals(rusefiSignature, review.signature)
        assertEquals(12, review.channelCount)
        assertEquals(48, review.blockSize)
        assertEquals(EcuFamily.RUSEFI, review.family)
        assertEquals(rus.source, review.source)
        assertEquals("https://final.example/rusefi.ini", review.finalSourceUrl)
        assertFalse(review.bundled)
        assertNull(review.existing)
        assertEquals(OpenReviewStatus.NEW, review.status)
        assertEquals("New definition", DefinitionWizardLogic.openReviewStatusLabel(review))
        assertTrue(DefinitionWizardLogic.openReviewStatusDetail(review).contains("revision 1"))
        assertEquals("Import & activate", DefinitionWizardLogic.openPrimaryLabel(review))

        val reviewState = DefinitionWizardLogic.openFetchSucceeded(rus)
        assertEquals(DefinitionWizardStep.REVIEW, reviewState.step)
        assertEquals(WizardReviewMode.OPEN_FAMILY, reviewState.reviewMode)
        val newDecision = DefinitionWizardLogic.openFinishDecision(reviewState, review)
        val imported = newDecision as DefinitionWizardFinish.ImportDownloaded
        assertEquals(EcuFamily.RUSEFI, imported.family)
        assertEquals(rus.source, imported.source)
        assertEquals(rusefiSignature, imported.signature)
        assertEquals(1, imported.revision)
        assertEquals("https://final.example/rusefi.ini", imported.sourceUrl)
        assertFalse(imported.allowMismatch)

        // Existing same-signature definitions: newest revision wins, including hidden ones.
        val definitions = listOf(
            storedDefinition("old", "RUSEFI MASTER...", revision = 1),
            storedDefinition("newest", "RUS Efi Mismatch", revision = 1),
            storedDefinition("rev2", rusefiSignature, revision = 2),
            storedDefinition("rev3-hidden", rusefiSignature, revision = 3, hidden = true),
            storedDefinition("other", "different signature", revision = 9),
        )
        val existingReview = DefinitionWizardLogic.buildOpenFetchedReview(
            state = rus,
            signature = rusefiSignature,
            channelCount = 12,
            blockSize = 48,
            definitions = definitions,
        )!!
        assertEquals(OpenReviewStatus.ALREADY_INSTALLED, existingReview.status)
        assertEquals("rev3-hidden", existingReview.existing?.id)
        assertEquals("Already installed at revision 3", DefinitionWizardLogic.openReviewStatusLabel(existingReview))
        assertTrue(DefinitionWizardLogic.openReviewStatusDetail(existingReview).contains("no duplicate", ignoreCase = true))
        assertEquals("Activate", DefinitionWizardLogic.openPrimaryLabel(existingReview))
        val existingDecision = DefinitionWizardLogic.openFinishDecision(reviewState, existingReview)
        val activate = existingDecision as DefinitionWizardFinish.ActivateExisting
        assertEquals("rev3-hidden", activate.definitionId)
        assertFalse(activate.allowMismatch)

        // Bundled Speeduino review resolves the stored bundled definition.
        val bundledState = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.SPEEDUINO),
            SpeeduinoSource.BUNDLED,
        )
        val bundled = storedDefinition(
            id = "bundled-speeduino",
            signature = speeduinoSignature,
            family = EcuFamily.SPEEDUINO,
            provenance = DefinitionProvenance.BUNDLED,
            hidden = true,
        )
        val bundledReview = DefinitionWizardLogic.buildOpenBundledReview(
            state = bundledState,
            definitions = listOf(storedDefinition("other", "other"), bundled),
        )!!
        assertEquals(OpenReviewStatus.BUNDLED, bundledReview.status)
        assertEquals("Bundled with the app", DefinitionWizardLogic.openReviewStatusLabel(bundledReview))
        assertTrue(DefinitionWizardLogic.openReviewStatusDetail(bundledReview).contains("no duplicate", ignoreCase = true))
        assertEquals("Activate", DefinitionWizardLogic.openPrimaryLabel(bundledReview))
        assertEquals(speeduinoSignature, bundledReview.signature)
        assertEquals(bundled.id, bundledReview.existing?.id)
        assertTrue(bundledReview.bundled)
        val bundledReviewState = DefinitionWizardLogic.openFetchSucceeded(bundledState)
        val bundledDecision = DefinitionWizardLogic.openFinishDecision(
            bundledReviewState,
            bundledReview,
        ) as DefinitionWizardFinish.ActivateExisting
        assertEquals(bundled.id, bundledDecision.definitionId)

        // Missing bundled definition blocks finish.
        assertNull(
            DefinitionWizardLogic.buildOpenBundledReview(
                bundledState,
                listOf(storedDefinition("other", "other")),
            ),
        )
        assertEquals(
            DefinitionWizardFinish.Blocked,
            DefinitionWizardLogic.openFinishDecision(bundledReviewState, null),
        )
        assertEquals(
            DefinitionWizardFinish.Blocked,
            DefinitionWizardLogic.openFinishDecision(
                DefinitionWizardState.EMPTY,
                review,
            ),
        )
    }

    @Test
    fun `open mismatch requires explicit confirmation and source or family change clears it`() {
        val manual = DefinitionWizardLogic.applyConnectedSignature(
            DefinitionWizardState.EMPTY,
            "unrecognized 9.9.9",
        )
        val rus = DefinitionWizardLogic.selectOpenFamily(manual, EcuFamily.RUSEFI)
        val fetched = DefinitionWizardLogic.buildOpenFetchedReview(
            state = rus,
            signature = rusefiSignature,
            channelCount = 10,
            blockSize = 32,
            definitions = emptyList(),
        )!!
        val reviewState = DefinitionWizardLogic.openFetchSucceeded(rus)
        assertTrue(DefinitionWizardLogic.isSignatureMismatch(reviewState, fetched.signature))
        assertEquals(
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.openFinishDecision(reviewState, fetched),
        )
        val confirmed = DefinitionWizardLogic.confirmMismatch(reviewState)
        val confirmedImport = DefinitionWizardLogic.openFinishDecision(confirmed, fetched)
        val imported = confirmedImport as DefinitionWizardFinish.ImportDownloaded
        assertTrue(imported.allowMismatch)

        val existing = DefinitionWizardLogic.buildOpenFetchedReview(
            state = rus,
            signature = rusefiSignature,
            channelCount = 10,
            blockSize = 32,
            definitions = listOf(storedDefinition("existing", rusefiSignature)),
        )!!
        assertEquals(
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.openFinishDecision(reviewState, existing),
        )
        val confirmedExisting = DefinitionWizardLogic.openFinishDecision(
            DefinitionWizardLogic.confirmMismatch(reviewState),
            existing,
        ) as DefinitionWizardFinish.ActivateExisting
        assertTrue(confirmedExisting.allowMismatch)

        val bundledChoice = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.selectOpenFamily(
                DefinitionWizardLogic.applyConnectedSignature(
                    DefinitionWizardState.EMPTY,
                    "unrecognized 9.9.9",
                ),
                EcuFamily.SPEEDUINO,
            ),
            SpeeduinoSource.BUNDLED,
        )
        val bundledReview = DefinitionWizardLogic.buildOpenBundledReview(
            bundledChoice,
            listOf(
                storedDefinition(
                    "bundled-speeduino",
                    speeduinoSignature,
                    EcuFamily.SPEEDUINO,
                    provenance = DefinitionProvenance.BUNDLED,
                ),
            ),
        )!!
        val bundledState = DefinitionWizardLogic.openFetchSucceeded(bundledChoice)
        assertEquals(
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.openFinishDecision(bundledState, bundledReview),
        )
        val bundledConfirmed = DefinitionWizardLogic.openFinishDecision(
            DefinitionWizardLogic.confirmMismatch(bundledState),
            bundledReview,
        ) as DefinitionWizardFinish.ActivateExisting
        assertTrue(bundledConfirmed.allowMismatch)

        // Changing source/family/connected signature drops confirmation.
        val switchedSource = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.confirmMismatch(bundledState),
            SpeeduinoSource.LATEST_UPSTREAM,
        )
        assertFalse(switchedSource.mismatchConfirmed)
        assertEquals(DefinitionWizardStep.CONTROLLER, switchedSource.step)
        val switchedReviewState = DefinitionWizardLogic.openFetchSucceeded(switchedSource)
        val switchedReview = DefinitionWizardLogic.buildOpenFetchedReview(
            state = switchedSource,
            signature = speeduinoSignature,
            channelCount = 10,
            blockSize = 32,
            definitions = emptyList(),
        )!!
        assertEquals(
            "a new source must require mismatch confirmation again",
            DefinitionWizardFinish.ConfirmMismatch,
            DefinitionWizardLogic.openFinishDecision(switchedReviewState, switchedReview),
        )
        assertFalse(
            DefinitionWizardLogic.selectOpenFamily(
                DefinitionWizardLogic.confirmMismatch(reviewState),
                EcuFamily.FOME,
            ).mismatchConfirmed,
        )
        assertFalse(
            DefinitionWizardLogic.applyConnectedSignature(
                DefinitionWizardLogic.confirmMismatch(reviewState),
                "MS3 Format 0601.16P",
            ).mismatchConfirmed,
        )
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, rus.source?.kind)
    }

    @Test
    fun `finishing open definitions writes downloaded provenance or activates existing and bundled records`() {
        val signature = DefinitionCatalogue.RUSEFI_INI_SIGNATURE
        val text = iniText(signature)
        val parsed = IniDefinitionParser.parse(text)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val state = DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.RUSEFI)
        val review = DefinitionWizardLogic.buildOpenFetchedReview(
            state = state,
            signature = parsed.signature,
            channelCount = parsed.channelCount,
            blockSize = parsed.manifest.blockSize,
            definitions = emptyList(),
            finalSourceUrl = "https://final.example/rusefi.ini",
        )!!
        val decision = DefinitionWizardLogic.openFinishDecision(
            DefinitionWizardLogic.openFetchSucceeded(state),
            review,
        )
        val store = EcuDefinitionsStore(tmp.newFolder("fresh"))
        assertTrue("nothing is written before Finish", store.definitions(includeHidden = true).isEmpty())
        val outcome = DefinitionWizardLogic.applyOpenFinish(decision, bytes, store)
        val imported = outcome as DefinitionWizardFinishOutcome.Imported
        val saved = imported.definition
        assertEquals(DefinitionProvenance.DOWNLOADED, saved.provenance)
        assertEquals("https://final.example/rusefi.ini", saved.sourceUrl)
        assertEquals(DefinitionAcquisition.LICENCE_RUSEFI, saved.licence)
        assertEquals(EcuFamily.RUSEFI, saved.family)
        assertEquals(1, saved.revision)
        assertEquals(signature, saved.signature)
        assertEquals(1, store.definitions(includeHidden = true).size)

        // Existing same-signature definitions activate the newest revision without adding a duplicate.
        val existingStore = EcuDefinitionsStore(tmp.newFolder("existing"))
        val rev1 = existingStore.saveDownloaded(
            bytes = bytes,
            sourceUrl = "https://example.com/1.ini",
            licence = DefinitionAcquisition.LICENCE_RUSEFI,
            familyOverride = EcuFamily.RUSEFI,
            revision = 1,
        ) as EcuDefinitionsStore.InstallResult.Ok
        val rev3 = existingStore.saveDownloaded(
            bytes = bytes,
            sourceUrl = "https://example.com/3.ini",
            licence = DefinitionAcquisition.LICENCE_RUSEFI,
            familyOverride = EcuFamily.RUSEFI,
            revision = 3,
        ) as EcuDefinitionsStore.InstallResult.Ok
        val existingReview = DefinitionWizardLogic.buildOpenFetchedReview(
            state = state,
            signature = parsed.signature,
            channelCount = parsed.channelCount,
            blockSize = parsed.manifest.blockSize,
            definitions = existingStore.definitions(includeHidden = true),
        )!!
        assertEquals(OpenReviewStatus.ALREADY_INSTALLED, existingReview.status)
        val existingDecision = DefinitionWizardLogic.openFinishDecision(
            DefinitionWizardLogic.openFetchSucceeded(state),
            existingReview,
        )
        val activated = DefinitionWizardLogic.applyOpenFinish(
            existingDecision,
            bytes,
            existingStore,
        ) as DefinitionWizardFinishOutcome.Activated
        assertEquals(rev3.definition.id, activated.definition.id)
        assertEquals(3, activated.definition.revision)
        assertEquals(
            "no duplicate is written",
            2,
            existingStore.definitions(includeHidden = true).size,
        )
        assertEquals(
            setOf(rev1.definition.id, rev3.definition.id),
            existingStore.definitions(includeHidden = true).map { it.id }.toSet(),
        )

        // Bundled Speeduino activation unhides a hidden bundled definition and writes nothing.
        val bundledStore = EcuDefinitionsStore(tmp.newFolder("bundled"))
        val bundledText = iniText(speeduinoSignature)
        val seed = bundledStore.seedBundled(mapOf("speeduino.ini" to bundledText))
        assertEquals(1, seed.added.size)
        val bundled = bundledStore.definitions(includeHidden = true).single()
        assertTrue(bundledStore.hide(bundled.id))
        assertTrue(bundledStore.definitions(includeHidden = true).single().hidden)
        val bundledState = DefinitionWizardLogic.selectSpeeduinoSource(
            DefinitionWizardLogic.selectOpenFamily(DefinitionWizardState.EMPTY, EcuFamily.SPEEDUINO),
            SpeeduinoSource.BUNDLED,
        )
        assertEquals(bundled.id, bundledStore.definitions(includeHidden = true).single().id)
        val bundledReview = DefinitionWizardLogic.buildOpenBundledReview(
            state = bundledState,
            definitions = bundledStore.definitions(includeHidden = true),
        )!!
        val bundledDecision = DefinitionWizardLogic.openFinishDecision(
            DefinitionWizardLogic.openFetchSucceeded(bundledState),
            bundledReview,
        )
        val bundledOutcome = DefinitionWizardLogic.applyOpenFinish(
            bundledDecision,
            null,
            bundledStore,
        ) as DefinitionWizardFinishOutcome.Activated
        assertEquals(bundled.id, bundledOutcome.definition.id)
        assertFalse(bundledOutcome.definition.hidden)
        assertEquals(1, bundledStore.definitions(includeHidden = true).size)
        assertFalse(bundledStore.definitions(includeHidden = false).single().hidden)

        // A hidden non-bundled record is activated as-is; only a hidden bundled one is unhidden.
        val hiddenStore = EcuDefinitionsStore(tmp.newFolder("hidden-nonbundled"))
        val importedDef = (
            hiddenStore.saveDownloaded(
                bytes = bytes,
                sourceUrl = "https://example.com/hidden.ini",
                licence = DefinitionAcquisition.LICENCE_RUSEFI,
                familyOverride = EcuFamily.RUSEFI,
                revision = 1,
            ) as EcuDefinitionsStore.InstallResult.Ok
            ).definition
        val indexFile = java.io.File(tmp.root, "hidden-nonbundled/index.json")
        val indexText = indexFile.readText()
        assertTrue(indexText.contains("\"hidden\": false"))
        indexFile.writeText(indexText.replaceFirst("\"hidden\": false", "\"hidden\": true"))
        assertTrue(hiddenStore.definition(importedDef.id)?.hidden == true)
        val hiddenOutcome = DefinitionWizardLogic.applyOpenFinish(
            DefinitionWizardFinish.ActivateExisting(
                definitionId = importedDef.id,
                allowMismatch = false,
            ),
            null,
            hiddenStore,
        ) as DefinitionWizardFinishOutcome.Activated
        assertEquals(importedDef.id, hiddenOutcome.definition.id)
        assertTrue(hiddenStore.definition(importedDef.id)?.hidden == true)
    }

    @Test
    fun `open saver round trips source descriptors and restore helper identifies refetch needs`() {
        val connectedSource = WizardSource(
            family = EcuFamily.RUSEFI,
            kind = WizardSourceKind.CONNECTED_UPSTREAM,
            label = "From connected ECU",
            url = "https://rusefi.com/online/ini/rusefi/master/2026/12/16/proteus_f4/3987388026.ini",
            licence = DefinitionAcquisition.LICENCE_RUSEFI,
            revision = 1,
            expectedSignature = rusefiSignature,
            sha256 = "b89b72a30a184458e6a193bd3e5afbc15aea976075295d0a164a00eae3e8f636",
        )
        val reviewState = DefinitionWizardState(
            step = DefinitionWizardStep.REVIEW,
            connectedSignature = rusefiSignature,
            mismatchConfirmed = true,
            openFamily = EcuFamily.RUSEFI,
            source = connectedSource,
            reviewMode = WizardReviewMode.OPEN_FAMILY,
        )
        val saved = reviewState.saved()
        assertTrue(
            "saved values must be Bundle-friendly primitives",
            saved.values.all { it is Int || it is String || it is Boolean || it == null },
        )
        assertEquals(reviewState, DefinitionWizardState.fromSaved(saved))
        assertTrue(DefinitionWizardLogic.restoreNeedsRefetch(reviewState))
        assertFalse(
            "restore at Step 1 never refetches",
            DefinitionWizardLogic.restoreNeedsRefetch(reviewState.copy(step = DefinitionWizardStep.CONTROLLER)),
        )
        assertFalse(
            "storage/full review reloads its URI instead",
            DefinitionWizardLogic.restoreNeedsRefetch(
                reviewState.copy(
                    storageShortcut = true,
                    reviewMode = WizardReviewMode.FULL,
                    pickedKind = WizardPickKind.INI,
                    pickedFileName = "custom.ini",
                    pickedUri = "content://custom",
                ),
            ),
        )

        val bundledSource = WizardSource(
            family = EcuFamily.SPEEDUINO,
            kind = WizardSourceKind.BUNDLED,
            label = "Bundled with the app",
            licence = DefinitionAcquisition.LICENCE_SPEEDUINO,
            revision = 1,
        )
        val bundledState = DefinitionWizardState(
            step = DefinitionWizardStep.REVIEW,
            openFamily = EcuFamily.SPEEDUINO,
            speeduinoSource = SpeeduinoSource.BUNDLED,
            source = bundledSource,
            reviewMode = WizardReviewMode.OPEN_FAMILY,
        )
        assertEquals(bundledState, DefinitionWizardState.fromSaved(bundledState.saved()))
        assertFalse(
            "bundled restore re-resolves the store instead of refetching",
            DefinitionWizardLogic.restoreNeedsRefetch(bundledState),
        )

        val crafted = DefinitionWizardState.fromSaved(
            mapOf(
                "step" to "REVIEW",
                "openFamily" to "SPEEDUINO",
                "speeduinoSource" to "LATEST_UPSTREAM",
                "reviewMode" to "OPEN_FAMILY",
                "connectedSignature" to speeduinoSignature,
                "sourceFamily" to "SPEEDUINO",
                "sourceKind" to "CURATED_DOWNLOAD",
                "sourceLabel" to "Curated · Speeduino upstream",
                "sourceUrl" to DefinitionCatalogue.SPEEDUINO_INI_URL,
                "sourceLicence" to DefinitionAcquisition.LICENCE_SPEEDUINO,
                "sourceRevision" to 1,
            ),
        )
        assertEquals(EcuFamily.SPEEDUINO, crafted.openFamily)
        assertEquals(SpeeduinoSource.LATEST_UPSTREAM, crafted.speeduinoSource)
        assertEquals(WizardReviewMode.OPEN_FAMILY, crafted.reviewMode)
        assertEquals(speeduinoSignature, crafted.connectedSignature)
        assertEquals(WizardSourceKind.CURATED_DOWNLOAD, crafted.source?.kind)
        assertEquals(DefinitionCatalogue.SPEEDUINO_INI_URL, crafted.source?.url)
        assertTrue(DefinitionWizardLogic.restoreNeedsRefetch(crafted))

        assertEquals(
            DefinitionWizardState.EMPTY,
            DefinitionWizardState.fromSaved(
                mapOf(
                    "openFamily" to "Bogus",
                    "speeduinoSource" to "Bogus",
                    "reviewMode" to "Bogus",
                    "sourceFamily" to "Bogus",
                    "sourceKind" to "Bogus",
                    "sourceLabel" to 42,
                    "sourceUrl" to false,
                    "sourceLicence" to listOf("x"),
                    "sourceRevision" to "1",
                    "sourceExpectedSignature" to 7,
                    "sourceSha256" to true,
                ),
            ),
        )
        val mismatched = DefinitionWizardState.fromSaved(
            mapOf(
                "openFamily" to "RUSEFI",
                "sourceFamily" to "FOME",
                "sourceKind" to "CURATED_DOWNLOAD",
                "sourceLabel" to "Mismatched family",
                "sourceUrl" to "https://example.com/x.ini",
            ),
        )
        assertEquals(EcuFamily.RUSEFI, mismatched.openFamily)
        assertNull("a source for another family is dropped", mismatched.source)
        assertEquals(null, DefinitionWizardLogic.connectedStatus(DefinitionWizardState.EMPTY))
    }
}
