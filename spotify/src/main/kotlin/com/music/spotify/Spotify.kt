// Catalogue and library operations adapted from Myspoti (https://github.com/kota-zo/myspoti), GPL-3.0.
package com.music.spotify

import com.music.spotify.models.*
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.delay
import kotlinx.serialization.json.*

object Spotify {
    @Volatile
    var accessToken: String? = null

    /** Spotify can ask for a pause of hours; nobody waits that long on a screen. */
    private const val MAX_RETRY_WAIT_SEC = 3L

    private const val GQL_URL = "https://api-partner.spotify.com/pathfinder/v2/query"

    /** The browser identity of this install; the app sets it so that every Spotify request shows the same one. */
    @Volatile
    var userAgent: String = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/155.0.0.0 Safari/537.36"

    private val json = Json {
        isLenient = true
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    private val gqlClient by lazy {
        HttpClient(OkHttp) {
            engine {
                config {
                    connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                    readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                    writeTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            defaultRequest {
                header("app-platform", "WebPlayer")
                header("Origin", "https://open.spotify.com")
                header("Referer", "https://open.spotify.com/")
                header("Accept", "application/json")
            }
            expectSuccess = false
        }
    }

    class SpotifyException(
        val statusCode: Int,
        override val message: String,
        val retryAfterSec: Long = 0,
    ) : Exception(message)

    // JSON parsing helpers
    private fun JsonObject.obj(key: String): JsonObject? =
        try { this[key]?.takeIf { it !is JsonNull }?.jsonObject } catch (_: Exception) { null }

    private fun JsonObject.str(key: String): String? =
        try { this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull } catch (_: Exception) { null }

    private fun JsonObject.int(key: String): Int? =
        try { this[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull } catch (_: Exception) { null }

    private fun JsonObject.arr(key: String): JsonArray? =
        try { this[key]?.takeIf { it !is JsonNull }?.jsonArray } catch (_: Exception) { null }

    private suspend fun graphqlPost(
        operationName: String,
        variables: JsonObject = buildJsonObject {},
    ): JsonObject {
        val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
        val sha256Hash = SpotifyHashProvider.getHash(operationName)
        val body = buildGqlBody(operationName, sha256Hash, variables)
        return executeGqlWithRetries(operationName, token, body)
    }

    private fun buildGqlBody(
        operationName: String,
        sha256Hash: String,
        variables: JsonObject,
    ): JsonObject =
        buildJsonObject {
            put("variables", variables)
            put("operationName", operationName)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", sha256Hash)
                }
            }
        }

    private suspend fun executeGqlWithRetries(
        operationName: String,
        token: String,
        body: JsonObject,
    ): JsonObject {
        val maxRetries = 3
        for (attempt in 0 until maxRetries) {
            val response = gqlClient.post(GQL_URL) {
                header("User-Agent", userAgent)
                header("Authorization", "Bearer $token")
                setBody(
                    TextContent(
                        body.toString(),
                        ContentType.Application.Json.withParameter("charset", "UTF-8"),
                    ),
                )
            }

            if (response.status == HttpStatusCode.Unauthorized) {
                throw SpotifyException(401, "Token expired or invalid")
            }
            if (response.status == HttpStatusCode.TooManyRequests) {
                val retryAfter = response.headers["Retry-After"]?.toLongOrNull() ?: (2L * (attempt + 1))
                if (attempt < maxRetries - 1 && retryAfter <= MAX_RETRY_WAIT_SEC) {
                    delay(retryAfter * 1000)
                    continue
                }
                throw SpotifyException(429, "Rate limited", retryAfterSec = retryAfter)
            }
            if (response.status.value !in 200..299) {
                val bodyText = response.bodyAsText()
                throw SpotifyException(response.status.value, "GraphQL error ${response.status.value}: $bodyText")
            }

            val responseJson = json.parseToJsonElement(response.bodyAsText()).jsonObject

            val errors = responseJson.arr("errors")
            if (errors != null && errors.isNotEmpty()) {
                val errorMsg = errors[0].jsonObject.str("message") ?: "Unknown GraphQL error"
                throw SpotifyException(400, "GraphQL: $errorMsg")
            }

            return responseJson
        }

        throw SpotifyException(429, "Rate limited after $maxRetries retries")
    }

    private fun parseGqlImage(source: JsonObject): SpotifyImage? {
        val url = source.str("url") ?: return null
        return SpotifyImage(url = url, height = source.int("height"), width = source.int("width"))
    }

    private fun parseGqlImages(sources: JsonArray?): List<SpotifyImage> =
        sources?.mapNotNull { parseGqlImage(it.jsonObject) } ?: emptyList()

    private fun parseGqlSimpleArtist(artistObj: JsonObject): SpotifySimpleArtist? {
        val uri = artistObj.str("uri") ?: return null
        return SpotifySimpleArtist(
            id = uri.substringAfterLast(":"),
            name = artistObj.obj("profile")?.str("name") ?: "",
            uri = uri,
        )
    }

    private fun parseGqlTrack(
        trackData: JsonObject,
        albumOverride: SpotifySimpleAlbum? = null,
        uriOverride: String? = null,
    ): SpotifyTrack {
        val uri = uriOverride ?: trackData.str("uri") ?: trackData.str("_uri") ?: ""
        val trackId = uri.substringAfterLast(":")

        val artists = trackData.obj("artists")?.arr("items")?.mapNotNull { elem ->
            parseGqlSimpleArtist(elem.jsonObject)
        } ?: emptyList()

        val album = albumOverride ?: run {
            val albumData = trackData.obj("albumOfTrack")
            val albumUri = albumData?.str("uri") ?: ""
            val albumId = albumUri.substringAfterLast(":")
            SpotifySimpleAlbum(
                id = albumId,
                name = albumData?.str("name") ?: "",
                images = parseGqlImages(albumData?.obj("coverArt")?.arr("sources")),
                uri = albumUri.ifEmpty { null },
            )
        }

        return SpotifyTrack(
            id = trackId,
            name = trackData.str("name") ?: "",
            artists = artists,
            album = album,
            durationMs = parseGqlTrackDurationMs(trackData),
            uri = uri.ifEmpty { null },
        )
    }

    private fun parseGqlTrackDurationMs(trackData: JsonObject): Int {
        trackData.obj("duration")?.int("totalMilliseconds")?.let { if (it > 0) return it }
        trackData.int("durationMs")?.let { if (it > 0) return it }
        trackData.int("duration_ms")?.let { if (it > 0) return it }
        trackData.int("duration")?.let { sec -> if (sec > 0) return sec * 1000 }
        return 0
    }

    private fun parseGqlPlaylistImages(imagesObj: JsonObject?): List<SpotifyImage> =
        imagesObj?.arr("items")?.flatMap { imageGroup ->
            parseGqlImages(imageGroup.jsonObject.arr("sources"))
        } ?: emptyList()

    suspend fun me(): Result<SpotifyUser> = runCatching {
        val response = graphqlPost(operationName = "profileAttributes")
        val profile = response.obj("data")?.obj("me")?.obj("profile")
            ?: throw SpotifyException(500, "Invalid profileAttributes response")

        val uri = profile.str("uri") ?: ""
        SpotifyUser(
            id = uri.substringAfterLast(":"),
            displayName = profile.str("name"),
            images = parseGqlImages(profile.obj("avatar")?.arr("sources")),
        )
    }

    suspend fun myPlaylists(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyPlaylist>> = runCatching {
        val vars = buildJsonObject {
            putJsonArray("filters") { add("Playlists") }
            put("order", null as String?)
            put("textFilter", "")
            putJsonArray("features") {
                add("LIKED_SONGS")
                add("YOUR_EPISODES_V2")
                add("PRERELEASES")
                add("PRERELEASES_V2")
                add("CLIPS")
                add("EVENTS")
            }
            put("limit", limit)
            put("offset", offset)
            put("flatten", true)
            putJsonArray("expandedFolders") {}
            put("folderUri", null as String?)
            put("includeFoldersWhenFlattening", false)
        }

        val response = graphqlPost(operationName = "libraryV3", variables = vars)
        val libraryData = response.obj("data")?.obj("me")?.obj("libraryV3")
            ?: throw SpotifyException(500, "Invalid libraryV3 response")

        val totalCount = libraryData.int("totalCount") ?: 0
        val pagingInfo = libraryData.obj("pagingInfo")

        val playlists = libraryData.arr("items")?.mapNotNull { itemElem ->
            val wrapper = itemElem.jsonObject.obj("item") ?: return@mapNotNull null
            if (wrapper.str("__typename") != "PlaylistResponseWrapper") return@mapNotNull null
            parsePlaylistWrapper(wrapper)
        } ?: emptyList()

        SpotifyPaging(
            items = playlists,
            total = totalCount,
            limit = pagingInfo?.int("limit") ?: limit,
            offset = pagingInfo?.int("offset") ?: offset,
        )
    }

    private fun parsePlaylistWrapper(wrapper: JsonObject): SpotifyPlaylist? {
        val data = wrapper.obj("data") ?: return null
        if (data.str("__typename") != "Playlist") return null
        val playlistUri = wrapper.str("_uri") ?: return null
        val playlistId = playlistUri.substringAfterLast(":")
        val ownerData = data.obj("ownerV2")?.obj("data")
        val ownerId = ownerData?.str("uri")?.substringAfterLast(":") ?: ownerData?.str("id") ?: ""
        return SpotifyPlaylist(
            id = playlistId,
            name = data.str("name") ?: "",
            description = data.str("description"),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner = SpotifyPlaylistOwner(
                id = ownerId,
                displayName = ownerData?.str("name"),
                uri = ownerData?.str("uri"),
            ),
            tracks = SpotifyPlaylistTracksRef(total = parsePlaylistTrackCount(data)),
            uri = playlistUri,
        )
    }

    private fun parsePlaylistTrackCount(data: JsonObject): Int? =
        data.obj("content")?.int("totalCount")
            ?: data.obj("contents")?.int("totalCount")
            ?: data.obj("tracks")?.int("totalCount")
            ?: data.obj("tracksV2")?.int("totalCount")
            ?: data.int("totalCount")
            ?: data.int("trackCount")
            ?: data.int("numTracks")

    suspend fun playlistTracks(
        playlistId: String,
        limit: Int = 100,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifyPlaylistTrack>> = runCatching {
        val vars = buildJsonObject {
            put("uri", "spotify:playlist:$playlistId")
            put("offset", offset)
            put("limit", limit)
            put("enableWatchFeedEntrypoint", false)
            put("includeEpisodeContentRatingsV2", true)
        }

        val response = graphqlPost(operationName = "fetchPlaylist", variables = vars)
        val content = response.obj("data")?.obj("playlistV2")?.obj("content")
            ?: throw SpotifyException(500, "No content in fetchPlaylist response")

        val tracks = content.arr("items")?.mapNotNull { elem ->
            val itemWrapper = elem.jsonObject.obj("itemV2") ?: return@mapNotNull null
            val itemData = itemWrapper.obj("data") ?: return@mapNotNull null
            val wrapperUri = itemWrapper.str("_uri") ?: itemWrapper.str("uri")
            SpotifyPlaylistTrack(
                track = parseGqlTrack(itemData, uriOverride = wrapperUri),
                uid = elem.jsonObject.str("uid") ?: itemWrapper.str("uid"),
            )
        } ?: emptyList()

        SpotifyPaging(
            items = tracks,
            total = content.int("totalCount") ?: 0,
            limit = limit,
            offset = offset,
        )
    }

    suspend fun likedSongs(
        limit: Int = 50,
        offset: Int = 0,
    ): Result<SpotifyPaging<SpotifySavedTrack>> = runCatching {
        val vars = buildJsonObject {
            put("offset", offset)
            put("limit", limit)
        }

        val response = graphqlPost(operationName = "fetchLibraryTracks", variables = vars)
        val tracksData = response.obj("data")?.obj("me")?.obj("library")?.obj("tracks")
            ?: throw SpotifyException(500, "Invalid fetchLibraryTracks response")

        val savedTracks = tracksData.arr("items")?.mapNotNull { elem ->
            val trackWrapper = elem.jsonObject.obj("track") ?: return@mapNotNull null
            val trackData = trackWrapper.obj("data") ?: return@mapNotNull null
            val wrapperUri = trackWrapper.str("_uri") ?: trackWrapper.str("uri")
            SpotifySavedTrack(track = parseGqlTrack(trackData, uriOverride = wrapperUri))
        } ?: emptyList()

        SpotifyPaging(
            items = savedTracks,
            total = tracksData.int("totalCount") ?: 0,
            limit = limit,
            offset = offset,
        )
    }

    data class HomeChip(
        val id: String,
        val label: String,
        val subChips: List<HomeChip> = emptyList(),
    )

    sealed class HomeCard {
        abstract val id: String
        abstract val uri: String
        abstract val name: String
        abstract val imageUrl: String

        data class Album(
            override val id: String,
            override val uri: String,
            override val name: String,
            override val imageUrl: String,
            val subtitle: String,
            val artists: String,
        ) : HomeCard()

        data class Artist(
            override val id: String,
            override val uri: String,
            override val name: String,
            override val imageUrl: String,
        ) : HomeCard()

        data class Playlist(
            override val id: String,
            override val uri: String,
            override val name: String,
            override val imageUrl: String,
            val subtitle: String,
        ) : HomeCard()

        data class Show(
            override val id: String,
            override val uri: String,
            override val name: String,
            override val imageUrl: String,
            val subtitle: String,
            val isEpisode: Boolean,
        ) : HomeCard()
    }

    data class HomeSection(
        val uri: String,
        val title: String,
        val items: List<HomeCard>,
    )

    data class HomeFeed(
        val greeting: String,
        val chips: List<HomeChip>,
        val sections: List<HomeSection>,
    )

    private fun isPromotionTypename(typename: String?): Boolean =
        typename != null && Regex("Promotion|Sponsor|Advert|(^|[a-z])Ad([A-Z]|$)").containsMatchIn(typename)

    private fun parseHomeChip(obj: JsonObject?): HomeChip? {
        if (obj == null) return null
        val id = obj.str("id")?.takeIf { it.isNotBlank() } ?: return null
        val label = obj.obj("label")?.str("transformedLabel")?.takeIf { it.isNotBlank() } ?: return null
        val subs = obj.arr("subChips")?.mapNotNull { parseHomeChip(it as? JsonObject) }.orEmpty()
        return HomeChip(id = id, label = label, subChips = subs)
    }

    private fun extractImageUrl(d: JsonObject): String {
        val sources = d.obj("coverArt")?.arr("sources")
            ?: d.obj("visuals")?.obj("avatarImage")?.arr("sources")
            ?: d.obj("images")?.arr("items")?.firstOrNull()?.let { (it as? JsonObject)?.arr("sources") }
            ?: d.obj("avatar")?.arr("sources")
            ?: d.obj("image")?.arr("sources")
            ?: d.obj("albumOfTrack")?.obj("coverArt")?.arr("sources")
            ?: return ""
        return sources.mapNotNull { it as? JsonObject }
            .maxByOrNull { (it.int("width") ?: 0) * (it.int("height") ?: 0) }
            ?.str("url")
            .orEmpty()
    }

    private fun parseHomeCard(wrapper: JsonObject?): HomeCard? {
        if (wrapper == null) return null
        val d = wrapper.obj("data") ?: wrapper
        val type = d.str("__typename")
        if (isPromotionTypename(wrapper.str("__typename")) || isPromotionTypename(type)) return null
        val uri = d.str("uri") ?: wrapper.str("_uri") ?: wrapper.str("uri") ?: return null
        val id = uri.substringAfterLast(':')
        val name = d.str("name")
            ?: d.obj("profile")?.str("name")
            ?: d.str("displayName")
            ?: d.obj("title")?.str("transformedLabel")
            ?: d.str("title")
            ?: return null
        val imageUrl = extractImageUrl(d)

        return when {
            uri.startsWith("spotify:artist:") || type == "Artist" -> {
                HomeCard.Artist(id = id, uri = uri, name = name, imageUrl = imageUrl)
            }
            uri.startsWith("spotify:album:") || type == "Album" -> {
                val artists = d.obj("artists")?.arr("items")
                    ?.mapNotNull { (it as? JsonObject)?.obj("profile")?.str("name") }
                    ?.joinToString(", ")
                    .orEmpty()
                HomeCard.Album(
                    id = id,
                    uri = uri,
                    name = name,
                    imageUrl = imageUrl,
                    subtitle = artists.ifBlank { "Album" },
                    artists = artists,
                )
            }
            uri.startsWith("spotify:episode:") || type == "Episode" || type == "Chapter" -> {
                val podcastName = d.obj("podcastV2")?.obj("data")?.str("name").orEmpty()
                HomeCard.Show(
                    id = id,
                    uri = uri,
                    name = name,
                    imageUrl = imageUrl,
                    subtitle = podcastName.ifBlank { "Episode" },
                    isEpisode = true,
                )
            }
            uri.startsWith("spotify:show:") || uri.startsWith("spotify:audiobook:") || type == "Podcast" || type == "Audiobook" -> {
                val publisher = d.obj("publisher")?.str("name")
                    ?: d.arr("authorsV2")?.mapNotNull { (it as? JsonObject)?.str("name") }?.joinToString(", ")
                    ?: ""
                HomeCard.Show(
                    id = id,
                    uri = uri,
                    name = name,
                    imageUrl = imageUrl,
                    subtitle = publisher.ifBlank { if (type == "Audiobook") "Audiobook" else "Podcast" },
                    isEpisode = false,
                )
            }
            else -> {
                val owner = d.obj("ownerV2")?.obj("data")?.str("name") ?: d.str("description").orEmpty()
                HomeCard.Playlist(
                    id = id,
                    uri = uri,
                    name = name,
                    imageUrl = imageUrl,
                    subtitle = owner,
                )
            }
        }
    }

    suspend fun home(
        facet: String = "",
        sectionItemsLimit: Int = 10,
    ): Result<HomeFeed> = runCatching {
        val vars = buildJsonObject {
            put("timeZone", java.util.TimeZone.getDefault().id)
            put("sp_t", "")
            put("facet", facet)
            put("sectionItemsLimit", sectionItemsLimit)
            put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
            put("includeEpisodeContentRatingsV2", true)
            put("includeHomeChapterVideoCards", false)
        }
        val response = graphqlPost(operationName = "home", variables = vars)
        val homeData = response.obj("data")?.obj("home")
            ?: throw SpotifyException(500, "Invalid home response")

        val greeting = homeData.obj("greeting")?.str("transformedLabel").orEmpty()
        val chips = homeData.arr("homeChips")?.mapNotNull { parseHomeChip(it as? JsonObject) }.orEmpty()
        val sections = homeData.obj("sectionContainer")?.obj("sections")?.arr("items")
            ?.mapNotNull { sectionElem ->
                val sec = sectionElem as? JsonObject ?: return@mapNotNull null
                val secData = sec.obj("data")
                if (isPromotionTypename(sec.str("__typename")) || isPromotionTypename(secData?.str("__typename"))) {
                    return@mapNotNull null
                }
                val title = secData?.obj("title")?.str("transformedLabel")
                    ?: secData?.obj("title")?.str("text")
                    .orEmpty()
                val items = sec.obj("sectionItems")?.arr("items")?.mapNotNull { itemElem ->
                    val content = (itemElem as? JsonObject)?.obj("content")
                    if (isPromotionTypename(content?.str("__typename")) || isPromotionTypename(content?.obj("data")?.str("__typename"))) {
                        null
                    } else {
                        parseHomeCard(content)
                    }
                }.orEmpty()
                if (items.isEmpty()) return@mapNotNull null
                HomeSection(
                    uri = sec.str("uri").orEmpty(),
                    title = title,
                    items = items,
                )
            }.orEmpty()

        HomeFeed(greeting = greeting, chips = chips, sections = sections)
    }

    // ── Catalogue, account and library (variables as the Web Player sends them) ──────────

    private fun JsonObject.at(path: String): JsonObject? =
        path.split('.').fold(this as JsonObject?) { node, key -> node?.obj(key) }

    private fun JsonArray?.objects(): List<JsonObject> = this?.mapNotNull { it as? JsonObject }.orEmpty()

    /** `null` for rows that are no songs (episodes, local files, removed tracks). */
    private fun parseSong(data: JsonObject?, album: SpotifySimpleAlbum? = null): SpotifyTrack? {
        val uri = data?.str("uri") ?: return null
        if (!uri.startsWith("spotify:track:")) return null
        val track = parseGqlTrack(data, albumOverride = album.takeIf { data.obj("albumOfTrack") == null })
        if (track.artists.isNotEmpty()) return track
        // getTrack splits the artists in two lists.
        val artists = (data.obj("firstArtist")?.arr("items").objects() + data.obj("otherArtists")?.arr("items").objects())
            .mapNotNull(::parseGqlSimpleArtist)
        return track.copy(artists = artists)
    }

    private fun parseArtist(data: JsonObject?): SpotifyArtist? {
        val uri = data?.str("uri") ?: return null
        return SpotifyArtist(
            id = uri.substringAfterLast(':'),
            name = data.obj("profile")?.str("name").orEmpty(),
            images = parseGqlImages(data.at("visuals.avatarImage")?.arr("sources")),
        )
    }

    private fun parseAlbum(data: JsonObject?): SpotifyAlbum? {
        val uri = data?.str("uri") ?: return null
        return SpotifyAlbum(
            id = uri.substringAfterLast(':'),
            name = data.str("name").orEmpty(),
            artists = data.obj("artists")?.arr("items").objects().mapNotNull(::parseGqlSimpleArtist),
            images = parseGqlImages(data.obj("coverArt")?.arr("sources")),
            releaseDate = data.obj("date")?.let { it.str("isoString") ?: it.str("year") },
            type = data.str("type").orEmpty(),
        )
    }

    /** Discography rows wrap the release in its editions; the first one is the one Spotify shows. */
    private fun parseRelease(row: JsonObject): SpotifyAlbum? = parseAlbum(row.obj("releases")?.arr("items").objects().firstOrNull() ?: row)

    private fun parseArtistPlaylists(list: JsonObject?): List<SpotifyPlaylist> = list?.arr("items").objects().mapNotNull { row ->
        val data = row.obj("data") ?: return@mapNotNull null
        val uri = (data.str("uri") ?: row.str("_uri"))?.takeIf { it.startsWith("spotify:playlist:") } ?: return@mapNotNull null
        val owner = data.at("ownerV2.data")
        SpotifyPlaylist(
            id = uri.substringAfterLast(':'),
            name = data.str("name").orEmpty(),
            images = parseGqlPlaylistImages(data.obj("images")),
            owner = owner?.str("name")?.let { SpotifyPlaylistOwner(displayName = it, uri = owner.str("uri")) },
            uri = uri,
        )
    }

    internal fun parseTrackSearch(response: JsonObject): List<SpotifyTrack> =
        response.at("data.searchV2.tracksV2")?.arr("items").objects().mapNotNull { parseSong(it.at("item.data")) }

    internal fun parseArtistSearch(response: JsonObject): List<SpotifyArtist> =
        response.at("data.searchV2.artists")?.arr("items").objects().mapNotNull { parseArtist(it.obj("data")) }

    internal fun parseArtistOverview(response: JsonObject): SpotifyArtistOverview {
        val union = response.at("data.artistUnion")
        val artist = parseArtist(union) ?: throw SpotifyException(404, "No such artist")
        val discography = union?.obj("discography")
        val related = union?.obj("relatedContent")
        fun releases(key: String) = discography?.obj(key)?.arr("items").objects().mapNotNull(::parseRelease)
        val top = discography?.obj("topTracks")?.arr("items").objects().mapNotNull { it.obj("track") }
        return SpotifyArtistOverview(
            artist = artist,
            topTracks = top.mapNotNull { parseSong(it) },
            albums = releases("popularReleasesAlbums"),
            relatedArtists = related?.obj("relatedArtists")?.arr("items").objects().mapNotNull(::parseArtist),
            headerImages = parseGqlImages(union?.at("headerImage.data")?.arr("sources")),
            verified = (union?.at("onPlatformReputationTrait.verification")?.str("isVerified") ?: union?.obj("profile")?.str("verified")) == "true",
            monthlyListeners = union?.obj("stats")?.str("monthlyListeners")?.toLongOrNull(),
            biography = union?.at("profile.biography")?.str("text"),
            playCounts = top.mapNotNull { track ->
                val id = track.str("uri")?.substringAfterLast(':') ?: return@mapNotNull null
                id to (track.str("playcount")?.toLongOrNull() ?: return@mapNotNull null)
            }.toMap(),
            discography = (releases("albums") + releases("singles") + releases("compilations")).distinctBy { it.id },
            latest = discography?.obj("latest")?.let(::parseAlbum),
            appearsOn = related?.obj("appearsOn")?.arr("items").objects().mapNotNull(::parseRelease),
            playlists = (parseArtistPlaylists(union?.at("profile.playlistsV2")) + parseArtistPlaylists(related?.obj("featuringV2")) +
                parseArtistPlaylists(related?.obj("discoveredOnV2"))).distinctBy { it.id },
        )
    }

    /** The account's own list; rows are plays, contexts and saved items, only the songs are kept. */
    internal fun parseRecents(response: JsonObject): List<SpotifyTrack> {
        val page = response.obj("data")?.arr("lists").objects().firstOrNull()?.obj("items")
        return page?.arr("items").objects().mapNotNull { row ->
            val entity = row.obj("entity") ?: return@mapNotNull null
            val data = entity.obj("data") ?: entity
            val uri = data.str("uri") ?: entity.str("_uri") ?: return@mapNotNull null
            if (!uri.startsWith("spotify:track:")) return@mapNotNull null
            val identity = data.obj("identityTrait")
            SpotifyTrack(
                id = uri.substringAfterLast(':'),
                name = identity?.str("name") ?: return@mapNotNull null,
                artists = identity.obj("contributors")?.arr("items").objects().mapNotNull { person ->
                    val artist = person.str("uri")
                    SpotifySimpleArtist(artist?.substringAfterLast(':'), person.str("name") ?: return@mapNotNull null, artist)
                },
                album = SpotifySimpleAlbum(
                    images = parseGqlImages(data.at("visualIdentityTrait.squareCoverImage.image.data")?.arr("sources")),
                ),
                // Seconds here, unlike every other operation.
                durationMs = (data.at("consumptionExperienceTrait.duration")?.int("seconds") ?: 0) * 1000,
                uri = uri,
            )
        }.distinctBy { it.id }
    }

    internal fun parseTopContent(response: JsonObject): SpotifyTopContent {
        val profile = response.at("data.me.profile")
        return SpotifyTopContent(
            artists = profile?.obj("topArtists")?.arr("items").objects().mapNotNull { parseArtist(it.obj("data")) },
            tracks = profile?.obj("topTracks")?.arr("items").objects().mapNotNull { parseSong(it.obj("data")) },
        )
    }

    internal fun parseCategories(response: JsonObject): List<SpotifyCategory> =
        response.at("data.browseStart.sections")?.arr("items").objects()
            .flatMap { it.obj("sectionItems")?.arr("items").objects() }
            .mapNotNull { item ->
                val card = item.at("content.data.data.cardRepresentation")
                    ?: item.at("content.data.cardRepresentation")
                    ?: return@mapNotNull null
                val id = item.str("uri")?.substringAfterLast(':') ?: return@mapNotNull null
                val name = card.obj("title")?.str("transformedLabel")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SpotifyCategory(id, name, card.obj("artwork")?.arr("sources").objects().firstNotNullOfOrNull { it.str("url") })
            }

    private fun searchVariables(query: String, limit: Int, offset: Int) = buildJsonObject {
        put("searchTerm", query)
        put("offset", offset)
        put("limit", limit)
        put("numberOfTopResults", limit)
        put("includeAudiobooks", true)
        put("includeAuthors", true)
        put("includePreReleases", false)
        put("includeAlbumPreReleases", false)
        put("includeEpisodeContentRatingsV2", true)
    }

    suspend fun searchTracks(query: String, limit: Int = 20, offset: Int = 0): Result<List<SpotifyTrack>> = runCatching {
        parseTrackSearch(graphqlPost("searchTracks", searchVariables(query, limit, offset)))
    }

    suspend fun searchArtists(query: String, limit: Int = 10, offset: Int = 0): Result<List<SpotifyArtist>> = runCatching {
        parseArtistSearch(graphqlPost("searchArtists", searchVariables(query, limit, offset)))
    }

    suspend fun track(trackId: String): Result<SpotifyTrack> = runCatching {
        val response = graphqlPost("getTrack", buildJsonObject {
            put("uri", "spotify:track:$trackId")
            put("includeVideoAssociationItems", false)
        })
        parseSong(response.at("data.trackUnion")) ?: throw SpotifyException(404, "No such track")
    }

    /** The looping video Spotify shows behind this song, or null when it has none. */
    suspend fun canvas(trackId: String): Result<String?> = runCatching {
        parseCanvas(graphqlPost("canvas", buildJsonObject { put("trackUri", "spotify:track:$trackId") }))
    }

    internal fun parseCanvas(response: JsonObject): String? {
        val union = response.at("data.trackUnion") ?: throw SpotifyException(404, "No such track")
        return union.obj("canvas")?.takeIf { it.str("type") != "IMAGE" }?.str("url")?.takeIf { it.startsWith("https://") }
    }

    suspend fun albumTracks(albumId: String, limit: Int = 50, offset: Int = 0): Result<List<SpotifyTrack>> = runCatching {
        val album = graphqlPost("getAlbum", buildJsonObject {
            put("uri", "spotify:album:$albumId")
            put("locale", "")
            put("offset", offset)
            put("limit", limit)
        }).at("data.albumUnion") ?: throw SpotifyException(404, "No such album")
        val ref = SpotifySimpleAlbum(
            id = albumId,
            name = album.str("name").orEmpty(),
            images = parseGqlImages(album.obj("coverArt")?.arr("sources")),
            uri = "spotify:album:$albumId",
        )
        album.obj("tracksV2")?.arr("items").objects().mapNotNull { parseSong(it.obj("track"), ref) }
    }

    suspend fun artistOverview(artistId: String): Result<SpotifyArtistOverview> = runCatching {
        parseArtistOverview(graphqlPost("queryArtistOverview", buildJsonObject {
            put("uri", "spotify:artist:$artistId")
            put("locale", "")
            put("preReleaseV2", false)
        }))
    }

    suspend fun recentlyPlayed(limit: Int = 50, offset: Int = 0): Result<List<SpotifyTrack>> = runCatching {
        parseRecents(graphqlPost("recents", buildJsonObject {
            putJsonArray("uris") { add("spotify:list:recents:page") }
            put("offset", offset)
            put("limit", limit)
        }))
    }

    /** New releases of the artists the account follows. */
    suspend fun newReleases(limit: Int = 50, offset: Int = 0): Result<List<SpotifyAlbum>> = runCatching {
        graphqlPost("queryWhatsNewFeed", buildJsonObject {
            put("offset", offset)
            put("limit", limit)
            put("onlyUnPlayedItems", false)
            putJsonArray("includedContentTypes") { add("ALBUM") }
            put("includeEpisodeContentRatingsV2", true)
        }).at("data.whatsNewFeedItems")?.arr("items").objects().mapNotNull { parseAlbum(it.at("content.data")) }
    }

    suspend fun topContent(limit: Int = 20): Result<SpotifyTopContent> = runCatching {
        val input = buildJsonObject {
            put("offset", 0)
            put("limit", limit)
            put("sortBy", "AFFINITY")
            put("timeRange", "SHORT_TERM")
        }
        parseTopContent(graphqlPost("userTopContent", buildJsonObject {
            put("includeTopArtists", true)
            put("topArtistsInput", input)
            put("includeTopTracks", true)
            put("topTracksInput", input)
        }))
    }

    suspend fun browseCategories(): Result<List<SpotifyCategory>> = runCatching {
        parseCategories(graphqlPost("browseAll", buildJsonObject {
            putJsonObject("pagePagination") { put("offset", 0); put("limit", 10) }
            putJsonObject("sectionPagination") { put("offset", 0); put("limit", 99) }
            put("browseEndUserIntegration", "INTEGRATION_WEB_PLAYER")
        }))
    }

    /** The playlist Spotify makes for a song's radio. */
    suspend fun radioPlaylist(trackId: String): Result<String> = runCatching {
        val token = accessToken ?: throw SpotifyException(401, "Not authenticated")
        val url = "https://spclient.wg.spotify.com/inspiredby-mix/v2/seed_to_playlist/spotify:track:$trackId?response-format=json"
        val response = gqlClient.get(url) {
            header("Authorization", "Bearer $token")
            header("User-Agent", userAgent)
        }
        if (response.status.value !in 200..299) {
            throw SpotifyException(response.status.value, "Radio error ${response.status.value}")
        }
        json.parseToJsonElement(response.bodyAsText()).jsonObject.arr("mediaItems").objects().firstOrNull()
            ?.str("uri")?.substringAfterLast(':')
            ?: throw SpotifyException(404, "No radio for this song")
    }

    /** Adds songs to Liked Songs, or takes them out. */
    suspend fun setSaved(trackIds: List<String>, saved: Boolean): Result<Unit> = setInLibrary(trackIds.map { "spotify:track:$it" }, saved)

    suspend fun setFollowing(artistId: String, following: Boolean): Result<Unit> = setInLibrary(listOf("spotify:artist:$artistId"), following)

    private suspend fun setInLibrary(uris: List<String>, saved: Boolean): Result<Unit> = runCatching {
        graphqlPost(if (saved) "addToLibrary" else "removeFromLibrary", buildJsonObject {
            putJsonArray("libraryItemUris") { uris.forEach { add(it) } }
        })
        Unit
    }

    suspend fun isFollowing(artistId: String): Result<Boolean> = runCatching {
        graphqlPost("areEntitiesInLibrary", buildJsonObject { putJsonArray("uris") { add("spotify:artist:$artistId") } })
            .obj("data")?.arr("lookup").objects().firstOrNull()?.obj("data")?.str("saved") == "true"
    }

    suspend fun addToPlaylist(playlistId: String, trackIds: List<String>): Result<Unit> = runCatching {
        graphqlPost("addToPlaylist", buildJsonObject {
            putJsonArray("playlistItemUris") { trackIds.forEach { add("spotify:track:$it") } }
            put("playlistUri", "spotify:playlist:$playlistId")
            putJsonObject("newPosition") {
                put("moveType", "BOTTOM_OF_PLAYLIST")
                put("fromUid", null as String?)
            }
        })
        Unit
    }

    /** [uids] are the rows' own ids ([SpotifyPlaylistTrack.uid]): one song can be in a playlist twice. */
    suspend fun removeFromPlaylist(playlistId: String, uids: List<String>): Result<Unit> = runCatching {
        graphqlPost("removeFromPlaylist", buildJsonObject {
            put("playlistUri", "spotify:playlist:$playlistId")
            putJsonArray("uids") { uids.forEach { add(it) } }
        })
        Unit
    }
}
