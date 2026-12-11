/*
 * SPDX-FileCopyrightText: 2026 Magic Lane International B.V. <info@magiclane.com>
 * SPDX-License-Identifier: Apache-2.0
 *
 * Contact Magic Lane at <info@magiclane.com> for SDK licensing options.
 */

package com.magiclane.sdk.examples.searchcompose.ui

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.magiclane.sdk.compose.components.search.LandmarkItem
import com.magiclane.sdk.compose.components.search.LandmarkList
import com.magiclane.sdk.compose.components.search.SearchCategoryRow
import com.magiclane.sdk.compose.components.search.SearchState
import com.magiclane.sdk.compose.components.search.rememberSearchState
import com.magiclane.sdk.compose.map.GemMap
import com.magiclane.sdk.compose.map.GemMapState
import com.magiclane.sdk.compose.map.ObstructionEdge
import com.magiclane.sdk.compose.map.mapObstruction
import com.magiclane.sdk.compose.map.rememberGemMapState
import com.magiclane.sdk.compose.sdk.rememberGemSdkState
import com.magiclane.sdk.compose.ui.ErrorDialog
import com.magiclane.sdk.compose.ui.LoadingOverlay
import com.magiclane.sdk.core.GemError
import com.magiclane.sdk.core.ImageDatabase
import com.magiclane.sdk.core.Rect
import com.magiclane.sdk.core.RectangleGeographicArea
import com.magiclane.sdk.core.Rgba
import com.magiclane.sdk.d3scene.Animation
import com.magiclane.sdk.d3scene.EAnimation
import com.magiclane.sdk.d3scene.EHighlightOptions
import com.magiclane.sdk.d3scene.HighlightRenderSettings
import com.magiclane.sdk.examples.searchcompose.EspressoIdlingResource
import com.magiclane.sdk.examples.searchcompose.R
import com.magiclane.sdk.examples.searchcompose.SearchViewModel
import com.magiclane.sdk.places.Landmark
import com.magiclane.sdk.util.SdkImages

private val SearchProgressGreen = Color(0xFF2E7D32)

private const val ANIMATION_DURATION_MS = 900
private const val HIGHLIGHT_ALPHA = 0.75
private const val HIGHLIGHT_IMAGE_SIZE = 6.0

// A highlight with a lower id is drawn over those with higher ids: the pin over the place's own icon.
private const val HIGHLIGHT_ID_PIN = 0
private const val HIGHLIGHT_ID_PLACE = 1

// The part of the screen the locations panel takes: its height in portrait, its width ( as the place's details' ) in
// landscape.
private const val PANEL_FRACTION = 0.45f

// Smallest span, in degrees ( about 500 m ), of the area the map fits the locations into, so a single place or places
// close together are not shown at the closest zoom.
private const val MIN_LOCATIONS_SPAN_DEG = 0.005

// The margin the free part of the map is shrunk by to fit places into: about the size of their icons, so they stay
// clear of the screen's edges, the search bar and the panels.
private val MapFitMargin = 40.dp

// Frames to wait after a panel changed: its layout, then the map's free area computed and applied from it.
private const val LAYOUT_FRAMES = 3

