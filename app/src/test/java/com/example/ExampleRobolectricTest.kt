package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("DeepDupe", appName)
  }

  @Test
  fun `test file type filter switching`() {
    val all = com.example.domain.model.FileTypeFilter.ALL
    val images = com.example.domain.model.FileTypeFilter.IMAGES
    val video = com.example.domain.model.FileTypeFilter.VIDEO

    // Starting with ALL
    var currentFilters = setOf(all)

    // Toggle images -> images is added, ALL is removed
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, images)
    assertEquals(setOf(images), currentFilters)

    // Toggle video -> video is added
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, video)
    assertEquals(setOf(images, video), currentFilters)

    // Toggle images off -> only video remains
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, images)
    assertEquals(setOf(video), currentFilters)

    // Toggle video off -> no filters remain, should automatically fall back to ALL
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, video)
    assertEquals(setOf(all), currentFilters)

    // Toggle images with ALL active -> images is selected, ALL is removed
    currentFilters = setOf(all)
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, images)
    assertEquals(setOf(images), currentFilters)

    // Select ALL -> clears images, sets to ALL
    currentFilters = com.example.presentation.ui.toggleFileTypeFilters(currentFilters, all)
    assertEquals(setOf(all), currentFilters)
  }
}
