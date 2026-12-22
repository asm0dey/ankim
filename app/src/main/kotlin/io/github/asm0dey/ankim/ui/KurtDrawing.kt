package io.github.asm0dey.ankim.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.asm0dey.ankim.R
import io.github.asm0dey.ankim.kurt.Growth
import io.github.asm0dey.ankim.kurt.Kurt
import io.github.asm0dey.ankim.kurt.KurtToday
import io.github.asm0dey.ankim.kurt.Mood
import io.github.asm0dey.ankim.ui.theme.AnkimTheme
import io.github.asm0dey.ankim.ui.theme.ClayButton
import io.github.asm0dey.ankim.ui.theme.clay
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

private const val WEEK = 7
private const val YEAR = 52 // stripes
private const val FULL_STRETCH = 60

/** What changes in Kurt's looks as he grows. At [FULL_STRETCH] days the body is as long as the screen allows. */
data class KurtShape(
    val bodyFraction: Float,
    /** All of them. The current sweater has [sweaterStripes]. */
    val stripes: Int,
    /** Sevenths of the next stripe that are knitted already. */
    val unfinishedStripe: Int,
    val yearBadges: Int,
    /** Which of the sweater colours, counted from 0. */
    val sweaterColour: Int,
) {
    val sweaterStripes get() = stripes - yearBadges * YEAR
}

fun kurtShape(length: Int): KurtShape {
    val stripes = length / WEEK
    val years = stripes / YEAR
    return KurtShape(
        bodyFraction = bodyFraction(length.coerceAtMost(FULL_STRETCH).toFloat()),
        stripes = stripes,
        unfinishedStripe = length % WEEK,
        yearBadges = years,
        sweaterColour = years % SWEATERS.size,
    )
}

private fun bodyFraction(days: Float) = sqrt((days - 1).coerceAtLeast(0f) / (FULL_STRETCH - 1))

