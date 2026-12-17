package com.securechat.app.ui.components

import android.animation.ValueAnimator
import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec
import com.airbnb.lottie.compose.LottieConstants
import com.airbnb.lottie.compose.rememberLottieComposition
import com.securechat.app.R
import com.securechat.app.data.model.MessageReaction
import com.securechat.app.ui.theme.SecureChatTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.BreakIterator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

enum class EmojiFeeling {
    LOVE,
    LAUGH,
    WOW,
    ANGRY,
    SAD,
    APPROVE,
    DISAPPROVE,
    DEFAULT
}

internal fun isSingleEmojiText(raw: String): Boolean {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return false

    val boundary = BreakIterator.getCharacterInstance()
    boundary.setText(trimmed)
    val firstStart = boundary.first()
    val firstEnd = boundary.next()
    if (firstEnd == BreakIterator.DONE || boundary.next() != BreakIterator.DONE) {
        return false
    }
    if (firstStart != 0 || firstEnd != trimmed.length) return false

    var i = 0
    while (i < trimmed.length) {
        val cp = trimmed.codePointAt(i)
        if (isEmojiCodePoint(cp)) return true
        i += Character.charCount(cp)
    }
    return false
}

internal fun notoEmojiCodepointHex(emoji: String): String {
    val clean = emoji.trim()
    if (clean.isEmpty()) return ""
    val codepoints = mutableListOf<String>()
    var i = 0
    while (i < clean.length) {
        val cp = clean.codePointAt(i)
        if (cp != 0xFE0F) {
            codepoints.add(cp.toString(16).lowercase())
        }
        i += Character.charCount(cp)
    }
    return codepoints.joinToString("_")
}

internal fun notoEmojiLottieUrl(emoji: String): String? {
    val hex = notoEmojiCodepointHex(emoji)
    if (hex.isBlank()) return null
    return "https://fonts.gstatic.com/s/e/notoemoji/latest/$hex/lottie.json"
}

@Composable
fun rememberPrefersReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        val animatorsOff = !ValueAnimator.areAnimatorsEnabled()
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        animatorsOff || scale == 0f
    }
}

private fun isEmojiCodePoint(cp: Int): Boolean =
    cp in 0x1F300..0x1FAFF ||
        cp in 0x2600..0x27BF ||
        cp in 0x1F1E6..0x1F1FF ||
        Character.getType(cp) == Character.OTHER_SYMBOL.toInt()

private val LOVE_EMOJIS = setOf(
    "❤️", "❤", "🩷", "🧡", "💛", "💚", "💙", "💜", "🖤", "🤍", "🤎",
    "💕", "💞", "💓", "💗", "💖", "💘", "💝", "😍", "🥰", "😘", "😗", "😙", "😚", "😻", "🤗", "🥹"
)
private val LAUGH_EMOJIS = setOf(
    "😂", "🤣", "😆", "😁", "😄", "😃", "😀", "🥳", "😹", "😜", "🤪", "😝", "😛", "😺", "😸"
)
private val WOW_EMOJIS = setOf(
    "😮", "🤯", "🤩", "😲", "😯", "😱", "😳", "🙀", "✨", "🔥", "⚡", "💥"
)
private val ANGRY_EMOJIS = setOf(
    "😠", "😡", "🤬", "😤", "👿", "😈", "💢", "😾"
)
private val SAD_EMOJIS = setOf(
    "😢", "😭", "🥺", "😞", "😔", "😟", "😕", "🙁", "☹️", "😿", "💔"
)
private val APPROVE_EMOJIS = setOf(
    "👍", "👏", "🙌", "👌", "✌️", "🤞", "🎉", "🎊"
)
private val DISAPPROVE_EMOJIS = setOf(
    "👎", "😒", "🙄", "🤦"
)

