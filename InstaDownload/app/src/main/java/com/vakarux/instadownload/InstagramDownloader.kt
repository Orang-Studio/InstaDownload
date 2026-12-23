package com.vakarux.instadownload

import android.content.Context
import androidx.annotation.StringRes
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.math.abs

data class PostMeta(
    val username: String?,
    val caption: String?,
    val url: String,
    val song: String?,
    val takenAtSec: Long,
)

private data class InstagramPostRef(
    val route: String,
    val shortcode: String,
)

data class MediaResult(
    val url: String,
    val isVideo: Boolean,
    val thumbnailUrl: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val durationSec: Double = 0.0,
    val reduced: Boolean = false,
    val baseName: String = "",
    val meta: PostMeta? = null,
) {
    val previewUrl: String? get() = thumbnailUrl ?: url.takeIf { !isVideo }
}

enum class PostType { PHOTO, VIDEO, CAROUSEL }

data class ProfilePost(
    val code: String,
    val type: PostType,
    val takenAtSec: Long,
    val caption: String,
    val previewUrl: String?,
    val mediaCount: Int,
)

class ProfilePage(val posts: List<ProfilePost>, val nextCursor: String?, val profilePicUrl: String?)

data class Highlight(val id: String, val title: String, val coverUrl: String?) {
    val url get() = "https://www.instagram.com/stories/highlights/$id/"
}

class IntendedErrorException(
    @StringRes val messageRes: Int,
    @StringRes val titleRes: Int? = null,
    val formatArgs: List<Any> = emptyList(),
    val suggestLogin: Boolean = false,
    cause: Throwable? = null,
) : Exception(null, cause) {
    fun resolveMessage(context: Context): String =
        if (formatArgs.isEmpty()) context.getString(messageRes)
        else context.getString(messageRes, *formatArgs.toTypedArray())

    fun resolveTitle(context: Context): String? =
        titleRes?.let(context::getString)
}

fun Throwable?.resolvedMessage(context: Context, fallback: String): String =
    (this as? IntendedErrorException)?.resolveMessage(context) ?: this?.message ?: fallback

private class NoPublicMediaException(message: String) : Exception(message)
private class HttpStatusException(val code: Int, message: String) : Exception(message)
private class StaleQueryException(message: String) : Exception(message)

object InstagramDownloader {

    private val SHORTCODE_REGEX = Pattern.compile(
        "(?:instagram\\.com|instagr\\.am)/(?:(?!(?:share|stories)/)[A-Za-z0-9_.]+/)?(reel|reels|p|tv)/(?!audio/)([A-Za-z0-9_-]+)"
    )
    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val INSTAGRAM_HOST_REGEX = Regex("""^https?://(?:www\.)?(?:instagram\.com|instagr\.am)/""", RegexOption.IGNORE_CASE)
    private val STORY_REGEX = Pattern.compile(
        "(?:instagram\\.com|instagr\\.am)/stories/(?!highlights(?:[/?#]|$))([A-Za-z0-9._]+)(?:/([0-9]+))?"
    )
    private val HIGHLIGHT_REGEX = Pattern.compile(
        "(?:instagram\\.com|instagr\\.am)/stories/highlights/([0-9]+)"
    )
    private val SHARE_REGEX = Regex("""(?:instagram\.com|instagr\.am)/share/""")
    private val FACEBOOK_REGEX = Regex(
        """^https?://(?:(?:www|m|web)\.)?(?:facebook\.com/(?:share/[rv]/|reels?/|watch/?\?v=|[^/]+/videos/)|fb\.watch/)""",
        RegexOption.IGNORE_CASE
    )
    private val PROFILE_REGEX = Pattern.compile(
        "^https?://(?:www\\.)?(?:instagram\\.com|instagr\\.am)/([A-Za-z0-9_.]+)/?(?:[?#].*)?$"
    )
    private val RESERVED_PROFILE_PATHS = setOf(
        "p", "reel", "reels", "tv", "share", "stories", "explore", "accounts", "direct",
        "about", "developer", "legal", "privacy", "graphql", "web", "download", "emails", "topics"
    )

