package tv.mymovies

import android.animation.ValueAnimator
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal val Ground = Color(0xFF1A1A1A)
/** Behind every screen except the player, which keeps [Ground]. */
private val Night = Color(0xFF080808)
private val Panel = Color(0xFF2C2C2E)
internal val Soft = Color(0xFFD1D1D6)
private val Grey = Color(0xFFA1A1A6)
private val Margin = 48.dp
private val Bright = Color(0xFFC7C7CC)
private val CardShape = RoundedCornerShape(6.dp)
private val RowHeight = 196.dp
private const val SLIDE_MS = 7000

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
    val spot = model.spot
    val screen = spot.screen
    // Layout is fixed for a TV, so the system font size must not break it.
    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
        Box(Modifier.fillMaxSize().background(Night)) {
            when (screen) {
                is Screen.Detail -> key(spot) { DetailScreen(model, screen.movie) }
                Screen.Search -> SearchScreen(model)
                else -> BrowseScreen(model)
            }
            if (screen !is Screen.Detail) TopMenu(model)
        }
    }
}

@Composable
private fun TopMenu(model: AppModel) {
    val spot = model.spot
    val current = when (spot.screen) { Screen.MyList -> 1; Screen.Search -> 2; else -> 0 }
    Row(Modifier.fillMaxWidth().padding(start = Margin, end = Margin, top = 24.dp), Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
        model.tabs.forEachIndexed { i, name -> TextItem(name, spot.line == 0 && spot.col == i, 14, if (i == current) Color.White else Bright) }
        Spacer(Modifier.weight(1f))
        var now by remember { mutableStateOf(LocalTime.now()) }
        LaunchedEffect(Unit) { while (true) { now = LocalTime.now(); delay(10_000) } }
        Label(now.format(DateTimeFormatter.ofPattern("HH:mm")), 14)
    }
}

/** Marks the focused text or icon with a thin line under it. */
private fun Modifier.underline(on: Boolean, color: Color = Color.White) =
    if (!on) this else drawBehind { drawRect(color, Offset(0f, size.height - 1.dp.toPx()), size.copy(height = 1.dp.toPx())) }

@Composable
private fun TextItem(text: String, on: Boolean, size: Int, color: Color = Bright) = Box(
    Modifier.height(24.dp).underline(on).semantics { selected = on }, Alignment.Center,
) { Label(text, size, color = if (on) Color.White else color) }

private const val BACK = "M15 5l-7 7 7 7"
private const val DOWN = "M5 9l7 7 7-7"
private const val PLUS = "M12 5v14M5 12h14"
private const val CHECK = "M5 12.500l4.500 4.500L19 7.500"
private const val SEARCH = "M10.500 4a6.500 6.500 0 1 0 0 13a6.500 6.500 0 0 0 0-13zM15.400 15.400L20 20"
private const val PLAY = "M7 4l13 8-13 8z"