internal fun emojiFeelingFor(rawEmoji: String): EmojiFeeling {
    val clean = rawEmoji.trim().replace("\uFE0F", "")
    return when {
        LOVE_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.LOVE
        LAUGH_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.LAUGH
        WOW_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.WOW
        ANGRY_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.ANGRY
        SAD_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.SAD
        APPROVE_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.APPROVE
        DISAPPROVE_EMOJIS.any { it.replace("\uFE0F", "") == clean } -> EmojiFeeling.DISAPPROVE
        else -> EmojiFeeling.DEFAULT
    }
}

private data class MotionTransform(
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    val txPx: Float = 0f,
    val tyPx: Float = 0f
)

private fun computeTelegramIdleMotion(
    feeling: EmojiFeeling,
    phaseRad: Float,
    intensity: Float
): MotionTransform {
    val wave = sin(phaseRad.toDouble()).toFloat()
    val halfWave = (wave + 1f) * 0.5f
    return when (feeling) {
        EmojiFeeling.LOVE -> {
            val lub = maxOf(0f, sin(phaseRad.toDouble()).toFloat())
            val dub = maxOf(0f, sin((phaseRad * 2f - 0.55f).toDouble()).toFloat()) * 0.65f
            val beat = maxOf(lub, dub)
            MotionTransform(
                scale = 1f + beat * 0.14f * intensity,
                rotationDeg = sin((phaseRad * 0.5f).toDouble()).toFloat() * 3.5f * intensity,
                tyPx = -beat * 2.5f * intensity
            )
        }
        EmojiFeeling.LAUGH -> {
            val hop = abs(sin((phaseRad * 1.5f).toDouble()).toFloat())
            MotionTransform(
                scale = 1f + hop * 0.10f * intensity,
                rotationDeg = sin((phaseRad * 2f).toDouble()).toFloat() * 8f * intensity,
                tyPx = -hop * 5.5f * intensity
            )
        }
        EmojiFeeling.WOW -> {
            MotionTransform(
                scale = 1f + halfWave * 0.14f * intensity,
                rotationDeg = wave * 4f * intensity,
                tyPx = -halfWave * 3f * intensity
            )
        }
        EmojiFeeling.ANGRY -> {
            val tremor = sin((phaseRad * 4f).toDouble()).toFloat()
            MotionTransform(
                scale = 1f + halfWave * 0.11f * intensity,
                rotationDeg = tremor * 5f * intensity,
                txPx = tremor * 3.2f * intensity
            )
        }
        EmojiFeeling.SAD -> {
            val sob = abs(sin((phaseRad * 2f).toDouble()).toFloat())
            MotionTransform(
                scale = 1f - halfWave * 0.04f * intensity,
                rotationDeg = -halfWave * 4.5f * intensity,
                tyPx = sob * 3.5f * intensity
            )
        }
        EmojiFeeling.APPROVE -> {
            val nod = maxOf(0f, wave)
            MotionTransform(
                scale = 1f + nod * 0.12f * intensity,
                rotationDeg = -nod * 9f * intensity,
                tyPx = -nod * 4.5f * intensity
            )
        }
        EmojiFeeling.DISAPPROVE -> {
            val dip = maxOf(0f, wave)
            MotionTransform(
                scale = 1f - dip * 0.05f * intensity,
                rotationDeg = dip * 8f * intensity,
                tyPx = dip * 4.5f * intensity
            )
        }
        EmojiFeeling.DEFAULT -> {
            MotionTransform(
                scale = 1f + halfWave * 0.08f * intensity,
                rotationDeg = wave * 3f * intensity,
                tyPx = -halfWave * 2.5f * intensity
            )
        }
    }
}

