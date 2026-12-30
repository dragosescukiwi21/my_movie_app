package tv.mymovies

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay

@Composable
fun PlayerScreen(m: PlayerModel) = CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
    LaunchedEffect(m.touched, m.playing, m.page) { if (m.playing && m.page == null) { delay(4000); m.hideBar() } }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(!m.started, enter = fadeIn(), exit = fadeOut(tween(300))) { Cover(m) }
        if (m.started && m.buffering) Spinner(Modifier.align(Alignment.Center))
        AnimatedVisibility(m.started && (m.bar || !m.playing && !m.buffering), Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) { Bar(m) }
        m.page?.let { Panel(m, it, Modifier.align(Alignment.BottomEnd).padding(end = 48.dp, bottom = 118.dp)) }
        if (m.showStats && m.stats.isNotEmpty()) StatsOverlay(m.stats, Modifier.align(Alignment.TopStart).padding(start = 24.dp, top = 20.dp))
    }
}

@Composable
private fun StatsOverlay(text: String, modifier: Modifier = Modifier) = Column(
    modifier.widthIn(max = 640.dp).background(Color.Black.copy(alpha = .68f), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 8.dp),
    Arrangement.spacedBy(2.dp),
) {
    text.lines().forEach { Label(it, 12, color = Color.White.copy(alpha = .92f), weight = 600, line = 1.2f, maxLines = 2) }
}

@Composable
private fun Cover(m: PlayerModel) = Box(Modifier.fillMaxSize().background(Ground)) {
    AsyncImage(Tmdb.image(m.movie.backdrop ?: m.movie.poster, "w1280"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, alpha = .45f)
    Column(Modifier.align(Alignment.BottomStart).padding(48.dp).width(640.dp), Arrangement.spacedBy(8.dp)) {
        Label(m.movie.title, 40, weight = 700, line = 1.05f, maxLines = 2)
        val p = m.problem
        if (p == null) { Meta(m.movie.meta, 16); Spinner(Modifier.padding(top = 10.dp)) }
        else {
            Label(p.title, 20, weight = 600)
            if (p.hint.isNotEmpty()) Label(p.hint, 16, color = Soft, maxLines = 3)
            Box(
                Modifier.padding(top = 10.dp).focusable(true, "Retry").height(40.dp).background(Color.White, CircleShape).padding(horizontal = 24.dp),
                Alignment.Center,
            ) { Label("Retry", 16, color = Ground, weight = 700) }
            Label("Press Back to return.", 16, color = Soft)
        }
    }
}

@Composable
private fun Spinner(modifier: Modifier = Modifier) {
    val turn by rememberInfiniteTransition(label = "spin").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "spin")
    Canvas(modifier.size(32.dp)) { rotate(turn) { drawArc(Color.White, 0f, 270f, false, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round), topLeft = Offset(2.dp.toPx(), 2.dp.toPx()), size = Size(size.width - 4.dp.toPx(), size.height - 4.dp.toPx())) } }
}

@Composable
private fun Bar(m: PlayerModel) = Column(
    Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .88f)))).padding(start = 48.dp, end = 48.dp, top = 70.dp, bottom = 30.dp),
) {
    Label(m.movie.title, 26, weight = 700)
    Meta(m.movie.meta, 14)
    Spacer(Modifier.height(14.dp))
    val onLine = m.focus == PlayerModel.Focus.TIMELINE && m.page == null
    val done = if (m.duration > 0) (m.position / m.duration).toFloat().coerceIn(0f, 1f) else 0f
    val loaded = if (m.duration > 0) (m.buffered / m.duration).toFloat().coerceIn(0f, 1f) else 0f
    Canvas(Modifier.fillMaxWidth().height(14.dp).semantics { contentDescription = "Timeline"; selected = onLine }) {
        val y = size.height / 2
        val w = (if (onLine) 6 else 4).dp.toPx()
        fun line(to: Float, c: Color) = drawLine(c, Offset(0f, y), Offset(size.width * to, y), w, StrokeCap.Round)
        line(1f, Color.White.copy(alpha = .25f)); line(loaded, Color.White.copy(alpha = .4f)); line(done, Color.White)
        if (onLine) drawCircle(Color.White, 7.dp.toPx(), Offset(size.width * done, y))
    }
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        m.buttons.forEachIndexed { i, name ->
            if (i == 3) { Label("${PlayerLogic.clock(m.position)} / ${PlayerLogic.clock(m.duration)}", 14, Modifier.padding(start = 8.dp), weight = 600); Spacer(Modifier.weight(1f)) }
            val on = m.focus == PlayerModel.Focus.BUTTONS && m.button == i && m.page == null
            Box(
                Modifier.focusable(on, if (i == 0 && m.playing) "Pause" else name).height(40.dp).widthIn(min = 40.dp).background(if (on) Color.White else Color.Transparent, CircleShape),
                Alignment.Center,
            ) {
                val tint = if (on) Ground else Color.White
                when (i) {
                    0 -> Icon(if (m.playing) PAUSE else PLAY, tint)
                    1 -> Label("-${m.skipSeconds}", 16, color = tint, weight = 700)
                    2 -> Label("+${m.skipSeconds}", 16, color = tint, weight = 700)
                    3 -> Icon(CAPTIONS, tint)
                    else -> Icon(SLIDERS, tint)
                }
            }
        }
    }
}

