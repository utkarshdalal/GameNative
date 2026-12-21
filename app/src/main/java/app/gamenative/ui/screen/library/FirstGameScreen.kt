package app.gamenative.ui.screen.library

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.LaunchedEffect
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.ui.component.RingTextButton
import app.gamenative.ui.component.focusOnOpen
import app.gamenative.ui.component.ringClickable
import app.gamenative.ui.model.FirstGameFollowUp
import app.gamenative.ui.model.FirstGameViewModel
import app.gamenative.ui.model.FirstGameViewModel.Pick
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemeBackdrop
import app.gamenative.ui.theme.ThemedAlertDialog
import com.posthog.PostHog
import com.skydoves.landscapist.ImageOptions
import com.skydoves.landscapist.coil.CoilImage

/** Steam header art is 460x215. */
private const val HEADER_ASPECT = 460f / 215f

/** First-run screen suggesting one game that works well on this device. Shows only when the view model decides so. */
@Composable
fun FirstGameHost(viewModel: FirstGameViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (!state.visible || state.picks.isEmpty()) return

    Dialog(
        onDismissRequest = viewModel::onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        FirstGameContent(
            state = state,
            onPick = viewModel::onPick,
            onSkip = viewModel::onSkip,
            onHelp = viewModel::onHelp,
        )
    }
}

