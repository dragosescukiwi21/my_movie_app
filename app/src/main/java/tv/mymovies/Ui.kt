package tv.mymovies

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter

internal val Ground = Color(0xFF1A1A1A)
private val Panel = Color(0xFF2C2C2E)
internal val Soft = Color(0xFFD1D1D6)
private val Grey = Color(0xFFA1A1A6)
private val Margin = 48.dp
private val CardShape = RoundedCornerShape(12.dp)
private val Pill = RoundedCornerShape(50)
private val RowHeight = 196.dp

@OptIn(ExperimentalTextApi::class)
private val SourceSans = FontFamily(listOf(400, 600, 700).map {
    Font(R.font.source_sans, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it)))
})

@Composable
internal fun Label(
    text: String, size: Int, modifier: Modifier = Modifier, color: Color = Color.White,
    weight: Int = 400, line: Float = 1.25f, maxLines: Int = 1,
) = BasicText(
    text, modifier,
    TextStyle(color = color, fontSize = size.sp, fontWeight = FontWeight(weight), fontFamily = SourceSans, lineHeight = (size * line).sp),
    overflow = TextOverflow.Ellipsis, maxLines = maxLines,
)

@Composable
fun App(model: AppModel) {
    val screen = model.spot.screen
    // Layout is fixed for a TV, so the system font size must not break it.
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
        Box(Modifier.fillMaxSize().background(Ground)) {
            when (screen) {
                is Screen.Detail -> DetailScreen(model, screen.movie)
                Screen.Search -> SearchScreen(model)
                else -> BrowseScreen(model)
            }
            TopMenu(model)
        }
    }
}

