# WinGallery (`Win Gallery`) — Complete Technical & Architectural Report

> **Purpose**: Self-contained reference for AI agents. Reading this file provides full knowledge of project identity, build configuration, architecture, data flow, UI/UX behavior, preferences, shared Metro UI system, unused launcher leftovers, and known code gaps without reading source files.

---

## 1. Project Identity & Build Configuration

- **App Name**: `Win Gallery` (`AndroidManifest.xml` label)
- **Root Project**: `WinGallery` (`settings.gradle.kts`)
- **Application ID**: `com.wingallery.app` (`app/build.gradle.kts`)
- **Code Namespace / Package**: `com.metrowin.launcher` (extracted from MetroWin Launcher; photo app lives in `com.metrowin.launcher.photos`)
- **Version**: `versionCode = 1`, `versionName = "1.0.0"`
- **Modules**: `:app` (Android application), `:logic` (pure JVM Kotlin library)
- **SDK & Tooling** (`gradle/libs.versions.toml`, `app/build.gradle.kts`, `logic/build.gradle.kts`):
  - `minSdk = 26`, `compileSdk = 36`, `targetSdk = 36`, JVM target `17`
  - AGP `8.13.2`, Kotlin `2.3.21`, Jetpack Compose BOM `2025.10.01`
  - Active `:app` dependencies: `:logic`, `androidx.core:core-ktx` (`1.17.0`), `androidx.activity:activity-compose` (`1.11.0`), `androidx.lifecycle:lifecycle-runtime-compose` (`2.9.4`), `androidx.compose.ui`, `androidx.compose.foundation`, `androidx.compose.animation`, `androidx.exifinterface:exifinterface` (`1.4.1`)
  - Unused catalog entries in `gradle/libs.versions.toml`: `android-mail`, `shizuku`, `commons-compress`, `xz`, `zxing-core`, `osmdroid`, test libs (inherited from MetroWin Launcher, not wired into `:app`)
- **Build Types**: `debug`, `release` (`isMinifyEnabled = true`, `isShrinkResources = true`, `vcsInfo.include = false`), `optimized` (inherits `release`, debug signing)
- **Compose Stability**: `app/compose_stability.conf` marks `java.time.*`, `java.io.File`, `kotlin.collections.*`, and `:logic` classes (`DisplayModeInfo`, `MetroSound`, `RestorePart`, `SearchEngine`) stable.
- **Tests**: None present (`src/test` and `src/androidTest` do not exist in `:app` or `:logic`).
- **Supported Locales** (`res/xml/locales_config.xml`): `en`, `it`, `fr`, `es`, `de`, `pt` (localized via `res/values*/strings*.xml`).

---

## 2. Manifest, Entry Point & Permissions

File: `app/src/main/AndroidManifest.xml`

- **Single Activity**: `com.metrowin.launcher.photos.PhotosActivity` (`exported = true`, `launchMode = "singleTop"`, `windowSoftInputMode = "adjustResize"`, `android.intent.action.MAIN` + `LAUNCHER`)
- **Application flags**: `allowBackup = true`, `supportsRtl = true`, `theme = @style/Theme.MetroWin` (dark window background `#000000`, transparent system bars)
- **Declared Permissions**:
  - `READ_MEDIA_IMAGES` (API 33+)
  - `READ_MEDIA_VISUAL_USER_SELECTED` (API 34+ partial photo picker access)
  - `READ_EXTERNAL_STORAGE` (`maxSdkVersion = 32`)
  - `ACCESS_MEDIA_LOCATION` (declared in manifest; not requested at runtime)

---

## 3. High-Level Architecture

WinGallery is a Windows Phone (Metro) styled local photo gallery built on Jetpack Compose, reading directly from Android `MediaStore` with zero network calls and zero local database.

