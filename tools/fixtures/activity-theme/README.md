# Activity theme fixture for ATL #107

This original fixture tests the class of failure reported in
[ATL #107](https://gitlab.com/android_translation_layer/android_translation_layer/-/issues/107).
Two activities load the same XML shape. Its width points to an inherited
app-defined theme attribute, which in turn aliases a second attribute.
The activities select different manifest themes. A parent style of the second
theme overrides the alias target. Widths are expressed in pixels to keep the
assertions independent of display density.

The expected sequence is 24 px in the first activity, 40 px in the second,
and 24 px after returning. Separate markers distinguish direct
`Theme.resolveAttribute` lookup from themed drawable inflation. A direct
lookup success followed by an inflation failure points to a later boundary.
A missing second or return stage without an assertion failure calls for
checking activity dispatch before drawing a conclusion about resources.

## Source review

- Android's [theme documentation](https://developer.android.com/develop/ui/views/theming/themes)
  describes activity-specific manifest themes and style inheritance.
  [AOSP GradientDrawable](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/graphics/java/android/graphics/drawable/GradientDrawable.java)
  reads shape dimensions using the supplied theme and returns the result from
  `getIntrinsicWidth()`.
- ATL's `ATLLoadedApp.createActivity` selects the parsed activity theme and
  attaches a fresh `ContextImpl`. `ContextImpl.getTheme` applies that style.
  `Resources.loadDrawable` forwards the theme to XML inflation and passes
  it to the drawable cache. ATL's `GradientDrawable` reads the shape size from
  themed attributes. Commit `23d0a932` also added deferred theme application.
- The pinned standalone ART checkout `381138f574985b593eaaa64ad5660cfc4040d4b4`
  uses `AssetManager2::GetBag` when applying a style, and
  `Theme::GetAttribute` follows attribute aliases before returning a value.
  This matches the relevant
  [AOSP lookup structure](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/libs/androidfw/AssetManager2.cpp).
  These source paths support testing the style input, direct lookup and
  drawable inflation independently. The source review does not establish
  which stage fails for the upstream report.

## Build and run on the designated runners

Set `ANDROID_JAR` and `BUILD_TOOLS` to the Android SDK platform jar and
build-tools directory. From this fixture directory:

```sh
mkdir -p build/generated build/classes build/dex
"$BUILD_TOOLS/aapt2" compile --dir res -o build/resources.zip
"$BUILD_TOOLS/aapt2" link -I "$ANDROID_JAR" --manifest AndroidManifest.xml \
    --java build/generated -o build/activity-theme.apk build/resources.zip
javac --release 8 -cp "$ANDROID_JAR" -d build/classes ThemeActivities.java \
    build/generated/org/atl/fixtures/activitytheme/R.java
jar cf build/classes.jar -C build/classes .
"$BUILD_TOOLS/d8" --lib "$ANDROID_JAR" --min-api 23 \
    --output build/dex build/classes.jar
(cd build/dex && zip -j ../activity-theme.apk classes.dex)
```

Launch ATL in the runner display session with stdout and stderr captured:

```sh
android-translation-layer build/activity-theme.apk \
    -l 'org/atl/fixtures/activitytheme/ThemeActivities$First' > build/atl.log 2>&1
```

For the Android reference, sign the same APK with the disposable runner's
test key, install on its API 23+ emulator and launch
`org.atl.fixtures.activitytheme/.ThemeActivities$First`. Capture logcat.
On each target click **Open second activity**, then **Return to first
activity**. Require all seven markers in this order before ending the run:

```text
ATL_ACTIVITY_THEME_FIRST_ATTRIBUTE_24
ATL_ACTIVITY_THEME_FIRST_DRAWABLE_24
ATL_ACTIVITY_THEME_SECOND_ATTRIBUTE_40
ATL_ACTIVITY_THEME_SECOND_DRAWABLE_40
ATL_ACTIVITY_THEME_RETURN_ATTRIBUTE_24
ATL_ACTIVITY_THEME_RETURN_DRAWABLE_24
ATL_ACTIVITY_THEME_RETURN_COMPLETE
```

If a stage fails, preserve the preceding markers and the exception chain.
Build and runtime results are pending. A passing fixture would establish
behavior for this inheritance chain and transition only.