@Composable
private fun TopMenu(model: AppModel) {
    val spot = model.spot
    val current = when (spot.screen) { Screen.MyList -> 1; Screen.Search -> 2; is Screen.Detail -> -1; else -> 0 }
    Row(Modifier.fillMaxWidth().padding(start = 34.dp, end = Margin, top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
        model.tabs.forEachIndexed { i, name ->
            val on = spot.line == 0 && spot.col == i
            val back = if (on) Color.White else if (i == current) Color.White.copy(alpha = .18f) else Color.Transparent
            Label(
                name, 16, Modifier.padding(end = 4.dp).background(back, Pill).padding(horizontal = 14.dp, vertical = 5.dp)
                    .semantics { selected = on },
                color = if (on) Ground else Color.White, weight = 600,
            )
        }
        Spacer(Modifier.weight(1f))
        var now by remember { mutableStateOf(LocalTime.now()) }
        LaunchedEffect(Unit) { while (true) { now = LocalTime.now(); delay(10_000) } }
        Label(now.format(DateTimeFormatter.ofPattern("HH:mm")), 16)
    }
}

/** Large artwork that fades into the background, so text on the left and rows below stay readable. */
@Composable
private fun Backdrop(movie: Movie?, modifier: Modifier) {
    // Wait for the remote to rest before loading, so fast scrolling stays smooth.
    var shown by remember { mutableStateOf(movie) }
    LaunchedEffect(movie) { delay(180); shown = movie }
    Box(modifier) {
        Crossfade(shown, animationSpec = tween(350), label = "backdrop") {
            AsyncImage(Tmdb.image(it?.backdrop ?: it?.poster, "w1280"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize()
            .background(Brush.horizontalGradient(0f to Ground, .34f to Ground.copy(alpha = .8f), .75f to Color.Transparent))
            .background(Brush.verticalGradient(0f to Ground.copy(alpha = .7f), .2f to Color.Transparent, .54f to Color.Transparent, 1f to Ground)))
    }
}

@Composable
internal fun Meta(parts: List<String>, size: Int) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    parts.filter { it.isNotEmpty() }.forEach { Label(it, size, color = Soft) }
}

@Composable
private fun BrowseScreen(model: AppModel) {
    val spot = model.spot
    val rows = model.rows
    if (rows.isEmpty()) return Notice(model)
    Box(Modifier.fillMaxSize()) {
        Backdrop(model.hero, Modifier.align(Alignment.TopEnd).size(700.dp, 395.dp))
        model.hero?.let { m ->
            Column(Modifier.padding(start = Margin, top = 82.dp).width(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Label(m.title, 40, weight = 700, line = 1.02f, maxLines = 2)
                Meta(m.meta, 14)
                Label(m.overview, 15, Modifier.width(370.dp), line = 1.35f, maxLines = 3)
            }
        }
        key(spot) {
            val list = rememberLazyListState((spot.line - 1).coerceAtLeast(0))
            LaunchedEffect(spot.line) { list.animateScrollToItem((spot.line - 1).coerceAtLeast(0)) }
            LazyColumn(
                Modifier.padding(top = 302.dp).fillMaxSize(), list, userScrollEnabled = false,
                contentPadding = PaddingValues(bottom = 60.dp),
            ) {
                itemsIndexed(rows) { i, row -> MovieRow(model, spot, i + 1, row) }
            }
        }
    }
}

@Composable
private fun MovieRow(model: AppModel, spot: Spot, line: Int, row: Shelf) {
    Column(Modifier.height(RowHeight).padding(top = 4.dp)) {
        Label(row.name, 16, Modifier.padding(start = Margin), weight = 600)
        Spacer(Modifier.height(10.dp))
        val list = follow(spot.colOn(line), if (row.wide) 3 else 6)
        LazyRow(
            state = list, userScrollEnabled = false, horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = Margin),
        ) {
            itemsIndexed(row.movies, key = { _, m -> m.id }) { i, m ->
                val on = spot.line == line && spot.col == i
                if (row.wide) ProgressCard(m, model.store.progressOf(m.id), on) else Card(m, on, 100.dp, 150.dp)
            }
        }
    }
}

/** Scrolls a row so the focused card stays visible once it passes [keep] cards. */
@Composable
private fun follow(col: Int, keep: Int): LazyListState {
    val list = rememberLazyListState((col - keep).coerceAtLeast(0))
    LaunchedEffect(col) { list.animateScrollToItem((col - keep).coerceAtLeast(0)) }
    return list
}

@Composable
internal fun Modifier.focusable(on: Boolean, title: String): Modifier {
    val scale by animateFloatAsState(if (on) 1.07f else 1f, tween(180), label = "focus")
    return zIndex(if (on) 1f else 0f).graphicsLayer { scaleX = scale; scaleY = scale }
        .semantics { contentDescription = title; selected = on }
}

@Composable
private fun Art(m: Movie, on: Boolean, width: Dp, height: Dp, wide: Boolean, content: @Composable BoxScope.() -> Unit = {}) {
    val path = if (wide) m.backdrop ?: m.poster else m.poster ?: m.backdrop
    Box(Modifier.size(width, height).clip(CardShape).background(Panel)) {
        AsyncImage(Tmdb.image(path, if (wide) "w500" else "w342"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        content()
        if (on) Box(Modifier.fillMaxSize().border(2.dp, Color.White, CardShape))
    }
}

@Composable
private fun Card(m: Movie, on: Boolean, width: Dp, height: Dp) = Box(Modifier.focusable(on, m.title)) {
    Art(m, on, width, height, wide = false) {
        if (m.poster == null) Label(m.title, 13, Modifier.align(Alignment.BottomStart).padding(9.dp), weight = 700, line = 1.1f, maxLines = 4)
    }
}

@Composable
private fun ProgressCard(m: Movie, p: Progress?, on: Boolean) = Column(Modifier.width(178.dp).focusable(on, m.title)) {
    Art(m, on, 178.dp, 100.dp, wide = true) {
        Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 10.dp, vertical = 9.dp).fillMaxWidth().height(3.dp).background(Color.Black.copy(alpha = .55f), Pill)) {
            Box(Modifier.fillMaxWidth(p?.fraction ?: 0f).fillMaxHeight().background(Color.White, Pill))
        }
    }
    Label(m.title, 13, Modifier.padding(top = 7.dp), weight = 600)
    if (p != null) Label("${Tmdb.runtime(((p.duration - p.position) / 60).toInt().coerceAtLeast(1))} left", 12, color = Grey)
}

@Composable
private fun Notice(model: AppModel) {
    val (title, text) = when {
        !model.store.ready -> "Finish setting up" to "Press OK to enter your server address and TMDB key."
        model.spot.screen == Screen.MyList -> "My List is empty" to "Open a film and choose Add to My List."
        model.error != null -> "Films didn't load" to model.error + " Press OK to try again."
        else -> "Loading films" to ""
    }
    Column(Modifier.fillMaxSize().padding(start = Margin), Arrangement.Center) {
        Label(title, 36, weight = 700)
        Spacer(Modifier.height(8.dp))
        Label(text, 18, Modifier.width(560.dp), color = Soft, line = 1.4f, maxLines = 3)
    }
}

@Composable
private fun DetailScreen(model: AppModel, m: Movie) {
    val spot = model.spot
    val d = spot.details
    Box(Modifier.fillMaxSize()) {
        Backdrop(m, Modifier.fillMaxSize())
        Column(Modifier.padding(start = Margin, top = 92.dp).width(450.dp)) {
            Label(m.title, 48, weight = 700, line = 1.02f, maxLines = 2)
            Spacer(Modifier.height(10.dp))
            Meta(listOf(m.year, d?.runtime.orEmpty(), d?.genres?.ifEmpty { null } ?: m.genres), 15)
            Spacer(Modifier.height(10.dp))
            Label(m.overview, 16, Modifier.width(390.dp), line = 1.35f, maxLines = if (spot.onServer) 3 else 2)
            if (!spot.onServer) Label("This film isn't on your server yet.", 16, Modifier.padding(top = 10.dp), weight = 600)
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                model.actions().forEachIndexed { i, a -> Button(a.label, spot.line == 1 && spot.col == i) }
            }
        }
        val similar = d?.similar.orEmpty()
        if (similar.isNotEmpty()) Column(Modifier.padding(start = Margin, top = 394.dp)) {
            Label("More like this", 16, weight = 600)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                similar.forEachIndexed { i, s ->
                    val on = spot.line == 2 && spot.col == i
                    Box(Modifier.focusable(on, s.title)) {
                        Art(s, on, 161.dp, 90.dp, wide = true) {
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.4f to Color.Transparent, 1f to Color.Black.copy(alpha = .8f))))
                            Label(s.title, 13, Modifier.align(Alignment.BottomStart).padding(10.dp, 8.dp), weight = 700, line = 1.1f, maxLines = 2)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Button(label: String, on: Boolean) = Box(
    Modifier.focusable(on, label).height(38.dp).widthIn(min = 100.dp)
        .background(if (on) Color.White else Panel.copy(alpha = .85f), Pill).padding(horizontal = 20.dp),
    Alignment.Center,
) { Label(label, 16, color = if (on) Ground else Color.White, weight = 600) }

@Composable
private fun SearchScreen(model: AppModel) {
    val spot = model.spot
    Column(Modifier.fillMaxSize().padding(top = 80.dp)) {
        Label(model.query.ifEmpty { "Search movies" }, 36, Modifier.padding(start = Margin), weight = 700, color = if (model.query.isEmpty()) Grey else Color.White)
        Spacer(Modifier.height(14.dp))
        model.keys.forEachIndexed { l, keys ->
            Row(Modifier.padding(start = Margin, bottom = 4.dp), Arrangement.spacedBy(3.dp)) {
                keys.forEachIndexed { i, k ->
                    val on = spot.line == l + 1 && spot.col == i
                    Box(
                        Modifier.focusable(on, k.label).size(if (k.wide) 72.dp else 30.dp, 32.dp).background(if (on) Color.White else Color.Transparent, RoundedCornerShape(8.dp)),
                        Alignment.Center,
                    ) { Label(k.label, 16, color = if (on) Ground else Color.White, weight = 600) }
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        val heading = when {
            model.query.isBlank() -> "Popular this week"
            model.searching -> "Searching"
            model.error != null -> model.error!!
            model.results.isEmpty() -> "No films match. Delete a letter to see more."
            else -> "Results"
        }
        Label(heading, 16, Modifier.padding(start = Margin), weight = 600)
        Spacer(Modifier.height(12.dp))
        LazyRow(
            state = follow(spot.colOn(3).coerceAtMost((model.results.size - 1).coerceAtLeast(0)), 4), userScrollEnabled = false,
            horizontalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(Margin, 8.dp),
        ) {
            itemsIndexed(model.results, key = { _, m -> m.id }) { i, m -> Card(m, spot.line == 3 && spot.col == i, 134.dp, 201.dp) }
        }
    }
}