private const val PLAY = "M8 5v14l11-7z"
private const val PAUSE = "M6 5h4v14H6zM14 5h4v14h-4z"
private const val CAPTIONS = "M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2zM4 7v10h16V7zM6 13h5v2H6zM13 13h5v2h-5zM6 9.500h8v2H6z"
private const val SLIDERS = "M3 6h10v2H3zM17 6h4v2h-4zM13.500 4h3v6h-3zM3 16h4v2H3zM11 16h10v2H11zM7.500 14h3v6h-3z"

@Composable
private fun Icon(path: String, tint: Color) {
    val shape = remember(path) { PathParser().parsePathString(path).toPath().apply { fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd } }
    Canvas(Modifier.size(24.dp)) { scale(size.width / 24f, Offset.Zero) { drawPath(shape, tint) } }
}

@Composable
private fun Panel(m: PlayerModel, page: Page, modifier: Modifier) {
    m.tracks // redraw when tracks change
    Column(modifier.width(340.dp).background(Color(0xF22C2C2E), RoundedCornerShape(16.dp)).padding(14.dp)) {
        Label(page.title, 18, Modifier.padding(start = 6.dp, bottom = 10.dp), weight = 700)
        if (page == Page.MAIN) {
            m.tiles.chunked(2).forEachIndexed { r, pair ->
                Row(Modifier.padding(bottom = 8.dp), Arrangement.spacedBy(8.dp)) {
                    pair.forEachIndexed { c, p -> Tile(p.title, m.current(p), m.item == r * 2 + c, Modifier.weight(1f)) }
                }
            }
            m.mainRows.forEachIndexed { i, name ->
                Item(name, m.item == m.tiles.size + i) { tint, on ->
                    when (i) {
                        0 -> Switch(m.subtitlesOn(), on)
                        3 -> Switch(m.showStats, on)
                        else -> Label("›", 20, color = tint)
                    }
                }
            }
        } else {
            val options = m.options(page)
            if (options.isEmpty()) Label("This film has none.", 16, Modifier.padding(6.dp), color = Soft)
            val list = rememberLazyListState((m.item - 3).coerceAtLeast(0))
            LaunchedEffect(m.item) { list.animateScrollToItem((m.item - 3).coerceAtLeast(0)) }
            LazyColumn(Modifier.heightIn(max = 252.dp), list, userScrollEnabled = false) {
                itemsIndexed(options) { i, o -> Item(o.label, m.item == i) { tint, _ -> if (o.selected) Box(Modifier.size(8.dp).background(tint, CircleShape)) } }
            }
        }
    }
}

@Composable
private fun Tile(name: String, value: String, on: Boolean, modifier: Modifier) = Column(
    modifier.semantics { contentDescription = "$name, $value"; selected = on }
        .background(if (on) Color.White else Color.White.copy(alpha = .07f), RoundedCornerShape(12.dp))
        .border(1.dp, Color.White.copy(alpha = .1f), RoundedCornerShape(12.dp)).padding(12.dp, 10.dp),
) {
    Label(name, 13, color = if (on) Color(0xFF48484A) else Soft, weight = 600)
    Label(value, 17, Modifier.padding(top = 4.dp), color = if (on) Ground else Color.White, weight = 700)
}

@Composable
private fun Item(name: String, on: Boolean, end: @Composable (Color, Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().height(42.dp).semantics { selected = on }.background(if (on) Color.White else Color.Transparent, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    val tint = if (on) Ground else Color.White
    Label(name, 16, Modifier.weight(1f), color = tint, weight = 600)
    end(tint, on)
}

@Composable
private fun Switch(checked: Boolean, on: Boolean) {
    val track = if (checked) (if (on) Ground else Color.White) else Color.Gray.copy(alpha = .5f)
    Box(Modifier.size(38.dp, 22.dp).background(track, CircleShape).padding(3.dp), if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.size(16.dp).background(if (checked && !on) Ground else Color.White, CircleShape))
    }
}
