/*
 * SPDX-FileCopyrightText: 2021-2026 Magic Lane International B.V. <info@magiclane.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Contact Magic Lane at <info@magiclane.com> for SDK licensing options.
 */

package com.magiclane.sdk.examples.search

import android.Manifest
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.constraintlayout.widget.ConstraintSet
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnNextLayout
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.search.SearchView
import com.magiclane.sdk.core.EOffboardListenerStatus
import com.magiclane.sdk.core.GemError
import com.magiclane.sdk.core.GemSdk
import com.magiclane.sdk.core.ImageDatabase
import com.magiclane.sdk.core.ProgressListener
import com.magiclane.sdk.core.Rect
import com.magiclane.sdk.core.RectangleGeographicArea
import com.magiclane.sdk.core.Rgba
import com.magiclane.sdk.core.SdkSettings
import com.magiclane.sdk.d3scene.Animation
import com.magiclane.sdk.d3scene.EAnimation
import com.magiclane.sdk.d3scene.EHighlightOptions
import com.magiclane.sdk.d3scene.HighlightRenderSettings
import com.magiclane.sdk.examples.search.databinding.ActivityMainBinding
import com.magiclane.sdk.examples.search.databinding.DialogLayoutBinding
import com.magiclane.sdk.places.Landmark
import com.magiclane.sdk.sensordatasource.PositionListener
import com.magiclane.sdk.sensordatasource.PositionService
import com.magiclane.sdk.sensordatasource.enums.EDataType
import com.magiclane.sdk.util.PermissionsHelper
import com.magiclane.sdk.util.SdkCall
import com.magiclane.sdk.util.SdkImages
import com.magiclane.sdk.util.Util
import kotlin.system.exitProcess

