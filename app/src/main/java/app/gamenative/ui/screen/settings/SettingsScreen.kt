package app.gamenative.ui.screen.settings

import android.content.res.Configuration
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.enums.AppTheme
import app.gamenative.ui.component.FocusOnOpen
import app.gamenative.ui.component.focusOnNavigationKey
import app.gamenative.ui.component.barBlurSource
import app.gamenative.ui.component.focusRing
import app.gamenative.ui.component.rememberBarBlurState
import app.gamenative.ui.component.requestFocusAfterLayout
import app.gamenative.ui.component.themedBar
import app.gamenative.ui.component.themedHeaderOrNull
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.ThemeBackdrop
import app.gamenative.ui.theme.scaleAlpha
import com.materialkolor.PaletteStyle

/**
 * The seven sections of the settings screen, in display order. Each section is its own submenu;
 * the controller switches between them with the d-pad or the shoulder buttons.
 */
enum class SettingsTab(
    val titleRes: Int,
    val icon: ImageVector,
) {
    EMULATION(R.string.settings_emulation_title, Icons.Default.Gamepad),
    GAME_NATIVE_ACCOUNT(R.string.gamenative_account_title, Icons.Default.AccountCircle),
    ACCOUNTS(R.string.settings_accounts_title, Icons.Default.ManageAccounts),
    PERFORMANCE(R.string.settings_performance_title, Icons.Default.Speed),
    INTERFACE(R.string.settings_interface_title, Icons.Default.Palette),
    INFO(R.string.settings_info_title, Icons.Default.Info),
    DEBUG(R.string.settings_debug_title, Icons.Default.BugReport);

    @Composable
    fun tint(): Color = when (this) {
        EMULATION, ACCOUNTS -> PluviaTheme.colors.accentCyan
        GAME_NATIVE_ACCOUNT, INTERFACE -> PluviaTheme.colors.accentPurple
        PERFORMANCE, DEBUG -> PluviaTheme.colors.accentWarning
        INFO -> PluviaTheme.colors.accentSuccess
    }
}

