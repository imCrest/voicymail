package com.sujal.voicymail.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.sujal.voicymail.R
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private const val REPOSITORY = "imCrest/voicymail"
private const val SPOILER = "dear mf, everyone knows you don't even own an iphone, so you're obviously using some tool for that voicemail. all this bs is just you tryna look cool, but everyone knows your reality. this shit ain't gonna impress anyone, and you know it too."

@Composable
internal fun AboutContent() {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val portrait = remember(context) {
        BitmapFactory.decodeResource(context.resources, R.drawable.dev_pfp,
            BitmapFactory.Options().apply { inScaled = false }).asImageBitmap()
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Image(portrait, null,
            Modifier.size(60.dp).border(1.dp, colors.outlineVariant, CircleShape).padding(3.dp).clip(CircleShape),
            contentScale = ContentScale.Crop)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Developed by SUJΛL", style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Default.Code, null, Modifier.size(18.dp), tint = colors.primary)
                Text("Android • Kotlin", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            }
        }
    }
    FilledTonalButton(onClick = {
        val url = "https://github.com/$REPOSITORY".toUri()
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }.onFailure {
            Toast.makeText(context, "Couldn’t open GitHub", Toast.LENGTH_SHORT).show()
        }
    }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        Icon(painterResource(R.drawable.ic_github), "GitHub", Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(REPOSITORY, Modifier.weight(1f))
        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open externally", Modifier.size(18.dp))
    }
    Spoiler(SPOILER)
}

@Composable
private fun Spoiler(message: String) {
    var revealed by remember { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    val reveal by animateFloatAsState(if (revealed) 1f else 0f, tween(320), label = "Reveal message")
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .background(colors.surfaceContainerLow)
        .onGloballyPositioned { visible = !it.boundsInWindow().isEmpty }
        .semantics { if (!revealed) contentDescription = "Hidden message" }
        .clickable(role = Role.Button, onClickLabel = if (revealed) "Hide message" else "Reveal message") {
            revealed = !revealed
        }, contentAlignment = Alignment.Center) {
        val ink = Modifier.padding(16.dp).graphicsLayer { alpha = reveal }
        Text(message, if (revealed) ink else ink.clearAndSetSemantics {},
            style = MaterialTheme.typography.bodyMedium)
        if (visible && reveal < 1f) {
            Box(Modifier.matchParentSize().graphicsLayer { alpha = 1f - reveal }, contentAlignment = Alignment.Center) {
                Sparkles()
                Icon(Icons.Default.Visibility, null,
                    Modifier.background(colors.surface.copy(alpha = 0.8f), CircleShape).padding(10.dp).size(22.dp),
                    tint = colors.onSurfaceVariant.copy(alpha = 0.8f))
            }
        }
    }
}

private class Particle(random: Random) {
    val x = random.nextFloat()
    val y = random.nextFloat()
    val phase = random.nextFloat() * 2 * PI
    val cycles = random.nextInt(2, 6)
    val radius = 0.35f + random.nextFloat() * 0.65f
}

@Composable
private fun Sparkles() {
    val particles = remember {
        val random = Random(17)
        List(1200) { Particle(random) }
    }
    val star = remember {
        Path().apply {
            moveTo(0f, -1f)
            quadraticTo(0.1f, -0.1f, 0.8f, 0f)
            quadraticTo(0.1f, 0.1f, 0f, 1f)
            quadraticTo(-0.1f, 0.1f, -0.8f, 0f)
            quadraticTo(-0.1f, -0.1f, 0f, -1f)
            close()
        }
    }
    val transition = rememberInfiniteTransition(label = "Invisible ink")
    val progress by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(6000, easing = LinearEasing)),
        label = "Twinkle")
    val colors = MaterialTheme.colorScheme
    val mist = Brush.linearGradient(listOf(colors.primaryContainer, colors.surfaceContainerLow, colors.secondaryContainer))
    Canvas(Modifier.fillMaxSize()) {
        drawRect(mist, alpha = 0.25f)
        val time = progress * 2 * PI
        particles.forEachIndexed { index, dot ->
            val phase = time * dot.cycles + dot.phase
            val light = (0.5 + 0.5 * sin(phase)).toFloat()
            val drift = 2.dp.toPx() * sin(time + dot.phase).toFloat()
            val center = Offset(size.width * dot.x + drift, size.height * dot.y + drift * 0.6f)
            val radius = dot.radius * density * (0.7f + 0.5f * light)
            drawCircle(colors.primary, radius, center, alpha = 0.13f + light * 0.6f)
            if (index % 24 == 0 && light > 0.5f) {
                val arm = (light - 0.5f) * 10.dp.toPx()
                withTransform({
                    translate(center.x, center.y)
                    scale(arm, arm, pivot = Offset.Zero)
                }) { drawPath(star, colors.onSurface, alpha = light) }
            }
        }
    }
}
