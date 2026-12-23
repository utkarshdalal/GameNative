@file:OptIn(ExperimentalFoundationApi::class)

package app.gamenative.ui.screen.library.components

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AirplaneTicket
import androidx.compose.material.icons.automirrored.filled.Help
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SupportAgent
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.gamenative.PluviaApp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.api.AccountApi
import app.gamenative.billing.Membership
import app.gamenative.data.SteamFriend
import app.gamenative.events.AndroidEvent
import app.gamenative.events.SteamEvent
import app.gamenative.service.SteamService
import app.gamenative.ui.component.GamepadButton
import app.gamenative.ui.component.GamepadButtonBadge
import app.gamenative.ui.component.RingIconButton
import app.gamenative.ui.component.focusOnNavigationKey
import app.gamenative.ui.component.focusRing
import app.gamenative.ui.screen.PluviaScreen
import app.gamenative.ui.screen.settings.ThemeManagerDialog
import app.gamenative.ui.screen.support.SupportReplyWatcher
import app.gamenative.ui.theme.MenuColorScope
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemedDropdownMenu
import app.gamenative.ui.theme.contentColor
import app.gamenative.ui.theme.themePanelLayers
import app.gamenative.ui.theme.themedFocusRow
import app.gamenative.ui.theme.themedPanelColor
import app.gamenative.ui.theme.themedRowFocus
import app.gamenative.ui.trackMembershipPrompt
import app.gamenative.ui.util.MenuSoundOnOpenChange
import app.gamenative.ui.util.SteamIconImage
import app.gamenative.ui.util.adaptivePanelWidth
import app.gamenative.ui.util.shouldShowGamepadUI
import app.gamenative.utils.LauncherOrientation
import app.gamenative.utils.getAvatarURL
import `in`.dragonbra.javasteam.enums.EPersonaState
import app.gamenative.service.store.StoreAdapters
import app.gamenative.service.store.StoreGames
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * A single menu item in the System Menu
 */
@Composable
private fun SystemMenuItem(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester = remember { FocusRequester() },
    isDestructive: Boolean = false,
    badge: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.02f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "menuItemScale",
    )
    val rowFocus = themedRowFocus()

    val backgroundColor = when {
        isFocused && rowFocus == null -> MaterialTheme.colorScheme.primaryContainer
        else -> Color.Transparent
    }

    val contentColor = when {
        isDestructive && isFocused -> MaterialTheme.colorScheme.error
        isDestructive -> MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
        isFocused -> rowFocus?.onFill ?: MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }

    Box(
        modifier = modifier
            .then(if (rowFocus != null) Modifier.fillMaxWidth() else Modifier)
            .scale(scale)
            .clip(PluviaTheme.shape(16.dp))
            .background(backgroundColor)
            .then(if (rowFocus != null) Modifier.themedFocusRow(rowFocus.copy(ring = null), isFocused, PluviaTheme.shape(16.dp)) else Modifier)
            .focusRing(interactionSource, PluviaTheme.shape(16.dp), width = 2.dp)
            .focusRequester(focusRequester)
            .selectable(
                selected = isFocused,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(28.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.titleMedium,
                color = contentColor,
                fontWeight = if (isFocused) FontWeight.SemiBold else FontWeight.Normal,
            )
            if (badge) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape),
                )
            }
        }
    }
}

/**
 * Status option item for the dropdown
 */
