## Overview

This example app demonstrates the following features:
- Searches for places, addresses and categories as the user types, around where the user is on the map: the GPS position while the map follows it, the centre of the visible map once the user moved it away or before the first GPS fix.
- Shows search suggestions among the results ("pharmacy near me", "pharmacy <town>", the store chains of a category, "Kaufland Romania"); tapping one runs `SearchState.searchSuggestion(item)` to list its places, searched around the reference point of the search that produced the suggestion (not the map's centre at tap time). Distances are counted from the user's position for suggestions made around the user (`SearchService.isSuggestionAroundUser`).
- Lists the places of a suggested search, or of a category ("<category> / See locations"), in a panel over the map, which shows them all; a place tapped there is shown with its details, and closing them returns to the list.
- Shows a place picked from the results on the map, pinned, with its details at the bottom of the screen.
- Follows the user's position once the first GPS fix arrives; after the map is panned, a button returns to the position.
- Uses Jetpack Compose and the maps-compose library (`rememberSearchState`, `GemMapState`).

## Requirements

- The target device must be running Android 5.0 (API level 21) or higher.
- An active internet connection is required on the target device.

## Set API Key

To unlock the full functionality of this example app, follow our [step-by-step guide](https://developer.magiclane.com/docs/guides/get-started) to sign up for a free account, create a project and generate an API key.

Define `GEM_TOKEN` as an environment variable or in `gradle.properties` before building the project, so the build system can access your API key. For example, add the following line to your `gradle.properties` file:

```properties
GEM_TOKEN=your_api_key_here
```

> **Note:**  
> You may still test your applications without an API key; however, a watermark will be displayed, and access to online services - including mapping, search, and routing - will be significantly slowed after a few minutes.

## Build Instructions

1. Open the project in **Android Studio**.
2. Navigate to **File** > **Sync Project with Gradle Files**.
3. Deploy the application to your device as you normally would.

## Getting Help

- **Bug Reports:**  
  If you encounter a bug, please [open an issue](https://github.com/magiclane/magiclane-maps-sdk-examples-for-android/issues). If possible, include the version of Magic Lane Maps SDK for Android and a minimal example that reproduces the problem.

- **Example Requests:**  
  If you would like to request a new example, please [open an issue](https://github.com/magiclane/magiclane-maps-sdk-examples-for-android/issues). Describe what the example should achieve and the motivation behind your request.

