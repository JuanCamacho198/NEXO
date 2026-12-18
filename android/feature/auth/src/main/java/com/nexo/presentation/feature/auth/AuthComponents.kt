package com.nexo.presentation.feature.auth

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.provider.Settings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.nexo.domain.auth.AuthUiState
import com.nexo.feature.auth.BuildConfig
import com.nexo.feature.auth.R
import com.nexo.ui.icons.NexoIcons
import com.nexo.ui.motion.rememberEntranceProgress
import com.nexo.ui.motion.staggeredEnter
import com.nexo.ui.tags.AuthTags
import com.nexo.ui.theme.NexoTheme
import kotlin.math.min

/**
 * Auth layout, one look in every theme: a light-sky canvas with the NEXO hero
 * centred in the free space, and the form flowing straight below it.
 *
 * The auth flow ignores the system light/dark setting on purpose. It is the
 * brand's first impression, so it always wears the brand palette (sky canvas,
 * navy ink, orange accent) through [AuthBrandTheme]; the in-app theme applies
 * from Home onwards.
 *
 * [AuthStage] centres the logo about a third of the way down and gives up that
 * air, then some of the logo's size, as the content grows; past that it scrolls.
 */
@Composable
fun AuthScreenScaffold(
    title: String,
    showBackArrow: Boolean,
    onNavigateBack: () -> Unit,
    subtitle: String? = null,
    opensTyping: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    AuthBrandTheme {
        val entrance = rememberEntranceProgress()
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val screenHeight = maxHeight
            AuthBackground(modifier = Modifier.matchParentSize())
            AuthStage(
                screenHeight = screenHeight,
                logoWidths = if (showBackArrow) CompactLogoWidths else LogoWidths,
                opensTyping = opensTyping,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(keyboardInsets())
                        .verticalScroll(rememberScrollState()),
                backButton = { if (showBackArrow) AuthTopBar(onNavigateBack = onNavigateBack) },
                logo = { AuthHero(modifier = if (showBackArrow) Modifier else Modifier.staggeredEnter(entrance, 0)) },
                title = {
                    Text(
                        text = title,
                        style = AuthText.Title,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.staggeredEnter(entrance, 1),
                    )
                },
                subtitle = {
                    if (subtitle != null) {
                        Text(
                            text = subtitle,
                            style = AuthText.Subtitle,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.staggeredEnter(entrance, 1),
                        )
                    }
                },
                content = {
                    Column(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .staggeredEnter(entrance, 1)
                                .padding(horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        content = content,
                    )
                },
            )
        }
    }
}

/**
 * The on-screen keyboard only. With a physical keyboard the system reports just
 * the navigation bar here, and padding for that would lift the page off the bottom.
 */
@Composable
private fun keyboardInsets(): WindowInsets {
    val ime = WindowInsets.ime
    val navigationBars = WindowInsets.navigationBars
    return remember(ime, navigationBars) {
        object : WindowInsets by ime {
            override fun getBottom(density: Density): Int = ime.getBottom(density).let { if (it > navigationBars.getBottom(density)) it else 0 }
        }
    }
}

/** Logo width in dp: the resting size, and how far it may shrink when the form needs the room. */
private val LogoWidths = 196f..249f
private val CompactLogoWidths = 132f..156f

/**
 * The brand palette for the auth flow, independent of the system theme.
 *
 * Starts from the light NEXO theme so typography, shapes and the light token
 * set carry over, then overrides the slots the auth screens read: orange as
 * `primary` (filled actions, focused fields) with navy ink on it, white fields
 * on the sky canvas. Status-bar icons are forced dark while it is shown, since
 * the canvas is light even when the system runs dark.
 */