@Composable
private fun FirstGameContent(
    state: FirstGameViewModel.UiState,
    onPick: (Pick, Int) -> Unit,
    onSkip: () -> Unit,
    onHelp: () -> Unit,
) {
    val main = state.picks.first()
    val alternates = state.picks.drop(1)
    val mainFocus = remember { FocusRequester() }
    val firstAlternateFocus = remember { FocusRequester() }
    val mainModifier = if (alternates.isNotEmpty()) {
        Modifier.focusRequester(mainFocus).focusProperties { right = firstAlternateFocus }
    } else {
        Modifier.focusRequester(mainFocus)
    }
    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        if (PluviaTheme.hasBackdrop) ThemeBackdrop(modifier = Modifier.fillMaxSize())
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = PluviaTheme.screenBackground,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                if (maxWidth >= 600.dp) {
                    // Side by side: everything fits the screen height and the main card's art takes what is left.
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        Header(state, onSkip, onHelp)
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            MainPickCard(
                                pick = main,
                                state = state,
                                fillHeight = true,
                                modifier = Modifier.weight(1.5f).fillMaxHeight().then(mainModifier),
                                onClick = { onPick(main, 0) },
                            )
                            if (alternates.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Alternates(alternates, state, mainFocus, firstAlternateFocus, onPick)
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Header(state, onSkip, onHelp)
                        MainPickCard(
                            pick = main,
                            state = state,
                            fillHeight = false,
                            modifier = Modifier.fillMaxWidth().then(mainModifier),
                            onClick = { onPick(main, 0) },
                        )
                        Alternates(alternates, state, mainFocus, firstAlternateFocus, onPick)
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(state: FirstGameViewModel.UiState, onSkip: () -> Unit, onHelp: () -> Unit) {
    val free = state.path == FirstGameViewModel.Path.FREE
    val failed = state.retryName
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = when {
                    failed != null && state.retrySoft -> stringResource(R.string.first_game_retry_title_soft, failed)
                    failed != null -> stringResource(R.string.first_game_retry_title, failed)
                    else -> stringResource(R.string.first_game_title)
                },
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(
                    when {
                        failed != null && free -> R.string.first_game_retry_subtitle_free
                        failed != null -> R.string.first_game_retry_subtitle_owned
                        free -> R.string.first_game_subtitle_free
                        else -> R.string.first_game_subtitle_owned
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = PluviaTheme.colors.textMuted,
            )
        }
        Spacer(Modifier.width(12.dp))
        if (failed != null && !PrefManager.hideAiFeatures) {
            // A long game name must not take the title's room or push "Not now" off the row.
            RingTextButton(onClick = onHelp, modifier = Modifier.widthIn(max = 260.dp)) {
                Text(
                    text = stringResource(R.string.first_game_retry_help, failed),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        RingTextButton(onClick = onSkip) {
            Text(
                text = stringResource(if (failed != null) R.string.first_game_more_dismiss else R.string.first_game_skip),
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
    state.lowSpace?.let { free ->
        Text(
            text = stringResource(R.string.first_launch_space_warning, free),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
    if (state.claimFailed) {
        Text(
            text = stringResource(R.string.first_game_claim_failed),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

@Composable
private fun Alternates(
    alternates: List<Pick>,
    state: FirstGameViewModel.UiState,
    mainFocus: FocusRequester,
    firstAlternateFocus: FocusRequester,
    onPick: (Pick, Int) -> Unit,
) {
    if (alternates.isEmpty()) return
    Text(
        text = stringResource(if (alternates.size == 1) R.string.first_game_alternate_one else R.string.first_game_alternates),
        style = MaterialTheme.typography.titleSmall,
        color = PluviaTheme.colors.textMuted,
    )
    alternates.forEachIndexed { i, pick ->
        val focus = if (i == 0) Modifier.focusRequester(firstAlternateFocus) else Modifier
        AlternatePickCard(
            pick = pick,
            state = state,
            modifier = focus.focusProperties { left = mainFocus },
            onClick = { onPick(pick, i + 1) },
        )
    }
}

@Composable
private fun MainPickCard(
    pick: Pick,
    state: FirstGameViewModel.UiState,
    fillHeight: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = PluviaTheme.shape(16.dp)
    val claiming = state.claimingAppId == pick.appId
    Column(
        modifier = modifier
            .focusOnOpen()
            .ringClickable(shape = shape, role = Role.Button, onClick = onClick)
            .clip(shape)
            .background(PluviaTheme.cardColor(MaterialTheme.colorScheme.surfaceVariant)),
    ) {
        Box(
            modifier = if (fillHeight) {
                Modifier.weight(1f).fillMaxWidth()
            } else {
                Modifier.fillMaxWidth().aspectRatio(HEADER_ASPECT)
            },
        ) {
            PickArt(pick, Modifier.fillMaxSize())
            if (claiming) ClaimingOverlay(Modifier.matchParentSize())
        }
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = pick.name,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = PluviaTheme.onCardColor(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PickDetails(pick)
            if (pick.kind != "owned") {
                Text(
                    text = stringResource(R.string.first_game_added_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = PluviaTheme.colors.textMuted,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(if (claiming) R.string.first_game_claiming else if (pick.kind == "owned") R.string.install else R.string.first_game_action_get),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier
                    .clip(PluviaTheme.shape(12.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun AlternatePickCard(
    pick: Pick,
    state: FirstGameViewModel.UiState,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val shape = PluviaTheme.shape(12.dp)
    val claiming = state.claimingAppId == pick.appId
    Row(
        modifier = modifier
            .fillMaxWidth()
            .ringClickable(shape = shape, role = Role.Button, onClick = onClick)
            .clip(shape)
            .background(PluviaTheme.cardColor(MaterialTheme.colorScheme.surfaceVariant))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.width(84.dp).clip(PluviaTheme.shape(8.dp))) {
            PickArt(pick, Modifier.fillMaxWidth().aspectRatio(HEADER_ASPECT))
            if (claiming) ClaimingOverlay(Modifier.matchParentSize())
        }
        Spacer(Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = pick.name,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = PluviaTheme.onCardColor(MaterialTheme.colorScheme.onSurfaceVariant),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PickDetails(pick)
        }
    }
}

/** Tier line, Free/Demo label and size. */
@Composable
private fun PickDetails(pick: Pick) {
    val context = LocalContext.current
    val tierText = when (pick.tier) {
        "device" -> stringResource(R.string.first_game_tier_device)
        "gpu", "family" -> stringResource(R.string.first_game_tier_similar)
        else -> null
    }
    if (tierText != null) {
        Text(
            text = tierText,
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.compatibilityGood,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val label = when (pick.kind) {
        "demo" -> stringResource(R.string.first_game_label_demo)
        "free" -> stringResource(R.string.first_game_label_free)
        else -> null
    }
    val size = pick.sizeBytes?.let { Formatter.formatShortFileSize(context, it) }
    val line = listOfNotNull(label, size).joinToString(" · ")
    if (line.isNotEmpty()) {
        Text(
            text = line,
            style = MaterialTheme.typography.bodySmall,
            color = PluviaTheme.colors.textMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PickArt(pick: Pick, modifier: Modifier) {
    CoilImage(
        modifier = modifier,
        imageModel = { pick.imageUrl },
        imageOptions = ImageOptions(
            contentScale = ContentScale.Crop,
            contentDescription = pick.name,
        ),
        loading = {},
        failure = {},
    )
}

@Composable
private fun ClaimingOverlay(modifier: Modifier) {
    Box(
        modifier = modifier.background(Color.Black.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(32.dp), color = PluviaTheme.progressColor)
    }
}

/**
 * Shown once after a good first session of the game picked on the first-game screen. [onShowCompatible] turns on
 * the library's Compatible filter.
 */
@Composable
fun FirstGameMoreDialog(onShowCompatible: () -> Unit) {
    val pending by FirstGameFollowUp.pending.collectAsStateWithLifecycle()
    if (!pending) return
    val count = PrefManager.firstGameMoreCount
    if (count <= 0) {
        LaunchedEffect(Unit) { FirstGameFollowUp.consume() }
        return
    }
    LaunchedEffect(Unit) {
        if (PrefManager.usageAnalyticsEnabled) {
            PostHog.capture(event = "first_game_more_shown", properties = mapOf("count" to count))
        }
    }
    ThemedAlertDialog(
        onDismissRequest = { FirstGameFollowUp.consume() },
        title = { Text(text = stringResource(R.string.first_game_more_title)) },
        text = { Text(text = stringResource(R.string.first_game_more_body, count)) },
        confirmButton = {
            RingTextButton(
                onClick = {
                    if (PrefManager.usageAnalyticsEnabled) {
                        PostHog.capture(event = "first_game_more_opened", properties = mapOf("count" to count))
                    }
                    FirstGameFollowUp.consume()
                    onShowCompatible()
                },
            ) {
                Text(text = stringResource(R.string.first_game_more_show))
            }
        },
        dismissButton = {
            RingTextButton(onClick = { FirstGameFollowUp.consume() }) {
                Text(text = stringResource(R.string.first_game_more_dismiss))
            }
        },
        containerColor = PluviaTheme.dialogContainerColor,
        titleContentColor = PluviaTheme.dialogTitleColor,
        textContentColor = PluviaTheme.dialogTextColor,
    )
}
