package com.example

import android.app.Application
import android.content.ComponentCallbacks2
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.imageLoader
import coil.decode.VideoFrameDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.player.AuraPlayerManager
import com.example.player.AuraStreamHeaderRegistry
import com.example.player.DeviceMemoryProfile
import com.example.player.NetworkStreamResolver
import com.example.player.WebStreamExtractor
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi

@HiltAndroidApp
class AuraApplication : Application(), ImageLoaderFactory {

  @Inject lateinit var playerManagerLazy: Lazy<AuraPlayerManager>

  val memoryProfile: DeviceMemoryProfile by lazy { DeviceMemoryProfile.fromContext(this) }

  override fun onCreate() {
    super.onCreate()
    val appCtx = applicationContext
    NetworkStreamResolver.webSniffer = { url -> WebStreamExtractor.extract(appCtx, url) }
    AuraStreamHeaderRegistry.cookiesProvider = { url -> WebStreamExtractor.cookiesForUrl(url) }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  override fun newImageLoader(): ImageLoader {
    val profile = memoryProfile
    val thumbnailDispatcher = Dispatchers.IO.limitedParallelism(profile.thumbnailMaxParallelism)
    return ImageLoader.Builder(this)
      .components { add(VideoFrameDecoder.Factory()) }
      .allowRgb565(profile.preferRgb565Thumbnails)
      .memoryCache {
        MemoryCache.Builder(this)
          .maxSizePercent(profile.thumbnailCachePercent)
          .build()
      }
      .diskCache {
        DiskCache.Builder()
          .directory(cacheDir.resolve("video_thumbnails"))
          .maxSizeBytes(profile.thumbnailDiskCacheBytes)
          .build()
      }
      .fetcherDispatcher(thumbnailDispatcher)
      .decoderDispatcher(thumbnailDispatcher)
      .respectCacheHeaders(false)
      .crossfade(!profile.isLowRamTier)
      .build()
  }

  @Suppress("DEPRECATION")
  override fun onTrimMemory(level: Int) {
    super.onTrimMemory(level)
    when {
      level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
        runCatching { imageLoader.memoryCache?.clear() }
        if (::playerManagerLazy.isInitialized) {
          playerManagerLazy.get().trimMemory(aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        }
      }
      level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
        runCatching { imageLoader.memoryCache?.trimMemory(level) }
        if (::playerManagerLazy.isInitialized) {
          playerManagerLazy.get().trimMemory(aggressive = false)
        }
      }
      else -> {
        runCatching { imageLoader.memoryCache?.trimMemory(level) }
      }
    }
  }

  override fun onLowMemory() {
    super.onLowMemory()
    runCatching { imageLoader.memoryCache?.clear() }
    if (::playerManagerLazy.isInitialized) {
      playerManagerLazy.get().trimMemory(aggressive = true)
    }
  }
}
