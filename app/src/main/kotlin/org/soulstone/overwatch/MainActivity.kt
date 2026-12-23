package org.soulstone.overwatch

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.soulstone.overwatch.data.cache.LocationTraces
import org.soulstone.overwatch.data.settings.IgnoreList
import org.soulstone.overwatch.data.settings.Settings
import org.soulstone.overwatch.fusion.DetectionEvent
import org.soulstone.overwatch.fusion.DetectionSource
import org.soulstone.overwatch.service.DetectionService
import org.soulstone.overwatch.ui.FindScreen
import org.soulstone.overwatch.ui.MainScreen
import org.soulstone.overwatch.ui.SettingsScreen
import org.soulstone.overwatch.ui.theme.OverwatchTheme
import org.soulstone.overwatch.ui.theme.isDarkTheme

class MainActivity : ComponentActivity() {

    private val requiredPermissions: Array<String>
        get() = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                add(Manifest.permission.BLUETOOTH)
                add(Manifest.permission.BLUETOOTH_ADMIN)
            }
            // Location is needed pre-S for BLE, pre-T for WiFi scan results,
            // and for Phase 3 DeFlock proximity.
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()

    /**
     * What to ask for: the required set, plus approximate location. Android 12
     * wants the two location permissions asked for together (its documentation
     * says a request for precise alone is ignored), and holding approximate is
     * what lets a later request be the "change to precise?" dialog.
     *
     * Approximate is not in [requiredPermissions]: granting it is what happens
     * when someone picks "Approximate", and that is not enough to scan with.
     */
    private val requestedPermissions: Array<String>
        get() = requiredPermissions + Manifest.permission.ACCESS_COARSE_LOCATION

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        // Read what is held, not what the dialog reported: the result also
        // carries the approximate permission, which nothing here depends on.
        val allGranted = checkAllPermissions()
        val approximateNow = hasApproximateOnly()
        // Approximate before this request and still approximate after it: the
        // upgrade was offered and turned down, or Android no longer offers it.
        val upgradeRefused = approximateOnly.value && approximateNow
        permissionsGranted.value = allGranted
        approximateOnly.value = approximateNow
        // "Approximate" chosen just now is not a refusal for good: the next
        // request is Android's "change to precise?" dialog. The rationale check
        // cannot be asked about it, since it answers false for precise location
        // after that choice, the same as after "don't ask again".
        val canStillAsk = anyMissingCanStillAsk() || approximateNow
        // "Cannot ask" is also what Android answers for a permission that was
        // never refused: a dialog closed by a tap beside it (Android 11 and
        // later) is not a refusal. Read alone, that sent a first-time user who
        // had dismissed the dialog to app settings for good. A refusal that is
        // final shows one of two ways: Android was willing to explain before
        // this request and is not now (the second "Don't allow"), or the
        // request came straight back with no dialog shown.
        val noDialog = SystemClock.elapsedRealtime() - askedAtMs < NO_DIALOG_MS
        val refusedForGood = !canStillAsk && (couldAskBefore || noDialog)
        permanentlyDenied.value = !allGranted && (upgradeRefused || refusedForGood)
        if (allGranted) {
            // First-run path: user just granted everything, kick off scanning
            // immediately so they don't have to tap START a second time.
            DetectionService.start(this)
        }
    }

    /** When the permission request went out, and whether Android would then
     *  explain any missing permission (true once it has been refused once). */
    private var askedAtMs = 0L
    private var couldAskBefore = false

    private fun askForPermissions() {
        askedAtMs = SystemClock.elapsedRealtime()
        couldAskBefore = requiredPermissions.any {
            !has(it) && ActivityCompat.shouldShowRequestPermissionRationale(this, it)
        }
        permissionLauncher.launch(requestedPermissions)
    }

    private val permissionsGranted = mutableStateOf(false)
    /** True when at least one required permission is denied AND the system says
     *  we can no longer prompt for it (user picked "don't ask again"). The UI
     *  swaps the START button's call-to-action for an "Open app settings" link. */
    private val permanentlyDenied = mutableStateOf(false)
    /** True when location was granted as "Approximate". The scan needs precise:
     *  Android hands over no WiFi results without it, and a camera's distance
     *  means little from a position good to a few kilometres. */
    private val approximateOnly = mutableStateOf(false)
    /** Whether "display over other apps" is granted. Re-read on every resume,
     *  because the only way to grant it is to leave for a system page. */
    private val overlayAllowed = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // osmdroid requires a User-Agent and a writable cache before any
        // MapView is constructed, otherwise OSM may rate-limit/IP-ban us.
        // Set it here once per process — Configuration is a singleton. Shared
        // with LocationTraces so a tile purge always targets this same cache.
        LocationTraces.configureOsmdroid(this)
        permissionsGranted.value = checkAllPermissions()
        permanentlyDenied.value = false  // reset on activity create
        approximateOnly.value = hasApproximateOnly()
        overlayAllowed.value = AndroidSettings.canDrawOverlays(this)
        val settings = Settings.get(this)
        val ignoreList = IgnoreList.get(this)

        // Android 15 (API 35) draws apps edge-to-edge whether or not they ask,
        // for anything targeting 35 — the old statusBarColor/navigationBarColor
        // theme attributes became no-ops at the same time. Opting in explicitly
        // makes the behaviour identical on older releases instead of the layout
        // shifting underneath the user on an upgrade; every screen then pads
        // itself with WindowInsets.safeDrawing, which covers the system bars
        // *and* a camera cutout.
        //
        // The bars' icons follow the theme the app shows, not the system's:
        // the app defaults to dark whatever the system says, and a bare
        // enableEdgeToEdge() gave a phone in light mode dark status-bar icons
        // on the dark background. androidx re-runs this first call's check on
        // every configuration change, so the check reads the setting each time
        // instead of capturing it; a change of setting re-runs it below.
        val appIsDark = { res: Resources ->
            val systemDark = (res.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES
            isDarkTheme(settings.themeMode.value, systemDark)
        }
        val statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT, appIsDark)
        val navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM, appIsDark)
        enableEdgeToEdge(statusBarStyle, navigationBarStyle)

        setContent {
            val themeMode by settings.themeMode.collectAsState()
            DisposableEffect(themeMode) {
                enableEdgeToEdge(statusBarStyle, navigationBarStyle)
                onDispose { }
            }
            OverwatchTheme(mode = themeMode) {
                var screen by rememberSaveable { mutableStateOf(Screen.MAIN) }
                var finding by remember { mutableStateOf<DetectionEvent?>(null) }
                // Keeps the main screen as it was left, the sheet open and scrolled:
                // whoever comes back from the Find screen came from a row in it.
                val screens = rememberSaveableStateHolder()

                when (screen) {
                    Screen.MAIN -> screens.SaveableStateProvider(Screen.MAIN.name) {
                        val running by DetectionService.running.collectAsState()
                        val events by DetectionService.store.events.collectAsState()
                        val threat by DetectionService.store.threatLevel.collectAsState()
                        val mapPoints by DetectionService.mapPoints.collectAsState()
                        val userLocation by DetectionService.location.collectAsState()
                        val locating by DetectionService.locating.collectAsState()
                        val coverage by DetectionService.coverage.collectAsState()
                        // The main sources as this scan was started with; the
                        // others follow their switches at once.
                        val asked by DetectionService.asked.collectAsState()
                        val micOn by settings.micEnabled.collectAsState()
                        val hackerOn by settings.hackerEnabled.collectAsState()
                        val trackerOn by settings.trackerEnabled.collectAsState()
                        // The map shows exactly the radius the sources use —
                        // one setting, so the circle and the detection area can
                        // no longer disagree.
                        val detectionRadius by settings.detectionRadiusM.collectAsState()
                        val ignoreRules by ignoreList.rules.collectAsState()
                        val granted by permissionsGranted
                        val denied by permanentlyDenied
                        val approximate by approximateOnly

                        val startError by DetectionService.startError.collectAsState()

                        val message = when {
                            running -> null
                            // Why the last START started nothing, if it did not.
                            granted -> startError
                            denied && approximate ->
                                "Location is set to approximate — open app settings and turn on precise location"
                            denied -> "Permissions permanently denied — open app settings to grant"
                            approximate -> "OVERWATCH needs precise location — tap START and choose Precise"
                            // Notifications are asked for from Android 13.
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                                "Tap START to grant Bluetooth, WiFi, location and notification permissions"
                            else -> "Tap START to grant Bluetooth, WiFi + location permissions"
                        }

                        MainScreen(
                            running = running,
                            threat = threat,
                            events = events,
                            mapPoints = mapPoints,
                            userLocation = userLocation,
                            locating = locating,
                            coverage = coverage,
                            switchedOn = asked + buildSet {
                                if (micOn) add(DetectionSource.MIC)
                                if (hackerOn) add(DetectionSource.HACKER)
                                if (trackerOn) add(DetectionSource.TRACKER)
                            },
                            detectionRadiusM = detectionRadius,
                            onRadiusChange = { settings.setDetectionRadiusM(it) },
                            ignoredCount = ignoreRules.size,
                            onIgnore = { rule ->
                                ignoreList.add(rule)
                                // The device is on screen now; take it off and
                                // let the tier settle without it.
                                DetectionService.store.dropIgnored()
                            },
                            canStart = true,
                            permissionMessage = message,
                            showOpenAppSettings = denied && !granted,
                            onOpenAppSettings = { openAppSettings() },
                            onStartStop = {
                                if (running) {
                                    DetectionService.stop(this)
                                } else {
                                    if (granted) {
                                        DetectionService.start(this)
                                    } else if (denied) {
                                        openAppSettings()
                                    } else {
                                        askForPermissions()
                                    }
                                }
                            },
                            onOpenSettings = { screen = Screen.SETTINGS },
                            onFind = { finding = it; screen = Screen.FIND }
                        )
                    }
                    Screen.FIND -> {
                        val running by DetectionService.running.collectAsState()
                        val ticking by settings.findTicks.collectAsState()
                        val target = finding
                        if (target == null || !running) {
                            // The scan was stopped, or the activity made again
                            // (a change of theme does that): nothing to follow.
                            LaunchedEffect(Unit) { screen = Screen.MAIN }
                        } else {
                            BackHandler { screen = Screen.MAIN }
                            FindScreen(
                                activity = this@MainActivity,
                                first = target,
                                ticking = ticking,
                                onTickingChange = { settings.setFindTicks(it) },
                                onBack = { screen = Screen.MAIN }
                            )
                        }
                    }
                    Screen.SETTINGS -> {
                        // Route system back into MAIN instead of letting the
                        // activity finish — the screen enum is internal to
                        // Compose and the OS doesn't know about it.
                        BackHandler { screen = Screen.MAIN }
                        val running by DetectionService.running.collectAsState()
                        val ignoreRules by ignoreList.rules.collectAsState()
                        SettingsScreen(
                            settings = settings,
                            ignoreRules = ignoreRules,
                            onUnignore = { ignoreList.remove(it) },
                            overlayAllowed = overlayAllowed.value,
                            isRunning = running,
                            onRestart = {
                                DetectionService.stop(this)
                                DetectionService.start(this)
                            },
                            onBack = { screen = Screen.MAIN }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // User may have granted permissions in app settings while we were paused.
        val nowGranted = checkAllPermissions()
        permissionsGranted.value = nowGranted
        approximateOnly.value = hasApproximateOnly()
        if (nowGranted) permanentlyDenied.value = false
        // Likewise "display over other apps": the bubble's switch sends the user
        // to that system page, and nothing else tells the service they are back.
        overlayAllowed.value = AndroidSettings.canDrawOverlays(this)
        DetectionService.recheckOverlay()
    }

    private fun has(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    /** Location granted, but only as "Approximate". */
    private fun hasApproximateOnly(): Boolean =
        has(Manifest.permission.ACCESS_COARSE_LOCATION) && !has(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun checkAllPermissions(): Boolean =
        requiredPermissions.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }

    /** True if at least one missing permission is still askable via the system
     *  prompt. False means everything missing was denied with "don't ask again". */
    private fun anyMissingCanStillAsk(): Boolean {
        val missing = requiredPermissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) return true
        return missing.any { ActivityCompat.shouldShowRequestPermissionRationale(this, it) }
    }

    private fun openAppSettings() {
        val intent = Intent(
            AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null)
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        startActivity(intent)
    }

    private enum class Screen { MAIN, SETTINGS, FIND }

    private companion object {
        /** A permission request answered faster than this showed no dialog. */
        const val NO_DIALOG_MS = 400L
        // androidx's own navigation-bar scrims, which only Android 8–9 draw
        // (EdgeToEdge.DefaultLightScrim / DefaultDarkScrim aren't public).
        val LIGHT_SCRIM = Color.argb(0xe6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1b, 0x1b, 0x1b)
    }
}
