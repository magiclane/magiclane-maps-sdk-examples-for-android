/*
 * SPDX-FileCopyrightText: 2026 Magic Lane International B.V. <info@magiclane.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Contact Magic Lane at <info@magiclane.com> for SDK licensing options.
 */

package com.magiclane.sdk.examples.search

import android.app.Application
import android.graphics.Bitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.magiclane.sdk.core.EUnitSystem
import com.magiclane.sdk.core.GemError
import com.magiclane.sdk.core.GenericCategories
import com.magiclane.sdk.core.Rect
import com.magiclane.sdk.core.Xy
import com.magiclane.sdk.d3scene.MapView
import com.magiclane.sdk.places.Coordinates
import com.magiclane.sdk.places.Landmark
import com.magiclane.sdk.places.SearchService
import com.magiclane.sdk.sensordatasource.PositionService
import com.magiclane.sdk.util.GEMLog
import com.magiclane.sdk.util.GemUtil
import com.magiclane.sdk.util.SdkCall
import com.magiclane.sdk.util.Util
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The search logic of the example, the same as the maps-compose library's SearchState ( used by SearchCompose ):
 *
 * - the searches run around the reference point: where the user is on the map - the position while the map follows
 *   it, the centre of the visible map once the user moved it away;
 * - the GPS position also goes to the search as the user's own position, apart from the reference point;
 * - the free-text searches return suggested searches among the places ( "pharmacy near me", "pharmacy <town>", the
 *   store chains of a category, "Kaufland Romania" ); tapping one runs it with [searchSuggestion];
 * - the distances are counted from the reference point, or from the user's position for the suggestions made around
 *   the user ( [SearchService.isSuggestionAroundUser] ).
 */
class SearchViewModel(application: Application) : AndroidViewModel(application) {

    /**
     * A row of the results: a place, a suggested search ( [isSuggestion] ) or the "<category> / See locations" row
     * heading a category's places ( [isCategoryLocations] ), both shown with the search icon.
     */
    data class SearchItem(
        val image: Bitmap? = null,
        val name: String = "",
        val description: String = "",
        val distance: String = "",
        val unit: String = "",
        val landmark: Landmark? = null,
        val isSuggestion: Boolean = false,
        val isCategoryLocations: Boolean = false,
    )

    data class CategoryItem(
        val name: String,
        val icon: Bitmap?,
        val landmarkStoreId: Int,
        val categoryId: Int,
    )

    companion object {
        private const val SEARCH_DEBOUNCE_MS = 500L
        const val NO_CATEGORY = -1
    }

    private val searchService = SearchService()
    private var reference: Coordinates? = null // SDK thread
    private var distanceOrigin: Coordinates? = null // SDK thread: where the distances of the results are counted from
    private var searchJob: Job? = null
    private var imageSize: Int = 0
    private var iconSize: Int = 0
    private var lastSubmittedText = ""
    private var categoriesLoaded = false

    // The current search, changed on the main thread by every search, category selection, suggestion and cancel.
    // Work of an older search ( a start still queued on the SDK thread, a completion ) is dropped.
    @Volatile
    private var generation = 0

    // The map the reference point is taken from, and the part of it the panels leave visible ( surface pixels ).
    private var mapView: MapView? = null

    @Volatile
    private var visibleArea: Rect? = null

    val results = MutableLiveData<List<SearchItem>>(emptyList())
    val categories = MutableLiveData<List<CategoryItem>>(emptyList())
    val selectedCategory = MutableLiveData(NO_CATEGORY)
    val isSearching = MutableLiveData(false)

    /** The text of the search field, when the search changes it ( a category, a suggestion ). */
    val query = MutableLiveData("")

    fun initialize(imageSize: Int, iconSize: Int) {
        this.imageSize = imageSize
        this.iconSize = iconSize
    }

    /** The map the searches run around, null when there is none ( the GPS position is used then ). */
    fun setMap(mapView: MapView?) {
        this.mapView = mapView
    }

    /** The part of the map the panels leave visible, in surface pixels; its centre is the map's reference point. */
    fun setVisibleArea(area: Rect?) {
        visibleArea = area
    }

