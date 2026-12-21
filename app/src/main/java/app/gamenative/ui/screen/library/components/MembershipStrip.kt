package app.gamenative.ui.screen.library.components

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AccountApi
import app.gamenative.billing.Membership
import app.gamenative.billing.PlayBilling
import app.gamenative.optimize.EntitlementLine
import app.gamenative.optimize.OptimizeController
import app.gamenative.optimize.OptimizeStatus
import app.gamenative.optimize.OptimizeWin
import app.gamenative.optimize.OptimizeWins
import app.gamenative.ui.component.GradientBorderSurface
import app.gamenative.ui.component.PremiumDialogButton
import app.gamenative.ui.component.dialog.fpsGainText
import app.gamenative.ui.component.dialog.optimizeEntitlementLine
import app.gamenative.ui.component.dialog.planText
import app.gamenative.ui.component.focusRing
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.screen.settings.openSubscriptionManagement
import app.gamenative.ui.screen.settings.tierLabel
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.themedFocusRow
import app.gamenative.ui.theme.themedRowFocus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The plan as the card and the sheet name it: the tier, "Your plan is active." for a plan with no tier loaded, or "No plan". */
@Composable
private fun planLabel(): String {
    val tier = AccountApi.account.value?.tier
    return when {
        Membership.isPaidTier(tier) -> tierLabel(tier.orEmpty())
        Membership.isMember() -> stringResource(R.string.support_plan_active)
        else -> stringResource(R.string.gamenative_account_plan_none)
    }
}

/** The Optimize allowance from the last answer the server gave; null when there is none to show. */
@Composable
private fun optimizeLine(): EntitlementLine? {
    val planKey = Membership.planKey()
    val entitlement = remember(planKey) { OptimizeController.shownEntitlement(null) }
    return optimizeEntitlementLine(entitlement)
}

/** What the plan gives in Optimize when the server has not said how much is used. */
@Composable
private fun optimizeAllowance(): String? = when (AccountApi.account.value?.tier) {
    "basic" -> {
        val games = OptimizeStatus.upsellMonthlyGames(null)
        pluralStringResource(R.plurals.membership_plan_basic_optimize, games, games)
    }
    "pro", "patron" -> stringResource(R.string.membership_plan_pro_optimize)
    else -> null
}

/**
 * The Optimize games as the strip words them: the use the server last reported, without the reset date. Once Optimize
 * has improved games on this device, a member's line is the allowance and how many games run better ([wins]).
 */
@Composable
private fun optimizeUse(line: EntitlementLine, wins: Int): String = when {
    wins > 0 && line is EntitlementLine.Unlimited -> stringResource(R.string.membership_strip_unlimited_wins, wins)
    wins > 0 && line is EntitlementLine.Monthly ->
        stringResource(R.string.membership_strip_left_wins, (line.limit - line.used).coerceAtLeast(0), wins)
    line is EntitlementLine.Monthly -> pluralStringResource(R.plurals.optimize_plan_monthly, line.limit, line.used, line.limit)
    else -> planText(OptimizeStatus.entitlementPill(line))
}

/** The games Optimize improved on this device, read again each time the plan strip or sheet opens. */
@Composable
private fun optimizeWins(): List<OptimizeWin> {
    val context = LocalContext.current
    LaunchedEffect(Unit) { OptimizeWins.refresh(context.applicationContext) }
    return OptimizeWins.wins.collectAsState().value
}

/** A game's result as the sheet words it: frame rate first, then stutter, then a held frame rate. */
@Composable
private fun winText(win: OptimizeWin): String = when {
    win.fpsGainPct != null -> fpsGainText(win.fpsGainPct, win.fpsBefore, win.fpsAfter)
    win.stutterDropPct != null -> stringResource(R.string.optimize_result_stutter, win.stutterDropPct)
    else -> stringResource(R.string.optimize_result_steady, win.capFps ?: 0)
}

/** The plans button's text with the lowest price: the store's own price on a Play install once it is known, the web price elsewhere. */
@Composable
private fun plansFromPrice(): String {
    val context = LocalContext.current
    if (!remember { PlayBilling.enabled(context) }) return stringResource(R.string.membership_plans_from)
    val playPrice = PlayBilling.cachedPlans.value.firstOrNull { it.tier == "basic" }?.price
    return playPrice?.let { stringResource(R.string.membership_plans_from_priced, it) }
        ?: stringResource(R.string.support_see_plans)
}

/** What AI Help gives this account: the plan's answers, replies and custom fixes, or whether the free analysis is still there; null when not known. */
@Composable
private fun aiHelpLine(): String? {
    val fixes = Membership.monthlyFixes(AccountApi.account.value?.tier)
    return when {
        fixes != null -> pluralStringResource(R.plurals.membership_ai_fixes, fixes, fixes)
        Membership.isMember() -> null
        Membership.aiTrialOffered() -> stringResource(R.string.debug_signin_first_free)
        Membership.aiTrialUsed() -> stringResource(R.string.membership_ai_trial_used)
        else -> null
    }
}

