# FlowX – motion editor (Kotlin, 3 activities)

```
app/src/main/java/app/motion/flowx/
  MainActivity.kt    theme + UI kit (icons, ruler slider, dialogs), project model/JSON store, project list
  EditorActivity.kt  effect library (XML loader), scene builder, GLES 3.0 compositor, timeline, gizmo, curve editor, panels
  ExportActivity.kt  export UI, EGL + MediaCodec(H.264) + MediaMuxer pipeline, PNG frame capture, saving
app/src/main/assets/effects/   501 effect XMLs (your files; 41 older duplicate versions removed); ~315 of them are usable by the engine
app/src/main/assets/shapes/    19 shape XMLs, evaluated with the Rhino JS engine
```

Effects are discovered from `assets/effects/*.xml` at start-up; parameter UI, defaults and ranges come from the XML.
Shader effects run your XML GLSL through a small compatibility preamble (see `Compositor.buildEffectSource`).
`blink2` and `oscillate2` are script effects; they are re-implemented natively in `SceneBuilder`.

## Build
```
gradle :app:assembleCompat32Release   # the only flavor in app/build.gradle.kts: 32-bit phones, Android 8+
```
Needs JDK 17, Android SDK 34, Gradle 8.7 (no wrapper committed: run `gradle wrapper --gradle-version 8.7` once if you want one).
CI: `.github/workflows/build.yml` builds all three, uploads APKs, attaches them to a GitHub release on `v*` tags.
Optional signing secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` (otherwise debug-signed).

## Not verified yet (written without a compiler or device)
- Never compiled or run. Expect a few compile fixes on first build.
- Effect dialect semantics were inferred from the six XMLs (see `buildEffectSource`): `acLayerNorm`, `acScreenNorm`, `acLayerToScreen`,
  `texture2DCv`, `getTexSize`, `acPass`, premultiplied alpha, buffer textures sampled with NEAREST. Compare each effect with the reference app.
- Script effects: `blink2` / `oscillate2` follow the JS in the XML; `AM.triangle` and "time since layer start" are assumptions.
- Not implemented: 3D, Null, Vector, Camera layers, audio, motion blur/shutter, value/speed graphs, per-effect keyframes on colors/switches.

## Added in this version
- All effects load from XML in the background; effects that need unsupported features (image textures, iterations, orient/hue-disc params,
  script-driven shader groups, acLTS) are hidden. Script-only transform/opacity effects run through Rhino.
- Real effect thumbnails: rendered once with an off-screen GL context on a test card and cached in cacheDir/fxthumb_v1. An effect whose shader
  fails to compile is marked broken (".bad" file) and hidden from thumbnails.
- Shapes from XML (Rhino `getPath()`), shape picker, per-shape parameters, fill + stroke.
- Cut tools: trim start / split / trim end at the playhead, delete. Layer toolbar (Edit, Move, Effects, Blend, Ease, Fit, Fill, Flip, Duplicate),
  layer menu (label color, fill/fit canvas, flips), separate scale X/Y with link.
- Render targets are now y-up like the effect dialect (acScreenNorm / acLayerNorm), so effects with direction (rain, gravity) go the right way.

## Alight Motion import (AlightImport.kt)
Projects list -> + -> IMPORT PROJECT accepts a FlowX project file, an Alight Motion scene XML, or a zip that contains the scene XML
(images inside the zip are matched by `<media filename>`). Mapping and unverified points are documented at the top of `AlightImport.kt`.
Imported: canvas size/fps/bg, shape / image / text layers, location, scale, rotation, keyframes with cubic-bezier easing, bookmarks (as beat marks),
effects whose id exists in `assets/effects`. Skipped and listed in the report: other layer types, gradients, fonts, video fills, unknown effects/easings.
Images that cannot be read (content:// URIs from another app) become gray placeholder layers; the report dialog offers a file picker and matches by file name.