```
PhotosActivity (: MiniActivity)
 ├── Permission & MediaStore ContentObserver + Pagination (LIMIT = 3000)
 ├── System Intent Launchers (Share, Wallpaper, Trash/Restore, Favorite)
 ├── PhotosScreen (HubPager: Albums | Date | Favorites | [Memories] | [Duplicates])
 │    ├── PhotoSections / PhotoGrid (Justified or Square grid, Sticky headers, Scrubber, Pinch-resize, Drag-select)
 │    ├── PhotoBar (Search / Select / Options OR Share / Favorite / Compare / Delete)
 │    ├── OptionsPanel (19 PhotoOption toggles + gap + date granularity)
 │    └── PhotoCompare (Side-by-side dual ZoomableImage for 2 selected photos)
 ├── PhotoViewer (Full-screen HorizontalPager, ZoomableImage, Filmstrip, InfoPanel, Slideshow)
 └── MetroToastHost + ConfirmDelete + Undo Trash Notice
```

---

## 4. Core Module Breakdown (`app/src/main/java/com/metrowin/launcher/photos/`)

### 4.1 `PhotosActivity.kt` (Controller & System Integration)
Inherits `MiniActivity`, which calls `enableEdgeToEdge()`, wraps `Content()` in `MetroTheme` (with default Classic dark cyan `#1BA1E2` theme), and overlays `MetroToastHost`.
- **Runtime Permissions** (`accessOf`):
  - API >= 34: requests `READ_MEDIA_IMAGES` + `READ_MEDIA_VISUAL_USER_SELECTED`; sets `partial = true` if only `READ_MEDIA_VISUAL_USER_SELECTED` is granted.
  - API 33: requests `READ_MEDIA_IMAGES`.
  - API <= 32: requests `READ_EXTERNAL_STORAGE`.
- **Live Updates**: Registers `ContentObserver` on `MediaStore.Images.Media.EXTERNAL_CONTENT_URI`; `onChange` increments `reload`, triggering a 400 ms debounced re-query preserving loaded count (`maxOf(photos?.size ?: 0, 3000)`).
- **Pagination**: Loads initial `PhotoReader.LIMIT` (`3000`); `actions.loadMore` appends pages of `3000` using SQL offset when `read.size >= keep`.
- **Viewer State**: Tracks `viewing: Long?` (photo ID, resilient to list mutations on delete) and `viewingFrom: Rect?` (window bounds of tapped thumbnail for hero expand/collapse animation). Viewer receives `photos` sorted descending by `takenAt`.
- **Actions**:
  - **Share**: `ACTION_SEND` / `ACTION_SEND_MULTIPLE` (`image/*`). When `PhotoOption.StripMetadata` is enabled, runs `strippedCopies()` on `Dispatchers.IO` before launching chooser (shows `ph_strip_failed` toast on failure).
  - **Delete**:
    - API >= 30 (`R`): Calls `MediaStore.createTrashRequest(..., true)` via `StartIntentSenderForResult`. On `RESULT_OK`, displays bottom `Notice` undo banner for 8 seconds calling `createTrashRequest(..., false)`.
    - API < 30: Opens `ConfirmDelete` dialog; confirmation calls `contentResolver.delete` per photo and increments `reload`.
  - **Favorite**: API >= 30 calls `MediaStore.createFavoriteRequest(..., on)` via `StartIntentSenderForResult`.
  - **Wallpaper**: Fires `Intent.ACTION_ATTACH_DATA` chooser (`image/*`).
- **Memory Management**: `onTrimMemory(level)` calls `PhotoThumbs.trim(level)` and clears `FullCache` when `level >= TRIM_MEMORY_UI_HIDDEN`.