    fun loadCategories() {
        if (categoriesLoaded) return
        categoriesLoaded = true
        SdkCall.postAsync {
            val items = GenericCategories().categories?.mapNotNull { cat ->
                CategoryItem(
                    name = cat.name ?: return@mapNotNull null,
                    icon = cat.image?.asBitmap(iconSize, iconSize),
                    landmarkStoreId = cat.landmarkStoreId,
                    categoryId = cat.id,
                )
            } ?: emptyList()
            categories.postValue(items)
            if (items.isEmpty()) categoriesLoaded = false
        }
    }

    /**
     * Debounced free-text search ( clears the category selection ). A blank [filter] clears the results. The text of
     * the current search again ( e.g. the field set to a suggestion's name ) keeps that search going.
     */
    fun search(filter: String) {
        if (selectedCategory.value == NO_CATEGORY && filter == lastSubmittedText) return

        selectedCategory.value = NO_CATEGORY
        lastSubmittedText = filter
        val id = newGeneration()

        if (filter.isBlank()) {
            stopSearching()
            results.value = emptyList()
            return
        }

        startSearching()
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MS)

            SdkCall.postAsync {
                if (id != generation) return@postAsync

                if (!searchService.preferences.searchAddressesEnabled) {
                    searchService.preferences.removeAllCategoryFilters()
                    searchService.preferences.searchAddressesEnabled = true
                }
                updateReferencePoint()
                // Suggested searches among the places; the GPS position gives the user's town and country.
                searchService.preferences.searchSuggestionsEnabled = true
                searchService.preferences.userPosition = userPosition()

                val error = searchService.searchByFilter(
                    textFilter = filter,
                    reference = reference,
                    onCompleted = { landmarks, errorCode, _ -> onSearchFinished(id, landmarks, errorCode) },
                )
                if (error != GemError.NoError) {
                    Util.postOnMain { onSearchFinished(id, arrayListOf(), error) }
                }
            }
        }
    }

    /** Searches the places of the category [index] around the reference point. Selecting it again does nothing. */
    fun selectCategory(index: Int) {
        if (selectedCategory.value == index) return
        selectedCategory.value = index
        lastSubmittedText = ""

        val id = newGeneration()
        val category = categories.value?.getOrNull(index) ?: return stopSearching()
        query.value = category.name

        startSearching()
        SdkCall.postAsync {
            if (id != generation) return@postAsync

            searchService.preferences.removeAllCategoryFilters()
            searchService.preferences.searchAddressesEnabled = false
            updateReferencePoint()
            searchService.preferences.landmarkStores?.addStoreCategoryId(category.landmarkStoreId, category.categoryId)

            val error = searchService.searchAroundPosition(
                reference = reference,
                onCompleted = { landmarks, errorCode, _ ->
                    onSearchFinished(id, landmarks, errorCode, categoryName = category.name)
                },
            )
            if (error != GemError.NoError) {
                Util.postOnMain { onSearchFinished(id, arrayListOf(), error) }
            }
        }
    }

    /**
     * Runs the suggested search [item] stands for: its places replace the results and its name goes into the search
     * field. A row which is not a suggestion is ignored.
     */
    fun searchSuggestion(item: SearchItem) {
        val suggestion = item.landmark ?: return
        if (!item.isSuggestion) return

        selectedCategory.value = NO_CATEGORY
        // the field now shows the suggestion's name: the same text from the field keeps this search going
        lastSubmittedText = item.name
        query.value = item.name

        val id = newGeneration()

        startSearching()
        SdkCall.postAsync {
            if (id != generation) return@postAsync

            if (!searchService.preferences.searchAddressesEnabled) {
                searchService.preferences.removeAllCategoryFilters()
                searchService.preferences.searchAddressesEnabled = true
            }
            // The reference point of the search that made the suggestion, not the map's centre now: the locations panel
            // opened for the suggestion's places moves the centre of the free part of the map up, and a chain row,
            // made for its stores around that point, searched elsewhere - "benzinarie" north of Paris suggested
            // Carrefour, whose tap listed one station, near Breteuil.
            if (reference == null) updateReferencePoint() else distanceOrigin = reference
            val user = userPosition()
            searchService.preferences.userPosition = user
            // "near me", the user's town and country, a chain's stores nearest the user: distances from the user
            if (SearchService.isSuggestionAroundUser(suggestion) && user != null) {
                distanceOrigin = user
            }

            val error = searchService.searchSuggestion(
                suggestion = suggestion,
                reference = reference,
                onCompleted = { landmarks, errorCode, _ -> onSearchFinished(id, landmarks, errorCode) },
            )
            if (error != GemError.NoError) {
                Util.postOnMain { onSearchFinished(id, arrayListOf(), error) }
            }
        }
    }

    /** Cancels the search in progress, if any; the results stay as they are. */
    fun cancelSearch() {
        newGeneration()
        stopSearching()
        lastSubmittedText = ""
    }

    // Cancel any pending search when the ViewModel is destroyed alongside the Activity.
    override fun onCleared() {
        cancelSearch()
        mapView = null
    }

    // Main thread. A search replacing the one running keeps the progress going: it does not start again with every
    // character typed.
    private fun startSearching() {
        if (isSearching.value == true) return
        isSearching.value = true
        EspressoIdlingResource.increment()
    }

    // Main thread.
    private fun stopSearching() {
        if (isSearching.value != true) return
        isSearching.value = false
        EspressoIdlingResource.decrement()
    }

    // Main thread. Drops the current search ( its debounce, its SDK search, its completion ) and returns the id of the
    // next one. The progress goes on: the caller starts the next search or stops it.
    private fun newGeneration(): Int {
        searchJob?.cancel()
        searchJob = null
        val id = ++generation
        SdkCall.postAsync { searchService.cancelSearch() }
        return id
    }

    // Main thread ( search completion ). The rows are built on the SDK thread. The places of a category ( named
    // [categoryName] ) come under a "<category> / See locations" row.
    private fun onSearchFinished(
        id: Int,
        landmarks: ArrayList<Landmark>,
        errorCode: Int,
        categoryName: String? = null,
    ) {
        // our cancels start a new generation: a cancel of the current search did not come from this model
        if (id != generation) return

        SdkCall.postAsync {
            if (id != generation) return@postAsync
            val places = buildSearchItems(landmarks)
            val items = if (categoryName != null && places.isNotEmpty()) {
                listOf(
                    SearchItem(
                        name = categoryName,
                        description = getApplication<Application>().getString(R.string.see_locations),
                        isCategoryLocations = true,
                    ),
                ) + places
            } else {
                places
            }
            Util.postOnMain {
                if (id != generation) return@postOnMain
                results.value = items
                stopSearching()
                if (errorCode != GemError.NoError && errorCode != GemError.Cancel) {
                    GEMLog.error(
                        this,
                        getApplication<Application>().getString(
                            R.string.search_error,
                            GemError.getMessage(errorCode, getApplication()),
                        ),
                    )
                }
            }
        }
    }

    // SDK thread.
    private fun buildSearchItems(landmarks: ArrayList<Landmark>): List<SearchItem> = landmarks.map { landmark ->
        // a suggested search: its name and "See locations" next to the search icon, no distance
        if (SearchService.isSearchSuggestion(landmark)) {
            return@map SearchItem(
                name = landmark.name ?: "",
                description = getApplication<Application>().getString(R.string.see_locations),
                landmark = landmark,
                isSuggestion = true,
            )
        }

        val meters = distanceOrigin?.let { landmark.coordinates?.getDistance(it)?.toInt() } ?: 0
        val dist = GemUtil.getDistText(meters, EUnitSystem.Metric, true)
        val details = GemUtil.pairFormatLandmarkDetails(landmark, true)

        SearchItem(
            image = landmark.imageAsBitmap(imageSize),
            name = details.first,
            description = details.second,
            distance = dist.first,
            unit = dist.second,
            landmark = landmark,
        )
    }

    // SDK thread. The reference point - where the user is on the map: the position while the map follows it, the
    // centre of the visible map once the user moved it away; ( 0, 0 ) in the moment before the map has a centre.
    private fun updateReferencePoint() {
        reference = mapReferencePoint() ?: userPosition() ?: Coordinates(0.0, 0.0)
        distanceOrigin = reference
    }

    // SDK thread. The centre of the visible part of the map when the map does not follow the position, else null.
    private fun mapReferencePoint(): Coordinates? {
        val map = mapView ?: return null
        if (map.isFollowingPosition()) return null
        val area = visibleArea ?: map.viewport ?: return null
        return map.transformScreenToWgs(Xy(area.x + area.width / 2, area.y + area.height / 2))
    }

    // SDK thread. The GPS position, null while there is no valid one.
    private fun userPosition(): Coordinates? = PositionService.position?.takeIf { it.isValid() }?.coordinates
}