private fun computeTelegramBurstMotion(feeling: EmojiFeeling, t: Float): MotionTransform {
    val envelope = sin((t * PI).toDouble()).toFloat()
    val angle = (t * 2f * PI).toFloat()
    return when (feeling) {
        EmojiFeeling.LOVE -> {
            val pulse = abs(sin((t * 2.2f * PI).toDouble()).toFloat())
            MotionTransform(
                scale = 1f + (0.28f * pulse + 0.10f) * envelope,
                rotationDeg = sin(angle.toDouble()).toFloat() * 7f * envelope,
                tyPx = -12f * envelope
            )
        }
        EmojiFeeling.LAUGH -> {
            val chuckle = sin((t * 4f * PI).toDouble()).toFloat()
            MotionTransform(
                scale = 1f + 0.24f * envelope,
                rotationDeg = chuckle * 14f * envelope,
                tyPx = -abs(chuckle) * 11f * envelope
            )
        }
        EmojiFeeling.WOW -> {
            MotionTransform(
                scale = 1f + 0.34f * envelope,
                rotationDeg = sin((t * 2f * PI).toDouble()).toFloat() * 8f * envelope,
                tyPx = -10f * envelope
            )
        }
        EmojiFeeling.ANGRY -> {
            val shake = sin((t * 7f * PI).toDouble()).toFloat()
            MotionTransform(
                scale = 1f + 0.22f * envelope,
                rotationDeg = shake * 10f * envelope,
                txPx = shake * 9f * envelope
            )
        }
        EmojiFeeling.SAD -> {
            // Sob tremble followed by grieving droop as tears fall
            val tremble = sin((t * 5f * PI).toDouble()).toFloat() * 2.5f * envelope
            MotionTransform(
                scale = 1f - 0.07f * envelope,
                rotationDeg = -9f * envelope,
                txPx = tremble,
                tyPx = 8f * envelope
            )
        }
        EmojiFeeling.APPROVE -> {
            MotionTransform(
                scale = 1f + 0.28f * envelope,
                rotationDeg = -16f * sin((t * PI).toDouble()).toFloat(),
                tyPx = -12f * envelope
            )
        }
        EmojiFeeling.DISAPPROVE -> {
            MotionTransform(
                scale = 1f + 0.12f * envelope,
                rotationDeg = 14f * envelope,
                tyPx = 8f * envelope
            )
        }
        EmojiFeeling.DEFAULT -> {
            MotionTransform(
                scale = 1f + 0.24f * envelope,
                rotationDeg = sin(angle.toDouble()).toFloat() * 8f * envelope,
                tyPx = -8f * envelope
            )
        }
    }
}

private fun DrawScope.drawTeardrop(
    tipCenter: Offset,
    dropRadius: Float,
    color: Color
) {
    val path = Path().apply {
        moveTo(tipCenter.x, tipCenter.y - dropRadius * 1.45f)
        cubicTo(
            tipCenter.x + dropRadius * 1.15f, tipCenter.y - dropRadius * 0.2f,
            tipCenter.x + dropRadius * 0.95f, tipCenter.y + dropRadius * 1.1f,
            tipCenter.x, tipCenter.y + dropRadius * 1.15f
        )
        cubicTo(
            tipCenter.x - dropRadius * 0.95f, tipCenter.y + dropRadius * 1.1f,
            tipCenter.x - dropRadius * 1.15f, tipCenter.y - dropRadius * 0.2f,
            tipCenter.x, tipCenter.y - dropRadius * 1.45f
        )
        close()
    }
    drawPath(path, color = color)
}

private fun DrawScope.drawMiniHeart(
    center: Offset,
    heartSize: Float,
    color: Color
) {
    val path = Path().apply {
        val x = center.x
        val y = center.y
        val s = heartSize
        moveTo(x, y + s * 0.45f)
        cubicTo(x - s * 0.65f, y + s * 0.05f, x - s * 0.65f, y - s * 0.55f, x, y - s * 0.22f)
        cubicTo(x + s * 0.65f, y - s * 0.55f, x + s * 0.65f, y + s * 0.05f, x, y + s * 0.45f)
        close()
    }
    drawPath(path, color = color)
}