### 4.2 `PhotoReader.kt` (MediaStore Query Layer)
- Queries `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` via `ContentResolver.query(uri, projection, Bundle, null)` using `QUERY_ARG_LIMIT`, `QUERY_ARG_OFFSET`, and `QUERY_ARG_SQL_SORT_ORDER = "${MediaStore.Images.Media.DATE_ADDED} DESC"`.
- Columns read: `_ID`, `BUCKET_DISPLAY_NAME`, `DATE_TAKEN`, `DATE_ADDED`, `DATE_MODIFIED`, `WIDTH`, `HEIGHT`, `SIZE`, `MIME_TYPE`, plus `VOLUME_NAME` (API >= 29) and `IS_FAVORITE` (API >= 30).
- `takenAt` falls back to `DATE_ADDED * 1000` if `DATE_TAKEN` is missing/zero.
- Errors are logged via `Result.logged("photos.read", withMessage = false)` under tag `"WinGallery"` and return `emptyList()`.

### 4.3 `PhotoLibrary.kt` (Pure Kotlin Domain Logic & Grid Layout)
- **Models**:
  - `Photo(id, album, takenAt, favorite, volume, width, height, bytes, mime, modified)` — `ratio` returns `width / height` or `1f`.
  - `Album(key, name, volume, photos)` — `key = "$volume/$name"` differentiates identically named folders across storage volumes.
  - `Section(key, date, photos)` and `Granularity { Day, Month, Year }`.
  - `GridRow(first, fractions, height)`.
- **Algorithms** (`PhotoLibrary`, all outputs sorted newest-first by `takenAt`):
  - `albums(photos, cameraFirst)`: Groups by `(volume, album)`. When `cameraFirst` is true, prioritizes lowercase folder names in `{"camera", "100andro", "dcim"}`; nameless folders sort last.
  - `sections(photos, granularity, zone)`: Groups by `Granularity.start(day)` (`day`, 1st of month, or Jan 1).
  - `favorites(photos)`: Filters `photo.favorite`.
  - `memories(photos, today, zone)`: Photos from earlier years matching `today.monthValue` & `today.dayOfMonth`, grouped by `yearsAgo` ascending.
  - `search(photos, query, monthName, zone)`: Splits query by `' '` and `','`; requires every word to match case-insensitively in `"${photo.album} ${monthName(month)} ${day.year} $day ${day.dayOfMonth}"`. No GPS/location search.
  - `duplicates(photos)`: Metadata-only grouping by `Triple(bytes, width to height, takenAt)` where `bytes > 0 && width > 0` and group size > 1 (does not read or hash image bytes).
- **Row Layout** (`PhotoRows.layout`):
  - `square = true`: Fixed square grid, `columns = max(1, ((width + gap) / (targetHeight + gap)).toInt())`.
  - `square = false`: Justified gallery rows; accumulates photos clamping `ratio` to `0.4f..2.5f` until `sum * targetHeight + gap * (n - 1) >= width`, then scales row height to fill exact row width (incomplete last row keeps `targetHeight`).

### 4.4 `PhotoPrefs.kt` (Settings Persistence)
Backed by `SharedPreferences` (`"photos_prefs"`, `MODE_PRIVATE`) with Compose-observable `mutableStateMapOf` / `mutableStateOf`:
- **`PhotoOption` (19 boolean flags)**:
  - Enabled by default (`true`): `Select`, `FavoriteEdit`, `Search`, `KeepRatio`, `DateScrubber`, `Mosaic`, `CameraFirst`, `Memories`, `ViewerFx`, `Immersive`, `SwipeClose`, `Extras`, `Duplicates`, `Hints`, `FavoriteMark`, `NeutralPlaceholder`.
  - Disabled by default (`false`, privacy/visual extras): `Filmstrip`, `AdaptiveBackground`, `StripMetadata`.
- **Layout & State**:
  - `cell`: `Int` (`64..200` dp, default `96`) — changed via two-finger pinch in grid.
  - `gap`: `Int` (`GAPS = [0, 2, 4, 8]` dp, default `2`).
  - `granularity`: `Granularity` (default `Day`).
  - `hintSeen`: `Boolean` (default `false`).

