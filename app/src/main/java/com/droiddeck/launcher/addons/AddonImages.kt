package com.droiddeck.launcher.addons

import android.content.Context
import coil.ImageLoader
import coil.imageLoader
import com.droiddeck.addons.runtime.AddonInstance
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.URL
import java.util.WeakHashMap

/**
 * Pictures screens load from the web: https on a host of the add-on's `network.hosts`, with `network` granted. Each
 * add-on has its own loader, whose client checks every hop of a redirect against the same list.
 */
internal object AddonImages {
    private val loaders = WeakHashMap<AddonInstance, ImageLoader>()

    fun allowed(inst: AddonInstance, url: String): Boolean =
        url.startsWith("https://") && inst.granted("network") && runCatching { inst.manifest.allowsHost(URL(url).host) }.getOrDefault(false)

    fun loader(context: Context, inst: AddonInstance): ImageLoader = synchronized(loaders) {
        loaders.getOrPut(inst) {
            val client = OkHttpClient.Builder().addNetworkInterceptor { chain ->
                val url = chain.request().url
                if (!url.isHttps || !inst.manifest.allowsHost(url.host) || !inst.active) throw IOException("the host ${url.host} is not listed under network.hosts")
                chain.proceed(chain.request())
            }.build()
            context.imageLoader.newBuilder().okHttpClient(client).build()
        }
    }
}
