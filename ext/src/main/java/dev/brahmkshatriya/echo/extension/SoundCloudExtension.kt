package dev.brahmkshatriya.echo.extension

import dev.brahmkshatriya.echo.common.clients.ArtistClient
import dev.brahmkshatriya.echo.common.clients.ExtensionClient
import dev.brahmkshatriya.echo.common.clients.FollowClient
import dev.brahmkshatriya.echo.common.clients.HomeFeedClient
import dev.brahmkshatriya.echo.common.clients.LibraryFeedClient
import dev.brahmkshatriya.echo.common.clients.LikeClient
import dev.brahmkshatriya.echo.common.clients.LoginClient
import dev.brahmkshatriya.echo.common.clients.PlaylistClient
import dev.brahmkshatriya.echo.common.clients.QuickSearchClient
import dev.brahmkshatriya.echo.common.clients.RadioClient
import dev.brahmkshatriya.echo.common.clients.TrackClient
import dev.brahmkshatriya.echo.common.helpers.ContinuationCallback.Companion.await
import dev.brahmkshatriya.echo.common.helpers.WebViewRequest
import dev.brahmkshatriya.echo.common.models.Artist
import dev.brahmkshatriya.echo.common.models.EchoMediaItem
import dev.brahmkshatriya.echo.common.models.Feed
import dev.brahmkshatriya.echo.common.models.Feed.Companion.toFeed
import dev.brahmkshatriya.echo.common.models.ImageHolder.Companion.toImageHolder
import dev.brahmkshatriya.echo.common.models.NetworkRequest
import dev.brahmkshatriya.echo.common.models.Playlist
import dev.brahmkshatriya.echo.common.models.QuickSearchItem
import dev.brahmkshatriya.echo.common.models.Radio
import dev.brahmkshatriya.echo.common.models.Shelf
import dev.brahmkshatriya.echo.common.models.Streamable
import dev.brahmkshatriya.echo.common.models.Streamable.Media.Companion.toServerMedia
import dev.brahmkshatriya.echo.common.models.Track
import dev.brahmkshatriya.echo.common.models.User
import dev.brahmkshatriya.echo.common.providers.GlobalSettingsProvider
import dev.brahmkshatriya.echo.common.settings.Setting
import dev.brahmkshatriya.echo.common.settings.SettingCategory
import dev.brahmkshatriya.echo.common.settings.SettingOnClick
import dev.brahmkshatriya.echo.common.settings.SettingTextInput
import dev.brahmkshatriya.echo.extension.SoundCloudDiagnostics.Stage
import java.util.Locale
import java.util.concurrent.CancellationException
import okhttp3.Call
import okhttp3.EventListener
import dev.brahmkshatriya.echo.common.settings.SettingSwitch
import dev.brahmkshatriya.echo.common.settings.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