### 4.5 `PhotoThumbs.kt` & `PhotoDecode.kt` (Thumbnails, Full Decode, EXIF, Strip)
- **`PhotoThumbs`**:
  - `LruCache<Key(id, modified), ImageBitmap>` with max byte budget `min(24 MB, maxMemory / 8)` (`4 bytes/px`).
  - Key includes `modified` timestamp so edited images invalidate stale thumbnails.
  - Decodes `256x256` thumbnails via `contentResolver.loadThumbnail` (API >= 29) or `MediaStore.Images.Thumbnails.getThumbnail(MINI_KIND)` (API < 29) on `Dispatchers.IO`.
  - `trim(level)`: evicts all on `TRIM_MEMORY_COMPLETE`; halves cache on `TRIM_MEMORY_BACKGROUND` or `TRIM_MEMORY_RUNNING_CRITICAL`.
- **`PhotoDecode.kt`**:
  - `FULL_SIDE = 2048`: caps longest side of viewer bitmaps.
  - `decodeFull(context, id, side)`: API >= 28 uses single-pass `ImageDecoder.decodeBitmap` (handles EXIF rotation & HEIC); API < 28 uses two-pass `BitmapFactory` (`inSampleSize` power-of-2 via `sampleFor`) + `ExifInterface` `Matrix` (`matrixFor`).
  - `FullCache`: `LruCache<Long, ImageBitmap>(3)`.
  - `details(context, id)`: queries MediaStore `DISPLAY_NAME`, dimensions, size, mime, plus `ExifInterface` (`TAG_MAKE`, `TAG_MODEL`, `TAG_F_NUMBER`, `TAG_EXPOSURE_TIME`, `TAG_PHOTOGRAPHIC_SENSITIVITY`, `TAG_FOCAL_LENGTH`) -> `PhotoInfo`.
  - `toneOf(bitmap)`: scales bitmap to `1x1` ARGB and darkens RGB by `0.35f` for `AdaptiveBackground`.
  - `strippedCopies(context, photos)`: deletes prior `photo-*` files in `cacheDir/shared`, decodes software bitmap (up to `4096` px on API < 28), re-compresses as PNG (if `image/png`) or JPEG (`95%`) without EXIF, and calls `FileProvider.getUriForFile(context, "${context.packageName}.files", file)` (see Section 8 for missing manifest `<provider>`).

### 4.6 `PhotosScreen.kt`, `PhotoGrid.kt`, `PhotoParts.kt`, `PhotoIcons.kt` (Hub UI)
- **Root Layout (`PhotosScreen`)**: `MiniFrame` -> `HubPager` titled `"Photo hub"` (`stock_photohub`).
- **Dynamic Pivot Tabs**: Always `Albums`, `Date`, `Favorites`; appends `Memories` and/or `Duplicates` only when corresponding option is enabled and result list is non-empty.
- **In-Page States**:
  - `!access.any`: permission prompt (`photos:permission`) on page 0.
  - `photos == null`: `Loading` progress bar.
  - `actions.partial`: banner (`ph_partial`) to expand Android 14+ selected photos.
  - `actions.loadMore != null`: banner (`ph_more_note`) to load next 3000 photos.
  - `searching`: `MetroTextField` above `PhotoBar` filtering all tabs live.
- **Tab Implementations**:
  - `AlbumsPage`: `LazyVerticalGrid` (`Adaptive(150.dp)`). `AlbumCover` displays either 1 thumbnail or 2x2 mosaic (`Mosaic` && `size >= 4`). Duplicate album names across volumes show `" · ${album.volume}"`. Tapping opens `PhotoList` for that album (`BackHandler` returns to album grid).
  - `DatePage`: `PhotoSections` grouped by `prefs.granularity` (`Today` / `Yesterday` / localized medium date, `"LLLL yyyy"`, or year) with `scrubber = true`.
  - `FavoritesPage`, `MemoriesPage`, `DuplicatesPage`: `PhotoSections` with respective headings.
