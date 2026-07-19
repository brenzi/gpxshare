# GPX Share

An Android app that bridges the gap between convenient online location search and offline navigation. Search for a place on your phone (where Google Maps, park4night, iOverlander etc. work well), then send it as a GPX waypoint to an offline navigator over Bluetooth.

## Motivation

Offline navigators like OsmAnd are indispensable in a car naviceiver — no cell coverage needed, no data costs, maps always available. But their search is terrible: typing a place name on a touchscreen head unit is painful, and OsmAnd's geocoder can't match Google's. The result is you know where you want to go but can't get it into the navigator.

GPX Share flips the workflow: do the search comfortably on your phone (where you have a keyboard, autocomplete, and the full web), then hand the destination to the naviceiver over Bluetooth as a GPX waypoint. The navigator receives a ready-made waypoint — no on-device search needed.

## Features

**Coordinate extraction** — Parses coordinates from:
- Google Maps short links (`maps.app.goo.gl`, `goo.gl/maps`) and full URLs
- park4night place pages
- iOverlander shares (text body or page fetch)
- `geo:` and `google.navigation:` URIs (fired by apps like Airbnb)
- Raw coordinate pairs pasted as text
- Place-ID-only Google Maps links (no coordinates in the URL or page) via the Google Places API — optional, requires a key (see [Google Places API key](#google-places-api-key-optional))

Short URLs are resolved through redirects; pages are fetched with Chrome-like headers to bypass consent walls. Results resolved through the Places API are marked with a 🌐 badge, since that path is a billed, name-based lookup rather than an exact pin.

**Waypoint naming** — The extracted place name pre-fills an editable field. Rename it before sharing; the GPX `<name>` element reflects your edit.

**Share via Bluetooth** — Targets the AOSP Bluetooth OPP activity directly (`com.android.bluetooth`) using `text/xml` (the MIME type its SEND filter accepts; `application/gpx+xml` is rejected). Falls back to the system share sheet if Bluetooth is unavailable (e.g. secondary user profiles where OPP isn't installed).

**Open in OsmAnd** — Fires a `geo:` intent targeted at OsmAnd+ / OsmAnd free / any geo handler, using the edited name as the place label.

## Getting Started

### Prerequisites

- Android Studio (Hedgehog or newer)
- JDK 17
- Android SDK with platform 34 and build-tools 34.0.0
- An emulator or device running Android 8.0 (API 26) or newer

### Build & Run

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the project in Android Studio, sync Gradle, and run the "app" configuration. The run config uses specific-activity mode targeting `ShareReceiverActivity`; pick or create an API 34 emulator when prompted.

### Google Places API key (optional)

Most Google Maps links carry their coordinates directly — in the URL (`/@lat,lon`, `!3d!4d`) or in the fetched page — and need no key. But some share links expand to a **place-ID-only** URL (`…/place/NAME/data=…!1s0x…`) that contains no coordinates in either the URL or the HTML; Google only resolves those via a later authenticated request. For such links, GPX Share falls back to the **Google Places API** (Find Place from Text), geocoding the place name/address parsed from the URL.

Without a key, these particular links can't be resolved — the app logs `Places API key not set` under tag `GPXShare` and keeps retrying — while every other link type works without one. Results obtained this way show a 🌐 badge next to the coordinates and `Source: Places API`, because it's a billed lookup and a name match rather than the exact pinned place.

To enable it:

1. In the [Google Cloud Console](https://console.cloud.google.com/), select or create a project, enable the **Places API** (the classic one — the app calls the `findplacefromtext` web-service endpoint, *not* "Places API (New)"), and create an API key.
2. Add the key to `local.properties` (this file is git-ignored and never committed):

   ```properties
   MAPS_API_KEY=AIzaSy...your key...
   ```

3. Rebuild. The key is read at build time into `BuildConfig.MAPS_API_KEY`; leaving it unset simply disables this one fallback.

> Find Place from Text is a billed Places API SKU, but it's only called for place-ID-only links — every other link resolves locally at no cost.

## How to use

GPX Share has no launcher icon — it's a share receiver. From another app:

1. **Share text into it** — In Google Maps, park4night, or any browser, tap Share and select "GPX Share". Or share a `geo:`/`google.navigation:` URI from a navigation app like Airbnb.
2. **Review the extracted coordinates** — The app shows the lat/lon and the source it extracted from.
3. **Rename if desired** — Edit the location name field; this becomes the `<name>` in the GPX file.
4. **Share via Bluetooth** — Sends the `.gpx` file to the Bluetooth OPP transfer flow. On secondary Android user profiles where OPP isn't installed, falls back to the system share sheet.
5. **Or open in OsmAnd** — Launches the waypoint directly in OsmAnd via a `geo:` intent.

## Architecture

```
app/src/main/
  AndroidManifest.xml      # Intent filters: SEND (text), VIEW (geo/google.navigation/HTTPS)
  java/ch/brenzi/gpxshare/
    ShareReceiverActivity.kt  # UI, intent handling, share/OsmAnd launch
    CoordExtractor.kt        # URL resolution, page fetching, regex extraction
  res/
    drawable/ic_launcher.xml  # Vector launcher icon
    values/styles.xml         # AppCompat theme
    xml/file_paths.xml        # FileProvider cache paths
```

`CoordExtractor` runs extraction on a background thread (network calls for short-URL resolution and page fetches). All network failures and non-matching fetches are logged under tag `GPXShare` for diagnosability.

## License

[GPLv3](LICENSE)
