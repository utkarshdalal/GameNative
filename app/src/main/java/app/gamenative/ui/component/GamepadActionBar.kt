package app.gamenative.ui.component

import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.gamenative.PrefManager
import app.gamenative.R
import app.gamenative.ui.icons.InputIcons
import app.gamenative.ui.theme.PluviaTheme
import app.gamenative.ui.theme.scaleAlpha
import app.gamenative.ui.util.shouldShowGamepadUI

// Icons from https://kenney.nl/assets/input-prompts (CC0 License)
enum class GamepadButton(@field:DrawableRes val iconRes: Int) {
    A(InputIcons.Xbox.buttonColorA),
    B(InputIcons.Xbox.buttonColorB),
    X(InputIcons.Xbox.buttonColorX),
    Y(InputIcons.Xbox.buttonColorY),
    LB(InputIcons.Xbox.lb),
    RB(InputIcons.Xbox.rb),
    LT(InputIcons.Xbox.lt),
    RT(InputIcons.Xbox.rt),
    START(InputIcons.Xbox.start),
    SELECT(InputIcons.Xbox.select),
    DPAD(InputIcons.Xbox.dpad),
    DPAD_UP(InputIcons.Xbox.dpadUp),
    DPAD_DOWN(InputIcons.Xbox.dpadDown),
    DPAD_LEFT(InputIcons.Xbox.dpadLeft),
    DPAD_RIGHT(InputIcons.Xbox.dpadRight),
}

data class GamepadAction(
    val button: GamepadButton,
    @get:StringRes val labelResId: Int,
    val onClick: (() -> Unit)? = null,
)

/** A controller button's glyph alone, to mark the control that the button presses. */
@Composable
fun GamepadButtonBadge(button: GamepadButton, modifier: Modifier = Modifier) {
    val shown = if (PrefManager.swapFaceButtons) {
        when (button) {
            GamepadButton.A -> GamepadButton.B
            GamepadButton.B -> GamepadButton.A
            GamepadButton.X -> GamepadButton.Y
            GamepadButton.Y -> GamepadButton.X
            else -> button
        }
    } else {
        button
    }
    Image(painter = painterResource(shown.iconRes), contentDescription = null, modifier = modifier)
}

@Composable
private fun GamepadButtonHint(
    action: GamepadAction,
    swapFaceButtons: Boolean,
    labelColor: Color,
    modifier: Modifier = Modifier,
    iconSize: Dp = 28.dp,
) {
    val clickableModifier = if (action.onClick != null) {
        modifier.clickable(onClick = action.onClick)
    } else {
        modifier
    }

    val label = stringResource(action.labelResId)
    val iconRes = if (swapFaceButtons) {
        when (action.button) {
            GamepadButton.A -> GamepadButton.B.iconRes
            GamepadButton.B -> GamepadButton.A.iconRes
            GamepadButton.X -> GamepadButton.Y.iconRes
            GamepadButton.Y -> GamepadButton.X.iconRes
            else -> action.button.iconRes
        }
    } else {
        action.button.iconRes
    }

    Row(
        modifier = clickableModifier.padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Image(
            painter = painterResource(iconRes),
            contentDescription = label,
            modifier = Modifier.size(iconSize),
            colorFilter = if (PluviaTheme.footerGlyphInvert) InvertGlyphFilter else null,
        )

        Text(
            text = PluviaTheme.footerText(label),
            color = labelColor,
            style = PluviaTheme.footerTextStyle(MaterialTheme.typography.labelMedium),
            fontWeight = FontWeight.Medium,
        )
    }
}

/** CSS `filter: invert(1)`: each RGB channel flipped, alpha kept. */
private val InvertGlyphFilter = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

@Composable
fun GamepadActionBar(
    actions: List<GamepadAction>,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
) {
    val showGamepadUI = shouldShowGamepadUI()
    val swapFaceButtons = PrefManager.swapFaceButtons

    AnimatedVisibility(
        visible = visible && actions.isNotEmpty() && showGamepadUI && !PluviaTheme.hideFooterHints,
        enter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMedium,
            ),
        ) + fadeIn(),
        exit = slideOutVertically(
            targetOffsetY = { it },
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioNoBouncy,
                stiffness = Spring.StiffnessHigh,
            ),
        ) + fadeOut(),
        modifier = modifier,
    ) {
        val footer = themedFooterOrNull()
        if (footer != null) {
            val height = FOOTER_HEIGHT * footer.heightScale
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .themedBar(footer, contentBelow = false, blurState = LocalBarBlur.current)
                    .navigationBarsPadding()
                    .height(height)
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions.forEach { action ->
                    GamepadButtonHint(
                        action = action,
                        swapFaceButtons = swapFaceButtons,
                        labelColor = footer.contentColor,
                        iconSize = (height - 12.dp).coerceIn(16.dp, 28.dp),
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                PluviaTheme.colors.bar.scaleAlpha(0.95f),
                            ),
                        ),
                    ),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .navigationBarsPadding(),
                    shape = PluviaTheme.shape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.3f),
                    tonalElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        actions.forEach { action ->
                            GamepadButtonHint(
                                action = action,
                                swapFaceButtons = swapFaceButtons,
                                labelColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                            )
                        }
                    }
                }
            }
        }
    }
}

private val FOOTER_HEIGHT = 52.dp

object LibraryActions {
    val select = GamepadAction(GamepadButton.A, R.string.action_select)
    val back = GamepadAction(GamepadButton.B, R.string.back)
    val options = GamepadAction(GamepadButton.START, R.string.options)
    val search = GamepadAction(GamepadButton.Y, R.string.search)
    val addGame = GamepadAction(GamepadButton.X, R.string.action_add_game)
    val refresh = GamepadAction(GamepadButton.RB, R.string.action_refresh)
    val play = GamepadAction(GamepadButton.A, R.string.run_app)
    val details = GamepadAction(GamepadButton.X, R.string.action_details)
}

@Preview(uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL)
@Preview(
    uiMode = Configuration.UI_MODE_NIGHT_YES or Configuration.UI_MODE_TYPE_NORMAL,
    device = "spec:width=1920px,height=1080px,dpi=440,orientation=landscape",
)
@Composable
private fun Preview_GamepadActionBar() {
    val context = LocalContext.current
    PrefManager.init(context)
    PluviaTheme {
        Surface(modifier = Modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(200.dp),
            ) {
                GamepadActionBar(
                    actions = listOf(
                        LibraryActions.select,
                        LibraryActions.options,
                        LibraryActions.search,
                        LibraryActions.addGame,
                    ),
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
        }
    }
}
