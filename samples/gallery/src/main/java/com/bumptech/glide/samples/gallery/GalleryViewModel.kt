package com.bumptech.glide.samples.gallery

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class GalleryViewModel(
  application: Application,
  private val useBenchmarkFixtures: Boolean = false,
) : AndroidViewModel(application) {
  private val mediaStoreDataSource = MediaStoreDataSource(application)

  private val _uiState: MutableStateFlow<List<MediaStoreData>> = MutableStateFlow(emptyList())
  val mediaStoreData: StateFlow<List<MediaStoreData>> = _uiState

  init {
    viewModelScope.launch {
      val sourceFlow =
        if (useBenchmarkFixtures) {
          mediaStoreDataSource.loadBenchmarkFixtureData()
        } else {
          mediaStoreDataSource.loadMediaStoreData()
        }
      sourceFlow.collect { _uiState.value = it }
    }
  }

  /** Triggers a MediaStore re-query when not running in benchmark fixture mode. */
  fun refresh() {
    if (!useBenchmarkFixtures) {
      mediaStoreDataSource.refresh()
    }
  }

  class Factory(
    private val application: Application,
    private val useBenchmarkFixtures: Boolean,
  ) : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
      return GalleryViewModel(application, useBenchmarkFixtures) as T
    }
  }
}
