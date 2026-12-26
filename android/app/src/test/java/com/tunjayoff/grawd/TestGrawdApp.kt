package com.tunjayoff.grawd

import android.content.Context
import com.tunjayoff.grawd.data.ReleaseChecker
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody

/** GitHub as the app sees it, without any network. Offline until [latest] is set. */
class FakeGitHub {
    @Volatile
    var latest: String? = null
    val requests = AtomicInteger()

    fun checker(context: Context) = ReleaseChecker(
        context,
        currentVersion = "1.2.1", // Whatever the build says, so that the tests outlive the next release
        http = OkHttpClient.Builder().addInterceptor { chain ->
            requests.incrementAndGet()
            val body = latest ?: throw IOException("offline")
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build(),
    )
}

fun releaseJson(
    tag: String,
    name: String = tag,
    body: String = "",
    url: String = "https://github.com/tunjayoff/grawd/releases/tag/$tag",
    extra: String = "",
) = """{"tag_name":"$tag","name":"$name","body":"$body","html_url":"$url","published_at":"2027-01-03T12:00:00Z",$extra"assets":[]}"""

/** The application of all tests that do not ask for another one, see `robolectric.properties`. */
class TestGrawdApp : GrawdApp() {
    val gitHub = FakeGitHub()

    override fun createReleaseChecker() = gitHub.checker(this)
}