/** Kurt in his scene, with his length. When [growth] is given he stretches from there to [today]. */
@Composable
fun KurtScene(
    today: KurtToday,
    modifier: Modifier = Modifier,
    growth: Growth? = null,
) {
    val colors = AnkimTheme.colors
    val scheme = MaterialTheme.colorScheme
    val kurt = today.kurt
    val frozen = today.mood == Mood.FROZEN
    val description = describe(today)
    var fullLength by rememberSaveable { mutableStateOf(false) }

    // Saved, so that turning the phone doesn't make him grow again.
    var grown by rememberSaveable(growth) { mutableStateOf(growth?.grew != true) }
    val progress = remember(growth) { Animatable(if (grown) 1f else 0f) }
    LaunchedEffect(growth) {
        // Compose finishes this at once when the system's animations are off.
        if (!grown) progress.animateTo(1f, tween(1100, easing = LinearEasing))
        grown = true
    }

    Column(
        modifier
            .clay(face = scheme.surface, edge = colors.edge, corner = 28.dp, depth = 6.dp)
            .padding(4.dp)
            .clip(RoundedCornerShape(24.dp))
            .drawBehind {
                drawRect(if (frozen) colors.frost else colors.sky)
                // Both end where the texts and Kurt begin.
                val top = 12.dp.toPx()
                val bottom = size.height - 14.dp.toPx()
                drawRect(Brush.verticalGradient(listOf(colors.skyShine, colors.skyShine.copy(alpha = 0f)), endY = top))
                drawRect(Brush.verticalGradient(listOf(colors.skyShade.copy(alpha = 0f), colors.skyShade), startY = bottom))
                if (frozen) drawIcicles()
            }.padding(start = 8.dp, top = 12.dp, end = 8.dp, bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(180.dp)
                .clip(RoundedCornerShape(20.dp))
                .then(
                    if (kurt.length > 0) {
                        Modifier.clickable(onClickLabel = stringResource(R.string.kurt_show_full_length)) { fullLength = true }
                    } else {
                        Modifier
                    },
                ).semantics { contentDescription = description },
        ) {
            val x = progress.value
            val length = if (growth != null && x <= 0.5f) growth.before.length else kurt.length
            val spring = sin(x * PI.toFloat() * 3) * (1 - x) * 12
            val left = NECK - bodyLength(bodyFraction(kurt.length.coerceAtMost(FULL_STRETCH) + spring))
            inViewBox {
                drawOval(colors.skyShadow, Offset(left - 36, 148f), Size(NECK - left + 92, 12f))
                drawBody(left, sad = today.mood == Mood.SAD)
                drawSweater(left, kurtShape(length))
                drawHead(kurtShape(length).yearBadges, sad = today.mood == Mood.SAD)
                if (frozen) drawIce(left)
            }
        }
        // The description above says the same in one sentence. Hiding a parent would not hide its texts.
        Text(
            "${kurt.length}",
            Modifier.semantics { hideFromAccessibility() },
            color = colors.onSky,
            style = MaterialTheme.typography.displayLarge,
            autoSize = TextAutoSize.StepBased(maxFontSize = 56.sp),
            maxLines = 1,
        )
        Text(
            pluralStringResource(R.plurals.days_long, kurt.length),
            Modifier.semantics { hideFromAccessibility() },
            color = colors.onSky,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
    }
    if (fullLength) FullLength(kurt, onClose = { fullLength = false })
}

@Composable
private fun describe(today: KurtToday): String {
    val kurt = today.kurt
    if (today.mood == Mood.NEW) return stringResource(R.string.kurt_new)
    return listOfNotNull(
        stringResource(R.string.kurt),
        when (today.mood) {
            Mood.FROZEN -> stringResource(R.string.kurt_frozen)
            Mood.SAD -> stringResource(R.string.kurt_sad)
            else -> null
        },
        pluralStringResource(R.plurals.kurt_days_long, kurt.length, kurt.length),
        if (kurt.stripes > 0 && today.mood != Mood.FROZEN) {
            pluralStringResource(R.plurals.kurt_stripes, kurt.stripes, kurt.stripes)
        } else {
            null
        },
    ).joinToString()
}

/** All of Kurt at one scale, to scroll along: one mark for each week, a number at every fifth. */
@Composable
private fun FullLength(
    kurt: Kurt,
    onClose: () -> Unit,
) {
    val colors = AnkimTheme.colors
    val scheme = MaterialTheme.colorScheme
    val description = pluralStringResource(R.plurals.kurt_full_length, kurt.stripes, kurt.stripes)
    val measurer = rememberTextMeasurer()
    val labels = MaterialTheme.typography.labelMedium.copy(color = colors.onSky)
    val labelHeight = with(LocalDensity.current) { labels.fontSize.toDp() * 1.5f }
    val body = TRUE_START + kurt.length * DAY
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .padding(16.dp)
                .fillMaxWidth()
                .clay(face = scheme.surface, edge = colors.edge, corner = 28.dp)
                .verticalScroll(rememberScrollState())
                .padding(vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                pluralStringResource(R.plurals.kurt_days_long, kurt.length, kurt.length),
                color = scheme.onSurface,
                style = MaterialTheme.typography.headlineSmall,
            )
            // Starts at his head, where the newest stripe is. He looks to the right in every language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            drawRect(colors.sky)
                            drawRect(colors.skyShadow, Offset(0f, (150 * TRUE_SCALE).dp.toPx()))
                        }.horizontalScroll(rememberScrollState(Int.MAX_VALUE)),
                ) {
                    Canvas(
                        Modifier
                            .size(((body + 130) * TRUE_SCALE).dp, (170 * TRUE_SCALE).dp + labelHeight)
                            .semantics { contentDescription = description },
                    ) {
                        val unit = TRUE_SCALE.dp.toPx()
                        val left = NECK - body
                        // Kurt's units start at his tail here, 46 of them before his body.
                        withTransform({
                            scale(unit, unit, Offset.Zero)
                            translate(46 - left, 0f)
                        }) {
                            drawBody(left, sad = false)
                            drawTrueSweater(left, kurt.length)
                            drawHead(kurtShape(kurt.length).yearBadges, sad = false)
                        }
                        for (week in 1..kurt.stripes) {
                            val x = (46 + 4 + week * WEEK * DAY - STRIPE / 2) * unit
                            val long = week % 5 == 0
                            drawLine(colors.onSky, Offset(x, 154 * unit), Offset(x, (if (long) 166 else 160) * unit), 1.5.dp.toPx())
                            if (long) {
                                val label = measurer.measure("$week", labels)
                                drawText(label, topLeft = Offset(x - label.size.width / 2, 167 * unit))
                            }
                        }
                    }
                }
            }
            Text(
                stringResource(R.string.kurt_marks),
                Modifier.padding(horizontal = 16.dp),
                color = scheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
            ClayButton(stringResource(R.string.close), onClose, Modifier.fillMaxWidth().padding(horizontal = 16.dp), primary = true)
        }
    }
}

// The drawing is the prototype's, in its units: a box of 280 by 170, with Kurt's neck always at 200 and his tail moving.
private const val BOX_WIDTH = 280f
private const val BOX_HEIGHT = 170f
private const val NECK = 200f
private const val BACK = 88f
private const val BODY_HEIGHT = 46f
private const val STRIPE = 7f

// Full length: a day is this wide, and the sweater has room for the ear in front.
private const val DAY = 2.5f
private const val TRUE_START = 34f
private const val TRUE_SCALE = 1.15f

