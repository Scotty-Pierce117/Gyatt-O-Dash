package dev.gyattodash.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.gyattodash.app.ui.InfoHint
import dev.gyattodash.decoder.CatalogueDownloadState
import dev.gyattodash.decoder.EcuFamily

/** The open-family choices grouped beside the MegaSquirt model groups on Step 1. */
@Composable
internal fun WizardOpenFamiliesGroup(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Text(
                    "Open families",
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (family in DEFINITION_OPEN_FAMILIES) {
                    WizardRadioRow(
                        label = family.label,
                        selected = state.openFamily == family,
                        onClick = {
                            onState(DefinitionWizardLogic.selectOpenFamily(state, family))
                        },
                    )
                }
            }
        }
    }
}

/** Source controls for the selected open family on Step 1. */
@Composable
internal fun WizardOpenFamilySource(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
) {
    val family = state.openFamily ?: return
    if (family == EcuFamily.SPEEDUINO) {
        WizardSpeeduinoSourceChoices(state, onState)
    } else {
        WizardOpenSourceSummary(state)
    }
}

@Composable
private fun WizardSpeeduinoSourceChoices(
    state: DefinitionWizardState,
    onState: (DefinitionWizardState) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        WizardSectionTitle(
            title = "Speeduino source",
            hintTitle = "Speeduino source",
            hintDetail = "Bundled ships with the app and activates immediately. Latest " +
                "upstream fetches the reference definition from GitHub at runtime and verifies " +
                "its family before Review. Nothing is stored until Finish.",
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                WizardRadioRow(
                    label = SpeeduinoSource.BUNDLED.label,
                    supporting = "Included with the app",
                    selected = state.speeduinoSource == SpeeduinoSource.BUNDLED,
                    onClick = {
                        onState(DefinitionWizardLogic.selectSpeeduinoSource(state, SpeeduinoSource.BUNDLED))
                    },
                )
                WizardRadioRow(
                    label = SpeeduinoSource.LATEST_UPSTREAM.label,
                    supporting = "Fetch the upstream reference definition",
                    selected = state.speeduinoSource == SpeeduinoSource.LATEST_UPSTREAM,
                    onClick = {
                        onState(
                            DefinitionWizardLogic.selectSpeeduinoSource(
                                state,
                                SpeeduinoSource.LATEST_UPSTREAM,
                            ),
                        )
                    },
                )
            }
        }
        val source = state.source
        if (source != null) {
            WizardOpenSourceSummary(state)
        }
    }
}

@Composable
private fun WizardOpenSourceSummary(state: DefinitionWizardState) {
    val source = state.source ?: return
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Definition source",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                InfoHint(
                    title = "Definition source",
                    detail = openSourceDetail(source),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                source.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val caption = when {
                source.isBundled -> "Activates the definition bundled with the app; no download."
                source.fromConnected -> "Fetched from the connected ECU's upstream signature."
                else -> "Fetched from the curated upstream catalogue."
            }
            Text(
                caption,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val meta = buildList {
                source.licence?.takeIf { it.isNotBlank() }?.let { add("Licence: $it") }
                add("Revision ${source.revision}")
            }.joinToString(" · ")
            Text(
                meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun openSourceDetail(source: WizardSource): String = buildString {
    append(
        when (source.kind) {
            WizardSourceKind.CONNECTED_UPSTREAM ->
                "Signature-addressed source derived from the connected ECU's reported signature."
            WizardSourceKind.CURATED_DOWNLOAD ->
                "Curated upstream catalogue source; verified before it is stored."
            WizardSourceKind.BUNDLED ->
                "Ships with the app; no network fetch is needed and no duplicate is created."
        },
    )
    source.url?.takeIf { it.isNotBlank() }?.let { append(" URL: $it.") }
    source.expectedSignature?.takeIf { it.isNotBlank() }?.let {
        append(" Expected signature: $it.")
    }
    source.sha256?.takeIf { it.isNotBlank() }?.let { append(" SHA-256: $it.") }
}

/** Step 1 fetch/bundle progress with Cancel, and failure with Retry. */
@Composable
internal fun WizardOpenFetchStatus(
    busy: Boolean,
    progress: CatalogueDownloadState?,
    error: String?,
    bundled: Boolean,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
) {
    if (busy) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                val downloading = progress as? CatalogueDownloadState.Downloading
                val fraction = downloading?.fraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        openProgressText(progress, bundled),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = onCancel) { Text("Cancel") }
                }
            }
        }
        return
    }
    if (error != null) {
        ErrorSurface(error)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onRetry) { Text("Retry") }
        }
    }
}