@Composable
private fun AuthBrandTheme(content: @Composable () -> Unit) {
    LightStatusBarIcons()
    NexoTheme(darkTheme = false) {
        MaterialTheme(
            colorScheme =
                MaterialTheme.colorScheme.copy(
                    primary = AuthOrange,
                    onPrimary = Color.White,
                    background = AuthSkyTop,
                    onBackground = AuthInk,
                    surface = Color.White,
                    onSurface = AuthInk,
                    surfaceVariant = AuthSkyBottom,
                    onSurfaceVariant = AuthInkSecondary,
                    outline = AuthInk.copy(alpha = 0.14f),
                    outlineVariant = AuthInk.copy(alpha = 0.10f),
                ),
            typography = MaterialTheme.typography.withAuthFont(),
            shapes = MaterialTheme.shapes,
            content = content,
        )
    }
}

@Composable
private fun LightStatusBarIcons() {
    val view = LocalView.current
    if (view.isInEditMode) return
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller == null) return@DisposableEffect onDispose {}
        if (authScreensShown++ == 0) statusBarsBeforeAuth = controller.isAppearanceLightStatusBars
        controller.isAppearanceLightStatusBars = true
        onDispose { if (--authScreensShown == 0) controller.isAppearanceLightStatusBars = statusBarsBeforeAuth }
    }
}

// Two auth screens overlap during a transition; only the last one to leave may
// hand the status bar back, or the incoming screen ends up with white icons.
private var authScreensShown = 0
private var statusBarsBeforeAuth = false

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

@Composable
private fun AuthTopBar(onNavigateBack: () -> Unit) {
    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Box(
            modifier =
                Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable(onClick = onNavigateBack)
                    .testTag(AuthTags.BACK),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = NexoIcons.ArrowBack,
                contentDescription = stringResource(R.string.nav_back),
                tint = AuthInk,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** The still backdrop: curved library shelves fading into a warm glow. */
@Composable
private fun AuthBackground(modifier: Modifier = Modifier) {
    Image(
        painter = painterResource(R.drawable.auth_bg_bookshelves),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(AuthSkyTop),
    )
}

/**
 * Whether the system plays animations. Off (animator duration scale 0) is how
 * users ask for less motion, so looping decoration holds still.
 */
@Composable
internal fun rememberSystemAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f
    }
}

/**
 * The hero: the crisp NEXO lockup floating gently in the glowing space between
 * the library shelves. Holds still when system animations are disabled.
 */
@Composable
private fun AuthHero(modifier: Modifier = Modifier) {
    val animate = rememberSystemAnimationsEnabled()
    val float by rememberInfiniteTransition(label = "authHero").animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = remember { infiniteRepeatable(tween(HeroFloatMs, easing = FastOutSlowInEasing), RepeatMode.Reverse, sharedClockOffset(2 * HeroFloatMs)) },
        label = "heroFloat",
    )
    AuthLogo(modifier = modifier.graphicsLayer { translationY = if (animate) float * HeroFloatDistance.dp.toPx() else 0f })
}

private const val HeroFloatMs = 3600

/** NEXO lockup: orange mark, navy wordmark (the export made for light canvases). */
@Composable
fun AuthLogo(
    modifier: Modifier = Modifier,
    width: Dp = 200.dp,
) {
    val vector = NexoBrandLockup.Light
    Icon(
        imageVector = vector,
        contentDescription = stringResource(R.string.app_name),
        modifier =
            modifier
                .width(width)
                .aspectRatio(vector.viewportWidth / vector.viewportHeight),
        tint = Color.Unspecified,
    )
}

/**
 * Warm cream canvas fallback matching the illustrated library backdrop.
 */
internal val AuthSkyTop = Color(0xFFFFF6EE)
internal val AuthSkyMid = Color(0xFFFFF9F4)
internal val AuthSkyBottom = Color(0xFFFFFBF8)

/** Navy ink: the wordmark colour of the light lockup, so text and logo match. */
internal val AuthInk = Color(0xFF0D1D3B)
internal val AuthInkSecondary = Color(0xFF4A5B7A)

/** Brand orange for primary filled auth actions (white ink on top). */
internal val AuthOrange = Color(0xFFEA5E08)

/**
 * Deeper orange for text links: clears 4.5:1 contrast on the warm cream canvas.
 */
