package com.example.player

data class ChannelVideoItem(
  val id: String,
  val title: String,
  val streamOrPageUrl: String,
  val thumbnailUrl: String? = null,
  val durationMs: Long = 0L,
  val durationText: String? = null,
  val channelName: String,
  val metaText: String? = null,
)

data class ChannelFeed(
  val channelId: String,
  val channelUrl: String,
  val channelTitle: String,
  val sourceHost: String,
  val sourceBadge: String,
  val videos: List<ChannelVideoItem>,
  val requestHeaders: Map<String, String> = emptyMap(),
)

sealed interface ChannelResolutionOutcome {
  data class ChannelFound(val feed: ChannelFeed) : ChannelResolutionOutcome

  data object NotAChannel : ChannelResolutionOutcome

  data class Failed(val reason: String) : ChannelResolutionOutcome
}