private fun DrawScope.drawFeelingParticles(
    feeling: EmojiFeeling,
    cycleProgress: Float,
    burstFactor: Float,
    showFullEffects: Boolean
) {
    if (!showFullEffects) return
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val cy = h * 0.5f
    val minDim = minOf(w, h)
    val effectBoost = 1f + burstFactor * 0.45f

    when (feeling) {
        EmojiFeeling.SAD -> {
            // Sequential realistic crying tears falling from left and right eyes
            val dropColor = Color(0xFF38BDF8)
            val tears = listOf(
                Triple(cx - w * 0.19f, cy - h * 0.04f, cycleProgress),
                Triple(cx + w * 0.19f, cy - h * 0.04f, (cycleProgress + 0.45f) % 1f)
            )
            tears.forEach { (startX, startY, t) ->
                val fallY = startY + t * h * 0.46f
                val alpha = when {
                    t < 0.18f -> t / 0.18f
                    t > 0.78f -> ((1f - t) / 0.22f).coerceAtLeast(0f)
                    else -> 1f
                }
                val dropR = (minDim * 0.095f * effectBoost).coerceAtLeast(2.4f)
                drawTeardrop(
                    tipCenter = Offset(startX, fallY),
                    dropRadius = dropR,
                    color = dropColor.copy(alpha = 0.92f * alpha)
                )
            }
        }
        EmojiFeeling.LOVE -> {
            // Soft warm heartbeat glow + rising mini hearts
            val pulseAlpha = (abs(sin(cycleProgress * PI)).toFloat() * 0.24f) + burstFactor * 0.16f
            drawCircle(
                color = Color(0xFFFB7185).copy(alpha = pulseAlpha.coerceIn(0f, 0.45f)),
                radius = minDim * 0.46f,
                center = Offset(cx, cy)
            )
            val hearts = listOf(
                Triple(-0.26f, 0.12f, cycleProgress),
                Triple(0.24f, 0.04f, (cycleProgress + 0.5f) % 1f)
            )
            hearts.forEach { (xRatio, _, t) ->
                val sway = sin((t * 2f * PI).toDouble()).toFloat() * w * 0.05f
                val hx = cx + w * xRatio + sway
                val hy = cy - h * 0.08f - t * h * 0.38f
                val alpha = (1f - t).coerceIn(0f, 1f)
                drawMiniHeart(
                    center = Offset(hx, hy),
                    heartSize = (minDim * 0.19f * effectBoost).coerceAtLeast(4.5f),
                    color = Color(0xFFF43F5E).copy(alpha = alpha * 0.9f)
                )
            }
        }
        EmojiFeeling.LAUGH -> {
            // Joyful tears spurting diagonally out of both sides
            val tearColor = Color(0xFF38BDF8)
            val leftT = cycleProgress
            val rightT = (cycleProgress + 0.35f) % 1f
            listOf(-1f to leftT, 1f to rightT).forEach { (dir, t) ->
                val x = cx + dir * (w * 0.26f + t * w * 0.22f)
                val y = cy - h * 0.06f - sin((t * PI).toDouble()).toFloat() * h * 0.14f + t * h * 0.12f
                val alpha = (1f - t).coerceIn(0f, 1f)
                drawCircle(
                    color = tearColor.copy(alpha = alpha * 0.9f),
                    radius = (minDim * 0.075f * effectBoost).coerceAtLeast(2.2f),
                    center = Offset(x, y)
                )
            }
        }
        EmojiFeeling.WOW -> {
            // Shockwave ring + radial surprise rays
            val ringRadius = minDim * (0.28f + cycleProgress * 0.26f)
            val ringAlpha = (1f - cycleProgress) * 0.5f * effectBoost
            drawCircle(
                color = Color(0xFFFBBF24).copy(alpha = ringAlpha.coerceIn(0f, 0.55f)),
                radius = ringRadius,
                center = Offset(cx, cy),
                style = Stroke(width = (minDim * 0.045f).coerceAtLeast(1.5f))
            )
            val rayAngles = listOf(45.0, 135.0, 225.0, 315.0)
            rayAngles.forEach { deg ->
                val rad = Math.toRadians(deg)
                val innerR = minDim * 0.36f
                val outerR = minDim * (0.44f + cycleProgress * 0.12f)
                drawLine(
                    color = Color(0xFFF59E0B).copy(alpha = (1f - cycleProgress).coerceIn(0f, 1f)),
                    start = Offset(cx + (cos(rad) * innerR).toFloat(), cy + (sin(rad) * innerR).toFloat()),
                    end = Offset(cx + (cos(rad) * outerR).toFloat(), cy + (sin(rad) * outerR).toFloat()),
                    strokeWidth = (minDim * 0.055f).coerceAtLeast(2f),
                    cap = StrokeCap.Round
                )
            }
        }
        EmojiFeeling.ANGRY -> {
            // Crimson heat aura + rising steam puffs from top corners
            val flare = (abs(sin(cycleProgress * 2.0 * PI)).toFloat() * 0.24f) + burstFactor * 0.15f
            drawCircle(
                color = Color(0xFFEF4444).copy(alpha = flare.coerceIn(0f, 0.42f)),
                radius = minDim * 0.44f,
                center = Offset(cx, cy)
            )
            listOf(-1f to cycleProgress, 1f to (cycleProgress + 0.5f) % 1f).forEach { (dir, t) ->
                val px = cx + dir * (w * 0.24f + t * w * 0.08f)
                val py = cy - h * 0.22f - t * h * 0.24f
                val alpha = (1f - t).coerceIn(0f, 0.75f)
                drawCircle(
                    color = Color(0xFFFCA5A5).copy(alpha = alpha),
                    radius = (minDim * (0.07f + t * 0.05f)).coerceAtLeast(2.2f),
                    center = Offset(px, py)
                )
            }
        }
        EmojiFeeling.APPROVE -> {
            // Celebratory sparkle specks popping outward
            val sparkleAngles = listOf(-40.0, -90.0, -140.0, 20.0)
            sparkleAngles.forEachIndexed { i, deg ->
                val t = (cycleProgress + i * 0.18f) % 1f
                val rad = Math.toRadians(deg)
                val dist = minDim * (0.34f + t * 0.18f)
                drawCircle(
                    color = Color(0xFF34D399).copy(alpha = (1f - t).coerceIn(0f, 0.9f)),
                    radius = (minDim * 0.06f * effectBoost).coerceAtLeast(2f),
                    center = Offset(cx + (cos(rad) * dist).toFloat(), cy + (sin(rad) * dist).toFloat())
                )
            }
        }
        EmojiFeeling.DISAPPROVE -> {
            // Subtle downward fading wave line
            val y = cy + h * (0.28f + cycleProgress * 0.16f)
            val alpha = (1f - cycleProgress) * 0.55f
            drawLine(
                color = Color(0xFF94A3B8).copy(alpha = alpha.coerceIn(0f, 0.6f)),
                start = Offset(cx - w * 0.16f, y),
                end = Offset(cx + w * 0.16f, y),
                strokeWidth = (minDim * 0.045f).coerceAtLeast(1.8f),
                cap = StrokeCap.Round
            )
        }
        EmojiFeeling.DEFAULT -> {
            val shimmerAlpha = abs(sin(cycleProgress * PI)).toFloat() * 0.18f
            drawCircle(
                color = Color(0xFF60A5FA).copy(alpha = shimmerAlpha),
                radius = minDim * 0.43f,
                center = Offset(cx, cy)
            )
        }
    }
}

