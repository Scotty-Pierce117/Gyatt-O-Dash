package dev.gyattodash.app

import dev.gyattodash.decoder.EcuFamily
import dev.gyattodash.decoder.ImportReview
import dev.gyattodash.decoder.ImportReviewResult
import dev.gyattodash.decoder.MegaSquirtModel
import dev.gyattodash.decoder.MegaSquirtPackages
import dev.gyattodash.decoder.MegaSquirtRelease
import dev.gyattodash.decoder.PackageIniCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Issue #110 pure definition wizard seams: model/release gating, connected
 * signature prefill, expected-ini helper, navigation/back chain, storage
 * shortcut, package auto-selection, overrides/mismatch finish and saveable
 * state round-trip.
 */
class DefinitionWizardLogicTest {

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
            val listed = DefinitionWizardLogic.releasesFor(model)
            assertEquals(
                "releases for $model must be exactly the supported ones",
                MegaSquirtPackages.releases.filter { it.supports(model) }.map { it.key }.toSet(),
                listed.map { it.key }.toSet(),
            )
            assertTrue("every listed release supports $model", listed.all { it.supports(model) })
        }
        assertTrue(
            "no release is offered before a model is chosen",
            DefinitionWizardLogic.releasesFor(null).isEmpty(),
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
        assertNull(DefinitionWizardLogic.knownFamily("rusEFI master.2026.12.16.proteus_f4.1"))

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
        val names = DefinitionWizardLogic.expectedIniNames(release.key, model)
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
        val expected = DefinitionWizardLogic.expectedIniNames(release.key, model).first()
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
        val expected = DefinitionWizardLogic.expectedIniNames(release.key, model).first()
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
        val expected = DefinitionWizardLogic.expectedIniNames(release.key, model).first()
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
        val expected = DefinitionWizardLogic.expectedIniNames(release.key, model).first()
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
}