private val COAT = Color(0xFF8A4B26)
private val LEGS = Color(0xFF6B3517)
private val EAR = Color(0xFF5A2A10)
private val SNOUT = Color(0xFFA8622F)
private val INK = Color(0xFF1B1020)
private val WOOL = Color(0xFFFFD23F)
private val SWEATERS =
    listOf(
        Color(0xFFE5383B),
        Color(0xFF2563EB),
        Color(0xFF15803D),
        Color(0xFF7C3AED),
        Color(0xFFC2255C),
        Color(0xFF0F766E),
    )
private val ICE = Color(0xFF8FD3FF)
private val FLAKE = Color(0xFF4FA8E0)

private object KurtPaths {
    private fun path(data: String) = PathParser().parsePathString(data).toPath()

    // The tails start where the body does, everything else is placed around the neck.
    val tail = path("M-8 104q-24 -8 -22 -34")
    val sadTail = path("M-8 108q-22 6 -20 30")
    val neck = path("M202 111L206 66L236 66L226 111Z")
    val ear = path("M208 42q-26 8 -18 46q16 8 24 -10z")
    val smile = path("M240 71q10 6 20 -1")
    val frown = path("M242 73q9 -5 18 1")
    val snowOnTop =
        path(
            "M66 40q0 -20 20 -18q14 -12 32 -2q20 -10 38 0q20 -9 40 0q20 -10 38 1q24 -6 44 6v10l-8 -4l-6 16l-6 -16h-30l-5 12l-5 -12" +
                "h-58l-6 20l-6 -20h-36l-5 11l-5 -11h-20z",
        )
    val snowBelow = path("M40 160q20 -16 46 -8q40 -10 80 0q50 -10 84 0q20 -4 28 8z")
    val flakeArm = path("M0 -11V11M-4 -9L0 -5L4 -9M-4 9L0 5L4 9")

    /** Along the top of the scene, in hundredths of its width and of the icicles' height. */
    val icicles =
        path(
            "M0 0L100 0L100 45L95 100L90 40L84 70L78 35L70 90L63 38L55 62L47 35L39 95L32 40L25 68L18 36L10 100L4 42L0 60Z",
        )
}

private fun bodyLength(fraction: Float) = 34 + 116 * fraction

/** Fits the prototype's box into the canvas, in the middle. */
private fun DrawScope.inViewBox(draw: DrawScope.() -> Unit) {
    val scale = minOf(size.width / BOX_WIDTH, size.height / BOX_HEIGHT)
    withTransform({
        translate((size.width - BOX_WIDTH * scale) / 2, (size.height - BOX_HEIGHT * scale) / 2)
        scale(scale, scale, Offset.Zero)
    }, draw)
}

private fun DrawScope.drawBody(
    left: Float,
    sad: Boolean,
) {
    translate(left = left) {
        drawPath(if (sad) KurtPaths.sadTail else KurtPaths.tail, COAT, style = Stroke(9f, cap = StrokeCap.Round))
    }
    for (x in listOf(left - 10, left + 8, NECK - 10, NECK + 8)) {
        drawRoundRect(LEGS, Offset(x, 114f), Size(15f, 38f), CornerRadius(7f))
    }
    // Two circles and a box: a single rounded box would be tens of thousands of pixels wide at full length.
    val radius = BODY_HEIGHT / 2
    drawCircle(COAT, radius, Offset(left + 5, BACK + radius))
    drawCircle(COAT, radius, Offset(NECK + 3, BACK + radius))
    drawRect(COAT, Offset(left + 5, BACK), Size(NECK - left - 2, BODY_HEIGHT))
}

/** The current sweater. The newest stripe always has its full width, so that every day's knitting can be seen. */
private fun DrawScope.drawSweater(
    left: Float,
    shape: KurtShape,
) {
    val length = NECK - left
    drawRect(SWEATERS[shape.sweaterColour], Offset(left + 4, BACK), Size(length - 6, BODY_HEIGHT))
    val stripes = shape.sweaterStripes + if (shape.unfinishedStripe > 0) 1 else 0
    if (stripes == 0) return
    val roomy = (length - 18) / stripes
    val step = if (roomy >= STRIPE * 1.7f) roomy else (length - 30) / (stripes - 1).coerceAtLeast(1)
    for (i in 0 until stripes - 1) {
        drawRect(WOOL, Offset(left + 12 + i * step, BACK), Size(minOf(STRIPE, step * 0.45f), BODY_HEIGHT))
    }
    val sevenths = if (shape.unfinishedStripe > 0) shape.unfinishedStripe else WEEK
    drawStripe(left + 12 + (stripes - 1) * step, sevenths)
}

/** A stripe that is knitted upwards. Darker wool shows what is still missing. */
private fun DrawScope.drawStripe(
    x: Float,
    sevenths: Int,
) {
    drawRect(Color.Black.copy(alpha = 0.18f), Offset(x, BACK), Size(STRIPE, BODY_HEIGHT))
    val height = BODY_HEIGHT * sevenths / WEEK
    drawRect(WOOL, Offset(x, BACK + BODY_HEIGHT - height), Size(STRIPE, height))
}