    private val cookieStore = mutableMapOf<String, MutableList<Cookie>>()
    private val cookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>): Unit = synchronized(cookieStore) {
            cookieStore.getOrPut(url.host) { mutableListOf() }.apply {
                removeAll { c -> cookies.any { it.name == c.name } }
                addAll(cookies)
            }
        }
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            synchronized(cookieStore) { cookieStore[url.host]?.toList() ?: emptyList() }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .cookieJar(cookieJar)
        .build()
    private val sessionClient = client.newBuilder().cookieJar(CookieJar.NO_COOKIES).build()
    private val sessionNoRedirectClient = sessionClient.newBuilder().followRedirects(false).build()

    private val MOBILE_UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) " +
            "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"
    private const val DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64; rv:157.0) Gecko/20100101 Firefox/157.0"
    private const val IG_APP_ID = "936619743392459"
    private const val PROFILE_QUERY = "PolarisLoggedOutDesktopWWWProfilePostsTabContentQuery_connection"
    private const val HIGHLIGHTS_QUERY = "PolarisProfileStoryHighlightsTrayContentQuery"
    private const val IG_EPOCH_MS = 1314220021721L

    private var lsd: String? = null
    private val profileIds: MutableMap<String, String> = ConcurrentHashMap()
    private val profilePics: MutableMap<String, String> = ConcurrentHashMap()

    fun getMediaItems(
        sharedUrl: String,
        targetWidth: Int = Int.MAX_VALUE,
        session: IgSession? = null,
        allStories: Boolean = false,
    ): List<MediaResult> {
        if (isFacebookUrl(sharedUrl)) return tryFacebookVideo(sharedUrl.trim(), targetWidth)
        val postUrl = try {
            resolveShareUrl(sharedUrl)
        } catch (e: IOException) {
            throw networkError(e)
        }
        HIGHLIGHT_REGEX.matcher(postUrl).takeIf { it.find() }?.group(1)?.let { id ->
            val s = session ?: throw IntendedErrorException(
                R.string.error_highlights_login_required,
                titleRes = R.string.error_login_required_short_title,
                suggestLogin = true
            )
            return highlightReel(id, s, targetWidth)
        }
        if (STORY_REGEX.matcher(postUrl).find()) {
            val s = session ?: throw IntendedErrorException(
                R.string.error_stories_login_required,
                titleRes = R.string.error_login_required_short_title,
                suggestLogin = true
            )
            val mediaId = extractStoryMediaId(postUrl) ?: return try {
                storyReel(postUrl, null, s, targetWidth)
            } catch (e: IOException) {
                throw networkError(e)
            } ?: throw IntendedErrorException(
                R.string.error_no_active_story,
                titleRes = R.string.error_content_unavailable_title
            )
            if (allStories) runCatching { storyReel(postUrl, mediaId, s, targetWidth) }.getOrNull()?.let { return it }
            return tryMediaInfoApi(mediaId, s, targetWidth)
        }

        val post = extractPostRef(postUrl) ?: run {
            extractProfileUsername(postUrl)?.let { username ->
                return listOf(fetchProfilePicture(username))
            }
            throw IntendedErrorException(
                R.string.error_invalid_link,
                titleRes = R.string.error_invalid_link_title
            )
        }

        var postPageStatus: Int? = null
        var postPageNoPublicMedia = false
        val postPageError = try {
            return tryPostPage(post, targetWidth)
        } catch (e: IOException) {
            throw networkError(e)
        } catch (e: HttpStatusException) {
            postPageStatus = e.code
            if (e.code == 429) {
                throw IntendedErrorException(
                    R.string.error_rate_limited,
                    titleRes = R.string.error_rate_limited_title,
                    cause = e
                )
            }
            e.message ?: "Post HTTP ${e.code}"
        } catch (e: NoPublicMediaException) {
            postPageNoPublicMedia = true
            e.message ?: "No public media found"
        } catch (postFailure: Exception) {
            postFailure.message ?: postFailure.javaClass.simpleName
        }

        if (session != null) {
            val apiError = try {
                return tryMediaInfoApi(shortcodeToMediaId(post.shortcode), session, targetWidth)
            } catch (e: IOException) {
                throw networkError(e)
            } catch (e: IntendedErrorException) {
                if (e.messageRes == R.string.error_rate_limited_account) throw e
                e
            } catch (e: Exception) {
                e
            }

            try {
                return tryAuthenticatedPostPage(post, session, targetWidth)
            } catch (e: IOException) {
                throw networkError(e)
            } catch (pageErr: Exception) {
                if (apiError is IntendedErrorException) throw apiError
                throw Exception(
                    "Could not fetch this post.\n\n" +
                        "Post page: $postPageError\n" +
                        "Logged-in API: ${apiError.message}\n" +
                        "Logged-in page: ${pageErr.message}",
                    apiError
                )
            }
        }

        if (postPageStatus == 404) {
            throw IntendedErrorException(
                R.string.error_post_not_found,
                titleRes = R.string.error_post_not_found_title
            )
        }
        if (postPageNoPublicMedia) {
            throw IntendedErrorException(
                R.string.error_login_required,
                titleRes = R.string.error_login_required_title,
                suggestLogin = true
            )
        }

        throw Exception(
            "Could not fetch this post.\n\n" +
                "Post page: $postPageError"
        )
    }

    private fun networkError(cause: IOException) = IntendedErrorException(
        R.string.error_connection,
        titleRes = R.string.error_connection_title,
        cause = cause
    )

    private fun sessionCookie(session: IgSession) = listOfNotNull(
        "sessionid=${session.sessionId}",
        session.csrfToken?.let { "csrftoken=$it" },
        session.userId?.let { "ds_user_id=$it" },
    ).joinToString("; ")

    private fun storyReel(storyUrl: String, mediaId: String?, session: IgSession, targetWidth: Int): List<MediaResult>? {
        val username = STORY_REGEX.matcher(storyUrl).takeIf { it.find() }?.group(1) ?: return null
        val items = (storyPageData("stories/$username/?r=1", "xdt_api__v1__feed__reels_media", session) as? JSONObject)
            ?.optJSONArray("reels_media")?.optJSONObject(0)?.optJSONArray("items")
            ?.let { arr -> (0 until arr.length()).mapNotNull { arr.optJSONObject(it) } }
            ?.takeIf { list -> mediaId == null || list.any { it.optString("pk") == mediaId } }
            ?: return null

        return items.mapNotNull { item ->
            val pk = item.optString("pk")
            item.put("user", (item.optJSONObject("user") ?: JSONObject()).put("username", username))
            extractSingleStoryItem(item, targetWidth)?.copy(
                baseName = postBaseName(item, item.optString("code").ifBlank { pk }),
                meta = postMeta(item, InstagramPostRef("p", "")).copy(url = "https://www.instagram.com/stories/$username/$pk/"),
            )
        }.ifEmpty { null }
    }

    private fun highlightReel(id: String, session: IgSession, targetWidth: Int): List<MediaResult> {
        val reel = try {
            (storyPageData("stories/highlights/$id/", "xdt_api__v1__feed__reels_media__connection", session) as? JSONObject)
                ?.optJSONArray("edges")?.optJSONObject(0)?.optJSONObject("node")
        } catch (e: IOException) {
            throw networkError(e)
        } ?: throw IntendedErrorException(
            R.string.error_highlight_unavailable,
            titleRes = R.string.error_highlight_unavailable_title,
            suggestLogin = true
        )
        val items = reel.optJSONArray("items") ?: JSONArray()
        return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { item ->
            reel.optJSONObject("user")?.optString("username")?.takeIf { it.isNotBlank() }?.let { name ->
                item.put("user", (item.optJSONObject("user") ?: JSONObject()).put("username", name))
            }
            extractSingleStoryItem(item, targetWidth)?.copy(
                baseName = postBaseName(item, item.optString("code").ifBlank { item.optString("pk") }),
                meta = postMeta(item, InstagramPostRef("stories/highlights", id)),
            )
        }.ifEmpty { throw Exception("This highlight has no downloadable media") }
    }

    private fun storyPageData(path: String, key: String, session: IgSession): Any? {
        val html = sessionHtml(path, session) ?: return null
        return Regex("""<script\b[^>]*\bdata-sjs[^>]*>(\{.+?\})</script>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(html)
            .filter { it.groupValues[1].contains(key) }
            .firstNotNullOfOrNull { runCatching { findKey(JSONObject(it.groupValues[1]), key) }.getOrNull() }
    }

    private fun sessionHtml(path: String, session: IgSession): String? =
        sessionClient.newCall(
            Request.Builder()
                .url("https://www.instagram.com/$path")
                .header("User-Agent", DESKTOP_UA)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Sec-Fetch-Dest", "document")
                .header("Sec-Fetch-Mode", "navigate")
                .header("Cookie", sessionCookie(session))
                .get().build()
        ).execute().use { it.body?.string() }

    fun hasActiveStory(username: String, session: IgSession): Boolean =
        ((storyPageData("stories/$username/?r=1", "xdt_api__v1__feed__reels_media", session) as? JSONObject)
            ?.optJSONArray("reels_media")?.length() ?: 0) > 0

    fun fetchHighlights(username: String, session: IgSession, settings: AppSettings): List<Highlight> {
        val html = sessionHtml("$username/", session) ?: throw Exception("Profile page: empty body")
        val token = { name: String -> Regex(""""$name",\[\],\{"token":"([^"]+)"""").find(html)?.groupValues?.get(1) }
        val dtsg = token("DTSGInitialData") ?: throw Exception("Session expired, log in again")
        val pageLsd = token("LSD").orEmpty()
        val userId = Regex(""""profile_id":"(\d+)"""").find(html)?.groupValues?.get(1)
            ?: throw Exception("Could not find @$username")
        settings.highlightsQuery?.let { cached ->
            queryHighlights(userId, cached, pageLsd, dtsg, session)?.let { return it }
        }
        val fresh = discoverQuery(html, HIGHLIGHTS_QUERY)
        settings.highlightsQuery = fresh
        return queryHighlights(userId, fresh, pageLsd, dtsg, session)
            ?: throw Exception("Could not load highlights for @$username")
    }

    private fun queryHighlights(userId: String, query: String, pageLsd: String, dtsg: String, session: IgSession): List<Highlight>? {
        val text = sessionClient.newCall(
            Request.Builder()
                .url("https://www.instagram.com/api/graphql")
                .header("User-Agent", DESKTOP_UA)
                .header("X-IG-App-ID", IG_APP_ID)
                .header("X-CSRFToken", session.csrfToken.orEmpty())
                .header("X-FB-LSD", pageLsd)
                .header("X-FB-Friendly-Name", HIGHLIGHTS_QUERY)
                .header("X-ASBD-ID", "359341")
                .header("Origin", "https://www.instagram.com")
                .header("Sec-Fetch-Dest", "empty")
                .header("Sec-Fetch-Mode", "cors")
                .header("Sec-Fetch-Site", "same-origin")
                .header("Cookie", sessionCookie(session))
                .post(
                    FormBody.Builder()
                        .add("lsd", pageLsd)
                        .add("fb_dtsg", dtsg)
                        .add("fb_api_caller_class", "RelayModern")
                        .add("fb_api_req_friendly_name", HIGHLIGHTS_QUERY)
                        .add("server_timestamps", "true")
                        .add("variables", JSONObject().put("user_id", userId).toString())
                        .add("doc_id", query.substringBefore('\n'))
                        .build()
                ).build()
        ).execute().use { it.body?.string().orEmpty() }
        val edges = runCatching { JSONObject(text) }.getOrNull()
            ?.optJSONObject("data")?.optJSONObject("highlights")?.optJSONArray("edges") ?: return null
        return (0 until edges.length()).mapNotNull { edges.optJSONObject(it)?.optJSONObject("node") }.map { node ->
            Highlight(
                id = node.optString("id").removePrefix("highlight:"),
                title = node.optString("title"),
                coverUrl = node.optJSONObject("cover_media")?.optJSONObject("cropped_image_version")
                    ?.optString("url")?.takeIf { it.isNotBlank() },
            )
        }
    }

    private fun findKey(value: Any?, key: String): Any? {
        when (value) {
            is JSONObject -> {
                if (value.has(key)) return value.opt(key)
                value.keys().forEach { k -> findKey(value.opt(k), key)?.let { return it } }
            }
            is JSONArray -> for (i in 0 until value.length()) findKey(value.opt(i), key)?.let { return it }
        }
        return null
    }

    fun isSharedStory(url: String, item: MediaResult): Boolean =
        extractStoryMediaId(url)?.let { item.meta?.url?.endsWith("/$it/") } ?: true

    private fun tryMediaInfoApi(mediaId: String, session: IgSession, targetWidth: Int): List<MediaResult> {
        val resp = try {
            sessionNoRedirectClient.newCall(
                Request.Builder()
                    .url("https://www.instagram.com/api/v1/media/$mediaId/info/")
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "*/*")
                    .header("X-IG-App-ID", IG_APP_ID)
                    .header("X-CSRFToken", session.csrfToken.orEmpty())
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Origin", "https://www.instagram.com")
                    .header("Referer", "https://www.instagram.com/")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .header("Cookie", sessionCookie(session))
                    .get().build()
            ).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }

        if (resp.isRedirect) {
            val location = resp.header("Location").orEmpty()
            resp.close()
            if (location.contains("/accounts/login")) throw IntendedErrorException(
                R.string.error_session_expired,
                titleRes = R.string.error_session_expired_title,
                suggestLogin = true
            )
            throw Exception("Media info HTTP ${resp.code}: redirected to $location")
        }

        val body = resp.use { it.body?.string().orEmpty() }
        if (resp.code == 429) {
            throw IntendedErrorException(
                R.string.error_rate_limited_account,
                titleRes = R.string.error_rate_limited_title
            )
        }
        if (resp.code == 401 || resp.code == 403 || body.trimStart().startsWith('<')) {
            val apiMsg = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
            if (apiMsg.contains("wait a few minutes", ignoreCase = true)) {
                throw IntendedErrorException(
                    R.string.error_rate_limited_account,
                    titleRes = R.string.error_rate_limited_title
                )
            }
            throw IntendedErrorException(
                R.string.error_session_expired,
                titleRes = R.string.error_session_expired_title,
                suggestLogin = true
            )
        }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: throw Exception("Media info HTTP ${resp.code}: bad JSON — ${body.take(150)}")
        val item = json.optJSONArray("items")?.optJSONObject(0) ?: run {
            val msg = json.optString("message").ifBlank { "no media returned" }
            if (msg.contains("geoblock", ignoreCase = true)) throw IntendedErrorException(
                R.string.error_region_blocked,
                titleRes = R.string.error_content_unavailable_title
            )
            if (resp.code == 404 || msg.contains("not found", ignoreCase = true) ||
                msg.contains("not authorized", ignoreCase = true) ||
                msg.contains("private", ignoreCase = true)
            ) {
                throw IntendedErrorException(
                    R.string.error_content_unavailable,
                    titleRes = R.string.error_content_unavailable_title
                )
            }
            throw Exception("Media info HTTP ${resp.code}: $msg")
        }

        val code = item.optString("code").ifBlank { mediaId }
        return extractProductMedia(item, targetWidth, postBaseName(item, code), postMeta(item, InstagramPostRef("p", code)))
            .ifEmpty { throw Exception("Media info: no downloadable media") }
    }

    private fun extractStoryMediaId(url: String): String? {
        val m = STORY_REGEX.matcher(url)
        return if (m.find()) m.group(2) else null
    }

    private val SIZE_TOKEN = Regex("""_[ps](\d+)x(\d+)""")

    private fun JSONObject.renditionWidth(): Int = optInt("width").takeIf { it > 0 }
        ?: SIZE_TOKEN.find(optString("url"))?.groupValues?.get(1)?.toInt() ?: Int.MAX_VALUE

    private fun JSONObject.renditionHeight(): Int = optInt("height").takeIf { it > 0 }
        ?: SIZE_TOKEN.find(optString("url"))?.groupValues?.get(2)?.toInt() ?: 0

    private fun JSONArray?.pick(targetWidth: Int): JSONObject? =
        (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }
            .filter { it.optString("url").isNotBlank() && !it.optString("url").contains(Regex("stp=c\\d")) }
            .minByOrNull { abs(it.renditionWidth() - targetWidth) }

    private fun extractSingleStoryItem(item: JSONObject, targetWidth: Int): MediaResult? {
        val images = item.optJSONObject("image_versions2")?.optJSONArray("candidates")
        val videos = item.optJSONArray("video_versions")
        val preview = images.pick(minOf(targetWidth, 640))?.optString("url")
            ?: item.optString("display_url").takeIf { it.isNotBlank() }

        val video = videos.pick(targetWidth)
        val chosen = video ?: images.pick(targetWidth)
            ?: return preview?.let { MediaResult(it, isVideo = false, thumbnailUrl = it) }
        val best = (if (video != null) videos else images).pick(Int.MAX_VALUE)?.renditionWidth() ?: 0
        val width = chosen.renditionWidth().takeIf { it < Int.MAX_VALUE } ?: item.optInt("original_width")
        val height = chosen.renditionHeight().takeIf { it > 0 } ?: item.optInt("original_height")
        return MediaResult(
            url = chosen.optString("url"),
            isVideo = video != null,
            thumbnailUrl = preview,
            width = width,
            height = height,
            durationSec = item.optDouble("video_duration", 0.0).takeIf { it > 0 }
                ?: dashDuration(item.optString("video_dash_manifest")),
            reduced = chosen.renditionWidth() < best
        )
    }

    private fun fetchProfilePicture(username: String): MediaResult {
        val response = try {
            client.newCall(
                Request.Builder()
                    .url("https://www.instagram.com/$username/")
                    .header("User-Agent", "Googlebot/2.1 (+http://www.google.com/bot.html)")
                    .get().build()
            ).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }

        val html = response.use {
            val body = it.body?.string()
                ?: throw Exception("Profile HTTP ${it.code}: empty body")
            when {
                it.code == 404 -> throw IntendedErrorException(
                    R.string.error_account_not_found_format,
                    titleRes = R.string.error_account_not_found_title,
                    formatArgs = listOf(username)
                )
                it.code == 429 -> throw IntendedErrorException(
                    R.string.error_rate_limited,
                    titleRes = R.string.error_rate_limited_title
                )
                !it.isSuccessful -> throw Exception("Profile HTTP ${it.code}")
            }
            body
        }

        val picUrl = Regex("""<meta property="og:image" content="([^"]+)"""")
            .find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
            ?: throw IntendedErrorException(
                R.string.error_profile_pic_not_found_format,
                titleRes = R.string.error_account_not_found_title,
                formatArgs = listOf(username)
            )

        return MediaResult(
            picUrl, isVideo = false, baseName = "${username}_profile",
            meta = PostMeta(username, null, "https://www.instagram.com/$username/", null, 0L)
        )
    }

    fun extractProfileUsername(url: String): String? {
        val m = PROFILE_REGEX.matcher(url.trim())
        return if (m.matches()) m.group(1)?.takeUnless { it.lowercase() in RESERVED_PROFILE_PATHS } else null
    }

    fun isProfileUrl(url: String): Boolean = extractProfileUsername(url) != null

    fun extractUrl(text: String): String = URL_REGEX.find(text)?.value ?: text.trim()

    fun isPostUrl(url: String): Boolean = INSTAGRAM_HOST_REGEX.containsMatchIn(url) &&
        (SHARE_REGEX.containsMatchIn(url) || SHORTCODE_REGEX.matcher(url).find())

    fun isFacebookUrl(url: String): Boolean = FACEBOOK_REGEX.containsMatchIn(url.trim())

    private fun tryFacebookVideo(url: String, targetWidth: Int): List<MediaResult> {
        val requestUrl = url.replaceFirst(Regex("://(?:m|web)\\.facebook\\.com/", RegexOption.IGNORE_CASE), "://www.facebook.com/")
        val response = try {
            client.newCall(
                Request.Builder()
                    .url(requestUrl)
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .header("Sec-Fetch-User", "?1")
                    .header("Upgrade-Insecure-Requests", "1")
                    .get().build()
            ).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }
        val (html, finalUrl) = response.use {
            if (!it.isSuccessful) throw IntendedErrorException(
                R.string.error_facebook_http_format,
                titleRes = R.string.error_video_unavailable_title,
                formatArgs = listOf(it.code)
            )
            (it.body?.string() ?: "") to it.request.url.toString().substringBefore('?')
        }
        val unescape = { raw: String -> JSONObject("""{"v":"$raw"}""").getString("v") }
        val hd = Regex(""""browser_native_hd_url":"((?:\\.|[^"\\])*)"""").find(html)?.groupValues?.get(1)?.let(unescape)?.takeIf { it.isNotBlank() }
        val sd = Regex(""""browser_native_sd_url":"((?:\\.|[^"\\])*)"""").find(html)?.groupValues?.get(1)?.let(unescape)?.takeIf { it.isNotBlank() }
        val chosen = (if (targetWidth <= 540) sd ?: hd else hd ?: sd)
            ?: throw IntendedErrorException(
                R.string.error_facebook_unavailable,
                titleRes = R.string.error_video_unavailable_title
            )
        val thumb = Regex(""""preferred_thumbnail":\{"image":\{"uri":"((?:\\.|[^"\\])*)"""").find(html)?.groupValues?.get(1)?.let(unescape)
            ?: Regex("""property="og:image" content="([^"]+)"""").find(html)?.groupValues?.get(1)?.replace("&amp;", "&")
        val durationSec = Regex(""""playable_duration_in_ms":(\d+)""").find(html)?.groupValues?.get(1)?.toDoubleOrNull()?.div(1000.0) ?: 0.0
        val width = Regex("""_(\d+)p\b""").find(chosen)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val caption = Regex("""property="og:description" content="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?.replace("&amp;", "&")?.replace("&quot;", "\"")?.replace("&#039;", "'")?.trim()?.takeIf { it.isNotBlank() }
        val postUrl = if (finalUrl.contains("/share/")) {
            Regex("""property="og:url" content="([^"]+)"""")
                .find(html)
                ?.groupValues?.get(1)
                ?.replace("&amp;", "&")
                ?.substringBefore('?')
                ?.takeIf { it.isNotBlank() && !it.contains("/share/") }
                ?: finalUrl
        } else {
            finalUrl
        }
        val id = Regex("""/(?:reels?|videos)/(\d+)""").find(postUrl)?.groupValues?.get(1)
            ?: postUrl.trimEnd('/').substringAfterLast('/')
        return listOf(
            MediaResult(
                url = chosen,
                isVideo = true,
                thumbnailUrl = thumb,
                width = width,
                durationSec = durationSec,
                reduced = chosen == sd && hd != null && width > 0,
                baseName = "facebook_$id",
                meta = PostMeta(null, caption, postUrl, null, 0L),
            )
        )
    }

    fun fetchProfilePage(username: String, cursor: String?, settings: AppSettings): ProfilePage {
        val html = if (cursor == null || lsd == null || username !in profileIds) profileHtml(username) else null
        settings.profileQuery?.let { cached ->
            try {
                return queryProfile(username, cursor, cached)
            } catch (e: StaleQueryException) {
                settings.profileQuery = null
            }
        }
        val fresh = discoverQuery(html ?: profileHtml(username), PROFILE_QUERY)
        settings.profileQuery = fresh
        return try {
            queryProfile(username, cursor, fresh)
        } catch (e: StaleQueryException) {
            throw IntendedErrorException(
                R.string.error_profile_unavailable_format,
                titleRes = R.string.error_profile_unavailable_title,
                formatArgs = listOf(username),
                cause = e
            )
        }
    }

    private fun profileHtml(username: String): String {
        val response = try {
            client.newCall(
                Request.Builder()
                    .url("https://www.instagram.com/$username/")
                    .header("User-Agent", DESKTOP_UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "en-US,en;q=0.9")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "none")
                    .header("Sec-Fetch-User", "?1")
                    .header("Upgrade-Insecure-Requests", "1")
                    .get().build()
            ).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }
        val html = response.use {
            val body = it.body?.string()
                ?: throw Exception("Profile HTTP ${it.code}: empty body")
            when {
                it.code == 404 -> throw IntendedErrorException(
                    R.string.error_account_not_found_format,
                    titleRes = R.string.error_account_not_found_title,
                    formatArgs = listOf(username)
                )
                it.code == 429 -> throw IntendedErrorException(
                    R.string.error_rate_limited_retry,
                    titleRes = R.string.error_rate_limited_title
                )
                !it.isSuccessful -> throw Exception("Profile HTTP ${it.code}")
            }
            body
        }
        lsd = Regex(""""LSD",\[\],\{"token":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: throw Exception("Profile page: no LSD token")
        Regex(""""profile_pic_url":"([^"]+)"""").find(html)?.groupValues?.get(1)?.let {
            profilePics[username] = JSONObject("{\"u\":\"$it\"}").getString("u")
        }
        profileIds[username] = Regex(""""all_media_count":[^,]*,"id":"(\d+)"""").find(html)?.groupValues?.get(1)
            ?: throw IntendedErrorException(
                R.string.error_profile_not_found_format,
                titleRes = R.string.error_account_not_found_title,
                formatArgs = listOf(username)
            )
        return html
    }

    private fun discoverQuery(html: String, name: String): String {
        var docId: String? = null
        var providedVariables: List<String>? = null
        val docRegex = Regex(""""${name}_instagramRelayOperation",\[\],\(function\([^)]*\)\{\w+\.exports="(\d+)"""")
        val varsRegex = Regex("""name:"$name",operationKind:"query",text:null(?:,providedVariables:\{([^}]*)\})?""")
        Regex("""https:\\?/\\?/static\.cdninstagram\.com\\?/rsrc\.php\\?/[^"]+?\.js[^"]*""").findAll(html)
            .map { it.value.replace("\\/", "/") }.distinct().toList().asReversed()
            .forEach { jsUrl ->
                if (docId != null && providedVariables != null) return@forEach
                val js = runCatching {
                    client.newCall(Request.Builder().url(jsUrl).header("User-Agent", DESKTOP_UA).get().build())
                        .execute().use { it.body?.string() }
                }.getOrNull() ?: return@forEach
                docId = docId ?: docRegex.find(js)?.groupValues?.get(1)
                providedVariables = providedVariables ?: varsRegex.find(js)?.groupValues?.get(1)
                    ?.let { Regex("__relay_internal__pv__\\w+").findAll(it).map { m -> m.value }.distinct().toList() }
            }
        return "${docId ?: throw Exception("Could not find Instagram's $name")}\n" +
            providedVariables.orEmpty().joinToString(",")
    }

    private fun queryProfile(username: String, cursor: String?, query: String): ProfilePage {
        val docId = query.substringBefore('\n')
        val variables = JSONObject()
            .put("after", cursor ?: JSONObject.NULL)
            .put("first", 12)
            .put("id", profileIds.getValue(username))
        query.substringAfter('\n').split(',').filter { it.isNotBlank() }.forEach { variables.put(it, false) }
        val csrf = synchronized(cookieStore) {
            cookieStore["www.instagram.com"]?.firstOrNull { it.name == "csrftoken" }?.value.orEmpty()
        }
        val response = try {
            client.newCall(
                Request.Builder()
                    .url("https://www.instagram.com/api/graphql")
                    .header("User-Agent", DESKTOP_UA)
                    .header("X-IG-App-ID", IG_APP_ID)
                    .header("X-CSRFToken", csrf)
                    .header("X-FB-LSD", lsd.orEmpty())
                    .header("X-FB-Friendly-Name", PROFILE_QUERY)
                    .header("X-ASBD-ID", "359341")
                    .header("Origin", "https://www.instagram.com")
                    .header("Referer", "https://www.instagram.com/$username")
                    .header("Sec-Fetch-Dest", "empty")
                    .header("Sec-Fetch-Mode", "cors")
                    .header("Sec-Fetch-Site", "same-origin")
                    .post(
                        FormBody.Builder()
                            .add("av", "0")
                            .add("__user", "0")
                            .add("__a", "1")
                            .add("lsd", lsd.orEmpty())
                            .add("fb_api_caller_class", "RelayModern")
                            .add("fb_api_req_friendly_name", PROFILE_QUERY)
                            .add("server_timestamps", "true")
                            .add("variables", variables.toString())
                            .add("doc_id", docId)
                            .build()
                    ).build()
            ).execute()
        } catch (e: IOException) {
            throw networkError(e)
        }
        val text = response.use { it.body?.string().orEmpty() }
        if (response.code == 429) throw IntendedErrorException(
            R.string.error_rate_limited_retry,
            titleRes = R.string.error_rate_limited_title
        )
        val connection = runCatching { JSONObject(text) }.getOrNull()
            ?.optJSONObject("data")?.optJSONObject("node")?.optJSONObject("polaris_ordered_timeline_connection")
            ?: throw StaleQueryException("Profile query HTTP ${response.code}: ${text.take(200)}")

        val edges = connection.optJSONArray("edges") ?: JSONArray()
        val posts = (0 until edges.length()).mapNotNull { i ->
            val node = edges.optJSONObject(i)?.optJSONObject("node") ?: return@mapNotNull null
            val code = node.optString("code").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ProfilePost(
                code = code,
                type = when (node.optInt("media_type")) {
                    8 -> PostType.CAROUSEL
                    2 -> PostType.VIDEO
                    else -> PostType.PHOTO
                },
                takenAtSec = node.optString("pk").toLongOrNull()?.let { ((it shr 23) + IG_EPOCH_MS) / 1000 } ?: 0L,
                caption = node.optJSONObject("caption")?.optString("text").orEmpty(),
                previewUrl = node.optString("display_uri").takeIf { it.isNotBlank() },
                mediaCount = node.optInt("carousel_media_count").coerceAtLeast(1),
            )
        }
        val pageInfo = connection.optJSONObject("page_info")
        val next = pageInfo?.optString("end_cursor")
            ?.takeIf { pageInfo.optBoolean("has_next_page") && it.isNotBlank() && it != cursor }
        return ProfilePage(posts, next, profilePics[username])
    }

    private fun dashDuration(manifest: String): Double {
        val m = Regex("""mediaPresentationDuration="PT(?:(\d+)H)?(?:(\d+)M)?(?:([\d.]+)S)?"""").find(manifest)
            ?: return 0.0
        val (h, min, sec) = m.destructured
        return (h.toDoubleOrNull() ?: 0.0) * 3600 + (min.toDoubleOrNull() ?: 0.0) * 60 + (sec.toDoubleOrNull() ?: 0.0)
    }

    private fun tryPostPage(post: InstagramPostRef, targetWidth: Int): List<MediaResult> {
        val response = client.newCall(
            Request.Builder()
                .url("https://www.instagram.com/${post.route}/${post.shortcode}/")
                .header("User-Agent", "Googlebot/2.1 (+http://www.google.com/bot.html)")
                .get().build()
        ).execute()

        response.use {
            if (!response.isSuccessful) throw HttpStatusException(response.code, "Post HTTP ${response.code}")
            val source = response.body?.source() ?: throw Exception("Post HTTP ${response.code}: empty body")
            val expectedMediaId = shortcodeToMediaId(post.shortcode)
            while (true) {
                val end = source.indexOf(SCRIPT_END)
                if (end == -1L) break
                val chunk = source.readUtf8(end + SCRIPT_END.size)
                if (!chunk.contains(expectedMediaId)) continue
                val json = SJS_SCRIPT.find(chunk)?.let { runCatching { JSONObject(it.groupValues[1]) }.getOrNull() } ?: continue
                val product = findPublicProduct(json, expectedMediaId) ?: continue
                extractProductMedia(product, targetWidth, postBaseName(product, post.shortcode), postMeta(product, post))
                    .takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        throw NoPublicMediaException("Post HTTP ${response.code}: no public media found")
    }

    private fun tryAuthenticatedPostPage(
        post: InstagramPostRef,
        session: IgSession,
        targetWidth: Int,
    ): List<MediaResult> {
        val html = sessionHtml("${post.route}/${post.shortcode}/", session)
            ?: throw Exception("Authenticated post page: empty body")
        val expectedMediaId = shortcodeToMediaId(post.shortcode)
        for (match in SJS_SCRIPT.findAll(html)) {
            val raw = match.groupValues[1]
            if (!raw.contains(expectedMediaId)) continue
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: continue
            val product = findPublicProduct(json, expectedMediaId) ?: continue
            extractProductMedia(product, targetWidth, postBaseName(product, post.shortcode), postMeta(product, post))
                .takeIf { it.isNotEmpty() }?.let { return it }
        }
        throw Exception("Authenticated post page: no media found for $expectedMediaId")
    }

    private val SCRIPT_END = "</script>".encodeUtf8()
    private val SJS_SCRIPT = Regex("""<script\b[^>]*\bdata-sjs[^>]*>(\{.+?\})</script>""", RegexOption.DOT_MATCHES_ALL)

    private fun findPublicProduct(value: Any?, expectedMediaId: String): JSONObject? {
        when (value) {
            is JSONObject -> {
                value.optJSONObject("if_not_gated_logged_out")?.let {
                    if (it.optString("pk") == expectedMediaId || it.optString("id") == expectedMediaId)
                        return it
                }
                if ((value.optString("pk") == expectedMediaId || value.optString("id") == expectedMediaId) &&
                    (value.has("video_versions") || value.has("carousel_media") || value.has("image_versions2")))
                    return value

                val keys = value.keys()
                while (keys.hasNext()) {
                    findPublicProduct(value.opt(keys.next()), expectedMediaId)?.let { return it }
                }
            }
            is JSONArray -> for (i in 0 until value.length()) {
                findPublicProduct(value.opt(i), expectedMediaId)?.let { return it }
            }
        }
        return null
    }

    private fun postUsername(product: JSONObject): String? =
        (product.optJSONObject("user") ?: product.optJSONObject("owner"))
            ?.optString("username")?.takeIf { it.isNotBlank() }

    private fun postBaseName(product: JSONObject, shortcode: String): String {
        val rawCaption = product.optJSONObject("caption")?.optString("text").orEmpty()
        val desc = Normalizer.normalize(rawCaption, Normalizer.Form.NFKC)
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()
            .takeSafe(30)
            .trim()
            .replace(' ', '_')
        return listOfNotNull(postUsername(product), desc.ifBlank { null }, if (desc.isBlank()) shortcode else shortcode.take(3))
            .joinToString("_")
    }

    private fun postMeta(product: JSONObject, post: InstagramPostRef): PostMeta {
        val clips = product.optJSONObject("clips_metadata")
        val licensed = clips?.optJSONObject("music_info")?.optJSONObject("music_asset_info")
            ?.let { listOf(it.optString("display_artist"), it.optString("title")) }
        val original = clips?.optJSONObject("original_sound_info")
            ?.let { listOf(it.optJSONObject("ig_artist")?.optString("username").orEmpty(), it.optString("original_audio_title")) }
        return PostMeta(
            username = postUsername(product),
            caption = product.optJSONObject("caption")?.optString("text")?.takeIf { it.isNotBlank() },
            url = "https://www.instagram.com/${post.route}/${post.shortcode}/",
            song = (licensed ?: original)?.filter { it.isNotBlank() }?.joinToString(" - ")?.takeIf { it.isNotBlank() },
            takenAtSec = product.optLong("taken_at"),
        )
    }

    private fun extractProductMedia(product: JSONObject, targetWidth: Int, baseName: String, meta: PostMeta): List<MediaResult> {
        product.optJSONArray("carousel_media")?.let { carousel ->
            return (0 until carousel.length()).mapNotNull { i ->
                carousel.optJSONObject(i)?.let { extractSingleStoryItem(it, targetWidth) }
                    ?.copy(baseName = "${baseName}_${i + 1}", meta = meta)
            }
        }
        return listOfNotNull(extractSingleStoryItem(product, targetWidth)?.copy(baseName = baseName, meta = meta))
    }

    private fun shortcodeToMediaId(shortcode: String): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        var id = 0L
        for (character in shortcode) {
            val digit = alphabet.indexOf(character)
            require(digit >= 0) { "Invalid Instagram shortcode" }
            id = Math.addExact(Math.multiplyExact(id, 64L), digit.toLong())
        }
        return id.toString()
    }

    private fun mediaRequest(url: String) = Request.Builder()
        .url(url)
        .header("User-Agent", MOBILE_UA)
        .header("Referer", "https://www.instagram.com/")
        .get().build()

    fun downloadToStream(url: String, out: java.io.OutputStream) {
        client.newCall(mediaRequest(url)).execute().use { response ->
            if (!response.isSuccessful) throw Exception("Download HTTP ${response.code}")
            response.body?.byteStream()?.copyTo(out)
                ?: throw Exception("Empty download body")
        }
    }

    fun contentLength(url: String): Long =
        client.newCall(mediaRequest(url).newBuilder().head().build()).execute().use {
            it.header("Content-Length")?.toLongOrNull() ?: -1L
        }

    fun fetchBytes(url: String): ByteArray {
        return client.newCall(mediaRequest(url)).execute().use { response ->
            if (!response.isSuccessful) throw Exception("Preview HTTP ${response.code}")
            response.body?.bytes() ?: throw Exception("Empty preview body")
        }
    }

    // /share is just a redirect
    private fun resolveShareUrl(url: String): String {
        if (!SHARE_REGEX.containsMatchIn(url)) return url
        return client.newCall(
            Request.Builder().url(url)
                .header("User-Agent", "Googlebot/2.1 (+http://www.google.com/bot.html)")
                .head().build()
        ).execute().use { it.request.url.toString() }
    }

    private fun extractPostRef(url: String): InstagramPostRef? {
        val m = SHORTCODE_REGEX.matcher(url)
        return if (m.find()) {
            InstagramPostRef(
                route = m.group(1)!!.let { if (it == "reels") "reel" else it },
                shortcode = m.group(2)!!.take(11)
            )
        } else null
    }

}
