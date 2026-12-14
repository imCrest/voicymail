package com.sujal.voicymail.xposed

import android.content.*
import android.content.pm.PackageManager
import android.os.SystemClock
import android.telecom.CallAudioState
import android.telecom.PhoneAccountHandle
import android.util.Log
import com.sujal.voicymail.*
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BiPredicate
import java.util.function.Supplier
import kotlin.concurrent.thread

internal class TelecomSettings(private val vector: () -> Options?) {
    @Volatile private var synced: Options? = null

    val current get() = synced ?: vector()

    fun update(value: Options) {
        if (value.timeout in 5L..30L) synced = value
    }
}

internal fun repairPickupClocks(
    state: Int, wall: Long, elapsed: Long,
    setWall: () -> Unit, setElapsed: () -> Unit
) {
    if (state != 15) return
    if (wall <= 0) setWall()
    if (elapsed <= 0) setElapsed()
}

class VoicymailModule : XposedModule() {
    private val tag = "VectorContext"
    private val settings = TelecomSettings(::vectorOptions)
    @Volatile private var manager = WeakReference<Any>(null)
    private val registered = AtomicBoolean()

    private val watching = AtomicBoolean()
    private val permissions = AudioPermissionPolicy()

    private inline fun <T> safely(operation: String? = null, work: () -> T): T? =
        try { work() } catch (error: Throwable) {
            if (operation != null) runCatching { log(Log.ERROR, tag, "$operation failed", error) }
            null
        }

    private fun info(message: String) {
        safely { log(Log.INFO, tag, "Voicymail $message") }
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        safely("audio permission hooks") { hookAudio(param.classLoader) }
        safely("permission checks") { hookPermissionChecks(param.classLoader) }
        safely("CallsManager") { hookCallsManager(param.classLoader) }
        safely("voicemail controller") { hookController(param.classLoader) }
        safely("voicemail notification") { hookNotification(param.classLoader) }
        info("Hook setup finished")
    }

    private fun hookPermissionChecks(loader: ClassLoader) {
        val service = "com.android.server.permission.access.permission.PermissionService"
        val activity = "com.android.server.am.ActivityManagerService"
        val string = String::class.java
        val int = Integer.TYPE

        fun install(owner: String, name: String, vararg args: Class<*>,
                    grant: (XposedInterface.Chain) -> Boolean) {
            safely("hook $owner.$name") {
                val method = loader.loadClass(owner).getDeclaredMethod(name, *args)
                check(method.returnType == int)
                hook(method).intercept { chain ->
                    if (safely { grant(chain) } == true) PackageManager.PERMISSION_GRANTED
                    else chain.proceed()
                }
            }
        }
        install(service, "checkPermission", string, string, string, int) {
            permissions.grantsPackage(it.getArg(0) as? String, it.getArg(1) as? String)
        }
        install(service, "checkUidPermission", int, string, string) {
            permissions.grantsUid(it.getArg(0) as Int, it.getArg(1) as? String)
        }
        install(activity, "checkPermission", string, int, int) {
            permissions.grantsUid(it.getArg(2) as Int, it.getArg(0) as? String)
        }
    }