@Composable
fun AnimatedFeelingEmoji(
    emoji: String,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    externalPhaseRad: Float? = null,
    intensity: Float = 1f,
    popInKey: Any? = null,
    playBurst: Boolean = false,
    showParticleEffects: Boolean = fontSize.value >= 20f,
    enableNotoLottie: Boolean = fontSize.value >= 36f
) {
    val reducedMotion = rememberPrefersReducedMotion()
    val feeling = remember(emoji) { emojiFeelingFor(emoji) }
    val notoUrl = remember(emoji, enableNotoLottie) {
        if (enableNotoLottie) notoEmojiLottieUrl(emoji) else null
    }
    val notoComposition = if (notoUrl != null && !reducedMotion) {
        rememberLottieComposition(LottieCompositionSpec.Url(notoUrl)).value
    } else {
        null
    }

    val phaseRad = when {
        reducedMotion -> 0f
        externalPhaseRad != null -> externalPhaseRad
        else -> {
            val transition = rememberInfiniteTransition(label = "feeling_emoji_transition")
            val phase by transition.animateFloat(
                initialValue = 0f,
                targetValue = (2.0 * PI).toFloat(),
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 2400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart
                ),
                label = "feeling_emoji_phase"
            )
            phase
        }
    }

    val entryScale = remember(popInKey, reducedMotion) {
        Animatable(if (popInKey != null && !reducedMotion) 0.45f else 1f)
    }
    val burstProgress = remember(popInKey, reducedMotion) { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(popInKey, reducedMotion) {
        if (popInKey != null && !reducedMotion) {
            launch {
                entryScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            }
            if (playBurst) {
                burstProgress.snapTo(0f)
                burstProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = 1200, easing = FastOutSlowInEasing)
                )
            }
        }
    }

    val idle = if (reducedMotion) {
        MotionTransform()
    } else {
        computeTelegramIdleMotion(
            feeling = feeling,
            phaseRad = phaseRad,
            intensity = if (playBurst) intensity * 0.45f else intensity
        )
    }
    val burst = if (!reducedMotion && playBurst && burstProgress.value < 1f) {
        computeTelegramBurstMotion(feeling, burstProgress.value)
    } else {
        MotionTransform()
    }
    val cycleProgress = ((phaseRad / (2.0 * PI)).toFloat() % 1f + 1f) % 1f
    val burstFactor = if (!reducedMotion && playBurst && burstProgress.value < 1f) {
        sin((burstProgress.value * PI).toDouble()).toFloat()
    } else {
        0f
    }
    val containerSize = remember(fontSize) { (fontSize.value * 1.48f).dp }

    Box(
        modifier = modifier.size(containerSize),
        contentAlignment = Alignment.Center
    ) {
        if (showParticleEffects && !reducedMotion && notoComposition == null) {
            Canvas(modifier = Modifier.matchParentSize()) {
                drawFeelingParticles(
                    feeling = feeling,
                    cycleProgress = cycleProgress,
                    burstFactor = burstFactor,
                    showFullEffects = true
                )
            }
        }
        if (notoComposition != null && !reducedMotion) {
            LottieAnimation(
                composition = notoComposition,
                iterations = LottieConstants.IterateForever,
                modifier = Modifier
                    .matchParentSize()
                    .semantics {
                        text = AnnotatedString(emoji)
                        contentDescription = emoji
                    }
                    .graphicsLayer {
                        scaleX = entryScale.value
                        scaleY = entryScale.value
                    }
            )
        } else {
            Text(
                text = emoji,
                fontSize = fontSize,
                modifier = Modifier.graphicsLayer {
                    val totalScale = entryScale.value * idle.scale * burst.scale
                    scaleX = totalScale
                    scaleY = totalScale
                    rotationZ = idle.rotationDeg + burst.rotationDeg
                    translationX = idle.txPx + burst.txPx
                    translationY = idle.tyPx + burst.tyPx
                }
            )
        }
    }
}