open class SoundCloudExtension : ExtensionClient, QuickSearchClient, TrackClient,
    HomeFeedClient, LibraryFeedClient, LoginClient.WebView, ArtistClient,
    PlaylistClient, RadioClient, LikeClient, FollowClient, GlobalSettingsProvider {

    private val diagnostics = SoundCloudDiagnostics()
    private val httpClient = OkHttpClient.Builder()
        .eventListenerFactory { call ->
            val stage = call.request().tag(Stage::class.java) ?: Stage.OTHER_HTTP
            val ticket = diagnostics.begin(stage, http = true)
            if (ticket == null) EventListener.NONE else SoundCloudHttpDiagnostics(diagnostics, ticket)
        }.build()

    private fun call(stage: Stage, request: Request): Call {
        syncDiagnostics()
        return httpClient.newCall(request.newBuilder().tag(Stage::class.java, stage).build())
    }

    private var globalSettings: Settings? = null
    override fun setGlobalSettings(globalSettings: Settings) {
        this.globalSettings = globalSettings
    }

    protected fun hostDiagnosticLocale(): Locale? =
        globalSettings?.getString("echo.l10n.locale")?.takeIf { it.isNotBlank() }
            ?.let(Locale::forLanguageTag)?.takeIf { it.language.isNotBlank() }
    protected open fun diagnosticLocale(): Locale = hostDiagnosticLocale() ?: Locale.getDefault()
    protected open suspend fun copyDiagnosticReport(report: String): Boolean = false
    protected open suspend fun exportDiagnosticReport(report: String): String? = null
    @Volatile private var diagnosticStatus: String? = null

    private fun syncDiagnostics() {
        if (::setting.isInitialized) {
            diagnostics.configure(setting.getBoolean("soundcloud_diagnostics") == true)
        }
    }

    private fun report() = diagnostics.report(oauthToken != null, diagnosticLocale())

    private suspend fun diagnosticAction(export: Boolean) {
        syncDiagnostics()
        val snapshot = report()
        if (snapshot.isBlank()) return
        val labels = SoundCloudDiagnosticLabels(diagnosticLocale())
        setting.putString("soundcloud_diagnostic_report", snapshot)
        diagnosticStatus = if (export) {
            val path = exportDiagnosticReport(snapshot)
            if (path == null) labels.exportFailed else "${labels.exported} $path"
        } else if (copyDiagnosticReport(snapshot)) labels.copied else labels.copyFailed
    }

    private inline fun <T> diagnosticCatching(stage: Stage, block: () -> T): Result<T> {
        syncDiagnostics()
        return try {
            Result.success(diagnostics.observe(stage, block))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun parseJson(body: String) = diagnostics.observe(Stage.JSON_DECODE) {
        json.parseToJsonElement(body)
    }
    private lateinit var setting: Settings
    private val json = Json { ignoreUnknownKeys = true }
    private var clientId = "tkIWLs4MIowq7bCXP80TOwx6DnDa7UPc"

    private var currentUser: User? = null
    private var oauthToken: String? = null
    private val hideSnip get() = setting.getBoolean("hide_snip") ?: false

    override suspend fun getSettingItems(): List<Setting> {
        syncDiagnostics()
        val labels = SoundCloudDiagnosticLabels(diagnosticLocale())
        val developer = mutableListOf<Setting>(
            SettingSwitch(labels.mode, "soundcloud_diagnostics", labels.help, false)
        )
        if (::setting.isInitialized && setting.getBoolean("soundcloud_diagnostics") == true) {
            val snapshot = report()
            setting.putString("soundcloud_diagnostic_report", snapshot)
            developer.add(SettingTextInput(labels.report, "soundcloud_diagnostic_report",
                diagnosticStatus ?: labels.reportHelp, snapshot))
            developer.add(SettingOnClick(labels.copy, "soundcloud_copy_report", labels.copyHelp) { diagnosticAction(false) })
            developer.add(SettingOnClick(labels.export, "soundcloud_export_report", labels.exportHelp) { diagnosticAction(true) })
            developer.add(SettingOnClick(labels.reset, "soundcloud_reset_report", labels.resetHelp) {
                syncDiagnostics()
                diagnostics.reset()
                setting.putString("soundcloud_diagnostic_report", report())
                diagnosticStatus = labels.resetDone
            })
        } else if (::setting.isInitialized) {
            diagnosticStatus = null
            setting.putString("soundcloud_diagnostic_report", "")
        }
        return listOf(
            SettingSwitch(
                key = "hide_snip",
                title = "Hide Preview-Only Tracks",
                summary = "Hide tracks that only play a 30-second preview (Go+ tracks)",
                defaultValue = false
            ),
            SettingCategory(labels.developer, "soundcloud_developer", developer)
        )
    }

    override fun setSettings(settings: Settings) {
        setting = settings
        oauthToken = settings.getString("auth_token")
        clientId = settings.getString("client_id") ?: clientId
        syncDiagnostics()
    }

    override suspend fun onInitialize() {
        refreshClientId()
    }

    private suspend fun refreshClientId() {
        diagnosticCatching(Stage.CLIENT_REFRESH) {
            val html = call(Stage.CLIENT_PAGE,
                Request.Builder().url("https://soundcloud.com").build()
            ).await().use { it.body?.string() } ?: return@diagnosticCatching null
            val scriptUrl = Regex("""<script[^>]+src="(https://a-v2\.sndcdn\.com/assets/[^"]+\.js)"""")
                .findAll(html).lastOrNull()?.groupValues?.get(1) ?: return@diagnosticCatching null
            val script = call(Stage.CLIENT_SCRIPT,
                Request.Builder().url(scriptUrl).build()
            ).await().use { it.body?.string() } ?: return@diagnosticCatching null
            val id = Regex("""client_id\s*:\s*"([a-zA-Z0-9]+)"""")
                .find(script)?.groupValues?.get(1) ?: return@diagnosticCatching null
            clientId = id
            setting.putString("client_id", id)
            id
        }
    }

    private fun Request.Builder.withAuth(): Request.Builder {
        oauthToken?.let { header("Authorization", "OAuth $it") }
        return this
    }

    // ---- LOGIN ----

    override val webViewRequest = object : WebViewRequest.Cookie<List<User>> {
        override val initialUrl = NetworkRequest("https://soundcloud.com/signin")
        override val stopUrlRegex = Regex("soundcloud\\.com/discover|soundcloud\\.com/feed|soundcloud\\.com/you")

        override suspend fun onStop(url: NetworkRequest, cookie: String): List<User>? {
            val token = cookie.split(";")
                .map { it.trim() }
                .firstOrNull { it.startsWith("auth_token=") || it.startsWith("oauth_token=") }
                ?.split("=", limit = 2)?.getOrNull(1)?.trim()?.removeSurrounding("\"")
                ?: return null

            oauthToken = token
            setting.putString("auth_token", token)

            val body = call(Stage.LOGIN,
                Request.Builder().url("https://api-v2.soundcloud.com/me?client_id=$clientId")
                    .withAuth().build()
            ).await().use { it.body?.string() } ?: return null
            val root = parseJson(body).jsonObject
            val user = User(
                id = root["id"]!!.jsonPrimitive.long.toString(),
                name = root["username"]!!.jsonPrimitive.content,
                cover = root["avatar_url"]?.jsonPrimitive?.contentOrNull?.toImageHolder(),
                extras = mapOf("auth_token" to token)
            )
            return listOf(user)
        }
    }

    override fun setLoginUser(user: User?) {
        currentUser = user
        oauthToken = user?.extras?.get("auth_token") ?: setting.getString("auth_token")
    }

    override suspend fun getCurrentUser(): User? = currentUser

    // ---- LIKE ----

    override suspend fun isItemLiked(item: EchoMediaItem): Boolean {
        val token = oauthToken ?: return false
        val userId = currentUser?.id ?: return false
        val trackId = (item as? Track)?.id ?: return false
        val code = call(Stage.LIKE_CHECK,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/users/$userId/track_likes/$trackId?client_id=$clientId")
                .header("Authorization", "OAuth $token").build()
        ).await().use { it.code }
        return code == 200
    }

    override suspend fun likeItem(item: EchoMediaItem, shouldLike: Boolean) {
        val token = oauthToken ?: return
        val userId = currentUser?.id ?: return
        val trackId = (item as? Track)?.id ?: return
        val url = "https://api-v2.soundcloud.com/users/$userId/track_likes/$trackId?client_id=$clientId"
        val request = if (shouldLike)
            Request.Builder().url(url).header("Authorization", "OAuth $token")
                .put("".toRequestBody("application/json".toMediaType())).build()
        else
            Request.Builder().url(url).header("Authorization", "OAuth $token").delete().build()
        call(Stage.LIKE_WRITE, request).await().close()
    }

    // ---- FOLLOW ----

    override suspend fun isFollowing(item: EchoMediaItem): Boolean {
        val token = oauthToken ?: return false
        val artistId = (item as? Artist)?.id ?: return false
        val code = call(Stage.FOLLOW_CHECK,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/me/followings/$artistId?client_id=$clientId")
                .header("Authorization", "OAuth $token").build()
        ).await().use { it.code }
        return code == 200
    }

    override suspend fun followItem(item: EchoMediaItem, shouldFollow: Boolean) {
        val token = oauthToken ?: return
        val artistId = (item as? Artist)?.id ?: return
        val url = "https://api-v2.soundcloud.com/me/followings/$artistId?client_id=$clientId"
        val request = if (shouldFollow)
            Request.Builder().url(url).header("Authorization", "OAuth $token")
                .put("".toRequestBody("application/json".toMediaType())).build()
        else
            Request.Builder().url(url).header("Authorization", "OAuth $token").delete().build()
        call(Stage.FOLLOW_WRITE, request).await().close()
    }

    override suspend fun getFollowersCount(item: EchoMediaItem): Long? {
        val artistId = (item as? Artist)?.id ?: return null
        val body = call(Stage.FOLLOWERS,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/users/$artistId?client_id=$clientId").build()
        ).await().use { it.body?.string() } ?: return null
        return parseJson(body).jsonObject["followers_count"]?.jsonPrimitive?.longOrNull
    }

    // ---- HOME FEED ----

    override suspend fun loadHomeFeed(): Feed<Shelf> {
        val shelves = mutableListOf<Shelf>()

        if (oauthToken != null) {
            diagnosticCatching(Stage.HOME_SECTION) {
                val body = call(Stage.HOME_HISTORY,
                    Request.Builder()
                        .url("https://api-v2.soundcloud.com/me/play-history/tracks?client_id=$clientId&limit=10")
                        .withAuth().build()
                ).await().use { it.body?.string() }
                if (!body.isNullOrBlank()) {
                    val tracks = parseJson(body).jsonObject["collection"]!!
                        .jsonArray.mapNotNull { it.jsonObject["track"]?.jsonObject?.toTrack() }
                        .filter { !hideSnip || !it.extras.containsKey("snip") }
                    if (tracks.isNotEmpty())
                        shelves.add(Shelf.Lists.Tracks(id = "recently_played", title = "Recently Played", list = tracks))
                }
            }

            diagnosticCatching(Stage.HOME_SECTION) {
                val body = call(Stage.HOME_STREAM,
                    Request.Builder()
                        .url("https://api-v2.soundcloud.com/stream?client_id=$clientId&limit=20")
                        .withAuth().build()
                ).await().use { it.body?.string() }
                if (!body.isNullOrBlank()) {
                    val tracks = parseJson(body).jsonObject["collection"]!!
                        .jsonArray.mapNotNull {
                            val obj = it.jsonObject
                            val track = obj["track"]?.jsonObject
                                ?: if (obj["kind"]?.jsonPrimitive?.content == "track") obj else null
                            track?.toTrack()
                        }.filter { !hideSnip || !it.extras.containsKey("snip") }
                    if (tracks.isNotEmpty())
                        shelves.add(Shelf.Lists.Tracks(id = "your_stream", title = "Your Stream", list = tracks))
                }
            }
        }

        diagnosticCatching(Stage.HOME_SECTION) {
            val body = call(Stage.HOME_CHARTS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/charts?kind=trending&genre=soundcloud:genres:all-music&client_id=$clientId&limit=20")
                    .build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val tracks = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { it.jsonObject["track"]?.jsonObject?.toTrack() }
                    .filter { !hideSnip || !it.extras.containsKey("snip") }
                if (tracks.isNotEmpty())
                    shelves.add(Shelf.Lists.Tracks(id = "trending", title = "Trending", list = tracks))
            }
        }

        return shelves.toFeed()
    }

    // ---- LIBRARY ----

    override suspend fun loadLibraryFeed(): Feed<Shelf> {
        val token = oauthToken ?: return listOf<Shelf>().toFeed()
        val userId = currentUser?.id ?: return listOf<Shelf>().toFeed()
        val shelves = mutableListOf<Shelf>()

        diagnosticCatching(Stage.LIBRARY_SECTION) {
            val body = call(Stage.LIBRARY_LIKES,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/users/$userId/track_likes?client_id=$clientId&limit=20")
                    .header("Authorization", "OAuth $token").build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val tracks = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull {
                        val obj = it.jsonObject
                        obj["track"]?.jsonObject?.toTrack()
                            ?: if (obj["kind"]?.jsonPrimitive?.content == "track") obj.toTrack() else null
                    }.filter { !hideSnip || !it.extras.containsKey("snip") }
                if (tracks.isNotEmpty())
                    shelves.add(Shelf.Lists.Tracks(id = "liked_tracks", title = "Liked Tracks", list = tracks))
            }
        }

        diagnosticCatching(Stage.LIBRARY_SECTION) {
            val body = call(Stage.LIBRARY_PLAYLISTS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/users/$userId/playlists_without_albums?client_id=$clientId&limit=20")
                    .header("Authorization", "OAuth $token").build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val playlists = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.PLAYLIST_PARSE) { it.jsonObject.toPlaylist() }.getOrNull() }
                if (playlists.isNotEmpty())
                    shelves.add(Shelf.Lists.Items(
                        id = "playlists", title = "Playlists",
                        list = playlists.map { it.toShelf().media }
                    ))
            }
        }

        return shelves.toFeed()
    }

    // ---- SEARCH ----

    override suspend fun quickSearch(query: String): List<QuickSearchItem> {
        if (query.isBlank()) return emptyList()
        val body = call(Stage.SEARCH_SUGGESTIONS,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/search/autocomplete?q=$query&client_id=$clientId&limit=5")
                .build()
        ).await().use { it.body?.string() } ?: return emptyList()
        return diagnosticCatching(Stage.SEARCH_SECTION) {
            parseJson(body).jsonObject["collection"]!!.jsonArray
                .mapNotNull { it.jsonObject["output"]?.jsonPrimitive?.contentOrNull }
                .map { QuickSearchItem.Query(it, false) }
        }.getOrDefault(emptyList())
    }

    override suspend fun deleteQuickSearch(item: QuickSearchItem) {}

    override suspend fun loadSearchFeed(query: String): Feed<Shelf> {
        val shelves = mutableListOf<Shelf>()

        diagnosticCatching(Stage.SEARCH_SECTION) {
            val body = call(Stage.SEARCH_TRACKS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/search/tracks?q=$query&client_id=$clientId&limit=20")
                    .build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val tracks = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.TRACK_PARSE) { it.jsonObject.toTrack() }.getOrNull() }
                    .filter { !hideSnip || !it.extras.containsKey("snip") }
                if (tracks.isNotEmpty())
                    shelves.add(Shelf.Lists.Tracks(id = "search_tracks", title = "Tracks", list = tracks))
            }
        }

        diagnosticCatching(Stage.SEARCH_SECTION) {
            val body = call(Stage.SEARCH_PLAYLISTS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/search/playlists?q=$query&client_id=$clientId&limit=10")
                    .build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val playlists = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.PLAYLIST_PARSE) { it.jsonObject.toPlaylist() }.getOrNull() }
                if (playlists.isNotEmpty())
                    shelves.add(Shelf.Lists.Items(
                        id = "search_playlists", title = "Playlists",
                        list = playlists.map { it.toShelf().media }
                    ))
            }
        }

        diagnosticCatching(Stage.SEARCH_SECTION) {
            val body = call(Stage.SEARCH_USERS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/search/users?q=$query&client_id=$clientId&limit=10")
                    .build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val artists = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.ARTIST_PARSE) { it.jsonObject.toArtist() }.getOrNull() }
                if (artists.isNotEmpty())
                    shelves.add(Shelf.Lists.Items(
                        id = "search_users", title = "Users",
                        list = artists.map { it.toShelf().media }
                    ))
            }
        }

        return shelves.toFeed()
    }

    // ---- ARTIST ----

    override suspend fun loadArtist(artist: Artist): Artist {
        val body = call(Stage.ARTIST,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/users/${artist.id}?client_id=$clientId").build()
        ).await().use { it.body?.string() } ?: return artist
        val root = parseJson(body).jsonObject
        return Artist(
            id = artist.id,
            name = root["username"]!!.jsonPrimitive.content,
            cover = root["avatar_url"]?.jsonPrimitive?.contentOrNull?.replace("large", "t500x500")?.toImageHolder(),
            bio = root["description"]?.jsonPrimitive?.contentOrNull,
            subtitle = root["followers_count"]?.jsonPrimitive?.longOrNull?.let { if (it > 0) "$it followers" else null },
            isFollowable = oauthToken != null
        )
    }

    override suspend fun loadFeed(artist: Artist): Feed<Shelf> {
        val shelves = mutableListOf<Shelf>()

        diagnosticCatching(Stage.ARTIST_SECTION) {
            val body = call(Stage.ARTIST_TRACKS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/users/${artist.id}/tracks?client_id=$clientId&limit=20").build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val tracks = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.TRACK_PARSE) { it.jsonObject.toTrack() }.getOrNull() }
                    .filter { !hideSnip || !it.extras.containsKey("snip") }
                if (tracks.isNotEmpty())
                    shelves.add(Shelf.Lists.Tracks(id = "artist_tracks", title = "Tracks", list = tracks))
            }
        }

        diagnosticCatching(Stage.ARTIST_SECTION) {
            val body = call(Stage.ARTIST_PLAYLISTS,
                Request.Builder()
                    .url("https://api-v2.soundcloud.com/users/${artist.id}/playlists_without_albums?client_id=$clientId&limit=10").build()
            ).await().use { it.body?.string() }
            if (!body.isNullOrBlank()) {
                val playlists = parseJson(body).jsonObject["collection"]!!
                    .jsonArray.mapNotNull { diagnosticCatching(Stage.PLAYLIST_PARSE) { it.jsonObject.toPlaylist() }.getOrNull() }
                if (playlists.isNotEmpty())
                    shelves.add(Shelf.Lists.Items(
                        id = "artist_playlists", title = "Playlists",
                        list = playlists.map { it.toShelf().media }
                    ))
            }
        }

        return shelves.toFeed()
    }

    // ---- PLAYLIST ----

    override suspend fun loadPlaylist(playlist: Playlist): Playlist = playlist

    override suspend fun loadTracks(playlist: Playlist): Feed<Track> {
        val body = call(Stage.PLAYLIST,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/playlists/${playlist.id}?client_id=$clientId&representation=full").build()
        ).await().use { it.body?.string() }
        if (body.isNullOrBlank()) return listOf<Track>().toFeed()
        val root = parseJson(body).jsonObject
        val trackIds = root["tracks"]?.jsonArray?.mapNotNull {
            it.jsonObject["id"]?.jsonPrimitive?.longOrNull?.toString()
        } ?: return listOf<Track>().toFeed()

        if (trackIds.isEmpty()) return listOf<Track>().toFeed()

        val idsParam = trackIds.take(50).joinToString(",")
        val tracksBody = call(Stage.PLAYLIST_TRACKS,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/tracks?ids=$idsParam&client_id=$clientId").build()
        ).await().use { it.body?.string() } ?: return listOf<Track>().toFeed()

        val tracks = parseJson(tracksBody).jsonArray
            .mapNotNull { diagnosticCatching(Stage.TRACK_PARSE) { it.jsonObject.toTrack() }.getOrNull() }
            .filter { !hideSnip || !it.extras.containsKey("snip") }
        return tracks.toFeed()
    }

    override suspend fun loadFeed(playlist: Playlist): Feed<Shelf>? = null

    // ---- RADIO ----

    override suspend fun radio(item: EchoMediaItem, context: EchoMediaItem?): Radio {
        return Radio(
            id = item.id,
            title = "Radio: ${item.title}",
            cover = item.cover,
            extras = mapOf("seed_id" to item.id)
        )
    }

    override suspend fun loadRadio(radio: Radio): Radio = radio

    override suspend fun loadTracks(radio: Radio): Feed<Track> {
        val seedId = radio.extras["seed_id"] ?: radio.id
        val body = call(Stage.RADIO,
            Request.Builder()
                .url("https://api-v2.soundcloud.com/tracks/$seedId/related?client_id=$clientId&limit=20").build()
        ).await().use { it.body?.string() }
        if (body.isNullOrBlank()) return listOf<Track>().toFeed()
        val tracks = parseJson(body).jsonObject["collection"]!!
            .jsonArray.mapNotNull { diagnosticCatching(Stage.TRACK_PARSE) { it.jsonObject.toTrack() }.getOrNull() }
            .filter { !hideSnip || !it.extras.containsKey("snip") }
        return tracks.toFeed()
    }

    // ---- TRACK ----

    override suspend fun loadTrack(track: Track, isDownload: Boolean): Track = track

    override suspend fun loadStreamableMedia(streamable: Streamable, isDownload: Boolean): Streamable.Media {
        syncDiagnostics()
        return diagnostics.observe(Stage.STREAM_RESOLVE) {
            val url = streamable.id.toHttpUrlOrNull()?.newBuilder()
                ?.apply {
                    removeAllQueryParameters("client_id")
                    addQueryParameter("client_id", clientId)
                }?.build() ?: throw IllegalArgumentException("Invalid SoundCloud stream URL")
            val builder = Request.Builder().url(url)
            oauthToken?.let { builder.header("Authorization", "OAuth $it") }
            val response = call(Stage.STREAM, builder.build()).await()
            val body = response.use { it.body?.string() }
            if (!response.isSuccessful || body.isNullOrBlank())
                throw IllegalStateException("SoundCloud stream request failed (HTTP ${response.code})")
            val streamUrl = parseJson(body).jsonObject["url"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() && it != "null" }
                ?: throw IllegalStateException("SoundCloud stream response has no URL (HTTP ${response.code})")
            val isHls = streamable.id.contains("/stream/hls")
            if (isHls) streamUrl.toServerMedia(type = Streamable.SourceType.HLS)
            else streamUrl.toServerMedia()
        }
    }

    override suspend fun loadFeed(track: Track): Feed<Shelf>? = null

    // ---- HELPERS ----

    private fun kotlinx.serialization.json.JsonObject.toTrack(): Track {
        val id = this["id"]!!.jsonPrimitive.long.toString()
        val title = this["title"]!!.jsonPrimitive.content
        val duration = this["duration"]!!.jsonPrimitive.long
        val artwork = this["artwork_url"]?.jsonPrimitive?.contentOrNull?.replace("large", "t500x500")
        val user = this["user"]!!.jsonObject
        val artist = Artist(
            id = user["id"]!!.jsonPrimitive.long.toString(),
            name = user["username"]!!.jsonPrimitive.content,
            cover = user["avatar_url"]?.jsonPrimitive?.contentOrNull?.toImageHolder()
        )
        val transcodings = this["media"]?.jsonObject?.get("transcodings")?.jsonArray
        val isSnip = this["policy"]?.jsonPrimitive?.contentOrNull == "SNIP"
        val stream = pickStream(transcodings)

        return Track(
            id = id, title = title, artists = listOf(artist),
            cover = artwork?.toImageHolder(), duration = duration,
            isLikeable = oauthToken != null,
            extras = if (isSnip) mapOf("snip" to "true") else emptyMap(),
            streamables = if (stream != null)
                listOf(Streamable.server(id = stream.url, quality = 0, title = stream.title))
            else emptyList()
        )
    }

    private fun kotlinx.serialization.json.JsonObject.toPlaylist(): Playlist {
        val id = this["id"]!!.jsonPrimitive.long.toString()
        val title = this["title"]!!.jsonPrimitive.content
        val artwork = this["artwork_url"]?.jsonPrimitive?.contentOrNull?.replace("large", "t500x500")
        val user = this["user"]?.jsonObject
        val artist = user?.let {
            Artist(
                id = it["id"]!!.jsonPrimitive.long.toString(),
                name = it["username"]!!.jsonPrimitive.content,
                cover = it["avatar_url"]?.jsonPrimitive?.contentOrNull?.toImageHolder()
            )
        }
        return Playlist(
            id = id, title = title, isEditable = false, isPrivate = false,
            cover = artwork?.toImageHolder(),
            authors = if (artist != null) listOf(artist) else emptyList(),
            trackCount = this["track_count"]?.jsonPrimitive?.longOrNull,
            description = this["description"]?.jsonPrimitive?.contentOrNull
        )
    }

    private fun kotlinx.serialization.json.JsonObject.toArtist(): Artist {
        return Artist(
            id = this["id"]!!.jsonPrimitive.long.toString(),
            name = this["username"]!!.jsonPrimitive.content,
            cover = this["avatar_url"]?.jsonPrimitive?.contentOrNull?.replace("large", "t500x500")?.toImageHolder(),
            subtitle = this["followers_count"]?.jsonPrimitive?.longOrNull?.let { if (it > 0) "$it followers" else null },
            isFollowable = oauthToken != null
        )
    }
}