    @android.annotation.SuppressLint("PrivateApi")
    private fun hookAudio(loader: ClassLoader) {
        val provider = loader.loadClass("com.android.server.audio.AudioServerPermissionProvider")
        safely("hook audio permission predicate") {
            val constructor = provider.getDeclaredConstructor(
                Map::class.java, BiPredicate::class.java, Supplier::class.java
            )
            hook(constructor).intercept { chain ->
                val args = safely {
                    val copy = chain.args.toTypedArray()
                    @Suppress("UNCHECKED_CAST")
                    val original = copy[1] as BiPredicate<Int?, String?>
                    copy[1] = BiPredicate<Int?, String?> { uid, name ->
                        safely { uid != null && permissions.grantsUid(uid, name) } == true ||
                            original.test(uid, name)
                    }
                    copy
                }
                safely("read audio package snapshot") {
                    permissions.seedFromPackages(chain.getArg(0) as Map<*, *>)
                }
                val result = if (args != null) chain.proceed(args) else chain.proceed()
                safely("start audio package observer") {
                    val activityThread = loader.loadClass("android.app.ActivityThread")
                    val context = activityThread.getMethod("currentApplication").invoke(null) as? Context
                    if (context != null) watchPackage(context)
                }
                result
            }
        }
        safely("hook audio hasPermission") {
            val monitored = provider.getDeclaredField("MONITORED_PERMS").apply { isAccessible = true }
            val method = provider.getDeclaredMethod("hasPermission", Integer.TYPE, java.lang.Byte.TYPE)
            check(method.returnType == java.lang.Boolean.TYPE)
            hook(method).intercept { chain ->
                val grant = safely {
                    permissions.grantsAudio(chain.getArg(0) as Int, chain.getArg(1) as Byte,
                        monitored.get(null) as Array<*>)
                }
                if (grant == true) true else chain.proceed()
            }
        }
    }