/** The profile card's resting look: the card color, and for a member a wash of the brand colors with one light sweep on open. */
@Composable
internal fun profileCardLook(member: Boolean): Modifier {
    val base = MaterialTheme.colorScheme.surfaceContainerHigh
    if (!member) return Modifier.background(base)
    val wash = Brush.linearGradient(PluviaTheme.colors.brandGradient.map { it.copy(alpha = 0.24f) })
    val sweep = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay(350)
        sweep.animateTo(1f, tween(durationMillis = 900))
    }
    return Modifier
        .background(base)
        .background(wash)
        .drawWithContent {
            drawContent()
            val progress = sweep.value
            if (progress > 0f && progress < 1f) {
                val band = size.width * 0.5f
                val x = (size.width + band * 2) * progress - band
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.14f), Color.Transparent),
                        start = Offset(x - band, 0f),
                        end = Offset(x, size.height),
                    ),
                )
            }
        }
}

/** The ring a member's avatar gets. */
@Composable
internal fun memberAvatarRing(member: Boolean): Modifier =
    if (member) Modifier.border(2.dp, Brush.linearGradient(PluviaTheme.colors.brandGradient), CircleShape) else Modifier

/** The plan name on the accent fill, as the profile card and the plan sheet show a paid plan. */
@Composable
internal fun PlanPill() {
    Text(
        text = planLabel(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onPrimary,
        maxLines = 1,
        modifier = Modifier
            .clip(PluviaTheme.shape(6.dp))
            .background(PluviaTheme.colors.accentPurple)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** The strip's lines as two columns: every label is as wide as the widest, so the values start together. */
@Composable
private fun AllowanceLines(
    lines: List<Pair<String?, String>>,
    labelColor: Color,
    valueColor: Color,
    maxValueLines: Int = Int.MAX_VALUE,
) {
    val labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold)
    // A value too long for its line breaks near the middle, not one word before the end.
    val valueStyle = MaterialTheme.typography.labelMedium.copy(lineBreak = LineBreak.Heading)
    val measurer = rememberTextMeasurer()
    val labels = lines.mapNotNull { it.first }
    val labelWidth = with(LocalDensity.current) {
        remember(labels, labelStyle) {
            labels.maxOfOrNull { measurer.measure(it, labelStyle, maxLines = 1).size.width } ?: 0
        }.toDp()
    }
    lines.forEach { (label, value) ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (label != null) {
                Text(text = label, style = labelStyle, color = labelColor, maxLines = 1, modifier = Modifier.width(labelWidth))
            }
            Text(
                text = value,
                style = valueStyle,
                color = valueColor,
                maxLines = maxValueLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/**
 * The plan strip at the foot of the profile card: the plan, what Optimize and AI Help give on it or how much is used, and one action.
 * A member opens the plan sheet; anyone else opens the plans.
 */
@Composable
internal fun MembershipStrip(
    onSeePlans: () -> Unit,
    onPlanDetails: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val member = Membership.isMember()
    val paidTier = Membership.isPaidTier(AccountApi.account.value?.tier)
    val line = optimizeLine()
    val wins = optimizeWins()
    val optimizeLabel = stringResource(R.string.option_optimize).takeIf { line != null }
    val optimizeValue = line?.let { optimizeUse(it, wins.size) } ?: optimizeAllowance()
    val aiValue = aiHelpLine()

    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val rowFocus = themedRowFocus()
    val shape = PluviaTheme.shape(12.dp)
    val accent = PluviaTheme.colors.accentPurple
    val titleColor = when {
        isFocused -> rowFocus?.onFill ?: MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val mutedColor = if (isFocused) titleColor else MaterialTheme.colorScheme.onSurfaceVariant
    val accentColor = when {
        isFocused -> titleColor
        member -> accent
        else -> MaterialTheme.colorScheme.primary
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(4.dp)
            .clip(shape)
            .background(if (isFocused && rowFocus == null) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .then(if (rowFocus != null) Modifier.themedFocusRow(rowFocus.copy(ring = null), isFocused, shape) else Modifier)
            .focusRing(interactionSource, shape, width = 2.dp)
            .focusRequester(focusRequester)
            .selectable(
                selected = isFocused,
                interactionSource = interactionSource,
                indication = null,
                onClick = if (member) onPlanDetails else onSeePlans,
            )
            // The arrow of a paid plan's strip sits in the end padding, so the values keep their width.
            .padding(start = 10.dp, end = if (paidTier) 4.dp else 10.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val lines = listOfNotNull(
            optimizeValue?.let { optimizeLabel to it },
            aiValue?.let { stringResource(R.string.support_title) to it },
        )
        // A paid plan: the plan name is beside the profile name, and the strip is the two lines and an arrow.
        if (paidTier) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    // Each value takes two lines at most, so no language makes the card taller than that.
                    AllowanceLines(lines = lines, labelColor = titleColor, valueColor = mutedColor, maxValueLines = 2)
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    // Read out with the lines: where the strip leads.
                    contentDescription = stringResource(R.string.membership_card_how_to),
                    tint = accentColor,
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = planLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                )
                Box(modifier = Modifier.weight(1f))
                if (member) {
                    Text(
                        text = stringResource(R.string.membership_card_how_to),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        color = accentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Text(
                        text = plansFromPrice(),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimary,
                        maxLines = 1,
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            AllowanceLines(lines = lines, labelColor = titleColor, valueColor = mutedColor)
        }
    }
}

/** The member's plan sheet: what the plan gives, how much of it is used, and where each part is in the app. */
@Composable
internal fun MembershipSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val canManage = PrefManager.gameNativeSignedIn.value || PlayBilling.hasActivePlan.value
    var manageBusy by remember { mutableStateOf(false) }
    var manageMessage by remember { mutableStateOf<Int?>(null) }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val firstFocus = remember { FocusRequester() }
    val line = optimizeLine()
    val wins = optimizeWins()
    val winsCount = if (wins.isEmpty()) null else pluralStringResource(R.plurals.membership_wins_count, wins.size, wins.size)
    val optimizeDetail = listOfNotNull(line?.let { planText(OptimizeStatus.entitlementPill(it)) } ?: optimizeAllowance(), winsCount)
        .takeIf { it.isNotEmpty() }?.joinToString(" · ")
    val aiDetail = when (AccountApi.account.value?.tier) {
        "basic" -> stringResource(R.string.debug_paywall_tier5_body)
        "pro", "patron" -> stringResource(R.string.debug_paywall_tier10_body)
        else -> null
    }
    val paidTier = Membership.isPaidTier(AccountApi.account.value?.tier)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = !landscape),
    ) {
        LaunchedEffect(Unit) { firstFocus.requestFocusAfterLayout() }
        GradientBorderSurface(
            modifier = Modifier
                .then(if (landscape) Modifier.widthIn(max = 620.dp).padding(16.dp) else Modifier.fillMaxWidth()),
            accent = PluviaTheme.colors.accentPurple,
            dialogPanel = true,
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.membership_sheet_title),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (paidTier) PlanPill()
                }
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    PlanSection(
                        title = stringResource(R.string.option_optimize),
                        detail = optimizeDetail,
                        where = stringResource(R.string.membership_sheet_optimize_how),
                        wins = wins.take(MAX_SHEET_WINS),
                    )
                    PlanSection(
                        title = stringResource(R.string.support_title),
                        detail = aiDetail,
                        where = stringResource(R.string.membership_sheet_ai_how),
                    )
                }
                manageMessage?.let {
                    Text(
                        text = stringResource(it),
                        style = MaterialTheme.typography.bodyMedium,
                        color = PluviaTheme.colors.textMuted,
                    )
                }
                val buttons: @Composable (Modifier) -> Unit = { each ->
                    if (canManage) {
                        PremiumDialogButton(
                            text = stringResource(R.string.gamenative_account_manage_subscription),
                            onClick = {
                                if (!manageBusy) {
                                    manageBusy = true
                                    manageMessage = R.string.gamenative_account_manage_subscription_opening
                                    scope.launch {
                                        manageMessage = openSubscriptionManagement(context, AccountApi.account.value)
                                        manageBusy = false
                                    }
                                }
                            },
                            modifier = each,
                            primary = false,
                        )
                    }
                    PremiumDialogButton(
                        text = stringResource(R.string.close),
                        onClick = onDismiss,
                        modifier = each.focusRequester(firstFocus),
                        primary = false,
                    )
                }
                if (landscape) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        buttons(Modifier.weight(1f))
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        buttons(Modifier)
                    }
                }
            }
        }
    }
}

/** One part of the plan in the sheet: its name, what the plan gives in it, and where it is in the app. */
@Composable
private fun PlanSection(title: String, detail: String?, where: String, wins: List<OptimizeWin> = emptyList()) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        if (detail != null) {
            Text(text = detail, style = MaterialTheme.typography.bodyMedium, color = PluviaTheme.colors.textMuted)
        }
        if (wins.isNotEmpty()) {
            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                wins.forEach { win ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = win.gameName,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = winText(win),
                            style = MaterialTheme.typography.bodyMedium,
                            color = PluviaTheme.colors.compatibilityGood,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Text(text = where, style = MaterialTheme.typography.bodyMedium)
    }
}

/** The sheet lists this many improved games, newest first; its count line holds the total. */
private const val MAX_SHEET_WINS = 3
