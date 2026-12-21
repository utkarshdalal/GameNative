package app.gamenative.ui.screen.library.components

import android.content.res.Configuration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AccountApi
import app.gamenative.billing.Membership
import app.gamenative.optimize.EntitlementLine
import app.gamenative.optimize.OptimizeController
import app.gamenative.optimize.OptimizeStatus
import app.gamenative.ui.component.BenefitRow
import app.gamenative.ui.component.GradientBorderSurface
import app.gamenative.ui.component.HeroBadge
import app.gamenative.ui.component.PremiumDialogButton
import app.gamenative.ui.component.dialog.optimizeEntitlementLine
import app.gamenative.ui.component.dialog.planText
import app.gamenative.ui.component.focusRing
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.screen.settings.tierLabel
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.themedFocusRow
import app.gamenative.ui.theme.themedRowFocus
import kotlinx.coroutines.delay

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

private fun EntitlementLine.usedFraction(): Float? = when (this) {
    is EntitlementLine.Trial -> used.toFloat() / limit.coerceAtLeast(1)
    is EntitlementLine.Exhausted -> 1f
    is EntitlementLine.Monthly -> used.toFloat() / limit.coerceAtLeast(1)
    else -> null
}

/**
 * The account and its plan at the top of the system menu: who is signed in, the plan, the Optimize games used,
 * and one action. A member gets the premium look and opens the plan sheet; anyone else opens the plans.
 */
@Composable
internal fun MembershipCard(
    onSeePlans: () -> Unit,
    onPlanDetails: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val member = Membership.isMember()
    val account = AccountApi.account.value
    val name = account?.email?.takeIf { it.isNotBlank() }
        ?: stringResource(
            if (PrefManager.gameNativeSignedIn.value) R.string.gamenative_account_title else R.string.settings_accounts_signed_out,
        )
    val line = optimizeLine()
    val usage = line?.let { stringResource(R.string.option_optimize) + " · " + planText(OptimizeStatus.entitlementPill(it)) }
        ?: optimizeAllowance()
    val fraction = line?.usedFraction()

    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.02f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "membershipCardScale",
    )
    val rowFocus = themedRowFocus()
    val shape = PluviaTheme.shape(16.dp)
    val accent = PluviaTheme.colors.accentPurple
    val focusedFill = isFocused && rowFocus == null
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

    val sweep = remember { Animatable(0f) }
    LaunchedEffect(member) {
        if (member) {
            delay(350)
            sweep.animateTo(1f, tween(durationMillis = 900))
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(shape)
            .background(
                when {
                    focusedFill -> MaterialTheme.colorScheme.primaryContainer
                    member -> accent.copy(alpha = 0.12f)
                    else -> MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                },
            )
            .then(
                if (member) {
                    Modifier.border(1.dp, Brush.linearGradient(PluviaTheme.colors.brandGradient.map { it.copy(alpha = 0.7f) }), shape)
                } else {
                    Modifier
                },
            )
            .drawWithContent {
                drawContent()
                val progress = sweep.value
                if (member && progress > 0f && progress < 1f) {
                    val band = size.width * 0.5f
                    val x = (size.width + band * 2) * progress - band
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.16f), Color.Transparent),
                            start = Offset(x - band, 0f),
                            end = Offset(x, size.height),
                        ),
                    )
                }
            }
            .then(if (rowFocus != null) Modifier.themedFocusRow(rowFocus.copy(ring = null), isFocused, shape) else Modifier)
            .focusRing(interactionSource, shape, width = 2.dp)
            .focusRequester(focusRequester)
            .selectable(
                selected = isFocused,
                interactionSource = interactionSource,
                indication = null,
                onClick = if (member) onPlanDetails else onSeePlans,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = if (member) Icons.Default.WorkspacePremium else Icons.Default.Person,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(28.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = planLabel(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (member) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (member) accentColor else mutedColor,
                )
            }
        }

        if (usage != null) {
            Text(text = usage, style = MaterialTheme.typography.bodySmall, color = mutedColor)
        }
        if (fraction != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(mutedColor.copy(alpha = 0.2f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                )
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(if (member) R.string.membership_card_how_to else R.string.membership_card_pitch),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (member) accentColor else titleColor,
                modifier = Modifier.weight(1f),
            )
            if (member) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Text(
                    text = stringResource(R.string.support_see_plans),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

/** The member's plan sheet: what the plan gives, how much of it is used, and where each part is in the app. */
@Composable
internal fun MembershipSheet(
    visible: Boolean,
    onDismiss: () -> Unit,
    onOpenSupport: () -> Unit,
    onManage: () -> Unit,
) {
    if (!visible) return
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val firstFocus = remember { FocusRequester() }
    val accent = PluviaTheme.colors.accentPurple
    val line = optimizeLine()
    val optimizeBody = listOfNotNull(
        line?.let { planText(OptimizeStatus.entitlementPill(it)) } ?: optimizeAllowance(),
        stringResource(R.string.membership_sheet_optimize_how),
    ).joinToString("\n")
    val aiBody = listOfNotNull(
        when (AccountApi.account.value?.tier) {
            "basic" -> stringResource(R.string.debug_paywall_tier5_body)
            "pro", "patron" -> stringResource(R.string.debug_paywall_tier10_body)
            else -> null
        },
        stringResource(R.string.membership_sheet_ai_how),
    ).joinToString("\n")

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = !landscape),
    ) {
        LaunchedEffect(Unit) { firstFocus.requestFocusAfterLayout() }
        GradientBorderSurface(
            modifier = Modifier
                .then(if (landscape) Modifier.widthIn(max = 620.dp).padding(16.dp) else Modifier.fillMaxWidth()),
            accent = accent,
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
                    HeroBadge(icon = Icons.Default.WorkspacePremium, accent = accent, size = 44.dp, iconSize = 24.dp)
                    Column {
                        Text(
                            text = stringResource(R.string.membership_sheet_title),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(text = planLabel(), style = MaterialTheme.typography.labelLarge, color = accent)
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    BenefitRow(
                        title = stringResource(R.string.option_optimize),
                        icon = Icons.Default.Speed,
                        iconTint = accent,
                        body = optimizeBody,
                        compact = true,
                    )
                    BenefitRow(
                        title = stringResource(R.string.support_title),
                        icon = Icons.Default.SupportAgent,
                        iconTint = accent,
                        body = aiBody,
                        compact = true,
                    )
                }
                val buttons: @Composable (Modifier) -> Unit = { each ->
                    PremiumDialogButton(
                        text = stringResource(R.string.support_title),
                        onClick = onOpenSupport,
                        modifier = each.focusRequester(firstFocus),
                    )
                    PremiumDialogButton(
                        text = stringResource(R.string.gamenative_account_manage_subscription),
                        onClick = onManage,
                        modifier = each,
                        primary = false,
                    )
                    PremiumDialogButton(
                        text = stringResource(R.string.close),
                        onClick = onDismiss,
                        modifier = each,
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
