package com.easytier.android.util

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackgroundPermissionTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        Shadows.shadowOf(pm).setIgnoringBatteryOptimizations(context.packageName, false)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        Shadows.shadowOf(nm).setNotificationsEnabled(true)
        Shadows.shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun registerResolvableIntent(action: String) {
        val intent = Intent(action, "package:${context.packageName}".toUri())
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.StubActivity"
                    }
            }
        Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }

    private fun registerResolvableNotificationSettingsIntent() {
        val intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = "com.android.settings"
                        name = "com.android.settings.NotificationSettingsActivity"
                    }
            }
        Shadows.shadowOf(context.packageManager).addResolveInfoForIntent(intent, resolveInfo)
    }

    @Test
    fun `hasCustomBatteryPolicy matches Xiaomi Redmi POCO and BlackShark case-insensitively`() {
        assertTrue(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "Xiaomi", brand = "Xiaomi"))
        assertTrue(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "Xiaomi", brand = "Redmi"))
        assertTrue(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "POCO", brand = "POCO"))
        assertTrue(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "BlackShark", brand = "blackshark"))
        assertFalse(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "Google", brand = "google"))
        assertFalse(BackgroundPermission.hasCustomBatteryPolicy(manufacturer = "Samsung", brand = "samsung"))
    }

    @Test
    fun `evaluateStatus maps all three battery exemption states`() {
        assertEquals(
            BatteryExemptionStatus.Whitelisted,
            BackgroundPermission.evaluateStatus(
                isIgnoringBatteryOptimizations = true,
                hasCustomBatteryPolicy = false,
            ),
        )
        assertEquals(
            BatteryExemptionStatus.Whitelisted,
            BackgroundPermission.evaluateStatus(
                isIgnoringBatteryOptimizations = true,
                hasCustomBatteryPolicy = true,
            ),
        )
        assertEquals(
            BatteryExemptionStatus.CustomRomManualVerify,
            BackgroundPermission.evaluateStatus(
                isIgnoringBatteryOptimizations = false,
                hasCustomBatteryPolicy = true,
            ),
        )
        assertEquals(
            BatteryExemptionStatus.NotWhitelisted,
            BackgroundPermission.evaluateStatus(
                isIgnoringBatteryOptimizations = false,
                hasCustomBatteryPolicy = false,
            ),
        )
    }

    @Test
    fun `batteryExemptionStatusAsync runs on injected dispatcher with applicationContext`() =
        runTest {
            val queryThreadName = AtomicReference<String?>(null)
            val appContextWrapper =
                object : ContextWrapper(context) {
                    override fun getSystemService(name: String): Any? {
                        if (name == Context.POWER_SERVICE) {
                            queryThreadName.set(Thread.currentThread().name)
                        }
                        return super.getSystemService(name)
                    }
                }
            val fakeActivityContext =
                object : ContextWrapper(context) {
                    override fun getApplicationContext(): Context = appContextWrapper

                    override fun getSystemService(name: String): Any? =
                        error("Activity context must not be queried on background dispatcher")
                }

            val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "battery-status-io") }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val status =
                try {
                    BackgroundPermission.batteryExemptionStatusAsync(
                        context = fakeActivityContext,
                        dispatcher = ioDispatcher,
                        manufacturer = "Xiaomi",
                        brand = "Redmi",
                    )
                } finally {
                    ioDispatcher.close()
                    ioExecutor.shutdownNow()
                }

            assertEquals(BatteryExemptionStatus.CustomRomManualVerify, status)
            assertTrue(queryThreadName.get().orEmpty().startsWith("battery-status-io"))
        }

    @Test
    fun `requestIgnoreIntent returns null when unresolvable and non-null when resolvable`() {
        assertNull(BackgroundPermission.requestIgnoreIntent(context))

        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        val intent = BackgroundPermission.requestIgnoreIntent(context)
        assertNotNull(intent)
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, intent?.action)
    }

    @Test
    fun `launchBatteryOptimizationSettings launches primary when resolvable`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<Intent>()

        val result =
            BackgroundPermission.launchBatteryOptimizationSettings(context) { intent ->
                launched += intent
            }

        assertEquals(SettingsLaunchResult.LaunchedPrimary, result)
        assertEquals(listOf(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS), launched.map { it.action })
    }

    @Test
    fun `launchBatteryOptimizationSettings falls back to App Info when primary is unresolvable`() {
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<Intent>()

        val result =
            BackgroundPermission.launchBatteryOptimizationSettings(context) { intent ->
                launched += intent
            }

        assertEquals(SettingsLaunchResult.LaunchedFallback, result)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched.map { it.action })
    }

    @Test
    fun `launchBatteryOptimizationSettings falls back to App Info when primary throws ActivityNotFoundException`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()

        val result =
            BackgroundPermission.launchBatteryOptimizationSettings(context) { intent ->
                launched += intent.action
                if (intent.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) {
                    throw ActivityNotFoundException("blocked by ROM")
                }
            }

        assertEquals(SettingsLaunchResult.LaunchedFallback, result)
        assertEquals(
            listOf(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            launched,
        )
    }

    @Test
    fun `launchBatteryOptimizationSettings returns Failed when neither intent resolves`() {
        val launched = mutableListOf<Intent>()

        val result =
            BackgroundPermission.launchBatteryOptimizationSettings(context) { intent ->
                launched += intent
            }

        assertEquals(SettingsLaunchResult.Failed, result)
        assertTrue(launched.isEmpty())
    }

    @Test
    fun `launchBatteryOptimizationSettings returns Failed when both primary and fallback throw`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)

        val result =
            BackgroundPermission.launchBatteryOptimizationSettings(context) {
                throw ActivityNotFoundException("all settings blocked")
            }

        assertEquals(SettingsLaunchResult.Failed, result)
    }

    @Test
    fun `launchBatterySettingsForStatus routes NotWhitelisted through Doze intent with fallback`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()

        val result =
            BackgroundPermission.launchBatterySettingsForStatus(
                context = context,
                status = BatteryExemptionStatus.NotWhitelisted,
            ) { intent ->
                launched += intent.action
            }

        assertEquals(SettingsLaunchResult.LaunchedPrimary, result)
        assertEquals(listOf(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS), launched)
    }

    @Test
    fun `launchBatterySettingsForStatus routes CustomRomManualVerify directly to App Info`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()

        val result =
            BackgroundPermission.launchBatterySettingsForStatus(
                context = context,
                status = BatteryExemptionStatus.CustomRomManualVerify,
            ) { intent ->
                launched += intent.action
            }

        assertEquals(SettingsLaunchResult.LaunchedPrimary, result)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched)
    }

    @Test
    fun `launchBatterySettingsForStatus routes Whitelisted directly to App Info`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()

        val result =
            BackgroundPermission.launchBatterySettingsForStatus(
                context = context,
                status = BatteryExemptionStatus.Whitelisted,
            ) { intent ->
                launched += intent.action
            }

        assertEquals(SettingsLaunchResult.LaunchedPrimary, result)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched)
    }

    @Test
    fun `launchBatterySettingsForStatus returns Failed when App Info cannot be launched`() {
        registerResolvableIntent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)

        assertEquals(
            SettingsLaunchResult.Failed,
            BackgroundPermission.launchBatterySettingsForStatus(
                context = context,
                status = BatteryExemptionStatus.CustomRomManualVerify,
            ) {},
        )
        assertEquals(
            SettingsLaunchResult.Failed,
            BackgroundPermission.launchBatterySettingsForStatus(
                context = context,
                status = BatteryExemptionStatus.Whitelisted,
            ) {},
        )
    }

    @Test
    fun `launchAppDetailsSettings checks resolution and catches launch exceptions`() {
        assertFalse(BackgroundPermission.launchAppDetailsSettings(context) {})

        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()
        assertTrue(
            BackgroundPermission.launchAppDetailsSettings(context) { intent ->
                launched += intent.action
            },
        )
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched)

        assertFalse(
            BackgroundPermission.launchAppDetailsSettings(context) {
                throw ActivityNotFoundException("blocked")
            },
        )
    }

    @Test
    fun `areNotificationsEnabled checks POST_NOTIFICATIONS and NotificationManagerCompat on Android 13+`() {
        val app = context as Application
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Denied runtime permission -> false even if NotificationManager is enabled
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(nm).setNotificationsEnabled(true)
        assertFalse(BackgroundPermission.areNotificationsEnabled(context, sdkInt = Build.VERSION_CODES.TIRAMISU))

        // Granted runtime permission + enabled NotificationManager -> true
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(BackgroundPermission.areNotificationsEnabled(context, sdkInt = Build.VERSION_CODES.TIRAMISU))

        // Granted runtime permission + disabled NotificationManager -> false
        Shadows.shadowOf(nm).setNotificationsEnabled(false)
        assertFalse(BackgroundPermission.areNotificationsEnabled(context, sdkInt = Build.VERSION_CODES.TIRAMISU))
    }

    @Test
    fun `areNotificationsEnabled relies on NotificationManagerCompat below Android 13`() {
        val app = context as Application
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        Shadows.shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        Shadows.shadowOf(nm).setNotificationsEnabled(true)
        assertTrue(BackgroundPermission.areNotificationsEnabled(context, sdkInt = Build.VERSION_CODES.S_V2))

        Shadows.shadowOf(nm).setNotificationsEnabled(false)
        assertFalse(BackgroundPermission.areNotificationsEnabled(context, sdkInt = Build.VERSION_CODES.S_V2))
    }

    @Test
    fun `areNotificationsEnabledAsync runs on injected dispatcher with applicationContext`() =
        runTest {
            val queryThreadName = AtomicReference<String?>(null)
            val app = context as Application
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
            val appContextWrapper =
                object : ContextWrapper(context) {
                    override fun getSystemService(name: String): Any? {
                        if (name == Context.NOTIFICATION_SERVICE) {
                            queryThreadName.set(Thread.currentThread().name)
                        }
                        return super.getSystemService(name)
                    }
                }
            val fakeActivityContext =
                object : ContextWrapper(context) {
                    override fun getApplicationContext(): Context = appContextWrapper

                    override fun getSystemService(name: String): Any? =
                        error("Activity context must not be queried on background dispatcher")
                }

            val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "notif-status-io") }
            val ioDispatcher = ioExecutor.asCoroutineDispatcher()
            val enabled =
                try {
                    BackgroundPermission.areNotificationsEnabledAsync(
                        context = fakeActivityContext,
                        dispatcher = ioDispatcher,
                        sdkInt = Build.VERSION_CODES.TIRAMISU,
                    )
                } finally {
                    ioDispatcher.close()
                    ioExecutor.shutdownNow()
                }

            assertTrue(enabled)
            assertTrue(queryThreadName.get().orEmpty().startsWith("notif-status-io"))
        }

    @Test
    fun `notificationSettingsIntent returns null when unresolvable or below API 26 and non-null when resolvable`() {
        assertNull(BackgroundPermission.notificationSettingsIntent(context, sdkInt = Build.VERSION_CODES.O))

        registerResolvableNotificationSettingsIntent()
        assertNull(BackgroundPermission.notificationSettingsIntent(context, sdkInt = Build.VERSION_CODES.N_MR1))

        val intent = BackgroundPermission.notificationSettingsIntent(context, sdkInt = Build.VERSION_CODES.O)
        assertNotNull(intent)
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, intent?.action)
        assertEquals(context.packageName, intent?.getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `launchNotificationSettings launches primary when resolvable`() {
        registerResolvableNotificationSettingsIntent()
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<Intent>()

        val result =
            BackgroundPermission.launchNotificationSettings(context, launch = { launched += it })

        assertEquals(SettingsLaunchResult.LaunchedPrimary, result)
        assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS), launched.map { it.action })
        assertEquals(context.packageName, launched.single().getStringExtra(Settings.EXTRA_APP_PACKAGE))
    }

    @Test
    fun `launchNotificationSettings falls back to App Info when primary is unresolvable or below API 26`() {
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<Intent>()

        val resultUnresolvable =
            BackgroundPermission.launchNotificationSettings(context, launch = { launched += it })
        assertEquals(SettingsLaunchResult.LaunchedFallback, resultUnresolvable)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched.map { it.action })

        launched.clear()
        registerResolvableNotificationSettingsIntent()
        val resultPreOreo =
            BackgroundPermission.launchNotificationSettings(
                context = context,
                launch = { launched += it },
                sdkInt = Build.VERSION_CODES.N_MR1,
            )
        assertEquals(SettingsLaunchResult.LaunchedFallback, resultPreOreo)
        assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launched.map { it.action })
    }

    @Test
    fun `launchNotificationSettings falls back to App Info when primary throws ActivityNotFoundException`() {
        registerResolvableNotificationSettingsIntent()
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        val launched = mutableListOf<String?>()

        val result =
            BackgroundPermission.launchNotificationSettings(
                context = context,
                launch = { intent ->
                    launched += intent.action
                    if (intent.action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) {
                        throw ActivityNotFoundException("blocked by ROM")
                    }
                },
            )

        assertEquals(SettingsLaunchResult.LaunchedFallback, result)
        assertEquals(
            listOf(
                Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            ),
            launched,
        )
    }

    @Test
    fun `launchNotificationSettings returns Failed when neither intent resolves or both throw`() {
        assertEquals(
            SettingsLaunchResult.Failed,
            BackgroundPermission.launchNotificationSettings(context, launch = {}),
        )

        registerResolvableNotificationSettingsIntent()
        registerResolvableIntent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        assertEquals(
            SettingsLaunchResult.Failed,
            BackgroundPermission.launchNotificationSettings(
                context = context,
                launch = { throw ActivityNotFoundException("blocked") },
            ),
        )
    }
}