@Composable
fun SearchApp(viewModel: SearchViewModel, onFatalDismiss: () -> Unit) {
    val context = LocalContext.current

    // The map, the SDK listeners and the whole search pipeline come from the maps-compose library. The searches run
    // around where the user is on the map ( mapState ) and also return suggested searches ( withSuggestions ):
    // "pharmacy near me", "pharmacy <town>", the store chains of a category, "Kaufland Romania".
    val mapState = rememberGemMapState()
    val sdkState = rememberGemSdkState()
    val searchState = rememberSearchState(
        mapState = mapState,
        withSuggestions = true,
        onSearchStarted = { EspressoIdlingResource.increment() },
        onSearchCompleted = { EspressoIdlingResource.decrement() },
    )

    LaunchedEffect(sdkState.isMapDataReady) {
        if (sdkState.isMapDataReady) {
            searchState.loadCategories()
            EspressoIdlingResource.decrement()
        }
    }

    LaunchedEffect(sdkState.isTokenRejected) {
        if (sdkState.isTokenRejected) {
            viewModel.showFatalError(context.getString(R.string.invalid_token))
        }
    }

    // Follow the position only once there is one: until the first fix the map is not following, so the searches run
    // around the centre of the visible map, not a default location.
    LaunchedEffect(viewModel.hasPosition) {
        if (viewModel.hasPosition) mapState.startFollowingPosition()
    }

    Box(modifier = Modifier.fillMaxSize()) {
        GemMap(
            modifier = Modifier.fillMaxSize(),
            mapState = mapState,
            sdkState = sdkState,
            // The map follows the position only once there is one ( see the LaunchedEffect above ); once the user moves
            // it, the searches run around its centre.
            onMapReady = {
                viewModel.waitForFirstPosition()
            },
            onSdkInitFailed = { errorCode ->
                viewModel.showFatalError(
                    context.getString(R.string.sdk_initialization_failed, GemError.getMessage(errorCode, context)),
                )
            },
        )

        SearchScreen(
            searchState = searchState,
            mapState = mapState,
            isSdkReady = sdkState.isMapDataReady,
            viewModel = viewModel,
            onFatalDismiss = onFatalDismiss,
        )
    }
}

/**
 * The map, with the search bar over its top, as in the BikeDemo example. Tapping the search bar opens the search view:
 * the categories and the results of the search. A place picked there is shown on the map, pinned, with its details at
 * the bottom of the screen. A suggested search, or the "<category> / See locations" row heading a category's places,
 * lists its places in a panel over the map, which shows them all; a place tapped there is shown with its details,
 * closing them comes back to the list. Tapping the search bar again brings the results back as they were; its "x"
 * clears the search, its results and the places shown, and stays on the map. The button back to the user's position
 * closes the panels.
 */