    private fun watchPackage(context: Context) {
        if (!watching.compareAndSet(false, true)) return
        try {
            thread(name = "Voicymail-packages") {
                safely("observe package") {
                    val filter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply {
                        addAction(Intent.ACTION_PACKAGE_REPLACED)
                        addAction(Intent.ACTION_PACKAGE_REMOVED)
                        addDataScheme("package")
                        addDataSchemeSpecificPart(APP_ID, android.os.PatternMatcher.PATTERN_LITERAL)
                    }
                    context.registerReceiver(object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            safely("update package identity") {
                                if (intent.data?.schemeSpecificPart != APP_ID) return
                                permissions.invalidate()
                                if (intent.action != Intent.ACTION_PACKAGE_REMOVED) {
                                    thread(name = "Voicymail-uid") { refreshUid(context) }
                                }
                            }
                        }
                    }, filter, Context.RECEIVER_NOT_EXPORTED)
                    Unit
                } ?: run {
                    permissions.invalidate()
                    watching.set(false)
                    return@thread
                }
                refreshUid(context)
            }
        } catch (failure: Throwable) {
            watching.set(false)
            throw failure
        }
    }

    private fun refreshUid(context: Context) {
        safely("resolve package identity") {
            permissions.refresh {
                val pm = checkNotNull(context.packageManager)
                try {
                    pm.getPackageUid(APP_ID, 0)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                }
            }
        }
    }

    private fun vectorOptions() = safely("read Vector preferences") {
        getRemotePreferences(REMOTE_PREFS).readOptions()
    }

    private fun ClassLoader.telecom(name: String) = loadClass("com.android.server.telecom.$name")

    private fun Class<*>.install(name: String, vararg args: Class<*>, hooker: XposedInterface.Hooker) {
        safely("hook $simpleName.$name") {
            val method = getDeclaredMethod(name, *args)
            hook(method).intercept(hooker)
            info("Installed ${this.name}.$name")
        }
    }

    private fun hookController(loader: ClassLoader) {
        val type = loader.telecom("LocalVoicemailController")
        val call = loader.telecom("Call")
        type.install("getActiveLocalVoicemailService") { chain ->
            if (settings.current?.enabled == true) APP_ID else chain.proceed()
        }
        safely("deoptimize voicemail scheduler") {
            val scheduler = type.getDeclaredMethod("maybeStartLocalVoicemailTimeout", call, Integer.TYPE)
            info("maybeStartLocalVoicemailTimeout deoptimized=${deoptimize(scheduler)}")
        }
        fun hookTimeout(owner: Class<*>, argument: Class<*>) {
            owner.install("getLocalVoicemailTimeout", argument) { chain ->
                val timeout = settings.current?.duration
                info("${owner.simpleName}.getLocalVoicemailTimeout configured=$timeout")
                timeout ?: chain.proceed()
            }
        }
        hookTimeout(type, call)
        safely("hook voicemail adapter") {
            val adapter = loader.telecom("LocalVoicemailController\$CallsManagerAdapter")
            val impl = loader.telecom("CallsManager\$5")
            check(adapter.isAssignableFrom(impl))
            hookTimeout(impl, PhoneAccountHandle::class.java)
        }
        for (name in listOf("sendCallToLocalVoicemail", "answerForLocalVoicemail")) {
            type.install(name, call) { chain ->
                info("LocalVoicemailController.$name")
                chain.proceed()
            }
        }
        val elapsed = call.getDeclaredField("mConnectElapsedTimeMillis").apply { isAccessible = true }
        val setWall = call.getDeclaredMethod("setConnectTimeMillis", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        val setElapsed = call.getDeclaredMethod("setConnectElapsedTimeMillis", Long::class.javaPrimitiveType)
            .apply { isAccessible = true }
        type.install("notifyLocalPickup", call) { chain ->
            val result = chain.proceed()
            safely("repair pickup clocks") {
                val tracked = checkNotNull(chain.getArg(0))
                if (chain.thisObject?.field("mCall") !== tracked) return@safely
                val state = tracked.invokeMethod("getState") as Int
                val wall = tracked.invokeMethod("getConnectTimeMillis") as Long
                val uptime = elapsed.getLong(tracked)
                repairPickupClocks(state, wall, uptime,
                    { setWall.invoke(tracked, System.currentTimeMillis()) },
                    { setElapsed.invoke(tracked, SystemClock.elapsedRealtime()) })
                info("notifyLocalPickup state=$state wall=$wall elapsed=$uptime " +
                    "updatedWall=${tracked.invokeMethod("getConnectTimeMillis")} updatedElapsed=${elapsed.getLong(tracked)}")
            }
            result
        }
    }

    private fun hookNotification(loader: ClassLoader) {
        val type = loader.telecom("ui.LocalVoicemailNotification")
        type.install("onCallStateChanged", loader.telecom("Call"), Integer.TYPE, Integer.TYPE) { chain ->
            safely("dismiss send action") {
                if (chain.getArg(1) == 4 && chain.getArg(2) != 4) {
                    val notifications = checkNotNull(chain.thisObject)
                    val controller = notifications.field("mLocalVoicemailController")
                    if (controller?.field("mCall") === chain.getArg(0)) {
                        notifications.invokeMethod("dequeueSendToVoicemailNotification")
                        info("LocalVoicemailNotification dismissed send action")
                    }
                }
            }
            chain.proceed()
        }
        val building = ThreadLocal<Boolean>()
        loader.telecom("TelecomResourceId").install("getIdentifier",
            Context::class.java, String::class.java, String::class.java) { chain ->
            if (building.get() != true || chain.getArg(2) != "drawable") return@install chain.proceed()
            when (chain.getArg(1)) {
                "ic_phone", "voicemail_24px", "person_circle" -> android.R.drawable.stat_notify_voicemail
                "ic_call_answer" -> android.R.drawable.sym_call_incoming
                else -> chain.proceed()
            }
        }
        for (name in listOf("makePersonIcon", "showSendToVoicemailNotification",
            "showLocalVoicemailProcessingNotification")) {
            safely("hook LocalVoicemailNotification.$name") {
                val method = type.declaredMethods.single { it.name == name }
                type.install(name, *method.parameterTypes) { chain ->
                    building.set(true)
                    try {
                        info("LocalVoicemailNotification.$name")
                        chain.proceed()
                    } finally {
                        building.remove()
                    }
                }
            }
        }
    }

    @android.annotation.SuppressLint("PrivateApi")
    private fun hookCallsManager(loader: ClassLoader) {
        safely("find CallsManager constructors") {
            for (constructor in loader.loadClass("com.android.server.telecom.CallsManager").declaredConstructors) {
                safely("hook $constructor") {
                    hook(constructor).intercept { chain ->
                        val result = chain.proceed()
                        safely("register call controls") {
                            val calls = checkNotNull(chain.thisObject)
                            manager = WeakReference(calls)
                            val context = calls.field("mContext") as Context
                            safely("start Telecom package observer") { watchPackage(context) }
                            register(context)
                        }
                        result
                    }
                }
            }
        }
    }

    private fun register(context: Context) {
        if (!registered.compareAndSet(false, true)) return
        try {
            val filter = IntentFilter(ACTION_PICKUP_CALL).apply {
                addAction(ACTION_SEND_NOW)
                addAction(ACTION_SETTINGS)
            }
            context.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    safely("handle ${intent.action}") {
                        if (intent.`package` != context.packageName || sentFromPackage != APP_ID ||
                            sentFromUid != context.packageManager.getPackageUid(APP_ID, 0)) return@safely
                        if (intent.action == ACTION_SETTINGS) {
                            if (!intent.hasExtra(ENABLED)) return@safely
                            settings.update(Options(intent.getBooleanExtra(ENABLED, false),
                                intent.getLongExtra(TIMEOUT, -1)))
                            info("Settings applied=${settings.current} Vector=${vectorOptions()}")
                            return@safely
                        }
                        val calls = checkNotNull(manager.get())
                        synchronized(checkNotNull(calls.field("mLock"))) {
                            val vm = calls.field("mLocalVoicemailController")
                            val accepted = vm != null && handle(calls, vm, intent)
                            info("${intent.action} accepted=$accepted")
                            if (accepted && isOrderedBroadcast) resultCode = android.app.Activity.RESULT_OK
                        }
                    }
                }
            }, filter, CONTROL_PERMISSION, null, Context.RECEIVER_EXPORTED)
            info("Call controls registered package=${context.packageName} Vector=${vectorOptions()}")
        } catch (failure: Throwable) {
            registered.set(false)
            throw failure
        }
    }

    private fun handle(calls: Any, vm: Any, intent: Intent): Boolean {
        val tracked = vm.field("mCall") ?: return false
        when (intent.action) {
            ACTION_PICKUP_CALL -> {
                if (tracked.invokeMethod("getState") != 15 ||
                    tracked.invokeMethod("getId") != intent.getStringExtra(CALL_ID)) return false
                calls.invokeMethod("answerCall", tracked, 0, 3)
                safely("unmute") { calls.invokeMethod("mute", false) }
                safely("route to earpiece") {
                    val state = calls.invokeMethod("getAudioState") as? CallAudioState
                    val earpiece = CallAudioState.ROUTE_EARPIECE
                    if (state != null && state.supportedRouteMask and earpiece != 0 &&
                        (state.route == 0 || state.route == CallAudioState.ROUTE_SPEAKER)) {
                        calls.invokeMethod("setAudioRoute", 0, earpiece, null)
                    }
                }
                safely("show in-call UI") {
                    val controller = checkNotNull(calls.invokeMethod("getInCallController"))
                    controller.invokeMethod("bringToForeground", true, tracked.invokeMethod("getAssociatedUser"))
                }
            }
            ACTION_SEND_NOW -> {
                if (tracked.invokeMethod("getState") != 4 || settings.current?.enabled != true ||
                    calls.invokeMethod("getRingingOrSimulatedRingingCall") !== tracked) return false
                vm.invokeMethod("sendCallToLocalVoicemail", tracked)
            }
            else -> return false
        }
        return true
    }

    private fun Any.field(name: String): Any? =
        javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)

    private fun Any.invokeMethod(name: String, vararg args: Any?): Any? {
        val types = args.map {
            when (it) {
                is Int -> Integer.TYPE
                is Boolean -> java.lang.Boolean.TYPE
                null -> String::class.java
                else -> it.javaClass
            }
        }.toTypedArray()
        return javaClass.getDeclaredMethod(name, *types).apply { isAccessible = true }.invoke(this, *args)
    }
}