@Composable
private fun StatusOption(
    text: String,
    statusColor: Color,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.02f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "statusOptionScale",
    )

    val backgroundColor = when {
        isFocused -> PluviaTheme.menuFocusColor(MaterialTheme.colorScheme.primaryContainer)
        isSelected -> MaterialTheme.colorScheme.surfaceContainerHighest
        else -> Color.Transparent
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .scale(scale)
            .clip(PluviaTheme.shape(12.dp))
            .background(backgroundColor)
            .focusRing(interactionSource, PluviaTheme.shape(12.dp), width = 2.dp)
            .selectable(
                selected = isFocused,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .background(statusColor, CircleShape),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (isFocused) {
                PluviaTheme.onMenuFocusColor(MaterialTheme.colorScheme.onPrimaryContainer)
            } else {
                MaterialTheme.colorScheme.onSurface
            },
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f),
        )
        if (isSelected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/** A window shorter than this, a phone in landscape with its system bars for one, gets a tighter panel. */
private const val SHORT_WINDOW_DP = 450

/**
 * Full-screen System Menu
 * Opens with START button, shows profile and system settings
 */
@Composable
fun SystemMenu(
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onNavigateRoute: (String) -> Unit,
    onDownloadsClick: () -> Unit = {},
    onLogout: () -> Unit,
    onGoOnline: () -> Unit,
    isOffline: Boolean = false,
    gogLoggedIn: Boolean,
    epicLoggedIn: Boolean,
    amazonLoggedIn: Boolean,
    onGogLoginClick: () -> Unit,
    onGogLogoutClick: () -> Unit,
    onEpicLoginClick: () -> Unit,
    onEpicLogoutClick: () -> Unit,
    onAmazonLoginClick: () -> Unit,
    onAmazonLogoutClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    MenuSoundOnOpenChange(isOpen)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val firstItemFocusRequester = remember { FocusRequester() }
    val rotateFocusRequester = remember { FocusRequester() }
    val profileFocusRequester = remember { FocusRequester() }
    val membershipFocusRequester = remember { FocusRequester() }
    val currentIsOpen by rememberUpdatedState(isOpen)
    // The profile card scrolls with the items, so a short screen can give the whole panel to the list.
    val listScroll = rememberScrollState()
    val cardIntoView = remember { BringIntoViewRequester() }

    val showMembershipRow = Membership.isMember() || Membership.tierKnown()

    LaunchedEffect(isOpen) {
        if (isOpen && PrefManager.gameNativeSignedIn.value) AccountApi.fetchAccount()
    }

    var persona by remember { mutableStateOf<SteamFriend?>(null) }
    var selectedStatus by remember(persona) { mutableStateOf(persona?.state ?: EPersonaState.Online) }
    var showMembership by remember { mutableStateOf(false) }
    var showThemeManager by rememberSaveable { mutableStateOf(false) }
    var showStatusPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        persona = SteamService.instance?.localPersona?.value
        SteamService.userSteamId?.let {
            SteamService.requestUserPersona()
        }
    }

    DisposableEffect(true) {
        val onPersonaStateReceived: (SteamEvent.PersonaStateReceived) -> Unit = { event ->
            Timber.d("SystemMenu onPersonaStateReceived: ${event.persona.state}")
            persona = event.persona
            selectedStatus = event.persona.state
        }

        val onLoggedOut: (SteamEvent.LoggedOut) -> Unit = {
            persona = SteamFriend()
            showStatusPicker = false
        }

        PluviaApp.events.on<SteamEvent.PersonaStateReceived, Unit>(onPersonaStateReceived)
        PluviaApp.events.on<SteamEvent.LoggedOut, Unit>(onLoggedOut)

        onDispose {
            PluviaApp.events.off<SteamEvent.PersonaStateReceived, Unit>(onPersonaStateReceived)
            PluviaApp.events.off<SteamEvent.LoggedOut, Unit>(onLoggedOut)
        }
    }

    BackHandler(enabled = isOpen && showStatusPicker) {
        showStatusPicker = false
    }
    BackHandler(enabled = isOpen && !showStatusPicker) {
        onDismiss()
    }

    MembershipSheet(
        visible = showMembership,
        onDismiss = { showMembership = false },
    )
    if (showThemeManager) {
        // Material pads small controls to a 48dp touch target; the focus outline is drawn on
        // those padded bounds, so without this it is larger than the control it surrounds.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            ThemeManagerDialog(open = true, onDismiss = { showThemeManager = false })
        }
    }

    val colorOnline = PluviaTheme.colors.statusInstalled
    val colorAway = PluviaTheme.colors.statusAway
    val colorOffline = PluviaTheme.colors.statusOffline

    val getStatusColor: (EPersonaState) -> Color = { state ->
        when (state) {
            EPersonaState.Online -> colorOnline
            EPersonaState.Away -> colorAway
            EPersonaState.Invisible, EPersonaState.Offline -> colorOffline
            else -> colorOnline
        }
    }

    Box(modifier = modifier.fillMaxSize().focusOnNavigationKey(firstItemFocusRequester, enabled = isOpen)) {
        // Backdrop
        AnimatedVisibility(
            visible = isOpen,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(150)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.7f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        // Menu panel - slides from right
        AnimatedVisibility(
            visible = isOpen,
            enter = slideInHorizontally(
                initialOffsetX = { fullWidth -> fullWidth },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ),
            exit = slideOutHorizontally(
                targetOffsetX = { fullWidth -> fullWidth },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
            ),
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Surface(
                modifier = Modifier
                    .width(adaptivePanelWidth(380.dp))
                    .fillMaxHeight(),
                shape = RoundedCornerShape(topStart = PluviaTheme.radius(32.dp), bottomStart = PluviaTheme.radius(32.dp)),
                color = themedPanelColor(MaterialTheme.colorScheme.surface),
                tonalElevation = 8.dp,
                shadowElevation = 24.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .themePanelLayers()
                        .statusBarsPadding()
                        .padding(if (LocalConfiguration.current.screenHeightDp < SHORT_WINDOW_DP) 16.dp else 24.dp)
                        .trapFocusWhile { currentIsOpen },
                ) {
                    // Header with close button
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.system_menu_title),
                            style = MaterialTheme.typography.headlineSmall.copy(
                                fontWeight = FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        // Orientation button + close button
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Highlighted while the launcher rotates freely (auto state).
                            val isAutoOrientation = !LauncherOrientation.isConcrete(
                                LauncherOrientation.stored(),
                            )
                            RingIconButton(
                                onClick = {
                                    PluviaApp.events.emit(AndroidEvent.RotateLauncherOrientation)
                                },
                                modifier = Modifier
                                    .focusRequester(rotateFocusRequester)
                                    .focusProperties { down = profileFocusRequester },
                                colors = if (isAutoOrientation) {
                                    IconButtonDefaults.iconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                } else {
                                    IconButtonDefaults.iconButtonColors(
                                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.ScreenRotation,
                                    contentDescription = stringResource(R.string.toggle_orientation),
                                )
                            }
                            Box {
                                RingIconButton(onClick = onDismiss) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(R.string.options_panel_close),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                // The controller button that closes the menu.
                                if (shouldShowGamepadUI()) {
                                    GamepadButtonBadge(
                                        button = GamepadButton.B,
                                        modifier = Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(2.dp)
                                            .size(16.dp),
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(listScroll),
                    ) {
                    // Profile section
                    val profileInteractionSource = remember { MutableInteractionSource() }
                    val isProfileFocused by profileInteractionSource.collectIsFocusedAsState()
                    val profileFocus = themedRowFocus()

                    val member = showMembershipRow && Membership.isMember()
                    val paidTier = showMembershipRow && Membership.isPaidTier(AccountApi.account.value?.tier)
                    var cardWidthPx by remember { mutableIntStateOf(0) }
                    val cardWidth = with(LocalDensity.current) { cardWidthPx.toDp() }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { cardWidthPx = it.width }
                            // Focus on either row shows the whole card, not only that row.
                            .bringIntoViewRequester(cardIntoView)
                            .onFocusChanged { if (it.hasFocus) scope.launch { cardIntoView.bringIntoView() } }
                            .clip(PluviaTheme.shape(16.dp))
                            .then(profileCardLook(member)),
                    ) {
                        // The status menu opens under the profile row, not under the plan strip.
                        Box {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                // Inset like the plan strip, so the focus fill and ring stay inside the card.
                                .padding(4.dp)
                                .clip(PluviaTheme.shape(12.dp))
                                .then(
                                    if (profileFocus != null) {
                                        Modifier.themedFocusRow(profileFocus.copy(ring = null), isProfileFocused, PluviaTheme.shape(12.dp))
                                    } else {
                                        Modifier.background(
                                            if (isProfileFocused) {
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                                            } else {
                                                Color.Transparent
                                            },
                                        )
                                    },
                                )
                                .focusRing(profileInteractionSource, PluviaTheme.shape(12.dp), width = 2.dp)
                                .focusRequester(profileFocusRequester)
                                // On the path between the header buttons and the plan strip, or the first item without one.
                                .focusProperties {
                                    up = rotateFocusRequester
                                    down = if (showMembershipRow) membershipFocusRequester else firstItemFocusRequester
                                }
                                .selectable(
                                    selected = isProfileFocused,
                                    interactionSource = profileInteractionSource,
                                    indication = null,
                                    onClick = { if (!isOffline && SteamService.isLoggedIn) showStatusPicker = !showStatusPicker },
                                )
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            // Avatar
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .then(memberAvatarRing(member)),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (persona?.avatarHash?.isNotEmpty() == true) {
                                    SteamIconImage(
                                        size = 48.dp,
                                        image = { persona?.avatarHash?.getAvatarURL() },
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        modifier = Modifier.size(24.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }

                            // Name and status
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = persona?.name ?: stringResource(R.string.default_user_name),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = profileFocus.contentColor(isProfileFocused, MaterialTheme.colorScheme.onSurface),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (paidTier) PlanPill()
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .background(getStatusColor(selectedStatus), CircleShape),
                                    )
                                    Text(
                                        text = when (selectedStatus) {
                                            EPersonaState.Online -> stringResource(R.string.status_online)
                                            EPersonaState.Away -> stringResource(R.string.status_away)
                                            EPersonaState.Invisible -> stringResource(R.string.status_invisible)
                                            else -> selectedStatus.name
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = profileFocus.contentColor(isProfileFocused, MaterialTheme.colorScheme.onSurfaceVariant),
                                    )
                                }
                            }

                            // Dropdown indicator (only when online)
                            if (!isOffline && SteamService.isLoggedIn) {
                                Icon(
                                    imageVector = if (showStatusPicker) {
                                        Icons.Default.KeyboardArrowUp
                                    } else {
                                        Icons.Default.KeyboardArrowDown
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        // Status picker dropdown
                        MenuColorScope {
                        ThemedDropdownMenu(
                            expanded = showStatusPicker,
                            onDismissRequest = { showStatusPicker = false },
                            // As wide as the card, so it covers the plan strip whole.
                            modifier = Modifier
                                .width(if (cardWidthPx > 0) cardWidth else 280.dp)
                                .background(PluviaTheme.menuColor(MaterialTheme.colorScheme.surfaceContainerHigh)),
                        ) {
                            Column(
                                modifier = Modifier
                                    .padding(8.dp)
                                    .focusGroup(),
                            ) {
                                Text(
                                    text = stringResource(R.string.status),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                                )
                                listOf(
                                    Triple(EPersonaState.Online, stringResource(R.string.status_online), PluviaTheme.colors.statusInstalled),
                                    Triple(EPersonaState.Away, stringResource(R.string.status_away), PluviaTheme.colors.statusAway),
                                    Triple(EPersonaState.Invisible, stringResource(R.string.status_invisible), PluviaTheme.colors.statusOffline),
                                ).forEach { (state, label, color) ->
                                    StatusOption(
                                        text = label,
                                        statusColor = color,
                                        isSelected = selectedStatus == state,
                                        onClick = {
                                            selectedStatus = state
                                            showStatusPicker = false
                                            scope.launch {
                                                SteamService.setPersonaState(state)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                        }
                        }

                        if (showMembershipRow) {
                            HorizontalDivider(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            )
                            MembershipStrip(
                                onSeePlans = {
                                    trackMembershipPrompt("membership_prompt_clicked", "system_menu")
                                    Membership.plansRequested.value = true
                                    onDismiss()
                                },
                                onPlanDetails = { showMembership = true },
                                focusRequester = membershipFocusRequester,
                                modifier = Modifier.focusProperties {
                                    up = profileFocusRequester
                                    down = firstItemFocusRequester
                                },
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    // Menu items
                    Column(
                        modifier = Modifier.focusGroup(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SystemMenuItem(
                            text = stringResource(R.string.settings_text),
                            icon = Icons.Default.Settings,
                            onClick = {
                                onNavigateRoute(PluviaScreen.Settings.route)
                                onDismiss()
                            },
                            modifier = Modifier.focusProperties {
                                up = if (showMembershipRow) membershipFocusRequester else profileFocusRequester
                            },
                            focusRequester = firstItemFocusRequester,
                        )

                        SystemMenuItem(
                            text = stringResource(R.string.themes_title),
                            icon = Icons.Default.Palette,
                            onClick = {
                                showThemeManager = true
                                onDismiss()
                            },
                        )

                        SystemMenuItem(
                            text = stringResource(R.string.support_title),
                            icon = Icons.Default.SupportAgent,
                            onClick = {
                                onNavigateRoute(PluviaScreen.Support.route)
                                onDismiss()
                            },
                            badge = SupportReplyWatcher.unread.value.isNotEmpty(),
                        )

                        SystemMenuItem(
                            text = stringResource(R.string.app_downloads),
                            icon = Icons.Default.Download,
                            onClick = {
                                onDownloadsClick()
                                onDismiss()
                            },
                        )

                        SystemMenuItem(
                            text = stringResource(R.string.help_and_support),
                            icon = Icons.AutoMirrored.Filled.Help,
                            onClick = {
                                uriHandler.openUri("https://discord.gg/2hKv4VfZfE")
                            },
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        if (isOffline || !SteamService.isLoggedIn) {
                            val goOnlineLabelRes = if (!SteamService.isLoggedIn) {
                                R.string.steam_sign_in
                            } else {
                                R.string.steam_go_online
                            }
                            SystemMenuItem(
                                text = stringResource(goOnlineLabelRes),
                                icon = Icons.AutoMirrored.Filled.Login,
                                onClick = {
                                    onGoOnline()
                                    onDismiss()
                                },
                            )
                        } else {
                            SystemMenuItem(
                                text = stringResource(R.string.steam_go_offline),
                                icon = Icons.AutoMirrored.Filled.AirplaneTicket,
                                onClick = {
                                    onNavigateRoute(PluviaScreen.Home.route + "?offline=true") // TODO: test this
                                    onDismiss()
                                },
                            )

                            SystemMenuItem(
                                text = stringResource(R.string.steam_sign_out),
                                icon = Icons.AutoMirrored.Filled.Logout,
                                onClick = {
                                    onLogout()
                                    onDismiss()
                                },
                                isDestructive = true,
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                        )

                        Spacer(modifier = Modifier.height(12.dp))

                        // GOG
                        SystemMenuItem(
                            text = stringResource(
                                if (gogLoggedIn) R.string.gog_settings_logout_title
                                else R.string.gog_settings_login_title,
                            ),
                            icon = if (gogLoggedIn) {
                                Icons.AutoMirrored.Filled.Logout
                            } else {
                                Icons.AutoMirrored.Filled.Login
                            },
                            onClick = {
                                if (gogLoggedIn) onGogLogoutClick() else onGogLoginClick()
                                onDismiss()
                            },
                            isDestructive = gogLoggedIn,
                        )

                        // Epic
                        SystemMenuItem(
                            text = stringResource(
                                if (epicLoggedIn) R.string.epic_settings_logout_title
                                else R.string.epic_settings_login_title,
                            ),
                            icon = if (epicLoggedIn) {
                                Icons.AutoMirrored.Filled.Logout
                            } else {
                                Icons.AutoMirrored.Filled.Login
                            },
                            onClick = {
                                if (epicLoggedIn) onEpicLogoutClick() else onEpicLoginClick()
                                onDismiss()
                            },
                            isDestructive = epicLoggedIn,
                        )

                        // Amazon
                        SystemMenuItem(
                            text = stringResource(
                                if (amazonLoggedIn) R.string.amazon_settings_logout_title
                                else R.string.amazon_settings_login_title,
                            ),
                            icon = if (amazonLoggedIn) {
                                Icons.AutoMirrored.Filled.Logout
                            } else {
                                Icons.AutoMirrored.Filled.Login
                            },
                            onClick = {
                                if (amazonLoggedIn) onAmazonLogoutClick() else onAmazonLoginClick()
                                onDismiss()
                            },
                            isDestructive = amazonLoggedIn,
                        )

                        val storeGames by StoreGames.all.collectAsState()
                        for (store in StoreAdapters.all) {
                            val signedIn = remember(isOpen, storeGames) { store.isSignedIn(context) }
                            val offered = remember(isOpen, storeGames) {
                                StoreGames.availability(context, store.source) != StoreGames.Availability.UNAVAILABLE
                            }
                            if (signedIn || offered) SystemMenuItem(
                                text = stringResource(
                                    if (signedIn) R.string.store_sign_out_of else R.string.store_sign_in_to,
                                    store.displayName,
                                ),
                                icon = if (signedIn) Icons.AutoMirrored.Filled.Logout else Icons.AutoMirrored.Filled.Login,
                                onClick = {
                                    if (signedIn) {
                                        scope.launch { StoreGames.signOut(context, store.source) }
                                    } else {
                                        StoreGames.startSignIn(context, store.source)
                                    }
                                    onDismiss()
                                },
                                isDestructive = signedIn,
                            )
                        }
                    }

                    }
                }
            }
        }
    }

    // Request focus on first item when menu opens
    LaunchedEffect(isOpen) {
        if (isOpen) {
            try {
                // Open at the top, so the whole card shows above the focused first item.
                listScroll.scrollTo(0)
                firstItemFocusRequester.requestFocus()
            } catch (_: Exception) {
                // TODO: Focus request may fail if composition is not ready
            }
        }
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    device = "spec:width=1920px,height=1080px,dpi=440,orientation=landscape",
)
@Composable
private fun Preview_SystemMenu() {
    val context = LocalContext.current
    PrefManager.init(context)
    PluviaTheme {
        Surface(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Fake background content
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Game Library",
                        style = MaterialTheme.typography.headlineLarge,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                    )
                }

                SystemMenu(
                    isOpen = true,
                    onDismiss = { },
                    onNavigateRoute = { },
                    onLogout = { },
                    onGoOnline = { },
                    isOffline = false,
                    gogLoggedIn = false,
                    epicLoggedIn = false,
                    amazonLoggedIn = false,
                    onGogLoginClick = { },
                    onGogLogoutClick = { },
                    onEpicLoginClick = { },
                    onEpicLogoutClick = { },
                    onAmazonLoginClick = { },
                    onAmazonLogoutClick = { },
                )
            }
        }
    }
}
