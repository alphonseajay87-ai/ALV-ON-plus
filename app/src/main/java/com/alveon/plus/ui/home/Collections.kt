package com.alveon.plus.ui.home

/** One Marvel film: TMDB id plus its title (the id survives translated titles, the title survives wrong matches). */
private data class McuFilm(val id: Int, val title: String)

/** The Marvel Cinematic Universe in story (timeline) order, as Marvel lists it. */
private val MCU_TIMELINE = listOf(
    McuFilm(1771, "Captain America: The First Avenger"),
    McuFilm(299537, "Captain Marvel"),
    McuFilm(1726, "Iron Man"),
    McuFilm(10138, "Iron Man 2"),
    McuFilm(1724, "The Incredible Hulk"),
    McuFilm(10195, "Thor"),
    McuFilm(24428, "The Avengers"),
    McuFilm(76338, "Thor: The Dark World"),
    McuFilm(68721, "Iron Man 3"),
    McuFilm(100402, "Captain America: The Winter Soldier"),
    McuFilm(118340, "Guardians of the Galaxy"),
    McuFilm(283995, "Guardians of the Galaxy Vol. 2"),
    McuFilm(99861, "Avengers: Age of Ultron"),
    McuFilm(102899, "Ant-Man"),
    McuFilm(271110, "Captain America: Civil War"),
    McuFilm(497698, "Black Widow"),
    McuFilm(284054, "Black Panther"),
    McuFilm(315635, "Spider-Man: Homecoming"),
    McuFilm(284052, "Doctor Strange"),
    McuFilm(284053, "Thor: Ragnarok"),
    McuFilm(363088, "Ant-Man and the Wasp"),
    McuFilm(299536, "Avengers: Infinity War"),
    McuFilm(299534, "Avengers: Endgame"),
    McuFilm(429617, "Spider-Man: Far From Home"),
    McuFilm(566525, "Shang-Chi and the Legend of the Ten Rings"),
    McuFilm(524434, "Eternals"),
    McuFilm(634649, "Spider-Man: No Way Home"),
    McuFilm(453395, "Doctor Strange in the Multiverse of Madness"),
    McuFilm(505642, "Black Panther: Wakanda Forever"),
    McuFilm(616037, "Thor: Love and Thunder"),
    McuFilm(640146, "Ant-Man and the Wasp: Quantumania"),
    McuFilm(447365, "Guardians of the Galaxy Vol. 3"),
    McuFilm(609681, "The Marvels"),
    McuFilm(533535, "Deadpool & Wolverine"),
    McuFilm(822119, "Captain America: Brave New World"),
    McuFilm(986056, "Thunderbolts*"),
    McuFilm(617126, "The Fantastic Four: First Steps"),
)

private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "").removePrefix("marvels")

private val mcuByTitle = MCU_TIMELINE.associateBy { norm(it.title) }
private val mcuById = MCU_TIMELINE.associateBy { it.id }

private fun mcuIndex(item: HomeItem): Int? {
    val film = mcuById[item.info?.tmdbId ?: 0] ?: mcuByTitle[norm(item.title)] ?: return null
    return MCU_TIMELINE.indexOf(film)
}

/** The Marvel films you own, in story order. Empty if you have fewer than two. */
fun marvelTimeline(movies: List<HomeItem>): List<HomeItem> =
    movies.mapNotNull { m -> mcuIndex(m)?.let { it to m } }
        .sortedBy { it.first }
        .map { it.second }
        .takeIf { it.size >= 2 }
        .orEmpty()

/**
 * Sagas such as "Rocky Collection": every TMDB collection that has at least two films in your
 * library, films in release order. Collections made only of Marvel films are left to the Marvel row.
 */
fun sagaRows(movies: List<HomeItem>): List<Pair<String, List<HomeItem>>> =
    movies.filter { (it.info?.collectionId ?: 0) != 0 }
        .groupBy { it.info!!.collectionId }
        .values
        .filter { it.size >= 2 }
        .filterNot { group -> group.all { mcuIndex(it) != null } }
        .map { group ->
            val ordered = group.sortedWith(
                compareBy({ it.info?.releaseDate.orEmpty().ifBlank { it.info?.year.orEmpty() + "-99-99" } }, { it.title }),
            )
            (group.first().info?.collectionName.orEmpty()) to ordered
        }
        .filter { it.first.isNotBlank() }
        .sortedBy { it.first.lowercase() }
