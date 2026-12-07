package com.example.player

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@Singleton
class ChannelFeedStore @Inject constructor() {
  private val _activeChannelFeed = MutableStateFlow<ChannelFeed?>(null)
  val activeChannelFeed: StateFlow<ChannelFeed?> = _activeChannelFeed.asStateFlow()

  fun setChannelFeed(feed: ChannelFeed) {
    _activeChannelFeed.value = feed
  }

  fun clearChannelFeed() {
    _activeChannelFeed.value = null
  }
}