/** All sweaters he ever had, one after the other, with [DAY] for each day. */
private fun DrawScope.drawTrueSweater(
    left: Float,
    length: Int,
) {
    val start = left + 4
    val week = WEEK * DAY
    val stripes = length / WEEK
    for (year in 0..stripes / YEAR) {
        val from = start + year * YEAR * week
        val to = minOf(from + YEAR * week, NECK - 2)
        drawRect(SWEATERS[year % SWEATERS.size], Offset(from, BACK), Size(to - from, BODY_HEIGHT))
    }
    for (i in 1..stripes) drawStripe(start + i * week - STRIPE, WEEK)
    if (length % WEEK > 0) drawStripe(start + (stripes + 1) * week - STRIPE, length % WEEK)
}

private fun DrawScope.drawHead(
    yearBadges: Int,
    sad: Boolean,
) {
    drawPath(KurtPaths.neck, COAT)
    if (yearBadges > 0) drawCollar(yearBadges)
    drawCircle(COAT, 23f, Offset(NECK + 20, 60f))
    drawRoundRect(SNOUT, Offset(NECK + 18, 54f), Size(50f, 22f), CornerRadius(11f))
    drawCircle(INK, 6.5f, Offset(NECK + 66, 58f))
    drawPath(if (sad) KurtPaths.frown else KurtPaths.smile, INK, style = Stroke(2.5f, cap = StrokeCap.Round))
    drawPath(KurtPaths.ear, EAR)
    drawCircle(INK, 4f, Offset(NECK + 30, 52f))
    drawCircle(Color.White, 4f / 3, Offset(NECK + 31.4f, 50.6f))
}

/** One medal for each year, in rows of five. */
private fun DrawScope.drawCollar(yearBadges: Int) {
    drawRoundRect(INK, Offset(NECK + 2, 97f), Size(28f, 5f), CornerRadius(2.5f))
    for (i in 0 until yearBadges) {
        val inRow = minOf(5, yearBadges - i / 5 * 5)
        val centre = Offset(NECK + 16 + (i % 5 - (inRow - 1) / 2f) * 5.6f, 105f + i / 5 * 5.6f)
        drawCircle(INK, 3.1f, centre)
        drawCircle(WOOL, 2.3f, centre)
    }
}

/** A block around Kurt, however long he is, with snow above and below and flakes where there is room. */
private fun DrawScope.drawIce(bodyLeft: Float) {
    val left = bodyLeft - 48
    val right = 278f
    drawRoundRect(ICE.copy(alpha = 0.34f), Offset(left, 26f), Size(right - left, 128f), CornerRadius(16f))
    drawRoundRect(Color.White, Offset(left, 26f), Size(right - left, 128f), CornerRadius(16f), Stroke(4f))
    for ((from, to) in listOf(
        Offset(left + 18, 60f) to Offset(left + 46, 38f),
        Offset(left + 18, 82f) to Offset(left + 72, 38f),
        Offset(244f, 142f) to Offset(264f, 124f),
    )) {
        drawLine(Color.White, from, to, 5f, StrokeCap.Round, alpha = 0.85f)
    }
    // Both were drawn for a block from 66 to 278.
    scale((right - left) / (right - 66), 1f, Offset(right, 0f)) { drawPath(KurtPaths.snowOnTop, Color.White) }
    scale((right - maxOf(left - 26, 0f)) / (right - 40), 1f, Offset(right, 0f)) { drawPath(KurtPaths.snowBelow, Color.White) }
    val beside = left > 60
    val flakes =
        if (beside) {
            listOf(Offset(left - 32, 74f) to 0.9f, Offset(left - 18, 124f) to 0.6f, Offset(left - 44, 112f) to 0.5f)
        } else {
            listOf(Offset(bodyLeft + 60, 66f) to 0.9f, Offset(bodyLeft + 88, 54f) to 0.6f, Offset(bodyLeft + 104, 76f) to 0.5f)
        }
    for ((centre, size) in flakes) drawFlake(centre, size, if (beside) FLAKE else Color.White)
}

internal fun DrawScope.drawFlake(
    centre: Offset,
    size: Float,
    color: Color,
) {
    withTransform({
        translate(centre.x, centre.y)
        scale(size, size, Offset.Zero)
    }) {
        for (angle in listOf(0f, 60f, 120f)) {
            rotate(angle, Offset.Zero) { drawPath(KurtPaths.flakeArm, color, style = Stroke(2.4f, cap = StrokeCap.Round)) }
        }
    }
}

private fun DrawScope.drawIcicles() {
    scale(size.width / 100, 34.dp.toPx() / 100, Offset.Zero) { drawPath(KurtPaths.icicles, Color.White) }
}