- **Grid Interactions (`PhotoSections` in `PhotoGrid.kt`)**:
  - **Pinch-to-resize**: `PointerEventPass.Initial` unconsumed multi-touch zoom adjusts `prefs.cell` by `1.3x` steps (`PINCH_STEP = 1.3f`).
  - **Multi-select**: Long-press + drag (`detectDragGesturesAfterLongPress`) enters `Selection.mode` and paints/unpaints selection across cells using tracked window `bounds` map (`HashMap<Long, Rect>`).
  - **Sticky Headers & Scrubber**: Uses `LazyColumn.stickyHeader` when `DateScrubber` is on; shows draggable side `Scrubber` handle with floating section title badge when `scrubber && sticky && entries.size > 12`.
  - **Visual Polish**: `scrollIndicator`, `featherRow` (staggered turnstile entrance for first 10 rows in Classic style), `arrival` fade-in for newly decoded thumbnails, favorite heart badge, selection accent border + checkmark.
- **Bottom Action Bar (`PhotoBar`)**:
  - Normal mode: `Search`, `Select`, `Options`.
  - Selection mode: `Share`, `Favorite`/`Unfavorite` (API >= 30 & `FavoriteEdit`), `Compare` (only when `picked.size == 2`), `Delete`.
- **Icons (`PhotoIcons.kt`)**: All 13 icons + empty-state `PhotoIllustration` are pure Compose `Canvas` vector paths (no font/drawable icon dependencies).

### 4.7 `PhotoViewer.kt` (Full-Screen Viewer, Slideshow, Compare)
- **Open/Close Transition**: Scales and translates from tapped thumbnail `Rect` (`from`) to full screen (300 ms decelerate open, 220 ms accelerate close if still on `startId` and `ReduceMotion` is off).
- **Pager & Chrome**: `HorizontalPager` (`beyondViewportPageCount = 1`, `userScrollEnabled = !zoomed`). Tap toggles `chrome` (top page counter `i / N`, bottom `PhotoBar` with Share / Favorite / Delete / Info, optional `Filmstrip` row, optional `InfoPanel`). `Immersive` hides system bars when `chrome == false` or `playing == true`.
- **ZoomableImage**:
  - Displays `PhotoThumbs.load(photo)` immediately, crossfades in `decodeFull()` (`FullCache` of 3) over 220 ms when `active == true`.
  - Pinch zoom (`1f..5f`, elastic `0.8f..5.75f` when `ViewerFx` enabled, springs back on release) anchored at gesture centroid (`zoomAbout`).
  - Double-tap toggles `1f` <-> `2.5f` animated zoom centered on tap point.
  - Panning clamped to fitted image bounds (`panLimit`), with `exponentialDecay` inertial fling when zoomed.
  - Swipe-down to dismiss (`SwipeClose && active && scale <= 1.001f` when vertical pull > 1.5x horizontal): dismisses at `pullProgress >= 0.5f` (35% height) or `velocity.y > 1800f`, otherwise springs back.
  - Accessibility: TalkBack `CustomAccessibilityAction` for zoom in (`* 1.6f`) and zoom out (`/ 1.6f`).
- **Adaptive Background**: When `PhotoOption.AdaptiveBackground` is on, animates background color to `toneOf(cachedThumb)` instead of `Color.Black`.
- **InfoPanel**: Shows filename, formatted date/time, album, dimensions + byte size, camera make/model, exposure summary (`f/ · shutter · ISO · focal`), plus `Slideshow` and `Set as wallpaper` actions (`PhotoOption.Extras`). Docks on the right (`320.dp`) when `windowClass.isWide`, or above bottom bar on compact screens.
- **Slideshow**: Full-screen black overlay, `view.keepScreenOn = true`, cycles every `4500 ms` with `900 ms` `Crossfade` and `5000 ms` `1f -> 1.08f` linear zoom drift. Tap or Back exits back to current slide index.
- **PhotoCompare**: Side-by-side black split view rendering two independent `ZoomableImage` panes with a `Done` bar.