@Composable
private fun Icon(path: String, size: Dp, color: Color, modifier: Modifier = Modifier, line: Float = 1.8f) {
    val shape = remember(path) { PathParser().parsePathString(path).toPath() }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, Offset.Zero) {
            if (line == 0f) drawPath(shape, color) else drawPath(shape, color, style = Stroke(line, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Large artwork. Waits for the remote to rest before loading, so fast scrolling stays smooth. */
@Composable
private fun Backdrop(movie: Movie?, modifier: Modifier, wait: Long, fade: Int, shade: Modifier) {
    var shown by remember { mutableStateOf(movie) }
    LaunchedEffect(movie) { delay(wait); shown = movie }
    Box(modifier) {
        Crossfade(shown, animationSpec = tween(fade), label = "backdrop") {
            AsyncImage(Tmdb.image(it?.backdrop ?: it?.poster, "w1280"), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize().then(shade))
    }
}

private fun across(vararg stops: Pair<Float, Float>) = Brush.horizontalGradient(*stops.map { it.first to Night.copy(alpha = it.second) }.toTypedArray())
private fun down(vararg stops: Pair<Float, Float>) = Brush.verticalGradient(*stops.map { it.first to Night.copy(alpha = it.second) }.toTypedArray())

private val PreviewShade = Modifier.background(across(0f to 1f, .4f to .7f, .8f to .15f)).background(down(0f to .6f, .25f to 0f, .5f to 0f, 1f to 1f))
private val ShowcaseShade = Modifier.background(across(0f to .92f, .36f to .66f, .76f to 0f)).background(down(0f to .7f, .22f to 0f, .6f to 0f, 1f to .85f))

private val FilmShade = Modifier.background(across(0f to .94f, .42f to .84f, .78f to .3f, 1f to .12f)).background(down(0f to .6f, .22f to 0f, .45f to 0f, .8f to .8f, .96f to 1f))

private fun stars(rating: Double) = if (rating > 0) "★ " + String.format(Locale.US, "%.1f", rating) else ""

/** The rating, then plain facts. */
@Composable
private fun Info(rating: Double, parts: List<String>, size: Int = 13) = Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    if (rating > 0) Label(stars(rating), size)
    parts.filter { it.isNotEmpty() }.forEach { Label(it, size, color = Bright) }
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
    val show = model.showcase
    Box(Modifier.fillMaxSize()) {
        Crossfade(show, animationSpec = tween(350), label = "top") { if (it) Showcase(model) else Preview(model.hero) }
        // The rows wait below the screen while the showcase has it to itself.
        val drop by animateDpAsState(if (show) 240.dp else 0.dp, tween(450, easing = Smooth), label = "rows")
        key(spot) {
            val at = (spot.line - model.firstRow).coerceAtLeast(0)
            val list = rememberLazyListState(at)
            LaunchedEffect(at) { list.animateScrollToItem(at) }
            LazyColumn(
                Modifier.padding(top = 302.dp).fillMaxSize().graphicsLayer { translationY = drop.toPx() }, list, userScrollEnabled = false,
                contentPadding = PaddingValues(bottom = 60.dp),
            ) {
                itemsIndexed(rows) { i, row -> MovieRow(model, spot, i + model.firstRow, row) }
            }
        }
    }
}

private val Smooth = CubicBezierEasing(.4f, 0f, .1f, 1f)

@Composable
private fun Preview(m: Movie?) = Box(Modifier.fillMaxSize()) {
    Backdrop(m, Modifier.align(Alignment.TopEnd).size(700.dp, 395.dp), 180, 350, PreviewShade)
    if (m != null) Column(Modifier.padding(start = Margin, top = 94.dp).width(400.dp), Arrangement.spacedBy(9.dp)) {
        Label(m.title, 34, weight = 600, line = 1.04f, maxLines = 2)
        Info(m.rating, m.meta)
        Label(m.overview, 14, Modifier.width(340.dp), line = 1.4f, maxLines = 3)
    }
}

/** One popular film at a time, with a line per film on the left that fills until the next one. */
@Composable
private fun Showcase(model: AppModel) {
    val films = model.top
    val m = films.getOrNull(model.slide) ?: return
    val on = model.spot.line == 1
    val filled = remember { Animatable(0f) }
    LaunchedEffect(model.slide, model.showcase) {
        filled.snapTo(0f)
        // With animations turned off on the TV this would finish at once, so the films only change by remote.
        if (!ValueAnimator.areAnimatorsEnabled() || !model.showcase) filled.snapTo(1f)
        else { filled.animateTo(1f, tween(SLIDE_MS, easing = LinearEasing)); model.nextSlide() }
    }
    Box(Modifier.fillMaxSize()) {
        Backdrop(m, Modifier.fillMaxSize(), 0, 700, ShowcaseShade)
        Row(Modifier.padding(start = Margin, top = 200.dp).height(160.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.width(30.dp), Arrangement.spacedBy(5.dp)) {
                films.forEachIndexed { i, film ->
                    val now = i == model.slide
                    Canvas(Modifier.size(if (now && on) 3.dp else 1.5.dp, 28.dp).semantics { contentDescription = film.title; selected = now && on }) {
                        drawRect(Color.White.copy(alpha = .28f))
                        if (now) drawRect(Color.White.copy(alpha = if (on) 1f else .75f), size = size.copy(height = size.height * filled.value))
                    }
                }
            }
            Column(Modifier.width(430.dp).wrapContentHeight(unbounded = true), Arrangement.spacedBy(10.dp)) {
                Label("Popular right now", 13, color = Bright)
                Label(m.title, titleSize(m.title), weight = 600, line = 1.04f, maxLines = 2)
                Info(m.rating, m.meta)
                Label(m.overview, 14, Modifier.width(340.dp), line = 1.4f, maxLines = 2)
            }
        }
        Icon(DOWN, 16.dp, Color.White.copy(alpha = .6f), Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp))
    }
}

private fun titleSize(title: String) = if (title.length > 40) 26 else if (title.length > 26) 32 else 40

@Composable
private fun MovieRow(model: AppModel, spot: Spot, line: Int, row: Shelf) {
    Column(Modifier.height(RowHeight).padding(top = 4.dp)) {
        Label(row.name, 13, Modifier.padding(start = Margin).height(20.dp), color = Bright)
        Spacer(Modifier.height(10.dp))
        val list = follow(spot.colOn(line), if (row.wide) 3 else 6)
        LazyRow(
            state = list, userScrollEnabled = false, horizontalArrangement = Arrangement.spacedBy(14.dp),
            contentPadding = PaddingValues(horizontal = Margin),
        ) {
            itemsIndexed(row.movies, key = { _, m -> m.id }) { i, m ->
                val on = spot.line == line && spot.col == i
                if (row.wide) WideCard(m, model.store.progressOf(m.id).takeIf { row.name == "Continue watching" }, on) else Card(m, on, Modifier.size(100.dp, 150.dp))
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

/** Used by the player. */
@Composable
internal fun Modifier.focusable(on: Boolean, title: String): Modifier {
    val scale by animateFloatAsState(if (on) 1.07f else 1f, tween(180), label = "focus")
    return zIndex(if (on) 1f else 0f).graphicsLayer { scaleX = scale; scaleY = scale }
        .semantics { contentDescription = title; selected = on }
}

@Composable
private fun Modifier.lift(on: Boolean, title: String): Modifier {
    val scale by animateFloatAsState(if (on) 1.04f else 1f, tween(180), label = "lift")
    return zIndex(if (on) 1f else 0f).graphicsLayer { scaleX = scale; scaleY = scale }
        .semantics { contentDescription = title; selected = on }
}

@Composable
private fun Art(path: String?, on: Boolean, modifier: Modifier, size: String, content: @Composable BoxScope.() -> Unit = {}) {
    Box(modifier.clip(CardShape).background(Panel)) {
        AsyncImage(Tmdb.image(path, size), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        content()
        if (on) Box(Modifier.fillMaxSize().border(1.5.dp, Color.White, CardShape))
    }
}

private val CardShade = Brush.verticalGradient(.4f to Color.Transparent, .72f to Color.Black.copy(alpha = .6f), 1f to Color.Black.copy(alpha = .85f))
private val Movie.mainGenre get() = genres.substringBefore(",")

@Composable
private fun Card(m: Movie, on: Boolean, modifier: Modifier) = Art(m.poster ?: m.backdrop, on, Modifier.lift(on, m.title).then(modifier), "w342") {
    Column(Modifier.fillMaxSize().background(CardShade).padding(8.dp, 9.dp), Arrangement.Bottom) {
        // Posters carry their own title.
        if (m.poster == null) Label(m.title, 12, Modifier.padding(bottom = 4.dp), weight = 600, line = 1.1f, maxLines = 4)
        if (m.rating > 0) Label(stars(m.rating), 11)
        Label(m.mainGenre, 11, color = Soft)
    }
}

@Composable
private fun WideCard(m: Movie, p: Progress?, on: Boolean) = Column(Modifier.width(178.dp).lift(on, m.title)) {
    Art(m.backdrop ?: m.poster, on, Modifier.size(178.dp, 100.dp), "w500") {
        if (p != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).background(Color.Black.copy(alpha = .5f))) {
            Box(Modifier.fillMaxWidth(p.fraction).fillMaxHeight().background(Color.White))
        }
    }
    Label(m.title, 12, Modifier.padding(top = 7.dp))
    Info(m.rating, listOf(if (p != null) "${Tmdb.runtime(((p.duration - p.position) / 60).toInt().coerceAtLeast(1))} left" else m.year), 11)
    Label(m.mainGenre, 11, color = Grey)
}

@Composable
private fun Notice(model: AppModel) {
    val (title, text) = when {
        !model.store.ready -> "Finish setting up" to "Press OK to enter your server address and TMDB key."
        model.spot.screen == Screen.MyList -> "My List is empty" to "Open a film and choose + to add it."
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
    val more = spot.line == 2
    val density = LocalDensity.current
    var top by remember { mutableStateOf(382.dp) }
    val moved by animateFloatAsState(if (more) 1f else 0f, tween(700, easing = Smooth), label = "page")
    Box(Modifier.fillMaxSize()) {
        Backdrop(m, Modifier.fillMaxSize(), 0, 0, FilmShade)
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = moved }.background(Night.copy(alpha = .7f)))
        Column(
            Modifier.wrapContentHeight(Alignment.Top, unbounded = true).padding(start = Margin, top = 88.dp)
                .graphicsLayer { translationY = -moved * (top - 142.dp).toPx() },
        ) {
            Row(Modifier.heightIn(min = 382.dp).padding(bottom = 12.dp).onSizeChanged { top = with(density) { it.height.toDp() } + 12.dp }) {
                About(model, m, d, spot)
            }
            val similar = d?.similar.orEmpty()
            if (similar.isNotEmpty()) Column(Modifier.graphicsLayer { alpha = .7f + .3f * moved }) {
                Label("More like this", 13, Modifier.height(20.dp), color = Bright)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    similar.forEachIndexed { i, s -> Card(s, more && spot.col == i, Modifier.size(132.dp, 198.dp)) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(110.dp).graphicsLayer { alpha = moved }.background(down(.2f to 1f, 1f to 0f)))
        val back = spot.line == 0
        Row(
            Modifier.padding(start = Margin, top = 24.dp).graphicsLayer { alpha = 1 - moved }.height(24.dp).underline(back)
                .semantics(mergeDescendants = true) { selected = back },
            Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
        ) {
            Icon(BACK, 12.dp, if (back) Color.White else Bright, line = 2f)
            Label(model.backName, 14, color = if (back) Color.White else Bright)
        }
    }
}

@Composable
private fun About(model: AppModel, m: Movie, d: Details?, spot: Spot) = Column(Modifier.width(586.dp)) {
    Label(m.title, titleSize(m.title), weight = 600, line = 1.04f, maxLines = 2)
    Spacer(Modifier.height(10.dp))
    Info(m.rating.takeIf { it > 0 } ?: d?.rating ?: 0.0, listOf(m.year, d?.runtime.orEmpty(), d?.certificate.orEmpty(), d?.genres?.ifEmpty { null } ?: m.genres))
    if (!spot.onServer) Label("This film isn't on your server yet.", 14, Modifier.padding(top = 10.dp), weight = 600)
    Spacer(Modifier.height(20.dp))
    Row(Modifier.height(30.dp), Arrangement.spacedBy(20.dp), Alignment.CenterVertically) {
        model.actions().forEachIndexed { i, a ->
            val on = spot.line == 1 && spot.col == i
            when (a.kind) {
                Action.Kind.MAIN -> PlayButton(a.label, on)
                Action.Kind.TEXT -> TextItem(a.label, on, 13)
                else -> Box(Modifier.size(24.dp).underline(on).semantics { contentDescription = a.label; selected = on }, Alignment.Center) {
                    Icon(if (a.kind == Action.Kind.ADDED) CHECK else PLUS, 18.dp, if (on) Color.White else Bright)
                }
            }
        }
        model.store.progressOf(m.id)?.let { Label("${Tmdb.runtime(((it.duration - it.position) / 60).toInt().coerceAtLeast(1))} left", 13, color = Grey) }
    }
    Label(m.overview, 14, Modifier.padding(top = 20.dp).width(490.dp), line = 1.45f, maxLines = 5)
    if (d == null) return@Column
    if (d.cast.isNotEmpty()) {
        Label("Cast", 12, Modifier.padding(top = 18.dp, bottom = 6.dp), color = Grey)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            d.cast.forEach { p -> Column(Modifier.width(107.dp)) { Label(p.name, 12); Label(p.role, 11, color = Grey) } }
        }
    }
    Row(Modifier.padding(top = 14.dp), Arrangement.spacedBy(12.dp)) {
        d.facts.forEach { (name, value) -> Column(Modifier.weight(1f)) { Label(name, 12, color = Grey); Label(value, 12, Modifier.padding(top = 2.dp), maxLines = 2) } }
    }
}

@Composable
private fun PlayButton(label: String, on: Boolean) = Row(
    Modifier.height(30.dp).background(if (on) Color.White else Color.Transparent, RoundedCornerShape(4.dp)).border(1.dp, Color.White, RoundedCornerShape(4.dp))
        .padding(start = 11.dp, end = 14.dp).semantics(mergeDescendants = true) { selected = on },
    Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
) {
    val ink = if (on) Ground else Color.White
    Icon(PLAY, 13.dp, ink, line = 0f)
    Label(label, 14, color = ink, weight = 600)
}

@Composable
private fun SearchScreen(model: AppModel) {
    val spot = model.spot
    Box(Modifier.fillMaxSize()) {
        SearchBar(model, spot.line == 1)
        Column(Modifier.padding(start = Margin, top = 139.dp), Arrangement.spacedBy(4.dp)) {
            CATEGORIES.forEachIndexed { i, c -> TextItem(c.name, spot.line == 2 && spot.col == i, 14, if (i == model.category) Color.White else Grey) }
        }
        val category = CATEGORIES[model.category]
        val inside = if (category.id == null) "" else " in ${category.name}"
        val heading = when {
            model.searchError != null -> model.searchError!!
            model.query.isBlank() -> if (category.id == null) "Popular films" else category.name
            model.searching -> "Searching"
            model.results.isEmpty() -> "No films match “${model.query.trim()}”$inside."
            else -> "Results$inside"
        }
        Label(heading, 13, Modifier.padding(start = 230.dp, top = 140.dp), color = Bright)
        val row = if (spot.line == 3) spot.col / AppModel.GRID else 0
        val grid = rememberLazyGridState(((row - 1).coerceAtLeast(0)) * AppModel.GRID)
        LaunchedEffect(row, model.results) { grid.animateScrollToItem((row - 1).coerceAtLeast(0) * AppModel.GRID) }
        LazyVerticalGrid(
            GridCells.Fixed(AppModel.GRID), Modifier.padding(start = 220.dp, end = 38.dp, top = 162.dp).fillMaxSize(), grid, userScrollEnabled = false,
            contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 10.dp, bottom = 40.dp),
            horizontalArrangement = Arrangement.spacedBy(13.dp), verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            itemsIndexed(model.results, key = { _, m -> m.id }) { i, m -> Card(m, spot.line == 3 && spot.col == i, Modifier.fillMaxWidth().aspectRatio(2 / 3f)) }
        }
    }
}

@Composable
private fun SearchBar(model: AppModel, on: Boolean) = Row(
    Modifier.padding(start = Margin, end = Margin, top = 72.dp).fillMaxWidth().height(40.dp)
        .underline(true, if (on) Color.White else Color.White.copy(alpha = .22f)).semantics { contentDescription = "Search movies"; selected = on },
    Arrangement.spacedBy(11.dp), Alignment.CenterVertically,
) {
    Icon(SEARCH, 17.dp, if (on) Color.White else Grey)
    // The field exists only while typing, so it can't take focus or open the keyboard by itself.
    if (model.typing) {
        val text = rememberTextFieldState(model.query)
        val focus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit) { focus.requestFocus(); keyboard?.show() }
        LaunchedEffect(text) { snapshotFlow { text.text.toString() }.drop(1).collect(model::type) }
        BasicTextField(
            text, Modifier.weight(1f).focusRequester(focus), lineLimits = TextFieldLineLimits.SingleLine, cursorBrush = SolidColor(Color.White),
            textStyle = TextStyle(color = Color.White, fontSize = 17.sp, fontFamily = SourceSans),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), onKeyboardAction = { model.typed() },
        )
    } else Label(model.query.ifEmpty { "Search movies" }, 17, color = if (on || model.query.isNotEmpty()) Color.White else Grey)
}
