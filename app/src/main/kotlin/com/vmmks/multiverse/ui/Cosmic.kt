@file:OptIn(ExperimentalTextApi::class)

package com.vmmks.multiverse.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Palette of the "multiverse" look. */
object Cosmos {
    val violet = Color(0xFF7F77DD)
    val lilac = Color(0xFFCECBF6)
    val deep = Color(0xFF534AB7)
    val teal = Color(0xFF1D9E75)
    val coral = Color(0xFFF0997B)
    val pink = Color(0xFFD4537E)
    val gradient = listOf(Color(0xFF7F77DD), Color(0xFFD4537E), Color(0xFFF0997B))
}

private class Star(val x: Float, val y: Float, val r: Float, val phase: Float, val speed: Float)

/** Slowly drifting nebula with twinkling stars, drawn behind every screen. */
@Composable
fun CosmicBackground(dark: Boolean, content: @Composable BoxScope.() -> Unit) {
    val stars = remember {
        val rnd = Random(7)
        List(70) { Star(rnd.nextFloat(), rnd.nextFloat(), 0.6f + rnd.nextFloat() * 1.6f, rnd.nextFloat() * 6.28f, 0.5f + rnd.nextFloat()) }
    }
    val t = rememberInfiniteTransition(label = "nebula")
    val time by t.animateFloat(0f, (2 * PI).toFloat(), infiniteRepeatable(tween(26000, easing = LinearEasing)), label = "time")
    val base = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().background(base)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val a = if (dark) 0.38f else 0.16f
            fun blob(cx: Float, cy: Float, r: Float, c: Color) = drawCircle(
                Brush.radialGradient(listOf(c.copy(alpha = a), Color.Transparent), Offset(cx, cy), r), r, Offset(cx, cy),
            )
            blob(w * (0.2f + 0.1f * cos(time)), h * (0.18f + 0.05f * sin(time)), w * 0.75f, Cosmos.violet)
            blob(w * (0.85f + 0.08f * sin(time * 2)), h * (0.55f + 0.06f * cos(time)), w * 0.7f, Cosmos.pink)
            blob(w * (0.3f + 0.12f * sin(time)), h * (0.95f + 0.04f * cos(time * 2)), w * 0.8f, Cosmos.teal)
            if (dark) {
                for (s in stars) {
                    val tw = 0.35f + 0.65f * ((sin(time * 6 * s.speed + s.phase) + 1f) / 2f)
                    drawCircle(Color.White.copy(alpha = 0.7f * tw), s.r.dp.toPx() / 1.6f, Offset(s.x * w, s.y * h))
                }
            }
        }
        content()
    }
}

/** Translucent card with a soft gradient border. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0.62f))
            .border(1.dp, Brush.linearGradient(listOf(Cosmos.violet.copy(alpha = 0.55f), Cosmos.pink.copy(alpha = 0.15f), Cosmos.teal.copy(alpha = 0.4f))), shape),
        content = content,
    )
}

/** Shrinks a little while pressed, springs back on release. */
fun Modifier.bounceClick(enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMedium), label = "press")
    this
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clickable(interactionSource = source, indication = null, enabled = enabled, onClick = onClick)
}

/** Big gradient button with a light sweep running across it. */
@Composable
fun GlowButton(text: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null, onClick: () -> Unit) {
    val t = rememberInfiniteTransition(label = "shine")
    val shine by t.animateFloat(-0.4f, 1.4f, infiniteRepeatable(tween(2200, easing = LinearEasing)), label = "x")
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier
            .height(58.dp)
            .bounceClick(onClick = onClick)
            .clip(shape)
            .background(Brush.horizontalGradient(Cosmos.gradient)),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val x = size.width * shine
            drawRect(
                Brush.linearGradient(
                    listOf(Color.Transparent, Color.White.copy(alpha = 0.35f), Color.Transparent),
                    start = Offset(x - size.height * 1.5f, 0f), end = Offset(x + size.height * 1.5f, size.height),
                ),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            leading?.invoke()
            Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
}

/** Title text painted with the multiverse gradient. */
@Composable
fun GradientTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier,
        style = MaterialTheme.typography.headlineSmall.copy(
            brush = Brush.linearGradient(listOf(Cosmos.lilac, Cosmos.violet, Cosmos.pink)), fontWeight = FontWeight.Bold,
        ),
    )
}

