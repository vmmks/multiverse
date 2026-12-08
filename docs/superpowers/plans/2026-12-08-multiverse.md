# Multiverse Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Android app that clones installed apps into real, separately installed copies (up to 10 per app) with editable package, label, icon and a round numeric badge, plus update, APK export and key backup.

**Architecture:** A pure-Kotlin `:engine` module rewrites APKs (binary manifest, resources.arsc, binary XML, dex strings), writes an aligned zip and signs it (v1 + v2) with its own code; it runs on the JVM (tests, CLI, CI end-to-end) and on Android. The `:app` module (Compose, RTL Persian) lists apps, renders icons, stores clone records as JSON, installs via `PackageInstaller` sessions and checks for updates with WorkManager.

**Tech Stack:** Kotlin 2.0.21, AGP 8.7.3, Gradle 8.14.3, Jetpack Compose (BOM 2024.12.01) + Material 3, WorkManager 2.10, dexlib2 2.5.2 (dex rewriting only), JUnit 4. CI: GitHub Actions with Android SDK build-tools (`apksigner`, `aapt2`) and an emulator.

**Spec:** `docs/superpowers/specs/2026-12-08-multiverse-design.md`

## Global Constraints

- minSdk 21, targetSdk 35; nothing in `:engine` or `:app` may use Java APIs missing on API 21 (no `java.util.Base64`, no `java.nio.file`, no `InputStream.readAllBytes`).
- Max 10 clones per source app.
- Clone signing key generated on device, exportable, backup is password-encrypted (PBKDF2WithHmacSHA1 + AES/GCM).
- STORED entries 4-byte aligned, STORED `.so` 16384-aligned; `resources.arsc` always STORED.
- Launcher label "Multiverse"; UI in Persian (RTL) and English (LTR), switchable in settings, default = device language (fa → Persian, anything else → English); dark theme default, launcher icon = design A (three offset rounded cards, `#26215C` / `#534AB7` / `#7F77DD` / `#CECBF6`).
- Badge: circle with the number centered, top-left of the clone icon, numbers 1–99.

## Builder calls (deviations from spec, recorded)

- Signing schemes v1 + v2 (v3 omitted: only needed for key rotation). v1 skipped when the source minSdk ≥ 24.
- Clone records stored as a JSON file instead of Room (no annotation processing, fewer moving parts).
- APK export uses the system "save file" dialog, so the user picks the file name and folder (replaces a fixed Downloads/Multiverse folder).

## Review Focus

1. Split APKs from Google Play: every split must be renamed, signed with the same key and installed in one session.
2. New package that starts with the old one (`com.x.y.mv1`): strings must not be renamed twice.
3. Class names that start with the package (`com.x.y.ui.Main`) must never be renamed, in manifest, XML or dex.
4. Adaptive (XML) launcher icons must be replaced by the PNG, in base and density splits.
5. Strings shared by several attributes (deduplicated pool) must not cause unrelated attributes to change.

---

### Task 1: Binary resource primitives (`:engine`)
**Files:** `engine/src/main/kotlin/mv/engine/res/{Bytes.kt,StringPool.kt}`, test `StringPoolTest.kt`
**Produces:** `class StringPool { val strings: MutableList<String>; fun add(s): Int; fun toByteArray(): ByteArray; companion fun parse(buf: ByteArray, offset: Int): StringPool }` — keeps raw bytes of unchanged strings, supports UTF-8/UTF-16 and styles, clears SORTED flag.
- [ ] Test: round-trip UTF-8 and UTF-16 pools byte-exact when unchanged; changed + appended strings re-read correctly; styles preserved.
- [ ] Implement, run, commit.

### Task 2: Binary XML + manifest patcher
**Files:** `res/AxmlDocument.kt`, `ManifestPatcher.kt`, `PackageRule.kt`, tests.
**Produces:** `PackageRule(old, new, classNames).map(s): String?`; `ManifestPatcher.patch(bytes, rule, label?, isBase): ManifestResult(bytes, oldPackage, iconIds: Set<Int>, minSdk: Int)`.
- [ ] Tests (on a synthetic manifest built by a test AXML writer): package renamed; `.Main` → absolute class name kept; authorities `a;b` mapped with `.newpkg` suffix for non-prefixed; permission renamed; sharedUserId removed; label set on application and LAUNCHER activity; new package `old.mv1` not doubled; meta-data names untouched.
- [ ] Implement, run, commit.

### Task 3: resources.arsc patcher
**Files:** `res/ArscTable.kt`, `ArscPatcher.kt`, tests.
**Produces:** `ArscPatcher.patch(bytes, rule, oldPkg, newPkg, iconIds): ArscResult(bytes, iconPaths: List<String>)` — renames package chunk, applies rule to global pool, rewrites icon file paths (following references, normal/sparse/offset16/compact entries) to `res/mv/icN.png`.
- [ ] Tests with a synthetic table; implement; commit.

### Task 4: Dex scan + dexlib2 string patch
**Files:** `dex/DexScanner.kt`, `dex/Dexlib2StringPatcher.kt`, test `DexScannerTest.kt`.
**Produces:** `DexScanner.strings(dex)`, `DexScanner.classNames(dex)`; `interface DexStringPatcher { fun patch(dex: ByteArray, map: Map<String,String>): ByteArray }`.
- [ ] Test scanner on a hand-built minimal dex; CI compiles the dexlib2 patcher and the e2e job exercises it.

### Task 5: Zip + signing
**Files:** `zip/ZipReader.kt`, `zip/ZipWriter.kt`, `sign/{Der.kt,CertBuilder.kt,V1Signer.kt,V2Signer.kt,KeyBackup.kt,Base64.kt}`, tests.
- [ ] Tests: raw copy of deflated entries; alignment of STORED entries (4 / 16384); `jarsigner -verify` passes on v1 output; generated certificate parses with `CertificateFactory`; key backup round-trip and wrong password fails. v2 verified by `apksigner` in CI.

### Task 6: CloneEngine + CLI
**Files:** `CloneEngine.kt`, `cli/Main.kt`.
**Produces:** `CloneEngine(dexPatcher).clone(CloneRequest(inputApks, newPackage, label, iconPng, outDir), SigningKey, progress): CloneResult(outputApks, oldPackage, versionCode)`.
- [ ] CI e2e: clone latest v2rayNG universal APK → `apksigner verify --min-sdk-version 21`, `aapt2 dump badging` shows new package/label; emulator installs original + clone side by side and launches the clone.

### Task 7: App
**Files:** `app/...` — `MultiverseApp`, `MainActivity`, `ui/{Theme,HomeScreen,PickerScreen,EditorScreen,SettingsScreen}.kt`, `data/{CloneRecord,CloneStore}.kt`, `core/{IconFactory,KeyManager,Installer,InstallReceiver,CloneRunner,UpdateWorker}.kt`, launcher icon drawables.
- [ ] Home cards with clone icons/badges and update chip; picker with search; editor with live preview, package validation, color palette, badge; long-press menu (open, edit/rebuild, export, delete); settings (key backup/restore, theme, system apps, help with VPN note); update notification worker.
- [ ] CI builds signed release APK and publishes a GitHub release.
