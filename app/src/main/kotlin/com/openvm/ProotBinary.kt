package com.openvm

import android.content.Context
import androidx.preference.PreferenceManager
import android.os.Looper
import android.util.Log
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Resolves which rootless runtime binary to exec:
 * - classic Termux proot ([libproot.so])
 * - experimental [wmww/tawc tawcroot](https://github.com/wmww/tawc) ([libtawcroot.so])
 *
 * Modes (Experimental settings):
 * - classic — always libproot.so
 * - tawcroot — always libtawcroot.so when present
 * - tawcroot_hybrid — routes classic vs tawcroot from last tawcroot performance check
 *
 * Stale prefs `proroot` / `hybrid` / `auto` map to classic (ProRoot is no longer shipped).
 * tawcroot CLI: `tawcroot -r ROOTFS [-b SRC:DST[:ro]]... -- CMD` (systrap, static ET_EXEC).
 */
object ProotBinary {
    private const val TAG = "ProotBinary"

    /** Legacy boolean; still written false so older readers cannot re-enable ProRoot. */
    const val PREF_ENABLE_PROROOT = "enableProroot"

    /**
     * One-shot host self-test for the classic engine, cached for the process
     * lifetime. libproot.so is a dynamically linked ELF: when any DT_NEEDED
     * entry cannot be satisfied on this device, exec() dies with
     * `CANNOT LINK EXECUTABLE … library "…" is needed by main executable and
     * not found` and every classic session is stillborn (this exact failure
     * shipped in v1.6.0: AGP never packages a versioned libtalloc.so.2).
     * Running `libproot.so --version` once (~10 ms) detects it and lets
     * [resolve] fall back to the statically linked tawcroot engine.
     *
     * Null = not yet tested; false = self-test failed; true = healthy.
     */
    @Volatile
    private var classicPreflight: Boolean? = null

    /** Last preflight outcome for diagnostics (null = never run / skipped). */
    val classicPreflightResult: Boolean?
        get() = classicPreflight

    /**
     * Whether the classic engine binary can actually exec on this device.
     * Never blocks the main thread (resolve() is also called for UI
     * summaries) and fails OPEN on any doubt — the session spawn error path
     * then reports the linker message verbatim to the user.
     */
    fun classicEngineHealthy(context: Context): Boolean {
        classicPreflight?.let { return it }
        if (Looper.myLooper() == Looper.getMainLooper()) return true
        return try {
            // Null on Robolectric/local JVM (a real device always sets it) —
            // fail-open there rather than crash on File(null).
            val nativeLibDir = context.applicationInfo.nativeLibraryDir ?: return true
            val lib = File(nativeLibDir, "libproot.so")
            if (!lib.isFile) {
                classicPreflight = false
                return false
            }
            val pb = ProcessBuilder(lib.absolutePath, "--version").redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = nativeLibDir
            val proc = pb.start()
            val ok = try {
                proc.waitFor(3, TimeUnit.SECONDS) && proc.exitValue() == 0
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                true // fail-open: interruption is not evidence of a broken lib
            } finally {
                proc.destroyForcibly()
            }
            classicPreflight = ok
            if (!ok) Log.e(TAG, "classic engine self-test FAILED (CANNOT LINK EXECUTABLE?) for $lib")
            ok
        } catch (t: Throwable) {
            Log.w(TAG, "classic engine self-test could not run (fail-open): ${t.message}")
            true
        }
    }

    /**
     * classic | tawcroot | tawcroot_hybrid
     * (legacy "proroot" / "hybrid" / "auto" migrate to classic)
     */
    const val PREF_RUNTIME_MODE = "prootRuntimeMode"

    enum class Engine {
        CLASSIC,
        TAWCROOT
    }

    enum class Mode(val value: String) {
        CLASSIC("classic"),
        TAWCROOT("tawcroot"),
        TAWCROOT_HYBRID("tawcroot_hybrid");

        companion object {
            fun from(raw: String?): Mode {
                return when (raw) {
                    "tawcroot" -> TAWCROOT
                    "tawcroot_hybrid" -> TAWCROOT_HYBRID
                    else -> CLASSIC
                }
            }
        }
    }

    /** Why the runtime is being resolved — drives hybrid routing. */
    enum class Purpose {
        GENERAL,
        TERMINAL,
        DESKTOP,
        SETUP
    }

    data class Runtime(
        val launcherPath: String,
        val engine: Engine,
        val nativeLibDir: String,
        /** proot ptrace loader path; null for tawcroot. */
        val loaderPath: String?,
        val mode: Mode = Mode.CLASSIC,
        val purpose: Purpose = Purpose.GENERAL
    ) {
        val useTawcroot: Boolean get() = engine == Engine.TAWCROOT

        /** tawcroot requires `-b host:guest` (not short `-b /dev`). */
        val requiresHostGuestBinds: Boolean get() = useTawcroot
    }

    fun getMode(context: Context): Mode {
        if (!FeatureGates.experimentalRuntimeAllowed()) return Mode.CLASSIC
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return Mode.from(prefs.getString(PREF_RUNTIME_MODE, null))
    }

    fun setMode(context: Context, mode: Mode) {
        PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(PREF_RUNTIME_MODE, mode.value)
            .putBoolean(PREF_ENABLE_PROROOT, false)
            .apply()
    }

    fun isTawcrootToggleEnabled(context: Context): Boolean {
        return getMode(context) == Mode.TAWCROOT
    }

    fun isTawcrootBinaryPresent(context: Context): Boolean {
        val f = File(context.applicationInfo.nativeLibraryDir, "libtawcroot.so")
        return f.exists()
    }

    fun classic(context: Context, mode: Mode = Mode.CLASSIC, purpose: Purpose = Purpose.GENERAL): Runtime {
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        return Runtime(
            launcherPath = File(nativeLibDir, "libproot.so").absolutePath,
            engine = Engine.CLASSIC,
            nativeLibDir = nativeLibDir,
            loaderPath = File(nativeLibDir, "libprootloader.so").absolutePath,
            mode = mode,
            purpose = purpose
        )
    }

    fun tawcrootOrNull(context: Context, mode: Mode = Mode.TAWCROOT, purpose: Purpose = Purpose.GENERAL): Runtime? {
        if (!isTawcrootBinaryPresent(context)) return null
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        return Runtime(
            launcherPath = File(nativeLibDir, "libtawcroot.so").absolutePath,
            engine = Engine.TAWCROOT,
            nativeLibDir = nativeLibDir,
            loaderPath = null,
            mode = mode,
            purpose = purpose
        )
    }

    fun resolve(context: Context, purpose: Purpose = Purpose.GENERAL): Runtime {
        val resolved = resolveByMode(context, purpose)
        // Auto-heal: if the classic engine cannot even link on this device
        // (dangling DT_NEEDED — see classicEngineHealthy), transparently run
        // this session on the static tawcroot engine instead of dying with
        // CANNOT LINK EXECUTABLE.
        if (resolved.engine == Engine.CLASSIC && !classicEngineHealthy(context)) {
            val fallback = tawcrootOrNull(context, resolved.mode, purpose)
            if (fallback != null) {
                Log.w(TAG, "classic engine failed its self-test — falling back to tawcroot for purpose=$purpose")
                return fallback
            }
            Log.e(TAG, "classic engine failed its self-test and libtawcroot.so is absent — staying classic; the session will report the linker error")
        }
        return resolved
    }

    private fun resolveByMode(context: Context, purpose: Purpose): Runtime {
        val mode = getMode(context)
        when (mode) {
            Mode.CLASSIC -> return classic(context, mode, purpose)
            Mode.TAWCROOT -> {
                val t = tawcrootOrNull(context, mode, purpose)
                if (t != null) {
                    Log.i(TAG, "Using tawcroot (mode=${mode.value}, purpose=$purpose)")
                    return t
                }
                Log.w(TAG, "tawcroot requested but libtawcroot.so missing — classic proot")
                return classic(context, mode, purpose)
            }
            Mode.TAWCROOT_HYBRID -> {
                if (TawcrootMicrobench.hybridUseTawcroot(context, purpose)) {
                    val t = tawcrootOrNull(context, mode, purpose)
                    if (t != null) {
                        Log.i(TAG, "Hybrid → tawcroot (purpose=$purpose)")
                        return t
                    }
                }
                return classic(context, mode, purpose)
            }
        }
    }

    fun applyHostEnv(env: MutableMap<String, String>, context: Context, runtime: Runtime) {
        when (runtime.engine) {
            Engine.TAWCROOT -> {
                // Static non-PIE ET_EXEC — needs no host linker path. Critically,
                // tawcroot feeds process envp into the first guest ELF; leaving
                // Android LD_LIBRARY_PATH (or a full JVM env) breaks guest
                // /lib/ld-linux and aborts desktop/terminal sessions.
                env.remove("LD_LIBRARY_PATH")
                env.remove("LD_PRELOAD")
                env.remove("PROOT_LOADER")
                env.remove("PROOT_TMP_DIR")
                env.remove("PROROOT_TMP_DIR")
            }
            Engine.CLASSIC -> {
                env["LD_LIBRARY_PATH"] = runtime.nativeLibDir
                runtime.loaderPath?.let { env["PROOT_LOADER"] = it }
                env["PROOT_TMP_DIR"] = context.cacheDir.absolutePath
                env.remove("PROROOT_TMP_DIR")
            }
        }
    }

    /**
     * Prepare ProcessBuilder environment for [runtime].
     * tawcroot: wipe inherited Android env (keeps only a host TMPDIR).
     */
    fun configureProcessBuilderEnv(
        env: MutableMap<String, String>,
        context: Context,
        runtime: Runtime
    ) {
        if (runtime.useTawcroot) {
            env.clear()
            env["TMPDIR"] = context.cacheDir.absolutePath
            applyHostEnv(env, context, runtime)
            return
        }
        applyHostEnv(env, context, runtime)
    }

    fun hostEnvPairs(context: Context, runtime: Runtime = resolve(context)): Array<String> {
        val map = mutableMapOf<String, String>()
        applyHostEnv(map, context, runtime)
        return map.map { "${it.key}=${it.value}" }.toTypedArray()
    }

    /**
     * tawcroot only accepts `-b host:guest`. Classic proot accepts both.
     */
    fun bindSpec(path: String, requireHostGuest: Boolean): String {
        if (!requireHostGuest) return path
        return if (path.contains(':')) path else "$path:$path"
    }

    fun bindSpec(host: String, guest: String, requireHostGuest: Boolean = true): String {
        return "$host:$guest"
    }

    /**
     * Optional guest chdir for engines without proot's `-w` (tawcroot).
     * Portable: `sh -c 'cd "$1" && shift; exec "$@"' _ WORKDIR CMD…`
     */
    fun withGuestWorkingDir(workDir: String, guestArgv: List<String>): List<String> {
        val wd = workDir.trim().ifBlank { "/" }
        if (wd == "/" || guestArgv.isEmpty()) return guestArgv
        return listOf(
            "/bin/sh",
            "-c",
            "cd \"\$1\" || exit 1; shift; exec \"\$@\"",
            "pl-cwd",
            wd
        ) + guestArgv
    }

    fun modeLabel(mode: Mode): String = when (mode) {
        Mode.CLASSIC -> "Classic proot"
        Mode.TAWCROOT -> "tawcroot always"
        Mode.TAWCROOT_HYBRID -> "tawcroot hybrid (from check)"
    }

    fun modeSummary(mode: Mode): String = when (mode) {
        Mode.CLASSIC -> "All sessions use Termux proot (safe default)"
        Mode.TAWCROOT -> "All sessions use tawcroot (systrap) when libtawcroot.so is present"
        Mode.TAWCROOT_HYBRID ->
            "Routes by last tawcroot check: terminal/setup use fork winner; desktop uses " +
                "file metrics. Run the tawcroot performance check first."
    }

    fun engineLabel(engine: Engine): String = when (engine) {
        Engine.CLASSIC -> "classic proot"
        Engine.TAWCROOT -> "tawcroot"
    }
}