/**
 * Rotating orbits around a center: three tilted rings with planets. [speed] multiplies rotation,
 * [progress] (0..1 or null) draws a gradient progress arc on top.
 */
@Composable
fun Orbits(size: Dp, progress: Float?, collapse: Float = 0f, modifier: Modifier = Modifier) {
    val t = rememberInfiniteTransition(label = "orbits")
    val spin by t.animateFloat(0f, 360f, infiniteRepeatable(tween(9000, easing = LinearEasing)), label = "spin")
    val pulse by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Reverse), label = "pulse")
    val shown by animateFloatAsState(progress ?: 0f, spring(stiffness = Spring.StiffnessVeryLow), label = "progress")
    val track = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.08f)
    Canvas(modifier.then(Modifier.fillMaxWidth().height(size))) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val r = this.size.height / 2 * (1f - 0.55f * collapse)
        val ringColors = listOf(Cosmos.violet, Cosmos.teal, Cosmos.coral)
        val speeds = listOf(1f, -1.6f, 2.3f)
        val tilts = listOf(-25f, 35f, 80f)
        for (i in 0..2) {
            val rr = r * (0.62f + 0.13f * i)
            val oval = Size(rr * 2, rr * 0.72f)
            rotate(tilts[i] + spin * 0.15f * speeds[i], c) {
                drawOval(ringColors[i].copy(alpha = 0.35f * (1f - collapse)), Offset(c.x - rr, c.y - oval.height / 2), oval, style = Stroke(1.5.dp.toPx()))
                val ang = Math.toRadians((spin * speeds[i] + i * 120f).toDouble())
                val p = Offset(c.x + rr * cos(ang).toFloat(), c.y + oval.height / 2 * sin(ang).toFloat())
                drawCircle(Brush.radialGradient(listOf(ringColors[i], Color.Transparent), p, 16.dp.toPx()), 16.dp.toPx() * (1f - collapse), p)
                drawCircle(Color.White.copy(alpha = 1f - collapse), 3.dp.toPx() * (1f - collapse), p)
            }
        }
        if (progress != null) {
            val pr = r * 0.98f
            val stroke = 7.dp.toPx()
            val tl = Offset(c.x - pr, c.y - pr)
            drawCircle(track, pr, c, style = Stroke(stroke))
            val sweep = 360f * shown
            rotate(-90f, c) {
                drawArc(
                    Brush.sweepGradient(listOf(Cosmos.violet, Cosmos.pink, Cosmos.coral, Cosmos.violet), c),
                    0f, sweep, false, tl, Size(pr * 2, pr * 2), style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
            val a = Math.toRadians((sweep - 90f).toDouble())
            val tip = Offset(c.x + pr * cos(a).toFloat(), c.y + pr * sin(a).toFloat())
            drawCircle(Brush.radialGradient(listOf(Color.White, Cosmos.coral.copy(alpha = 0f)), tip, (10 + 6 * pulse).dp.toPx()), (10 + 6 * pulse).dp.toPx(), tip)
        }
    }
}

/** One-shot burst of sparks around the center, driven by [t] from 0 to 1. */
@Composable
fun SparkBurst(t: Float, size: Dp, modifier: Modifier = Modifier) {
    val sparks = remember { val rnd = Random(3); List(28) { Triple(rnd.nextFloat() * 6.283f, 0.5f + rnd.nextFloat() * 0.5f, rnd.nextInt(3)) } }
    if (t <= 0f || t >= 1f) return
    Canvas(modifier.then(Modifier.fillMaxWidth().height(size))) {
        val c = Offset(this.size.width / 2, this.size.height / 2)
        val maxR = this.size.height / 2
        val colors = listOf(Cosmos.lilac, Cosmos.coral, Cosmos.teal)
        for ((ang, len, ci) in sparks) {
            val d = maxR * len * t
            val p = Offset(c.x + d * cos(ang), c.y + d * sin(ang))
            drawCircle(colors[ci].copy(alpha = 1f - t), (4f * (1f - t) + 1f).dp.toPx(), p)
        }
    }
}