---

## 5. Shared UI & Theme Infrastructure (MetroWin Base)

Even though `PhotosActivity` instantiates `MiniActivity` with default `MetroTheme` settings (no settings UI exposed for theme switching), the shared Metro design system is actively compiled and used:
- **`ui/mini/`**: `MiniActivity.kt` (edge-to-edge host + `MetroToastHost`), `MiniFrame.kt` (status/nav bar padding + `pageBackground()`).
- **`ui/theme/`**:
  - `Theme.kt`: `MetroTheme`, `MetroColors` (`DarkColors`, `LightColors`), `MetroAccents` (21 Windows Phone 8.1 colors; `DefaultAccent = #1BA1E2`), `MetroFont` (`selawik_light/regular/semibold`), `SystemBarIcons`, `rememberIsDark`.
  - `Style.kt`: `ThemeStyle` (`Classic` flat squares + Selawik, `Glass` frosted aurora backdrop + rounded, `Droid` Material You tonal containers + elevation), `pageBackground()`, `glass()`, `panel()`.
  - `Palettes.kt`, `ColorMath.kt`, `AppFonts.kt`, `Accessibility.kt`: Material You tonal ramp generator, HSV/contrast math, 20 bundled Google variable fonts, `LocalReduceMotion` / `LocalHighContrast`.
- **`ui/components/`**: `PanoramaHub.kt` (`HubPager`), `Pivot.kt` (`PivotHeader`), `Controls.kt` (`MetroButton`, `ChoiceRow`, `MetroToggle`, `MetroTextField`, `MetroSlider`), `MetroText.kt` (auto-shrink-to-fit text without mid-word wrapping), `ClassicBits.kt` (`scrollIndicator`, `featherRow`, `arrival`), `Tokens.kt` (`Spacing`, `MetroType`), `FontScale.kt` (`FontScaleAtMost`), `WindowClass.kt` (`Compact`/`Medium`/`Expanded` breakpoints at `600`/`840` dp), `PagePadding.kt`.
- **`ui/anim/`**: `Motion.kt` (Windows Phone cubic-bezier curves, `turnstile`, `featherIn`, `metroTween`, `metroPress` 3D tilt-on-touch + focus ring + semantics), `Active.kt` (`LaunchedWhileStarted`), `TapFeedback.kt` (synthesized click WAV + haptics; not initialized by `MiniActivity`, so `LocalTapFeedback` is a no-op).
- **`ui/actioncenter/MetroToast.kt`**: In-app top banner toast with `Toast.makeText` fallback when no host attached.
- **`gestures/NavBarStub.kt` & `model/ModelStubs.kt`**: No-op compile stubs decoupling shared UI components from the original MetroWin Launcher's navigation bar overlay and launcher models.

---

## 6. Unused Legacy Code & Resources (MetroWin Launcher Leftovers)

