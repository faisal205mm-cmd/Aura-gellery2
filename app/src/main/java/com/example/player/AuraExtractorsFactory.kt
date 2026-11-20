package com.example.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.avi.AviExtractor

/**
 * Provides Media3 extractors preserving full MP4, MKV, WebM, MOV, TS, and audio support
 * while replacing Media3's stock AviExtractor with AuraAviExtractor for complete FourCC coverage
 * and accurate container/codec identification.
 */
@OptIn(UnstableApi::class)
class AuraExtractorsFactory : ExtractorsFactory {

  private val delegate =
    DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)

  override fun createExtractors(): Array<Extractor> {
    return upgradeAviExtractor(delegate.createExtractors(), preferAviFirst = false)
  }

  override fun createExtractors(
    uri: Uri,
    responseHeaders: MutableMap<String, MutableList<String>>,
  ): Array<Extractor> {
    val contentType =
      responseHeaders.entries
        .firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }
        ?.value
        ?.firstOrNull()
    val preferAviFirst = AviContainerInspector.isAviUriOrMime(uri.toString(), contentType)
    return upgradeAviExtractor(
      delegate.createExtractors(uri, responseHeaders),
      preferAviFirst = preferAviFirst,
    )
  }

  private fun upgradeAviExtractor(
    extractors: Array<Extractor>,
    preferAviFirst: Boolean,
  ): Array<Extractor> {
    var replacedAvi = false
    val upgraded =
      extractors.map { extractor ->
        if (extractor is AviExtractor) {
          replacedAvi = true
          AuraAviExtractor()
        } else {
          extractor
        }
      }

    if (!preferAviFirst) {
      return if (replacedAvi) upgraded.toTypedArray() else (upgraded + AuraAviExtractor()).toTypedArray()
    }

    val aviExtractors = upgraded.filterIsInstance<AuraAviExtractor>().ifEmpty { listOf(AuraAviExtractor()) }
    val others = upgraded.filterNot { it is AuraAviExtractor }
    return (aviExtractors + others).toTypedArray()
  }
}
