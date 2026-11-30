# Add over-the-air (OTA) updates to this Android app — no Expo, no API keys

**Instructions for Claude:** implement everything below in this repository. It is the
same update system used in the "My To do" app (MySoftwares1996/To-do).

## How it works
- **Server:** GitHub Releases of this (public) repository. No Expo, Firebase or API key.
- **Publishing:** GitHub Actions builds a **signed APK on every push** to the default branch
  and publishes it as release `v1.0.<versionCode>` with the APK attached.
- **In the app:**
  1. Checks `https://api.github.com/repos/<owner>/<repo>/releases/latest` when the app opens
     (at most every 6 hours) and from a "Check for updates" button.
  2. If the release number is higher than `BuildConfig.VERSION_CODE`, shows "Update available"
     with the release notes.
  3. Downloads the APK with a progress bar and verifies its SHA-256 (GitHub's `digest`).
  4. Checks that it is signed with the same key, then opens Android's installer through a
     FileProvider. The user allows "Install unknown apps" once.
- **Version number** = number of git commits + OFFSET. It always grows. The workflow sets the
  `VERSION_CODE` environment variable and Gradle reads it.

## Requirements
- Native Android app (Kotlin, Gradle, AndroidX/AppCompat, Material Components).
  If the project is Expo/React Native, stop and tell the user; this guide does not apply.
- The GitHub repository must be **public**, so the app can read releases without a token.
- minSdk 26 or higher is assumed (Android 8+).

---

## Step 1 — Ask the user for, or check, these values
- `PACKAGE`: the app's Kotlin package / `applicationId` (read it from `app/build.gradle(.kts)`).
- `REPO`: `owner/repo` on GitHub (read it from `git remote -v`).
- `APP_NAME`: shown in dialogs and in the release title.
- `OFFSET`: if the app is already installed on phones, the first CI `versionCode` must be
  **higher** than the installed one. Use OFFSET = (current versionCode + 1), or 0 for a new app.

Replace `PACKAGE`, `REPO`, `APP_NAME` and `OFFSET` everywhere below.

## Step 2 — Signing key (same key for every build, or updates cannot install)
Tell the user to run this once on their computer and keep `release.keystore` safe (losing it
means every phone must uninstall and reinstall once):

```
keytool -genkeypair -v -keystore release.keystore -alias app -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 release.keystore      # (macOS: base64 -i release.keystore)
```

Then, in the repository on GitHub: **Settings → Secrets and variables → Actions → New repository secret**:

| Secret | Value |
|---|---|
| `SIGNING_KEYSTORE_B64` | output of the base64 command |
| `SIGNING_STORE_PASSWORD` | keystore password |
| `SIGNING_KEY_ALIAS` | `app` (the alias used above) |
| `SIGNING_KEY_PASSWORD` | key password |

> **Important:** if the app is already installed on phones and was signed with another key
> (e.g. a debug key), the first update with the new key needs one manual reinstall.
> After that, every update installs over the old version and keeps the app's data.

## Step 3 — `app/build.gradle.kts`
Add to `android { defaultConfig { … } }` (replace the existing versionCode/versionName lines):

```kotlin
        // CI sets VERSION_CODE (commit count + offset); the updater compares it with the latest release.
        val buildNumber = System.getenv("VERSION_CODE")?.toIntOrNull() ?: 1
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
        // Repository the updater checks; CI passes the repository that built the app.
        val repo = System.getenv("GITHUB_REPOSITORY") ?: "REPO"
        buildConfigField("String", "UPDATE_REPO", "\"$repo\"")
```

Inside `android { … }` add or merge:

```kotlin
    // Release signing from GitHub Secrets (written to a temp file by CI).
    val releaseStore = System.getenv("SIGNING_STORE_FILE")
    signingConfigs {
        create("release") {
            if (releaseStore != null) {
                storeFile = file(releaseStore)
                storePassword = System.getenv("SIGNING_STORE_PASSWORD")
                keyAlias = System.getenv("SIGNING_KEY_ALIAS")
                keyPassword = System.getenv("SIGNING_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            signingConfig = if (releaseStore != null) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }
    buildFeatures { buildConfig = true }
```

Dependencies needed (add if missing):
```kotlin
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
```

## Step 4 — `.github/workflows/build.yml`
If there is no Gradle wrapper in the repo, keep the `gradle-version` line. If there is a
wrapper (`gradlew`), you may use `./gradlew` instead of `gradle`.

```yaml
name: Build APK

on:
  push:
  workflow_dispatch:

permissions:
  contents: write # needed to publish the release used for over-the-air updates

jobs:
  build:
    runs-on: ubuntu-latest
    steps:
      - uses: actions/checkout@v4
        with:
          fetch-depth: 0 # full history: the version number is the commit count
      - name: Version number
        run: echo "VERSION_CODE=$(( $(git rev-list --count HEAD) + OFFSET ))" >> "$GITHUB_ENV"
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: 17
      - uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: "8.14.3"
      - name: Prepare signing key
        env:
          KEYSTORE_B64: ${{ secrets.SIGNING_KEYSTORE_B64 }}
        run: |
          if [ -n "$KEYSTORE_B64" ]; then
            echo "$KEYSTORE_B64" | base64 -d > "$RUNNER_TEMP/release.keystore"
            echo "SIGNING_STORE_FILE=$RUNNER_TEMP/release.keystore" >> "$GITHUB_ENV"
          else
            echo "::warning::SIGNING_KEYSTORE_B64 secret not set - signing with the debug key"
          fi
      - name: Build APK
        env:
          SIGNING_STORE_PASSWORD: ${{ secrets.SIGNING_STORE_PASSWORD }}
          SIGNING_KEY_ALIAS: ${{ secrets.SIGNING_KEY_ALIAS }}
          SIGNING_KEY_PASSWORD: ${{ secrets.SIGNING_KEY_PASSWORD }}
        run: gradle --no-daemon assembleRelease
      - name: Rename APK
        run: cp app/build/outputs/apk/release/app-release.apk App.apk
      - name: Remove signing key
        if: always()
        run: rm -f "$RUNNER_TEMP/release.keystore"
      - uses: actions/upload-artifact@v4
        with:
          name: apk
          path: App.apk
      # Every build of the default branch becomes a release; the app installs the latest one.
      - name: Publish release (OTA update)
        if: github.event_name != 'pull_request' && github.ref_name == github.event.repository.default_branch
        uses: softprops/action-gh-release@v2
        with:
          tag_name: v1.0.${{ env.VERSION_CODE }}
          name: APP_NAME 1.0.${{ env.VERSION_CODE }}
          target_commitish: ${{ github.sha }}
          body: ${{ github.event.head_commit.message }}
          files: App.apk
          make_latest: "true"
```

## Step 5 — `AndroidManifest.xml`
Inside `<manifest>`:
```xml
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.REQUEST_INSTALL_PACKAGES" />
```
Inside `<application>`:
```xml
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
```
(If the app already has a FileProvider with this authority, just add the `cache-path` below to
its existing paths file instead.)

`app/src/main/res/xml/file_paths.xml`:
```xml
<?xml version="1.0" encoding="utf-8"?>
<paths>
    <cache-path name="updates" path="updates/" />
</paths>
```

## Step 6 — `Updater.kt` (network, download, checks, install)
Put it in the app's main package (`app/src/main/java/<PACKAGE path>/Updater.kt`):

```kotlin
package PACKAGE

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Over-the-air updates from this app's GitHub Releases.
 * CI publishes every build as release v1.0.<versionCode> with an .apk attached, signed with the
 * same key, so the update installs over the old version and keeps the app's data.
 */
object Updater {
    private val LATEST = "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest"
    val RELEASES_PAGE = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/latest"
    private const val PREFS = "updater"
    private const val KEY_LAST_CHECK = "last_check"
    private const val AUTO_CHECK_INTERVAL = 6 * 60 * 60 * 1000L // 6 hours

    data class Release(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val notes: String,
        val sha256: String?,
    )

    val currentVersionCode: Int get() = BuildConfig.VERSION_CODE
    val currentVersionName: String get() = BuildConfig.VERSION_NAME

    /** True if an automatic check is due (at most every 6 hours). Records the check time. */
    fun autoCheckDue(context: Context): Boolean {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong(KEY_LAST_CHECK, 0) < AUTO_CHECK_INTERVAL) return false
        p.edit().putLong(KEY_LAST_CHECK, now).apply()
        return true
    }

    /** Blocking network call – run off the main thread. Returns the latest release, or null. */
    fun fetchLatest(): Release? {
        val conn = (URL(LATEST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Android-App-Updater")
        }
        try {
            if (conn.responseCode != 200) return null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name")                      // e.g. "v1.0.87"
            val code = Regex("(\\d+)$").find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: return null
            val assets = json.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name").endsWith(".apk")) {
                    return Release(
                        versionCode = code,
                        versionName = tag.removePrefix("v"),
                        apkUrl = a.getString("browser_download_url"),
                        notes = json.optString("body").lines()
                            .filterNot { it.startsWith("Co-Authored-By:") || it.startsWith("Claude-Session:") }
                            .joinToString("\n").trim(),
                        sha256 = a.optString("digest").takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:"),
                    )
                }
            }
            return null
        } finally {
            conn.disconnect()
        }
    }

    /** Blocking download with progress (0–100). Verifies the SHA-256 checksum when GitHub provides one. */
    fun download(context: Context, release: Release, progress: (Int) -> Unit): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "update-${release.versionName}.apk")
        val digest = MessageDigest.getInstance("SHA-256")

        var url = URL(release.apkUrl)
        var conn: HttpURLConnection
        var redirects = 0
        while (true) { // follow GitHub's redirect to its download server
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Android-App-Updater")
            }
            val rc = conn.responseCode
            if (rc in 300..399 && redirects < 5) {
                url = URL(url, conn.getHeaderField("Location")); conn.disconnect(); redirects++; continue
            }
            if (rc != 200) throw IllegalStateException("Download failed (HTTP $rc)")
            break
        }
        try {
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        done += n
                        if (total > 0) progress((done * 100 / total).toInt())
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
        release.sha256?.let { expected ->
            val actual = digest.digest().joinToString("") { "%02x".format(it) }
            if (!actual.equals(expected, ignoreCase = true)) {
                out.delete()
                throw IllegalStateException("Downloaded file is corrupted. Please try again.")
            }
        }
        return out
    }

    /** True if the downloaded APK is signed with the same key as this app (or if that cannot be checked). */
    @Suppress("DEPRECATION")
    fun sameSigner(context: Context, apk: File): Boolean = try {
        val pm = context.packageManager
        fun certs(info: android.content.pm.PackageInfo?): Set<String>? {
            if (info == null) return null
            val sigs = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners else info.signatures
            return sigs?.map { it.toCharsString() }?.toSet()
        }
        val flag = if (Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                   else android.content.pm.PackageManager.GET_SIGNATURES
        val mine = certs(pm.getPackageInfo(context.packageName, flag))
        val theirs = certs(pm.getPackageArchiveInfo(apk.path, flag))
        mine == null || theirs == null || mine == theirs
    } catch (_: Exception) { true }

    /** Opens the system installer. Returns false if the user first has to allow installs from this app. */
    fun install(activity: Activity, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
            )
            return false
        }
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
        activity.startActivity(
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        return true
    }
}
```

## Step 7 — `UpdateUi.kt` (dialogs: check → ask → download → install)

```kotlin
package PACKAGE

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.util.concurrent.Executors

/** Over-the-air update flow for an activity: check, ask, download with progress, verify, install. */
class UpdateUi(private val a: AppCompatActivity) {
    private val io = Executors.newSingleThreadExecutor()
    /** Downloaded update waiting for the user to allow "Install unknown apps". */
    private var pendingApk: File? = null

    /** Call from the main activity's onResume(). */
    fun onResume() {
        pendingApk?.let {
            if (Build.VERSION.SDK_INT < 26 || a.packageManager.canRequestPackageInstalls()) {
                pendingApk = null
                Updater.install(a, it)
            }
        }
        if (Updater.autoCheckDue(a)) checkForUpdate(manual = false)
    }

    private fun toast(msg: String) = Toast.makeText(a, msg, Toast.LENGTH_LONG).show()

    /** manual = true from a "Check for updates" button (shows "latest version" / errors). */
    fun checkForUpdate(manual: Boolean) {
        if (manual) toast("Checking for updates…")
        io.execute {
            val rel = runCatching { Updater.fetchLatest() }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing || a.isDestroyed) return@runOnUiThread
                when {
                    rel == null -> if (manual) toast("Could not check for updates. Please check your internet connection.")
                    rel.versionCode > Updater.currentVersionCode -> showUpdateDialog(rel)
                    manual -> toast("You have the latest version (${Updater.currentVersionName}).")
                }
            }
        }
    }

    private fun showUpdateDialog(rel: Updater.Release) {
        val notes = rel.notes.trim().take(600)
        AlertDialog.Builder(a)
            .setTitle("Update available")
            .setMessage(
                "Version ${rel.versionName} is ready (you have ${Updater.currentVersionName}).\nYour data is kept." +
                    if (notes.isNotEmpty()) "\n\nWhat's new:\n$notes" else ""
            )
            .setPositiveButton("Update now") { _, _ -> downloadAndInstall(rel) }
            .setNegativeButton("Later", null)
            .show()
    }

    /** The new APK has a different signing key: Android cannot install it over this version. */
    private fun showReinstallHelp() {
        AlertDialog.Builder(a)
            .setTitle("One-time reinstall needed")
            .setMessage(
                "This update is signed with a different key, so Android can't install it over this version.\n\n" +
                    "1. Back up your data if the app has a backup option\n" +
                    "2. Uninstall the app\n" +
                    "3. Install the new version from the releases page\n\n" +
                    "After this, updates install normally again."
            )
            .setPositiveButton("Releases page") { _, _ ->
                runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.RELEASES_PAGE))) }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstall(rel: Updater.Release) {
        val bar = LinearProgressIndicator(a).apply {
            max = 100
            isIndeterminate = false
            val pad = (24 * a.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        val dialog = AlertDialog.Builder(a)
            .setTitle("Downloading update…")
            .setView(bar)
            .setCancelable(false)
            .show()
        io.execute {
            val result = runCatching {
                Updater.download(a, rel) { p -> a.runOnUiThread { bar.setProgressCompat(p, true) } }
            }
            a.runOnUiThread {
                if (!a.isDestroyed) dialog.dismiss()
                result.onSuccess { apk ->
                    if (!Updater.sameSigner(a, apk)) { showReinstallHelp(); return@onSuccess }
                    if (!Updater.install(a, apk)) {
                        pendingApk = apk
                        toast("Allow 'Install unknown apps' for this app, then press Back to continue.")
                    }
                }.onFailure { toast("Update failed: ${it.message}") }
            }
        }
    }
}
```

## Step 8 — Wire it into the main activity
In the app's main activity (it must be an `AppCompatActivity` and use a Material/AppCompat theme):

```kotlin
    private val updates by lazy { UpdateUi(this) }

    override fun onResume() {
        super.onResume()
        updates.onResume()          // installs a pending update; auto-checks at most every 6 hours
    }
```

Add a **"Check for updates"** button or row in the app's settings screen that calls:
```kotlin
    updates.checkForUpdate(manual = true)
```
It is also useful to show the installed version next to it: `Updater.currentVersionName`.

## Step 9 — Optional: restart background work after an update
Android clears alarms/scheduled jobs when an app is updated. If the app uses AlarmManager or
similar, register a receiver for `android.intent.action.MY_PACKAGE_REPLACED` (and
`BOOT_COMPLETED`) that re-schedules them.

## Step 10 — Verify
1. Commit and push to the default branch.
2. In GitHub → Actions, the "Build APK" run must succeed.
3. In GitHub → Releases there is a new `v1.0.N` release with `App.apk`.
4. Install that APK on the phone once (from the release page).
5. Push any small change → a new release appears → open the app → "Update available" →
   Update now → Android's installer → the app updates and keeps its data.

## Notes for the user
- First install: download the APK from the GitHub release page; after that, updates come in the app.
- Android always shows its own install screen (no silent installs outside the Play Store).
- Never delete the keystore or change the 4 secrets, or phones need a one-time reinstall.
- If the repository is made private, the app can no longer read the releases.
