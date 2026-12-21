package dev.gyattodash.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/**
 * The Dashboards home plus FAB and its two-action speed dial (spec #155). The
 * button itself is always visible (the shell hides it on IME, non-home and
 * full-screen surfaces); tapping it toggles [expanded]. Each labelled action
 * closes the dial and then performs its one destination through
 * [routeHomeFabAction].
 */
@Composable
internal fun HomeSpeedDial(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onNewDashboard: () -> Unit,
    onImport: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(durationMillis = 160)) + slideInVertically(
                animationSpec = tween(
                    durationMillis = 200,
                    easing = FastOutSlowInEasing,
                ),
                initialOffsetY = { it / 3 },
            ) + scaleIn(
                initialScale = 0.9f,
                animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing),
            ),
            exit = fadeOut(tween(durationMillis = 110)) + slideOutVertically(
                animationSpec = tween(
                    durationMillis = 150,
                    easing = FastOutLinearInEasing,
                ),
                targetOffsetY = { it / 3 },
            ) + scaleOut(
                targetScale = 0.9f,
                animationSpec = tween(durationMillis = 140, easing = FastOutLinearInEasing),
            ),
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                homeFabActions.forEach { action ->
                    HomeSpeedDialAction(
                        action = action,
                        onClick = {
                            onExpandedChange(false)
                            routeHomeFabAction(
                                action = action,
                                onNewDashboard = onNewDashboard,
                                onImport = onImport,
                            )
                        },
                    )
                }
            }
        }
        SmallFloatingActionButton(
            onClick = { onExpandedChange(!expanded) },
        ) {
            Icon(
                Icons.Filled.Add,
                contentDescription = if (expanded) {
                    "Close dashboard actions"
                } else {
                    "Open dashboard actions"
                },
            )
        }
    }
}

@Composable
private fun HomeSpeedDialAction(
    action: HomeFabAction,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        tonalElevation = 3.dp,
        shadowElevation = 2.dp,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                action.label,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.width(10.dp))
            Icon(
                painterResource(
                    when (action) {
                        HomeFabAction.NewDashboard -> R.drawable.ic_dashboard
                        HomeFabAction.ImportBundle -> R.drawable.ic_upload
                    },
                ),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