@Composable
fun SearchScreen(
    searchState: SearchState,
    mapState: GemMapState,
    isSdkReady: Boolean,
    viewModel: SearchViewModel,
    onFatalDismiss: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fitMarginPx = with(LocalDensity.current) { MapFitMargin.roundToPx() }

    var isSearchViewOpen by remember { mutableStateOf(false) }
    // The place shown on the map and in the details panel; null while there is none.
    var selectedPlace by remember { mutableStateOf<LandmarkItem?>(null) }
    // The title of the locations panel while the places of a suggested search or of a category are listed in it.
    var locationsTitle by remember { mutableStateOf<String?>(null) }
    val isBrowsingLocations = locationsTitle != null

    // the places listed in the locations panel: those of the search, once it is done
    val locations = if (searchState.isSearching) emptyList() else searchState.results.filterNot { it.isSuggestion }

    fun closeSearchView() {
        isSearchViewOpen = false
        focusManager.clearFocus()
    }

    // Opening the search again ends browsing the locations: its results are listed in the search view.
    fun openSearchView() {
        if (isBrowsingLocations) {
            selectedPlace = null
            locationsTitle = null
        }
        isSearchViewOpen = true
    }

    fun openLocationsPanel(title: String) {
        selectedPlace = null
        locationsTitle = title
        closeSearchView()
    }

    // Clears the search text, the results and the places shown; the search view stays closed.
    fun clearSearch() {
        searchState.search("")
        selectedPlace = null
        locationsTitle = null
    }

    // The places on the map follow the panels: the place shown, pinned, or the locations listed, fitted into the free
    // part of the map ( shrunk by a margin ), once the panels are laid out; again after a rotation.
    val shownLocations = if (isBrowsingLocations) locations else emptyList()
    LaunchedEffect(selectedPlace, isBrowsingLocations, shownLocations, isLandscape) {
        repeat(LAYOUT_FRAMES) { withFrameNanos { } }
        val area = mapState.visibleArea(fitMarginPx)
        val place = selectedPlace
        when {
            place != null -> showPlaceOnMap(mapState, place, area)
            isBrowsingLocations -> showLocationsOnMap(mapState, shownLocations, area)
            else -> mapState.postToMap { it.deactivateAllHighlights() }
        }
        // drawn again at once, so the Magic Lane logo follows the free part of the map
        mapState.postToMap { it.invalidate() }
    }

    // Back closes the search view, then the place shown ( back to the locations listed, if it came from them ), then
    // the locations panel ( back to the search view ); with none of them, it leaves the app.
    BackHandler(enabled = isSearchViewOpen || selectedPlace != null || isBrowsingLocations) {
        when {
            isSearchViewOpen -> closeSearchView()
            selectedPlace != null -> selectedPlace = null
            else -> {
                locationsTitle = null
                isSearchViewOpen = true
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            MapSearchBar(
                query = searchState.query,
                enabled = isSdkReady,
                onClick = ::openSearchView,
                onClear = ::clearSearch,
                modifier = Modifier.mapObstruction(mapState, ObstructionEdge.Top),
            )

            // The map below the search bar: the panels over its bottom ( its left side in landscape ) and the button
            // back to the user's position.
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                MapPanels(
                    mapState = mapState,
                    isLandscape = isLandscape,
                    selectedPlace = selectedPlace,
                    locationsTitle = locationsTitle,
                    locations = locations,
                    isSearching = searchState.isSearching,
                    showFollowButton = isSdkReady && mapState.isMapReady && viewModel.hasPosition &&
                        !mapState.isFollowingPosition,
                    onPlaceClose = { selectedPlace = null },
                    onLocationsClose = { locationsTitle = null },
                    onLocationClick = { selectedPlace = it },
                    onFollowPosition = {
                        selectedPlace = null
                        locationsTitle = null
                        mapState.startFollowingPosition()
                    },
                )
            }
        }

        if (isSearchViewOpen) {
            SearchView(
                searchState = searchState,
                onBack = ::closeSearchView,
                onQueryChange = { text ->
                    // a new text, or the text cleared, replaces the results: the place shown goes too
                    selectedPlace = null
                    searchState.search(text)
                },
                onCategoryClick = { index ->
                    // another category replaces the results: the place shown goes too
                    if (index != searchState.selectedCategory) selectedPlace = null
                    searchState.selectCategory(index)
                },
                onCategoryLocationsClick = { name -> openLocationsPanel(name) },
                onItemClick = { item ->
                    if (item.isSuggestion) {
                        openLocationsPanel(item.name)
                        searchState.searchSuggestion(item)
                    } else if (item.landmark != null) {
                        selectedPlace = item
                        closeSearchView()
                    }
                },
            )
        }

        LoadingOverlay(visible = !isSdkReady)
    }

    if (viewModel.errorMessage.isNotEmpty()) {
        ErrorDialog(
            message = viewModel.errorMessage,
            onDismiss = {
                if (viewModel.isFatalError) onFatalDismiss() else viewModel.dismissError()
            },
            cancelable = false,
        )
    }
}

