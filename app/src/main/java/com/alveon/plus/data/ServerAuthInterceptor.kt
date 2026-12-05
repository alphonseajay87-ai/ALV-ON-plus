package com.alveon.plus.data

import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response

/** Adds HTTP Basic auth, but only for requests to the exact host/port of a saved server. */
class ServerAuthInterceptor(private val servers: () -> List<ServerEntry>) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (request.header("Authorization") != null) return chain.proceed(request)
        val sameHost = servers().filter { s ->
            s.url.toHttpUrlOrNull()?.let { it.host == request.url.host && it.port == request.url.port } == true
        }
        // Jellyfin uses its own token instead of Basic auth
        sameHost.firstOrNull { it.type == ServerType.JELLYFIN }?.let { jf ->
            val token = JellyfinClient.tokenFor(jf.id)
            return chain.proceed(if (token != null) request.newBuilder().header("X-Emby-Token", token).build() else request)
        }
        val match = sameHost.firstOrNull { it.username.isNotBlank() } ?: return chain.proceed(request)
        return chain.proceed(
            request.newBuilder().header("Authorization", Credentials.basic(match.username, match.password)).build()
        )
    }
}