@Composable
fun SettingsScreen(
    appTheme: AppTheme,
    paletteStyle: PaletteStyle,
    onAppTheme: (AppTheme) -> Unit,
    onPaletteStyle: (PaletteStyle) -> Unit,
    onBack: () -> Unit,
) {
    SettingsScreenContent(
        appTheme = appTheme,
        paletteStyle = paletteStyle,
        onAppTheme = onAppTheme,
        onPaletteStyle = onPaletteStyle,
        onBack = onBack,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingsScreenContent(
    appTheme: AppTheme,
    paletteStyle: PaletteStyle,
    onAppTheme: (AppTheme) -> Unit,
    onPaletteStyle: (PaletteStyle) -> Unit,
    onBack: () -> Unit,
) {
    val hasBackdrop = PluviaTheme.hasBackdrop
    val rowsFocus = remember { FocusRequester() }
    val backFocus = remember { FocusRequester() }
    FocusOnOpen(rowsFocus, fallback = backFocus)
    val barBlur = if (hasBackdrop) rememberBarBlurState(footer = false) else null

    // selected section; per-section scroll positions survive tab switches
    var selectedTab by remember { mutableStateOf(SettingsTab.EMULATION) }
    val emulationScroll = rememberScrollState()
    val gameNativeScroll = rememberScrollState()
    val accountsScroll = rememberScrollState()
    val performanceScroll = rememberScrollState()
    val interfaceScroll = rememberScrollState()
    val infoScroll = rememberScrollState()
    val debugScroll = rememberScrollState()
    val scrollState = when (selectedTab) {
        SettingsTab.EMULATION -> emulationScroll
        SettingsTab.GAME_NATIVE_ACCOUNT -> gameNativeScroll
        SettingsTab.ACCOUNTS -> accountsScroll
        SettingsTab.PERFORMANCE -> performanceScroll
        SettingsTab.INTERFACE -> interfaceScroll
        SettingsTab.INFO -> infoScroll
        SettingsTab.DEBUG -> debugScroll
    }

    fun selectAdjacentTab(delta: Int) {
        selectedTab = SettingsTab.entries[
            (selectedTab.ordinal + delta + SettingsTab.entries.size) % SettingsTab.entries.size
        ]
    }

    LaunchedEffect(selectedTab) {
        // the previously focused row has left composition; bring controller focus back to the section
        rowsFocus.requestFocusAfterLayout()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusOnNavigationKey(rowsFocus, fallback = backFocus)
            // switch sections with the d-pad or the shoulder buttons
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft, Key.ButtonL1 -> {
                        selectAdjacentTab(-1)
                        true
                    }
                    Key.DirectionRight, Key.ButtonR1 -> {
                        selectAdjacentTab(1)
                        true
                    }
                    else -> false
                }
            }
            .then(
                if (hasBackdrop) {
                    Modifier
                } else {
                    Modifier.background(
                        Brush.verticalGradient(
                            colors = listOf(
                                PluviaTheme.colors.surfacePanel,
                                MaterialTheme.colorScheme.background,
                                MaterialTheme.colorScheme.background,
                            ),
                        ),
                    )
                },
            ),
    ) {
        ThemeBackdrop(modifier = Modifier.barBlurSource(barBlur))
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .displayCutoutPadding(),
        ) {
            SettingsHeader(
                onBack = onBack,
                backFocus = backFocus,
                modifier = Modifier
                    .then(
                        themedHeaderOrNull()?.let { Modifier.themedBar(it, contentBelow = true, blurState = barBlur) }
                            ?: Modifier,
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
            )

            SettingsTabRail(
                selectedTab = selectedTab,
                onTabSelected = { selectedTab = it },
                modifier = Modifier.padding(horizontal = 16.dp),
            )

            // Scrollable content: the selected section only
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(rowsFocus)
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Spacer(modifier = Modifier.height(8.dp))

                when (selectedTab) {
                    SettingsTab.EMULATION ->
                        SettingsSection(
                            title = stringResource(R.string.settings_emulation_title),
                            icon = Icons.Default.Gamepad,
                            iconTint = PluviaTheme.colors.accentCyan,
                        ) {
                            SettingsGroupEmulation()
                        }

                    SettingsTab.GAME_NATIVE_ACCOUNT ->
                        SettingsSection(
                            title = stringResource(R.string.gamenative_account_title),
                            icon = Icons.Default.AccountCircle,
                            iconTint = PluviaTheme.colors.accentPurple,
                        ) {
                            SettingsGroupGameNativeAccount()
                        }

                    SettingsTab.ACCOUNTS ->
                        SettingsSection(
                            title = stringResource(R.string.settings_accounts_title),
                            icon = Icons.Default.ManageAccounts,
                            iconTint = PluviaTheme.colors.accentCyan,
                        ) {
                            SettingsGroupAccounts()
                        }

                    SettingsTab.PERFORMANCE ->
                        SettingsSection(
                            title = stringResource(R.string.settings_performance_title),
                            icon = Icons.Default.Speed,
                            iconTint = PluviaTheme.colors.accentWarning,
                        ) {
                            SettingsGroupPerformance()
                        }

                    SettingsTab.INTERFACE ->
                        SettingsSection(
                            title = stringResource(R.string.settings_interface_title),
                            icon = Icons.Default.Palette,
                            iconTint = PluviaTheme.colors.accentPurple,
                        ) {
                            SettingsGroupInterface(
                                appTheme = appTheme,
                                paletteStyle = paletteStyle,
                                onAppTheme = onAppTheme,
                                onPaletteStyle = onPaletteStyle,
                            )
                        }

                    SettingsTab.INFO ->
                        SettingsSection(
                            title = stringResource(R.string.settings_info_title),
                            icon = Icons.Default.Info,
                            iconTint = PluviaTheme.colors.accentSuccess,
                        ) {
                            SettingsGroupInfo()
                        }

                    SettingsTab.DEBUG ->
                        SettingsSection(
                            title = stringResource(R.string.settings_debug_title),
                            icon = Icons.Default.BugReport,
                            iconTint = PluviaTheme.colors.accentWarning,
                        ) {
                            SettingsGroupDebug()
                        }
                }

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}

/**
 * The section selector strip. The chips are tap-only: controller users switch sections with the
 * d-pad or the shoulder buttons, which the screen binds globally, so the strip stays out of the
 * d-pad focus flow.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SettingsTabRail(
    selectedTab: SettingsTab,
    onTabSelected: (SettingsTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PluviaTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingsTab.entries.forEach { tab ->
            val selected = tab == selectedTab
            val tint = tab.tint()
            Row(
                modifier = Modifier
                    .pointerInput(tab) { detectTapGestures { onTabSelected(tab) } }
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) tint.copy(alpha = 0.16f) else colors.surfaceElevated)
                    .border(
                        width = if (selected) 1.5.dp else 0.dp,
                        color = if (selected) tint.copy(alpha = 0.7f) else colors.borderDefault.copy(alpha = 0.3f),
                        shape = RoundedCornerShape(14.dp),
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(tab.titleRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) tint else colors.textMuted,
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_sections_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted.copy(alpha = 0.7f),
            modifier = Modifier.padding(start = 8.dp),
        )
    }
}

@Composable
private fun SettingsHeader(
    onBack: () -> Unit,
    backFocus: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BackButton(onClick = onBack, modifier = Modifier.focusRequester(backFocus))

        // Title
        Column {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.5.sp,
                ),
                color = themedHeaderOrNull()?.contentColor ?: MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.settings_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = PluviaTheme.colors.textMuted,
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        // Settings icon decoration
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            PluviaTheme.colors.accentCyan.copy(alpha = 0.2f),
                            Color.Transparent,
                        ),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = null,
                tint = PluviaTheme.colors.accentCyan.copy(alpha = 0.6f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun BackButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    // the ring marks focus; a theme focus color also tints the fill and icon
    val focusColor = if (PluviaTheme.spec.focus != null) PluviaTheme.colors.focus else null

    val scale by animateFloatAsState(
        targetValue = if (isFocused) 1.1f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "backButtonScale",
    )

    Box(
        modifier = modifier
            .scale(scale)
            .size(44.dp)
            .clip(CircleShape)
            .background(
                if (isFocused && focusColor != null) {
                    focusColor.copy(alpha = 0.2f)
                } else {
                    PluviaTheme.colors.surfaceElevated
                },
            )
            .then(
                if (isFocused) {
                    Modifier
                } else {
                    Modifier.border(
                        1.dp,
                        PluviaTheme.colors.borderDefault.copy(alpha = 0.3f),
                        CircleShape,
                    )
                },
            )
            .focusRing(interactionSource, CircleShape, width = 2.dp)
            .selectable(
                selected = isFocused,
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
            contentDescription = stringResource(R.string.back),
            tint = if (isFocused && focusColor != null) focusColor else themedHeaderOrNull()?.contentColor?.scaleAlpha(0.8f) ?: Color.White.copy(alpha = 0.8f),
            modifier = Modifier.size(24.dp),
        )
    }
}

@Composable
private fun SettingsSection(
    title: String,
    icon: ImageVector,
    iconTint: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = PluviaTheme.colors.surfaceElevated,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(top = 16.dp, bottom = 8.dp),
        ) {
            // Section header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Icon with glow background
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(iconTint.copy(alpha = 0.15f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(20.dp),
                    )
                }

                Text(
                    text = PluviaTheme.headingText(title),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = PluviaTheme.headingWeight(FontWeight.SemiBold),
                        letterSpacing = 0.3.sp,
                    ),
                    color = PluviaTheme.headingColor(Color.White),
                )
            }

            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                color = PluviaTheme.colors.borderDefault.copy(alpha = 0.2f),
            )

            // Section content
            content()
        }
    }
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    device = "spec:width=1920px,height=1080px,dpi=440,orientation=landscape",
)
@Composable
private fun Preview_SettingsScreen() {
    val isPreview = LocalInspectionMode.current
    if (!isPreview) {
        val context = LocalContext.current
        PrefManager.init(context)
    }
    PluviaTheme {
        SettingsScreenContent(
            appTheme = AppTheme.DAY,
            paletteStyle = PaletteStyle.TonalSpot,
            onAppTheme = { },
            onPaletteStyle = { },
            onBack = { },
        )
    }
}