// The search bar over the map: the text of the search, or the hint; its "x" clears the search.
@Composable
private fun MapSearchBar(
    query: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .statusBarsPadding()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            shape = RoundedCornerShape(percent = 50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp),
                )
                Text(
                    text = query.ifBlank { stringResource(R.string.search_hint) },
                    color = if (query.isBlank()) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (query.isNotBlank()) {
                    IconButton(onClick = onClear) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.clear_search),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

// The search view, over the whole screen: the search field, the categories, the progress of the search and its
// results. Back to the results of a search, the keyboard stays hidden; it shows for a new search.
@Composable
private fun SearchView(
    searchState: SearchState,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCategoryClick: (Int) -> Unit,
    onCategoryLocationsClick: (String) -> Unit,
    onItemClick: (LandmarkItem) -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    val query = searchState.query
    var fieldValue by remember { mutableStateOf(TextFieldValue(query, selection = TextRange(query.length))) }

    // a category or a suggested search puts its name into the field
    LaunchedEffect(query) {
        if (fieldValue.text != query) fieldValue = TextFieldValue(query, selection = TextRange(query.length))
    }

    LaunchedEffect(Unit) {
        if (!searchState.hasActiveSearch) focusRequester.requestFocus()
    }

    // A category's places come under a "<category> / See locations" row.
    val category = searchState.categories.getOrNull(searchState.selectedCategory)
    val categoryRow = if (category != null && searchState.results.isNotEmpty()) {
        LandmarkItem(name = category.name, description = stringResource(R.string.see_locations), isSuggestion = true)
    } else {
        null
    }
    val rows = listOfNotNull(categoryRow) + searchState.results
    val fieldTextStyle = MaterialTheme.typography.bodyLarge.copy(lineHeight = TextUnit.Unspecified)

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxSize()
            // the taps on its empty part do not reach the map below
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            ) {
                IconButton(onClick = onBack, modifier = Modifier.padding(start = 4.dp)) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                    )
                }
                TextField(
                    value = fieldValue,
                    onValueChange = { newValue ->
                        // a moved cursor or selection is not a new search
                        val textChanged = newValue.text != fieldValue.text
                        fieldValue = newValue
                        if (textChanged) onQueryChange(newValue.text)
                    },
                    // The text typed and the hint in the same style, without a line height: a one-line field draws
                    // its text without it, the hint with it, so with large fonts the field shrank when the first
                    // letter replaced the hint.
                    placeholder = { Text(stringResource(R.string.search_hint), style = fieldTextStyle, maxLines = 1) },
                    singleLine = true,
                    textStyle = fieldTextStyle,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    trailingIcon = {
                        if (fieldValue.text.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    onQueryChange("")
                                    focusRequester.requestFocus()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.clear_search),
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester),
                )
            }
            HorizontalDivider()

            if (searchState.categories.isNotEmpty()) {
                SearchCategoryRow(
                    categories = searchState.categories,
                    selectedIndex = searchState.selectedCategory,
                    onCategoryClick = onCategoryClick,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .alpha(if (searchState.isSearching) 1f else 0f),
                color = SearchProgressGreen,
                trackColor = SearchProgressGreen.copy(alpha = 0.3f),
            )

            if (searchState.hasActiveSearch && searchState.results.isEmpty() && !searchState.isSearching) {
                Text(
                    text = stringResource(R.string.no_results),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                        .padding(16.dp),
                )
            } else {
                LandmarkList(
                    items = rows,
                    onItemClick = { index ->
                        val row = rows.getOrNull(index) ?: return@LandmarkList
                        if (row === categoryRow) onCategoryLocationsClick(row.name) else onItemClick(row)
                    },
                )
            }
        }
    }
}

// The panels over the map: the locations listed and the place's details, at the bottom of the screen in portrait, on
// its left side in landscape; the button back to the user's position in the bottom-right corner, above the panel in
// portrait.
@Composable
private fun MapPanels(
    mapState: GemMapState,
    isLandscape: Boolean,
    selectedPlace: LandmarkItem?,
    locationsTitle: String?,
    locations: List<LandmarkItem>,
    isSearching: Boolean,
    showFollowButton: Boolean,
    onPlaceClose: () -> Unit,
    onLocationsClose: () -> Unit,
    onLocationClick: (LandmarkItem) -> Unit,
    onFollowPosition: () -> Unit,
) {
    // the panels cut the map from below in portrait, from the left in landscape
    val edge = if (isLandscape) ObstructionEdge.Start else ObstructionEdge.Bottom
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        key(isLandscape) {
            when {
                selectedPlace != null -> PlaceDetails(
                    item = selectedPlace,
                    onClose = onPlaceClose,
                    modifier = modifier.mapObstruction(mapState, edge),
                )
                locationsTitle != null -> LocationsPanel(
                    title = locationsTitle,
                    locations = locations,
                    isSearching = isSearching,
                    onClose = onLocationsClose,
                    onItemClick = onLocationClick,
                    modifier = modifier
                        .mapObstruction(mapState, edge)
                        .fillMaxHeight(if (isLandscape) 1f else PANEL_FRACTION),
                )
            }
        }
    }
    val followButton: @Composable (Modifier) -> Unit = { modifier ->
        if (showFollowButton) {
            FloatingActionButton(onClick = onFollowPosition, modifier = modifier.padding(16.dp)) {
                Icon(
                    painter = painterResource(R.drawable.ic_gps_fixed_24),
                    contentDescription = stringResource(R.string.follow_gps),
                )
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (isLandscape) {
            panel(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth(PANEL_FRACTION),
            )
            followButton(
                Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.End + WindowInsetsSides.Bottom),
                    ),
            )
        } else {
            // the whole width, so the button stays on the right also without a panel
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth(),
            ) {
                val hasPanel = selectedPlace != null || locationsTitle != null
                followButton(
                    if (hasPanel) {
                        Modifier
                    } else {
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    },
                )
                panel(Modifier.fillMaxWidth())
            }
        }
    }
}