Do **not** mistake these files for active WinGallery features—they are unreferenced by `PhotosActivity`:
- **`:logic` module** (`logic/src/main/kotlin/com/metrowin/launcher/data/`): 28 files (`AppLinks`, `BackupCopies`, `BackupSchedule`, `BoundedRead`, `CalcEngine`, `CalcSession`, `CalcTools`, `Calculator`, `Checklist`, `ClickSound`, `ClockFormat`, `Countdown`, `DeferWhileAway`, `GlassIcon`, `HomePresses`, `LockIconRow`, `MetroSounds`, `NavButtons`, `NavGlyphs`, `NavTouch`, `PhotoFraming`, `PhotoMemories`, `Places`, `RefreshRate`, `SearchEngine`, `SiteInput`, `SyncCrypto`, `WhenParser`). Note: `photos/PhotoLibrary.kt` implements its own `memories()` instead of `:logic`'s `PhotoMemories`. Only `ClickSound` and `MetroSounds` are imported in `:app` (`TapFeedback.kt`, `MetroSoundPlayer.kt`), neither called by `PhotosActivity`.
- **Unused `:app` Kotlin files**: `data/Prefs.kt`, `data/SecureStore.kt`, `data/AtomicEncryptedFile.kt`, `data/WalletCompat.kt`, `notes/KeystoreCrypt.kt`, `model/Models.kt`, `ui/mini/DateTimeDialog.kt`, `ui/pages/PageNote.kt`, `ui/gesture/BackGestures.kt`, `ui/anim/CountUp.kt`, `ui/anim/MetroSoundPlayer.kt`, `ui/anim/MotionTable.kt`, `ui/anim/Swivel.kt`, `ui/anim/TurnAnimation.kt`, `ui/components/AppBar*.kt`, `DialogFrame.kt`, `Glyphs.kt`, `Insets.kt`, `PageSwitch.kt`, `Pickers.kt`, `PopupMenu.kt`, `RetroBar.kt`, `StatusBarLocal.kt`, `TurnstileHost.kt`.
- **Unused `:app` Resources**: `res/font/font_*.ttf` (20 fonts), `res/drawable-nodpi/prj_*.jpg` & `tip_*.jpg`, `res/anim/*`, `res/xml/lock_accessibility_service.xml`, `res/xml/network_security_config.xml`, `res/xml/data_extraction_rules.xml` (neither xml is referenced in `AndroidManifest.xml`), and non-photo `res/values*/strings*.xml` files.

---

## 7. Data Storage & Caching Summary

| Store | Mechanism | Location / Name | Contents |
| :--- | :--- | :--- | :--- |
| Preferences | `SharedPreferences` | `"photos_prefs"` | 19 `PhotoOption` booleans, `cell`, `gap`, `granularity`, `hint_seen` |
| Thumbnails | In-memory `LruCache` | `PhotoThumbs` (<= 24 MB or 1/8 heap) | `256x256` `ImageBitmap` keyed by `(id, modified)` |
| Viewer Full Cache | In-memory `LruCache` | `FullCache` (3 entries) | `<= 2048px` `ImageBitmap` keyed by `id` |
| Stripped Share Cache | App cache files | `cacheDir/shared/photo-<id>.(jpg|png)` | EXIF-stripped copies cleaned before each share |
| Media Source | Android `MediaStore` | `MediaStore.Images.Media.EXTERNAL_CONTENT_URI` | Read-only queries + system trash/favorite requests |

---

## 8. Known Issues & Gaps in Current Codebase

1. **Broken Import in `PanoramaHub.kt`**:
   - `app/src/main/java/com/metrowin/launcher/ui/components/PanoramaHub.kt` (lines 28–29, 76, 108) imports and uses `com.metrowin.launcher.ui.gesture.PANORAMA_SPEED` and `com.metrowin.launcher.ui.gesture.panoramaOffset`.
   - `app/src/main/java/com/metrowin/launcher/ui/gesture/` only contains `BackGestures.kt`, which does **not** define `PANORAMA_SPEED` or `panoramaOffset`. Building `:app` will fail Kotlin compilation until those symbols are restored.
2. **Missing `FileProvider` in `AndroidManifest.xml`**:
   - `PhotoDecode.kt` (`strippedCopies()`, line 140) calls `FileProvider.getUriForFile(context, "${context.packageName}.files", file)` referencing `res/xml/file_paths.xml` (`<cache-path name="shared" path="shared/" />`).
   - `AndroidManifest.xml` does not declare a `<provider>` for `androidx.core.content.FileProvider` with `android:authorities="${applicationId}.files"`. Consequently, enabling `PhotoOption.StripMetadata` and sharing will fail and show `R.string.ph_strip_failed`.
3. **No Build/Test Verification Here**:
   - No `src/test` or `src/androidTest` exists; Gradle compilation was not executed in this workspace snapshot due to invalid `JAVA_HOME` in environment.
