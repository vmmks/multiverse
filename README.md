# Multiverse

Multiverse clones installed Android apps into separately installable copies. Each copy is a
real, independent app with its own package name, data and lifecycle — not a virtual-space
container. Split APKs (base + config splits from Google Play) are cloned and installed as a
set, and copies can be updated when the original app updates.

## How it works

The project has two modules:

- **`engine`** — a pure-JVM Kotlin library (also runnable as a CLI) that turns an app's
  APK(s) into a re-signed copy under a new package name:
  - rewrites `AndroidManifest.xml` (package, authorities, permissions, label, split names),
  - rewrites `resources.arsc` (package chunk and global string pool, launcher icon paths),
  - renames package strings in binary XML resources,
  - renames package strings in every `classes*.dex`,
  - copies every other entry raw (still compressed), preserving STORED alignment
    (4 bytes, 16 KiB for native libraries),
  - signs with APK Signature Scheme v2, plus v1 (JAR) signing when the clone's
    `minSdk < 24` so old Android versions can install it.
- **`app`** — the Android UI (Jetpack Compose, English/Persian) around the engine:
  app picker, clone library, build progress with ETA and cancellation, a foreground
  service so long builds survive leaving the app, install via the system installer or a
  `PackageInstaller` session for split sets, APK/.apks export, signing-key backup/restore,
  and update notifications when a source app gets a newer version.

### Clone speed

Renaming a handful of package strings must not mean rewriting the whole app:

- **String-pool dex patching** — each dex's string pool is decoded, renamed, re-sorted and
  rebuilt with every string-index reference remapped (tables, const-string instructions,
  debug info, annotations, encoded arrays), keeping the pool sorted and the map list exact
  as ART's verifier requires. Code and class data stay byte-for-byte identical; anything
  the fast path does not fully understand falls back to a full dexlib2 rewrite.
- **Parallel entry patching** — dex/resources/XML entries are patched across CPU cores in
  bounded windows (at most two memory-heavy dex rewrites at once); the output zip is written
  sequentially in the original entry order.
- **Fast paths** — binary XML files that do not literally contain the old package name in
  either string-pool encoding are copied raw, as are dexes with nothing to rename.
- **Cost-weighted progress** — the percentage tracks estimated patching cost, with a live
  ETA, instead of compressed bytes.

## Building

Requirements: JDK 17 and the Android SDK (compileSdk 35).

```sh
./gradlew :engine:test :app:assembleRelease
```

The engine CLI clones an APK from the desktop (used by CI end-to-end tests):

```sh
./gradlew :engine:installDist
engine/build/install/engine/bin/engine <outDir> <newPackage> <label|-> [--icon png] [--key file.mvk] <base.apk> [split.apk ...]
```

CI (`.github/workflows/build.yml`) runs the engine tests, builds the app, clones v2rayNG and
Multiverse itself with the engine, verifies signatures with `apksigner`, installs and
launches the clones on emulators (API 21 and 34), and only then publishes a GitHub release
with `multiverse.apk`. The version is `1.0.<CI run number>` with the run number as
`versionCode`, so every release installs over the previous one.

## Limitations

- Copies start with fresh data; the original app's data/OBB is not copied.
- Apps that verify their own signature or package at runtime (banking apps, some
  Firebase/Google-services setups, native/JNI package checks) may not work as copies.
- Android allows one active VPN at a time; copies of a VPN app each keep their own configs,
  but only one can be connected in VPN mode.
