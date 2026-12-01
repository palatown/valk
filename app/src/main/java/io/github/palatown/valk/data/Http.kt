package io.github.palatown.valk.data

import io.github.palatown.valk.BuildConfig
import java.net.HttpURLConnection
import java.net.URL

/**
 * How valk introduces itself to the services it uses: the app, its version and where to read about
 * it, as tile and data providers ask of apps. Nothing about the user or the device.
 */
object Http {
    val AGENT = "valk/${BuildConfig.VERSION_NAME} (+https://github.com/palatown/valk)"

    /** A connection to [url] that says who's asking. */
    fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply { setRequestProperty("User-Agent", AGENT) }

    /** For MapLibre's client: the same User-Agent on everything the map asks for. */
    val interceptor = okhttp3.Interceptor { chain ->
        chain.proceed(chain.request().newBuilder().header("User-Agent", AGENT).build())
    }
}
