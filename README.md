# QS Free Test

Test-only LSPosed module (libxposed API 102) for the ColorOS 17 Control Center editor.
Scope: `com.android.systemui`. Enabling the module turns the feature on; there is no settings screen.

- Tile resize handles in both areas while editing; small single-size tiles switch between 1×1 and 2×1.
- One big top area: 6 rows while editing (4 by default); outside edit mode the lower area is hidden once it holds no tile.
- Guards for SystemUI crashes in the unfinished resize gesture.

Build: `./gradlew :app:assembleRelease` (signed with the debug key), or run the "Build test APK" workflow.