@Composable
fun ReactionLabel(reaction: MessageReaction): String = when (reaction) {
    MessageReaction.LOVE -> stringResource(R.string.reaction_love)
    MessageReaction.WOW -> stringResource(R.string.reaction_wow)
    MessageReaction.LIKE -> stringResource(R.string.reaction_like)
    MessageReaction.DISLIKE -> stringResource(R.string.reaction_dislike)
    MessageReaction.ANGRY -> stringResource(R.string.reaction_angry)
    MessageReaction.SAD -> stringResource(R.string.reaction_sad)
}

@Composable
fun ReactionPickerBar(
    selectedReactionKey: String?,
    onSelectReaction: (MessageReaction) -> Unit,
    onBoundsInRootChanged: ((Rect) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = SecureChatTheme.colors
    val reducedMotion = rememberPrefersReducedMotion()
    val phase = if (reducedMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "telegram_reaction_bar")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "telegram_reaction_phase"
        )
        animated
    }

    Surface(
        modifier = modifier.onGloballyPositioned { coords ->
            if (coords.isAttached) {
                onBoundsInRootChanged?.invoke(coords.boundsInRoot())
            }
        },
        shape = RoundedCornerShape(28.dp),
        color = if (colors.isDark) Color(0xFF22303E) else Color.White,
        shadowElevation = 10.dp,
        border = BorderStroke(
            0.5.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            MessageReaction.entries.forEachIndexed { idx, reaction ->
                val isSelected = selectedReactionKey == reaction.key
                val waveScale = remember(reducedMotion) { Animatable(if (reducedMotion) 1f else 0.3f) }
                LaunchedEffect(Unit, reducedMotion) {
                    if (!reducedMotion) {
                        delay(idx * 28L)
                        waveScale.animateTo(
                            targetValue = 1f,
                            animationSpec = spring(
                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                stiffness = Spring.StiffnessMediumLow
                            )
                        )
                    }
                }

                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(150),
                    label = "reaction_item_bg"
                )
                val selectedScale by animateFloatAsState(
                    targetValue = if (isSelected) 1.2f else 1f,
                    animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
                    label = "reaction_item_scale"
                )
                val label = ReactionLabel(reaction)
                val cd = stringResource(R.string.cd_react_with, label)

                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(bgColor)
                        .clickable { onSelectReaction(reaction) }
                        .semantics { contentDescription = cd }
                        .graphicsLayer {
                            val combined = waveScale.value * selectedScale
                            scaleX = combined
                            scaleY = combined
                        },
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedFeelingEmoji(
                        emoji = reaction.emoji,
                        fontSize = 23.sp,
                        externalPhaseRad = phase + idx * 0.52f,
                        intensity = 0.7f,
                        showParticleEffects = true
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReactionChipsRow(
    reactions: Map<String, String>,
    currentUserId: String,
    isMe: Boolean,
    onToggleReaction: (MessageReaction) -> Unit,
    modifier: Modifier = Modifier
) {
    if (reactions.isEmpty()) return

    val grouped = remember(reactions) {
        MessageReaction.entries.mapNotNull { reaction ->
            val users = reactions.filterValues { it == reaction.key }.keys
            if (users.isEmpty()) null else Triple(reaction, users.size, users.contains(currentUserId))
        }
    }
    if (grouped.isEmpty()) return

    val colors = SecureChatTheme.colors

    FlowRow(
        modifier = modifier.animateContentSize(
            animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy)
        ),
        horizontalArrangement = Arrangement.spacedBy(
            space = 4.dp,
            alignment = if (isMe) Alignment.End else Alignment.Start
        ),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        grouped.forEach { (reaction, count, isSelectedByMe) ->
            val label = ReactionLabel(reaction)
            val cd = stringResource(R.string.cd_toggle_reaction, label)
            val chipBg by animateColorAsState(
                targetValue = when {
                    isSelectedByMe -> MaterialTheme.colorScheme.primaryContainer
                    colors.isDark -> Color(0xFF213040)
                    else -> Color(0xFFF3F6FA)
                },
                animationSpec = tween(160),
                label = "chip_bg"
            )
            val chipBorderColor = if (isSelectedByMe) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
            }

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = chipBg,
                border = BorderStroke(if (isSelectedByMe) 1.dp else 0.5.dp, chipBorderColor),
                modifier = Modifier
                    .sizeIn(minHeight = 28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable { onToggleReaction(reaction) }
                    .semantics { contentDescription = cd }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AnimatedFeelingEmoji(
                        emoji = reaction.emoji,
                        fontSize = 14.sp,
                        intensity = 0.55f,
                        popInKey = "${reaction.key}_$count",
                        playBurst = true,
                        showParticleEffects = false
                    )
                    if (count > 1) {
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = count.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = if (isSelectedByMe) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelectedByMe) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }
        }
    }
}