// Thin UI layer: binds views, reacts to SDK lifecycle events, and delegates search logic to SearchViewModel.
// The map fills the screen, with the search bar over its top. Tapping the search bar opens the search view: the
// categories and the results of the search. The searches run around where the user is on the map, a suggested search
// tapped lists its places, a place tapped closes the search view and shows the place on the map, pinned, with its
// details at the bottom of the screen. A suggested search, or the "<category> / See locations" row heading a
// category's places, lists its places in a panel over the map, which shows them all; a place tapped there is shown with
// its details, closing them comes back to the list. Tapping the search bar again brings the results back as they were;
// the "x" of the search bar clears the search, its results and the places shown, and stays on the map.
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: SearchViewModel by viewModels()
    private lateinit var searchAdapter: SearchAdapter
    private lateinit var locationsAdapter: SearchAdapter
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var portraitConstraintSet: ConstraintSet
    private var isProgrammaticQuery = false

    // The text of the search the results belong to: typed, or set by a category or a suggested search. The search view
    // puts the search bar's text into its field each time it opens; that same text must not search again.
    private var searchText = ""

    // The place picked from the results, shown on the map and in the details panel; null while there is none.
    private var selectedPlace: SearchViewModel.SearchItem? = null

    // While the places of a suggested search or of a category are listed in the locations panel over the map.
    private var isBrowsingLocations = false

    // Waits for the first GPS fix: the follow position button is enabled only once there is a position to go to.
    private var positionListener: PositionListener? = null

    // Back closes the search view, then the place shown ( back to the locations listed, if it came from them ), then the
    // locations panel ( back to the search view ); with none of them, it leaves the app.
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            when {
                binding.searchView.isShowing -> binding.searchView.hide()
                selectedPlace != null -> closePlace()
                isBrowsingLocations -> {
                    closeLocationsPanel()
                    binding.searchView.show()
                }
            }
        }
    }

    private companion object {
        private const val REQUEST_PERMISSIONS = 110
        private const val ANIMATION_DURATION_MS = 900
        private const val HIGHLIGHT_ALPHA = 0.75
        private const val HIGHLIGHT_IMAGE_SIZE = 6.0

        // A highlight with a lower id is drawn over those with higher ids: the pin over the place's own icon.
        private const val HIGHLIGHT_ID_PIN = 0
        private const val HIGHLIGHT_ID_PLACE = 1

        // The part of the screen width the panels take in landscape, on the left side.
        private const val PANEL_LANDSCAPE_RATIO = 0.45f

        // Smallest span, in degrees ( about 500 m ), of the area the map fits the locations into, so a single place or
        // places close together are not shown at the closest zoom.
        private const val MIN_LOCATIONS_SPAN_DEG = 0.005

        val searchDiffCallback = object : DiffUtil.ItemCallback<SearchViewModel.SearchItem>() {
            override fun areItemsTheSame(
                oldItem: SearchViewModel.SearchItem,
                newItem: SearchViewModel.SearchItem,
            ): Boolean = false

            override fun areContentsTheSame(
                oldItem: SearchViewModel.SearchItem,
                newItem: SearchViewModel.SearchItem,
            ): Boolean = false
        }

        val categoryDiffCallback = object : DiffUtil.ItemCallback<SearchViewModel.CategoryItem>() {
            override fun areItemsTheSame(
                oldItem: SearchViewModel.CategoryItem,
                newItem: SearchViewModel.CategoryItem,
            ): Boolean = oldItem.categoryId == newItem.categoryId

            override fun areContentsTheSame(
                oldItem: SearchViewModel.CategoryItem,
                newItem: SearchViewModel.CategoryItem,
            ): Boolean = oldItem == newItem
        }
    }

    // Handles the async result of SDK token verification.
    private val checkAuthorizationListener = ProgressListener.create(
        onCompleted = { errorCode, _ ->
            if (errorCode != GemError.NoError) showInvalidTokenDialog()
        },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // dark status bar icons over the light search bar
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        val imageSize = resources.getDimensionPixelSize(R.dimen.list_image_size)
        val iconSize = resources.getDimensionPixelSize(R.dimen.category_icon_size)
        viewModel.initialize(imageSize, iconSize)

        // Keep the idling resource busy until the SDK map data is ready.
        EspressoIdlingResource.increment()

        binding.listView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            addItemDecoration(DividerItemDecoration(applicationContext, LinearLayoutManager.VERTICAL))
            searchAdapter = SearchAdapter(::onItemClick)
            adapter = searchAdapter
            itemAnimator = null
        }

        binding.locationsPanel.locationsList.apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            addItemDecoration(DividerItemDecoration(applicationContext, LinearLayoutManager.VERTICAL))
            // a place of the locations panel is shown with its details; closing them comes back to the list
            locationsAdapter = SearchAdapter { item -> item.landmark?.let { showPlace(item, it) } }
            adapter = locationsAdapter
            itemAnimator = null
        }

        binding.categoriesView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity, LinearLayoutManager.HORIZONTAL, false)
            categoryAdapter = CategoryAdapter()
            adapter = categoryAdapter
            itemAnimator = null
        }

        setUpSearch()

        binding.placePanel.closeButton.setOnClickListener { closePlace() }
        binding.locationsPanel.closeButton.setOnClickListener { closeLocationsPanel() }
        onBackPressedDispatcher.addCallback(this, backCallback)

        viewModel.results.observe(this) { items ->
            // once the list is in, from its first row ( the "<category> / See locations" row of a category )
            searchAdapter.submitList(items) { binding.listView.scrollToPosition(0) }
            updateResultsVisibility()
            // the places of the suggested search browsed
            if (isBrowsingLocations) showLocations(items.filterNot { it.isCategoryLocations })
        }

        // A category or a suggested search puts its name into the search field, without searching it again.
        viewModel.query.observe(this) { text ->
            searchText = text
            if (binding.searchView.text.toString() != text) {
                isProgrammaticQuery = true
                binding.searchView.setText(text)
                binding.searchView.editText.setSelection(text.length)
                isProgrammaticQuery = false
            }
            updateSearchBar()
        }

        viewModel.isSearching.observe(this) { searching ->
            binding.searchProgressBar.isInvisible = !searching
            if (isBrowsingLocations) binding.locationsPanel.progressBar.isInvisible = !searching
            updateResultsVisibility()
        }

        viewModel.categories.observe(this) { items ->
            categoryAdapter.submitList(items)
        }

        viewModel.selectedCategory.observe(this) { selectedIndex ->
            categoryAdapter.setSelectedIndex(selectedIndex)
        }

        binding.gemSurfaceView.onDefaultMapViewCreated = { mapView ->
            viewModel.setMap(mapView)

            // The map follows the position only once there is one: until the first fix it is not following, so the
            // searches run around the centre of the visible map. Once a fix comes the map follows it, and the user can
            // then pan away ( the searches run around the map's centre ) and come back with the follow-position button.
            if (PositionService.position?.isValid() == true) {
                mapView.followPosition()
                Util.postOnMain { enableGpsButton() }
            } else {
                positionListener = PositionListener {
                    if (!it.isValid()) return@PositionListener
                    positionListener?.let { listener -> PositionService.removeListener(listener) }
                    positionListener = null
                    SdkCall.postAsync { mapView.followPosition() }
                    Util.postOnMain { enableGpsButton() }
                }.also { PositionService.addListener(it, EDataType.Position) }
            }
        }

        // Back to the user's position: the locations panel and the place shown go, the map follows the position instead.
        binding.followGpsButton.setOnClickListener {
            closeLocationsPanel()
            closePlace()
            SdkCall.postAsync { binding.gemSurfaceView.mapView?.followPosition() }
        }

        // The part of the map the search bar and the place's details leave free is the visible map: the searches
        // run around its centre and the place picked is shown in its middle.
        portraitConstraintSet = ConstraintSet().also { it.clone(binding.mapRoot) }
        binding.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateFollowGpsButtonMargins()
            updateVisibleMapArea()
        }
        binding.mapRoot.post { applyOrientationLayout() }
        // The locations panel goes below the search bar in landscape: it follows the bar's height, which changes with
        // the orientation and is known only once the bar is laid out.
        binding.appBarLayout.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) binding.mapRoot.post { applyOrientationLayout() }
        }

        val initResult = GemSdk.initSdkWithDefaults(this)
        if (initResult != GemError.NoError) {
            showDialog(
                message = getString(
                    R.string.sdk_initialization_failed,
                    SdkCall.runSynced {
                        GemError.getMessage(initResult, this)
                    },
                ),
            ) { finish() }
            return
        }

        requestPermissions()

        if (!Util.isInternetConnected(this)) {
            runOnAliveUi { showDialog(message = getString(R.string.internet_required)) }
        }

        registerSdkListeners()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        binding.mapRoot.post {
            applyOrientationLayout()
            // The free part of the map changed shape: the place, or the locations, go into it again.
            binding.mapRoot.doOnNextLayout {
                updateFollowGpsButtonMargins()
                updateVisibleMapArea()
                val place = selectedPlace
                val landmark = place?.landmark
                when {
                    landmark != null -> showPlaceOnMap(landmark, fitMapArea())
                    isBrowsingLocations -> showLocationsOnMap(locationsAdapter.currentList, fitMap = true)
                }
            }
            binding.mapRoot.requestLayout()
        }
    }

    override fun onDestroy() {
        clearSdkListeners()
        GemSdk.release()
        super.onDestroy()
        exitProcess(0)
    }

    private fun registerSdkListeners() {
        // Self-clearing listener: fires once when the SDK map data is ready, then removes itself.
        SdkSettings.onWorldwideRoadMapSupportStatus = { status, _ ->
            if (status == EOffboardListenerStatus.UpToDate) {
                SdkSettings.onWorldwideRoadMapSupportStatus = { _, _ -> }
                runOnAliveUi {
                    binding.progressBar.visibility = View.GONE
                    binding.searchBar.isEnabled = true
                    viewModel.loadCategories()
                    EspressoIdlingResource.decrement()
                }
            }
        }

        SdkSettings.onApiTokenRejected = { showInvalidTokenDialog() }

        // Verify the app token on the first successful internet connection.
        // Self-clearing so it fires only once per session.
        SdkSettings.onConnectionStatusUpdated = { isConnected ->
            if (isConnected) {
                SdkSettings.appAuthorization?.let {
                    SdkCall.execute { SdkSettings.verifyAppAuthorization(it, checkAuthorizationListener) }
                } ?: showInvalidTokenDialog()
                SdkSettings.onConnectionStatusUpdated = {}
            }
        }
    }

    //region Search

    private fun setUpSearch() {
        binding.searchView.setupWithSearchBar(binding.searchBar)

        // The "x" of the search bar, shown while there is a search.
        binding.searchBar.inflateMenu(R.menu.search_bar_menu)
        binding.searchBar.setOnMenuItemClickListener { item ->
            if (item.itemId != R.id.clear_search) return@setOnMenuItemClickListener false
            clearSearch()
            true
        }

        // A new text, or the text cleared, replaces the results: the place shown goes too. The text of the current
        // search, put back into the field when the search view opens, keeps its results as they are.
        binding.searchView.editText.addTextChangedListener { text ->
            val newText = text.toString()
            if (isProgrammaticQuery || newText == searchText) return@addTextChangedListener
            searchText = newText
            closePlace()
            viewModel.search(newText.trim())
        }

        binding.searchView.addTransitionListener { _, _, newState ->
            when (newState) {
                // Opening the search again ends browsing the locations: its results are listed in the search view.
                SearchView.TransitionState.SHOWING -> if (isBrowsingLocations) {
                    closePlace()
                    closeLocationsPanel()
                }
                // the search bar shows the text of the search once the search view is closed
                SearchView.TransitionState.HIDDEN -> updateSearchBar()
                else -> {}
            }
            updateBackCallback()
        }
    }

    // Clears the search text, the results and the places shown; the search view stays closed.
    private fun clearSearch() {
        searchText = ""
        isProgrammaticQuery = true
        binding.searchView.setText("")
        isProgrammaticQuery = false
        viewModel.search("")
        closeLocationsPanel()
        closePlace()
        updateSearchBar()
    }

    private fun updateSearchBar() {
        val text = binding.searchView.text.toString()
        binding.searchBar.setText(text)
        binding.searchBar.menu.findItem(R.id.clear_search)?.isVisible = text.isNotBlank()
        // back to the results of a search, the keyboard stays hidden; it shows for a new search
        binding.searchView.setAutoShowKeyboard(text.isBlank())
    }

    private fun updateResultsVisibility() {
        val hasSearch = binding.searchView.text.toString().isNotBlank() ||
            viewModel.selectedCategory.value != SearchViewModel.NO_CATEGORY
        val items = viewModel.results.value.orEmpty()
        binding.noResultText.isVisible = hasSearch && items.isEmpty() && viewModel.isSearching.value != true
    }

    // A row of the search view tapped: a suggested search and a category's "See locations" row list their places in the
    // locations panel over the map, a place is shown on the map with its details.
    private fun onItemClick(item: SearchViewModel.SearchItem) {
        when {
            item.isCategoryLocations -> {
                openLocationsPanel(item.name)
                showLocations(searchAdapter.currentList.filterNot { it.isCategoryLocations })
            }
            item.isSuggestion -> {
                openLocationsPanel(item.name)
                viewModel.searchSuggestion(item)
            }
            else -> {
                val landmark = item.landmark ?: return
                hideSearchViewNow()
                showPlace(item, landmark)
            }
        }
    }

    // Closes the search view at once, for a row tapped: its animated close fades the list out first and then shrinks
    // the empty background over the map, seen as an empty panel while the map shows what was tapped.
    private fun hideSearchViewNow() {
        binding.searchView.clearFocusAndHideKeyboard()
        binding.searchView.setVisible(false)
        // setVisible() leaves the scrim the animated close fades out over the screen
        binding.searchView.findViewById<View>(com.google.android.material.R.id.open_search_view_scrim)?.alpha = 0f
    }

    //endregion

    //region Locations panel

    // Shows the locations panel over the map, titled [title], waiting for the places of a suggested search or of a
    // category. The map shows them in the space the panel leaves free: above it in portrait, to its right in landscape.
    private fun openLocationsPanel(title: String) {
        closePlace()
        isBrowsingLocations = true
        hideSearchViewNow()
        SdkCall.postAsync { binding.gemSurfaceView.mapView?.deactivateAllHighlights() }

        applyOrientationLayout()
        binding.locationsPanel.apply {
            this.title.text = title
            locationsAdapter.submitList(emptyList())
            progressBar.isInvisible = false
            noResults.isVisible = false
            root.isVisible = true
        }
        updateBackCallback()
        onPanelsChanged()
    }

    // Lists [items] in the locations panel and shows them on the map.
    private fun showLocations(items: List<SearchViewModel.SearchItem>) {
        val searching = viewModel.isSearching.value == true
        binding.locationsPanel.apply {
            locationsAdapter.submitList(items) { locationsList.scrollToPosition(0) }
            progressBar.isInvisible = !searching
            noResults.isVisible = items.isEmpty() && !searching
        }
        // after the panel's layout, so the free part of the map is known
        binding.mapRoot.doOnNextLayout {
            if (isBrowsingLocations && selectedPlace == null) showLocationsOnMap(items, fitMap = true)
        }
        binding.mapRoot.requestLayout()
    }

    // Ends browsing the locations: hides the panel and takes its places off the map.
    private fun closeLocationsPanel() {
        if (!isBrowsingLocations) return
        isBrowsingLocations = false
        locationsAdapter.submitList(emptyList())
        binding.locationsPanel.root.isVisible = false
        updateBackCallback()
        onPanelsChanged()
        SdkCall.postAsync { binding.gemSurfaceView.mapView?.deactivateAllHighlights() }
    }

    // Shows the places of [items] on the map with their own icons and, with [fitMap], fits them all into the part of
    // the map the panels leave free.
    private fun showLocationsOnMap(items: List<SearchViewModel.SearchItem>, fitMap: Boolean) {
        val area = fitMapArea()
        val landmarks = items.mapNotNull { it.landmark }
        SdkCall.postAsync {
            val mapView = binding.gemSurfaceView.mapView ?: return@postAsync
            mapView.deactivateAllHighlights()

            var minLat = Double.MAX_VALUE
            var maxLat = -Double.MAX_VALUE
            var minLon = Double.MAX_VALUE
            var maxLon = -Double.MAX_VALUE
            val shown = ArrayList<Landmark>()
            for (landmark in landmarks) {
                val coordinates = landmark.coordinates ?: continue
                shown.add(landmark)
                minLat = minOf(minLat, coordinates.latitude)
                maxLat = maxOf(maxLat, coordinates.latitude)
                minLon = minOf(minLon, coordinates.longitude)
                maxLon = maxOf(maxLon, coordinates.longitude)
            }
            if (shown.isEmpty()) return@postAsync

            mapView.activateHighlightLandmarks(
                shown,
                HighlightRenderSettings(EHighlightOptions.ShowLandmark.value or EHighlightOptions.Overlap.value).apply {
                    imageSize = HIGHLIGHT_IMAGE_SIZE
                },
            )
            if (!fitMap) return@postAsync

            // Widen a too small area ( a single place, places next to each other ) around its centre.
            val latPad = ((MIN_LOCATIONS_SPAN_DEG - (maxLat - minLat)) / 2).coerceAtLeast(0.0)
            val lonPad = ((MIN_LOCATIONS_SPAN_DEG - (maxLon - minLon)) / 2).coerceAtLeast(0.0)
            mapView.centerOnRectArea(
                RectangleGeographicArea(minLat - latPad, maxLat + latPad, minLon - lonPad, maxLon + lonPad),
                -1,
                area,
                Animation(EAnimation.Linear, ANIMATION_DURATION_MS),
            )
        }
    }

    //endregion

    //region Place

    // Shows the place of [item] on the map, pinned, with its details; the locations panel, if open, makes room for them.
    private fun showPlace(item: SearchViewModel.SearchItem, landmark: Landmark) {
        selectedPlace = item
        applyOrientationLayout()
        binding.locationsPanel.root.isVisible = false
        binding.placePanel.apply {
            title.text = item.name
            message.text = item.description
            message.isVisible = item.description.isNotEmpty()
            root.isVisible = true
        }
        updateBackCallback()

        // Once the details are laid out, the free part of the map is known: the map ( and the Magic Lane logo in its
        // bottom-left corner ) moves above them.
        binding.mapRoot.doOnNextLayout {
            updateFollowGpsButtonMargins()
            updateVisibleMapArea()
            if (selectedPlace === item) showPlaceOnMap(landmark, fitMapArea())
        }
        binding.mapRoot.requestLayout()
    }

    // Takes the place shown off the map and hides its details. A place of the locations panel brings the panel, and
    // its places on the map, back.
    private fun closePlace() {
        if (selectedPlace == null) return
        selectedPlace = null
        binding.placePanel.root.isVisible = false
        updateBackCallback()

        if (isBrowsingLocations) {
            binding.locationsPanel.root.isVisible = true
            onPanelsChanged()
            binding.mapRoot.doOnNextLayout {
                if (isBrowsingLocations && selectedPlace == null) {
                    showLocationsOnMap(locationsAdapter.currentList, fitMap = true)
                }
            }
            binding.mapRoot.requestLayout()
        } else {
            // The map takes the space of the details again: the Magic Lane logo goes back to the bottom-left corner.
            onPanelsChanged()
            SdkCall.postAsync { binding.gemSurfaceView.mapView?.deactivateAllHighlights() }
        }
    }

    private fun updateBackCallback() {
        backCallback.isEnabled = binding.searchView.isShowing || selectedPlace != null || isBrowsingLocations
    }

    // A panel shown or hidden: the GPS button and the free part of the map ( with the Magic Lane logo ) follow at once.
    private fun onPanelsChanged() {
        updateFollowGpsButtonMargins()
        updateVisibleMapArea()
    }

    // SDK thread work: the place, with its own icon ( and its outline, when it has one ), and a pin over it, so the pin
    // always marks something, even where the map does not draw the place. The pin is a copy without a name, the place
    // keeps its icon. The map moves the place into the middle of [area].
    private fun showPlaceOnMap(landmark: Landmark, area: Rect?) = SdkCall.postAsync {
        val mapView = binding.gemSurfaceView.mapView ?: return@postAsync
        mapView.deactivateAllHighlights()

        val pin = Landmark().also { it.assign(landmark) }
        pin.name = ""
        pin.image = ImageDatabase().getImageById(SdkImages.Core.Search_Results_Pin.value)

        val animation = Animation(EAnimation.Linear, ANIMATION_DURATION_MS)
        val contour = landmark.getContourGeographicArea()
        val placeSettings = if (contour != null && !contour.isEmpty()) {
            mapView.centerOnRectArea(contour, -1, area, animation)
            HighlightRenderSettings(
                EHighlightOptions.ShowContour.value or EHighlightOptions.ShowLandmark.value or
                    EHighlightOptions.Overlap.value,
                Rgba(255, 98, 0, 255),
                Rgba(255, 98, 0, 255),
                HIGHLIGHT_ALPHA,
            )
        } else {
            landmark.coordinates?.let { mapView.centerOnCoordinates(it, -1, area?.center, animation, 0.0, 0.0) }
            HighlightRenderSettings(EHighlightOptions.ShowLandmark.value or EHighlightOptions.Overlap.value)
        }.apply { imageSize = HIGHLIGHT_IMAGE_SIZE }

        mapView.activateHighlightLandmarks(landmark, placeSettings, HIGHLIGHT_ID_PLACE)
        mapView.activateHighlightLandmarks(
            pin,
            HighlightRenderSettings(EHighlightOptions.ShowLandmark.value or EHighlightOptions.Overlap.value).apply {
                imageSize = HIGHLIGHT_IMAGE_SIZE
            },
            HIGHLIGHT_ID_PIN,
        )
    }

    //endregion

    //region Layout

    private fun isLandscape() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // The panels shown over the map: the place's details and the locations panel.
    private fun visiblePanels(): List<View> =
        listOf(binding.placePanel.root, binding.locationsPanel.root).filter { it.isVisible }

    // Portrait: the place's details take the bottom of the screen, the locations panel its lower 45%, both the whole
    // width. Landscape: both on the left side, the details at the bottom, the locations panel the whole side below the
    // search bar, as in the BikeDemo example.
    private fun applyOrientationLayout() {
        val placeVisibility = binding.placePanel.root.visibility
        val locationsVisibility = binding.locationsPanel.root.visibility
        val gpsVisibility = binding.followGpsButton.visibility
        val progressVisibility = binding.progressBar.visibility

        ConstraintSet().apply {
            clone(portraitConstraintSet)
            if (isLandscape()) {
                val panelWidth = (resources.displayMetrics.widthPixels * PANEL_LANDSCAPE_RATIO).toInt()
                val appBarHeight = binding.appBarLayout.height
                for (panelId in listOf(R.id.place_panel, R.id.locations_panel)) {
                    constrainWidth(panelId, panelWidth)
                    connect(panelId, ConstraintSet.START, ConstraintSet.PARENT_ID, ConstraintSet.START, 0)
                    connect(panelId, ConstraintSet.BOTTOM, ConstraintSet.PARENT_ID, ConstraintSet.BOTTOM, 0)
                    clear(panelId, ConstraintSet.END)
                }
                // The place's details take only their own height, at the bottom of the screen.
                constrainHeight(R.id.place_panel, ConstraintSet.WRAP_CONTENT)
                clear(R.id.place_panel, ConstraintSet.TOP)
                // The locations panel is a fixed part of the screen in portrait; here it takes the whole side.
                val locationsId = R.id.locations_panel
                constrainHeight(locationsId, 0)
                connect(locationsId, ConstraintSet.TOP, ConstraintSet.PARENT_ID, ConstraintSet.TOP, appBarHeight)
                constrainPercentHeight(locationsId, 1f)
                constrainDefaultHeight(locationsId, ConstraintSet.MATCH_CONSTRAINT_SPREAD)
            }
        }.applyTo(binding.mapRoot)

        // applyTo() also applies the visibilities of the constraint set
        binding.placePanel.root.visibility = placeVisibility
        binding.locationsPanel.root.visibility = locationsVisibility
        binding.followGpsButton.visibility = gpsVisibility
        binding.progressBar.visibility = progressVisibility
        updateFollowGpsButtonMargins()
    }

    // The GPS button sits above the panel at the bottom in portrait, in the bottom-right corner otherwise.
    private fun updateFollowGpsButtonMargins() {
        val params = binding.followGpsButton.layoutParams as? ConstraintLayout.LayoutParams ?: return
        val padding = resources.getDimensionPixelSize(R.dimen.panel_padding)
        val insets = ViewCompat.getRootWindowInsets(binding.root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val panelHeight = if (isLandscape()) 0 else visiblePanels().maxOfOrNull { it.height } ?: 0
        val bottom = if (panelHeight > 0) panelHeight + padding else (insets?.bottom ?: 0) + padding
        val end = (insets?.right ?: 0) + padding
        if (params.bottomMargin != bottom || params.marginEnd != end) {
            params.bottomMargin = bottom
            params.marginEnd = end
            binding.followGpsButton.layoutParams = params
        }
    }

    // The map the search bar, the panels and the system bars leave free, in the map surface's pixels. The Magic Lane
    // logo is drawn in its bottom-left corner.
    private fun visibleMapArea(): Rect? {
        val surface = binding.gemSurfaceView
        if (surface.width <= 0 || surface.height <= 0) return null
        val insets = ViewCompat.getRootWindowInsets(binding.root)
            ?.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val panels = visiblePanels()
        val top = binding.appBarLayout.bottom.coerceIn(0, surface.height - 1)
        val left = if (isLandscape()) panels.maxOfOrNull { it.right } ?: insets?.left ?: 0 else insets?.left ?: 0
        val right = surface.width - (insets?.right ?: 0)
        val bottom = if (isLandscape()) {
            surface.height - (insets?.bottom ?: 0)
        } else {
            panels.minOfOrNull { it.top } ?: (surface.height - (insets?.bottom ?: 0))
        }
        return Rect(
            left.coerceIn(0, surface.width - 1),
            top,
            right.coerceIn(left + 1, surface.width),
            bottom.coerceIn(top + 1, surface.height),
        )
    }

    // The free part of the map shrunk by a margin, to fit places into: their icons, drawn around their positions,
    // stay inside it, clear of the screen's edges, the search bar and the panels.
    private fun fitMapArea(): Rect? {
        val area = visibleMapArea() ?: return null
        val margin = resources.getDimensionPixelSize(R.dimen.map_fit_margin)
            .coerceAtMost(minOf(area.width, area.height) / 4)
        return Rect(area.x + margin, area.y + margin, area.x + area.width - margin, area.y + area.height - margin)
    }

    private fun updateVisibleMapArea() {
        val area = visibleMapArea() ?: return
        viewModel.setVisibleArea(area)
        SdkCall.postAsync {
            val mapView = binding.gemSurfaceView.mapView ?: return@postAsync
            mapView.preferences?.focusViewport = area
            // drawn again at once, so the Magic Lane logo follows the free part of the map
            mapView.invalidate()
        }
    }

    //endregion

    private fun enableGpsButton() {
        val mapView = binding.gemSurfaceView.mapView ?: return
        mapView.onExitFollowingPosition = { binding.followGpsButton.isVisible = true }
        mapView.onEnterFollowingPosition = { binding.followGpsButton.isVisible = false }
        // The map was panned before the fix came.
        binding.followGpsButton.isVisible = SdkCall.runSynced { mapView.isFollowingPosition() } == false
    }

    private fun clearSdkListeners() {
        SdkSettings.onWorldwideRoadMapSupportStatus = { _, _ -> }
        SdkSettings.onApiTokenRejected = {}
        SdkSettings.onConnectionStatusUpdated = {}
        positionListener?.let { PositionService.removeListener(it) }
        positionListener = null
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            PermissionsHelper.instance?.notifyOnPermissionsStatusChanged()
        }
    }

    private fun requestPermissions(): Boolean {
        val permissions = arrayListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        return PermissionsHelper.requestPermissions(REQUEST_PERMISSIONS, this, permissions.toTypedArray())
    }

    private fun showDialog(
        title: String = getString(R.string.error),
        message: String,
        onDismiss: (() -> Unit)? = null,
    ) {
        if (!isActivityAlive()) return

        val dialog = BottomSheetDialog(this)
        val dialogBinding = DialogLayoutBinding.inflate(layoutInflater).apply {
            this.title.text = title
            this.message.text = message
            button.setOnClickListener {
                onDismiss?.invoke()
                dialog.dismiss()
            }
        }
        dialog.apply {
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.isDraggable = false
            setCancelable(false)
            setContentView(dialogBinding.root)
            show()
        }
    }

    private fun showInvalidTokenDialog() {
        runOnAliveUi { showDialog(message = getString(R.string.invalid_token)) { finish() } }
    }

    private fun runOnAliveUi(block: () -> Unit) {
        Util.postOnMain { if (isActivityAlive()) block() }
    }

    private fun isActivityAlive(): Boolean = !isFinishing && !isDestroyed

    inner class SearchAdapter(private val onClick: (SearchViewModel.SearchItem) -> Unit) :
        ListAdapter<SearchViewModel.SearchItem, SearchAdapter.SearchViewHolder>(searchDiffCallback) {

        inner class SearchViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val textView: TextView = view.findViewById(R.id.text)
            val descriptionView: TextView = view.findViewById(R.id.description)
            val imageView: ImageView = view.findViewById(R.id.image)
            val distanceTextView: TextView = view.findViewById(R.id.status_text)
            val unitTextView: TextView = view.findViewById(R.id.status_description)
        }

        override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): SearchViewHolder {
            val view = LayoutInflater.from(viewGroup.context).inflate(R.layout.list_item, viewGroup, false)
            return SearchViewHolder(view)
        }

        override fun onBindViewHolder(viewHolder: SearchViewHolder, position: Int) {
            val item = getItem(position)
            with(viewHolder) {
                SdkCall.execute {
                    textView.text = item.name
                    descriptionView.text = item.description
                    if (item.isSuggestion || item.isCategoryLocations) {
                        imageView.setImageResource(R.drawable.ic_search_dark_24dp)
                    } else {
                        imageView.setImageBitmap(item.image)
                    }
                    distanceTextView.text = item.distance
                    unitTextView.text = item.unit
                }
                itemView.setOnClickListener { onClick(item) }
            }
        }
    }

    inner class CategoryAdapter :
        ListAdapter<SearchViewModel.CategoryItem, CategoryAdapter.CategoryViewHolder>(categoryDiffCallback) {

        private var selectedIndex: Int = SearchViewModel.NO_CATEGORY

        fun setSelectedIndex(index: Int) {
            val previous = selectedIndex
            selectedIndex = index
            if (previous != SearchViewModel.NO_CATEGORY) notifyItemChanged(previous)
            if (index != SearchViewModel.NO_CATEGORY) notifyItemChanged(index)
        }

        inner class CategoryViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val container: View = view.findViewById(R.id.category_container)
            val icon: ImageView = view.findViewById(R.id.category_icon)
        }

        override fun onCreateViewHolder(viewGroup: ViewGroup, viewType: Int): CategoryViewHolder {
            val view = LayoutInflater.from(viewGroup.context)
                .inflate(R.layout.list_item_category, viewGroup, false)
            return CategoryViewHolder(view)
        }

        override fun onBindViewHolder(viewHolder: CategoryViewHolder, position: Int) {
            val item = getItem(position)
            val isSelected = position == selectedIndex

            viewHolder.icon.setImageBitmap(item.icon)

            if (isSelected) {
                viewHolder.container.setBackgroundResource(R.drawable.rounded_background_primary)
            } else {
                viewHolder.container.background = null
            }

            viewHolder.container.setOnClickListener {
                val index = viewHolder.bindingAdapterPosition
                // another category replaces the results: the place shown goes too
                if (index != viewModel.selectedCategory.value) closePlace()
                viewModel.selectCategory(index)
            }
        }
    }
}