private val PanelShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)

// The panel's close button, as in the BikeDemo example.
@Composable
private fun PanelCloseButton(onClose: () -> Unit) {
    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
        Icon(
            painter = painterResource(R.drawable.cancel_24px),
            contentDescription = stringResource(R.string.close),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(40.dp),
        )
    }
}

// The details of the place shown on the map: its name and address, and a button closing them.
@Composable
private fun PlaceDetails(item: LandmarkItem, onClose: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        shape = PanelShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 8.dp,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = Modifier
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                )
                .padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 16.dp),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(top = 6.dp, end = 8.dp),
            ) {
                Text(text = item.name, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                if (item.description.isNotEmpty()) {
                    Text(text = item.description, fontSize = 16.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            PanelCloseButton(onClose)
        }
    }
}

// The places of a suggested search or of a category, listed over the map while the map shows them all.
@Composable
private fun LocationsPanel(
    title: String,
    locations: List<LandmarkItem>,
    isSearching: Boolean,
    onClose: () -> Unit,
    onItemClick: (LandmarkItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = PanelShape,
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 8.dp,
        modifier = modifier,
    ) {
        Column(modifier = Modifier.padding(top = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .padding(start = 16.dp, end = 8.dp),
            ) {
                Text(
                    text = title,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                PanelCloseButton(onClose)
            }
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .alpha(if (isSearching) 1f else 0f),
            )
            if (locations.isEmpty() && !isSearching) {
                Text(
                    text = stringResource(R.string.no_results),
                    fontSize = 20.sp,
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .padding(top = 16.dp),
                )
            } else {
                LandmarkList(
                    items = locations,
                    onItemClick = { index -> locations.getOrNull(index)?.let(onItemClick) },
                )
            }
        }
    }
}

// Shows the place of [item] on the map, in the middle of [area]: with its own icon ( and its outline, when it has
// one ) and a pin over it, so the pin always marks something, even where the map does not draw the place. The pin is
// a copy without a name, the place keeps its icon.
private fun showPlaceOnMap(mapState: GemMapState, item: LandmarkItem, area: Rect?) {
    val landmark = item.landmark ?: return
    mapState.postToMap { mapView ->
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
}

// Shows the places of [items] on the map with their own icons and fits them all into [area].
private fun showLocationsOnMap(mapState: GemMapState, items: List<LandmarkItem>, area: Rect?) {
    val landmarks = items.mapNotNull { it.landmark }
    mapState.postToMap { mapView ->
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
        if (shown.isEmpty()) return@postToMap

        mapView.activateHighlightLandmarks(
            shown,
            HighlightRenderSettings(EHighlightOptions.ShowLandmark.value or EHighlightOptions.Overlap.value).apply {
                imageSize = HIGHLIGHT_IMAGE_SIZE
            },
        )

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