internal val AuthLinkOrange = Color(0xFFC94F08)

internal val AuthPillShape = CircleShape

@Composable
fun AuthOrDivider(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Text(
            text = text,
            style = AuthText.Divider,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.outlineVariant,
        )
    }
}

@Composable
fun AuthErrorText(uiState: AuthUiState) {
    uiState.errorMessage?.let { error ->
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text =
                authFailureMessageTemplateRes(uiState.failureKind)
                    ?.let { messageTemplateRes -> stringResource(messageTemplateRes, error) }
                    ?: error,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(AuthTags.ERROR),
        )
    }
}

@Composable
fun AuthFooterLink(
    prefix: String,
    link: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = prefix,
            style = AuthText.Footer,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onClick, shape = RoundedCornerShape(8.dp), contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(
                text = link,
                style = AuthText.Footer,
                fontWeight = FontWeight.SemiBold,
                color = AuthLinkOrange,
            )
        }
    }
}

@Composable
fun AuthConfigError(uiState: com.nexo.domain.auth.AuthUiState) {
    if (!uiState.isConfigured) {
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = stringResource(R.string.auth_config_error_google_unavailable),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
    } else {
        Spacer(modifier = Modifier.height(33.dp))
    }
}

/**
 * Debug-only shortcut into a local session. Kept small and quiet: it is a
 * developer escape hatch, and at full size it read as a third sign-in option.
 */
@Composable
fun AuthDevBypass(onContinueLocal: () -> Unit) {
    if (BuildConfig.DEBUG) {
        Spacer(modifier = Modifier.height(8.dp))
        TextButton(
            onClick = onContinueLocal,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
            modifier = Modifier.testTag(AuthTags.DEV_BYPASS),
        ) {
            Icon(
                imageVector = NexoIcons.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = stringResource(R.string.auth_continue_local_dev),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * "By continuing, you agree to the Terms and the Privacy Policy", with both
 * labels linking to the public pages on the NEXO site: the same policy the
 * Google consent screen points at.
 *
 * The sentence is one format string with the labels as arguments, so each
 * language keeps its own word order; the links are attached by locating the
 * label text inside the formatted sentence.
 */
@Composable
fun AuthLegalNotice(modifier: Modifier = Modifier) {
    val terms = stringResource(R.string.auth_legal_terms)
    val privacy = stringResource(R.string.auth_legal_privacy)
    val sentence = stringResource(R.string.auth_legal_notice, terms, privacy)
    val termsUrl = stringResource(R.string.auth_legal_terms_url)
    val privacyUrl = stringResource(R.string.auth_legal_privacy_url)
    val linkStyles = TextLinkStyles(style = SpanStyle(color = AuthLinkOrange, fontWeight = FontWeight.Medium))
    val text =
        buildAnnotatedString {
            append(sentence)
            listOf(terms to termsUrl, privacy to privacyUrl).forEach { (label, url) ->
                val start = sentence.indexOf(label)
                if (start >= 0) addLink(LinkAnnotation.Url(url, linkStyles), start, start + label.length)
            }
        }
    var textLayout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        style = AuthText.Legal,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        onTextLayout = { textLayout = it },
        modifier = modifier.fillMaxWidth().drawBehind { textLayout?.let { drawLegalHairlines(it) } },
    )
}

private val LegalHairlineLength = 11.dp
private val LegalHairlineGap = 6.dp

private fun DrawScope.drawLegalHairlines(textLayout: TextLayoutResult) {
    if (textLayout.lineCount != 1) return
    val length = min(LegalHairlineLength.toPx(), textLayout.getLineLeft(0) - LegalHairlineGap.toPx())
    if (length < LegalHairlineLength.toPx() / 2) return
    listOf(0f, size.width - length).forEach { x ->
        drawLine(AuthInk.copy(alpha = 0.1f), Offset(x, size.height / 2), Offset(x + length, size.height / 2), 1.dp.toPx())
    }
}