/**
 * Picks a stream that SoundCloud can resolve. Progressive streams are preferred. Some HLS entries
 * use the legacy `audio/mpegurl` type and answer 404, so HLS with an mp4 playlist comes next.
 */
internal data class StreamChoice(val url: String, val protocol: String, val mimeType: String) {
    val title: String
        get() = streamTitle(protocol, mimeType)
}

internal fun streamTitle(protocol: String, mimeType: String): String = when {
    protocol == "progressive" && mimeType.contains("mpeg", true) -> "SoundCloud MP3"
    mimeType.contains("mp4", true) -> "SoundCloud AAC (HLS)"
    protocol == "hls" -> "SoundCloud HLS"
    else -> "SoundCloud"
}

internal fun pickStream(transcodings: JsonArray?): StreamChoice? {
    val candidates = transcodings.orEmpty().mapNotNull { element ->
        val obj = element.jsonObject
        val format = obj["format"]?.jsonObject
        val url = obj["url"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() && it != "null" }
        val protocol = format?.get("protocol")?.jsonPrimitive?.contentOrNull
        if (url == null || protocol == null) null
        else StreamChoice(url, protocol, format["mime_type"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }
    return candidates.firstOrNull { it.protocol == "progressive" }
        ?: candidates.firstOrNull { it.protocol == "hls" && !it.mimeType.contains("mpegurl", true) }
        ?: candidates.firstOrNull { it.protocol == "hls" }
}

internal fun pickStreamUrl(transcodings: JsonArray?): String? = pickStream(transcodings)?.url