private fun openProgressText(progress: CatalogueDownloadState?, bundled: Boolean): String =
    when (progress) {
        is CatalogueDownloadState.Downloading -> downloadProgressLabel(progress)
        CatalogueDownloadState.Verifying -> "Verifying definition…"
        else -> if (bundled) "Reading bundled definition…" else "Fetching definition…"
    }

/** The read-only Review & activate step for fetched or bundled open-family definitions. */
@Composable
internal fun WizardOpenReviewStep(
    state: DefinitionWizardState,
    review: OpenDefinitionReview?,
    error: String?,
    busy: Boolean,
    progress: CatalogueDownloadState?,
    finishError: String?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    WizardScrollBody {
        WizardProgressHeader(
            state = state,
            detail = review?.source?.label ?: state.source?.label,
        )
        if (review == null) {
            OpenReviewLoadingOrError(
                state = state,
                error = error,
                busy = busy,
                progress = progress,
                onRetry = onRetry,
                onBack = onBack,
            )
            return@WizardScrollBody
        }
        OpenReviewFacts(state = state, review = review, finishError = finishError)
    }
}

@Composable
private fun OpenReviewLoadingOrError(
    state: DefinitionWizardState,
    error: String?,
    busy: Boolean,
    progress: CatalogueDownloadState?,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val source = state.source
    if (source == null) {
        ErrorSurface("No definition source is selected. Go back and choose one.")
        TextButton(onClick = onBack) { Text("Back") }
        return
    }
    if (error != null) {
        ErrorSurface(error)
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedButton(onClick = onRetry) { Text("Retry") }
            TextButton(onClick = onBack) { Text("Back") }
        }
        return
    }
    val downloading = progress as? CatalogueDownloadState.Downloading
    val label = if (!busy) {
        if (source.isBundled) "Reading bundled definition…" else "Fetching definition…"
    } else {
        openProgressText(progress, source.isBundled)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
    val fraction = downloading?.fraction
    if (fraction != null) {
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun OpenReviewFacts(
    state: DefinitionWizardState,
    review: OpenDefinitionReview,
    finishError: String?,
) {
    Text(
        review.signature,
        style = MaterialTheme.typography.titleMedium,
        fontFamily = FontFamily.Monospace,
    )
    Spacer(Modifier.height(2.dp))
    InfoLine("Channels", "${review.channelCount} channels")
    InfoLine("Block size", "${review.blockSize} bytes")
    InfoLine("Verified family", review.family.label)
    InfoLine("Source", review.source.label)
    Spacer(Modifier.height(4.dp))
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    DefinitionWizardLogic.openReviewStatusLabel(review),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                InfoHint(
                    title = "Review status",
                    detail = DefinitionWizardLogic.openReviewStatusDetail(review),
                )
            }
            Text(
                DefinitionWizardLogic.openReviewStatusDetail(review),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    val connected = state.connectedSignature
    if (connected != null) {
        Text(
            "Connected ECU signature",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            connected,
            style = MaterialTheme.typography.bodySmall,
            fontFamily = FontFamily.Monospace,
        )
    }
    val actionVerb = if (review.status == OpenReviewStatus.NEW) "Importing" else "Activating"
    WizardMismatchWarning(
        state = state,
        signature = review.signature,
        allowFamilyOverride = false,
        actionVerb = actionVerb,
    )
    if (finishError != null) ErrorSurface(finishError)
    Spacer(Modifier.height(8.dp))
}

/** The connected-ECU mismatch warning shared by full and open-family Review. */
@Composable
internal fun WizardMismatchWarning(
    state: DefinitionWizardState,
    signature: String,
    allowFamilyOverride: Boolean,
    actionVerb: String,
) {
    if (!DefinitionWizardLogic.isSignatureMismatch(state, signature)) return
    val connected = state.connectedSignature
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Signature mismatch",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                )
                InfoHint(
                    title = "Signature mismatch",
                    detail = if (allowFamilyOverride) {
                        "This .ini reports a different signature from the connected ECU. Only " +
                            "the wizard can import it, after you confirm the dialog. The family " +
                            "override still applies."
                    } else {
                        "This definition reports a different signature from the connected ECU. " +
                            "Finish requires confirming the dialog first."
                    },
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                "This .ini reports $signature; the connected ECU reports $connected.",
                style = MaterialTheme.typography.bodySmall,
            )
            Spacer(Modifier.height(4.dp))
            if (state.mismatchConfirmed) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        painterResource(R.drawable.ic_check),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Mismatch confirmed", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                Text(
                    "$actionVerb requires confirming the mismatch.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
