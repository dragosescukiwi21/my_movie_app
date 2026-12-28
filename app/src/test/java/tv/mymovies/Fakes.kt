package tv.mymovies

val FILMS = listOf(
    "Furiosa: A Mad Max Saga" to 0xFFE07B34, "Dune: Part Two" to 0xFFD8A468, "Oppenheimer" to 0xFF7A2A12, "Blade Runner 2049" to 0xFFD9652A,
    "Interstellar" to 0xFF27405C, "Arrival" to 0xFF9DB0B4, "Alien" to 0xFF16302A, "The Grand Budapest Hotel" to 0xFFF0B7B0,
    "Parasite" to 0xFF7E9A84, "Spirited Away" to 0xFF26406F,
).mapIndexed { i, (t, _) ->
    Movie(i + 1, t, "20${10 + i}", "Taken from her home as a child, a driver spends years among rival warlords planning her way back across the desert.", "/p${i + 1}.jpg", "/b${i + 1}.jpg", "Action, Adventure")
}

class FakeCatalog(var missing: Set<Int> = emptySet(), var fail: String? = null) : Catalog {
    override suspend fun home(): List<Shelf> {
        fail?.let { throw CatalogError(it) }
        return listOf(Shelf("Popular this week", FILMS), Shelf("Top rated", FILMS.reversed()), Shelf("Comedy", FILMS.take(4)))
    }
    override suspend fun search(query: String) = FILMS.filter { it.title.contains(query, true) }
    override suspend fun details(id: Int) = Details("2h 28m", "Action, Adventure", FILMS.filter { it.id != id }.take(5))
    override suspend fun onServer(id: Int) = id !in missing
}
