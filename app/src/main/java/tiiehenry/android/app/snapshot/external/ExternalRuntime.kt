package tiiehenry.android.app.snapshot.external

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import java.security.SecureRandom

/** What the MCP switch in settings should say about the loopback listener. */
sealed interface McpStatus {
    data object Off : McpStatus

    /** MCP is on but the master switch is off, so nothing listens. */
    data object ServiceDisabled : McpStatus

    data object Listening : McpStatus

    /** MCP should listen but does not; [reason] is the technical error, possibly empty. */
    data class Failed(val reason: String) : McpStatus
}

object ExternalRuntime {
    @Volatile
    private var mcp: McpInstanceServer? = null
    @Volatile
    private var retryAt = 0L
    @Volatile
    private var lastError: String? = null

    @Synchronized
    fun refresh(context: Context) {
        // The server is process-wide; holding an Activity here would leak it.
        val appContext = context.applicationContext
        val state = ExternalAccessStore(appContext).read()
        val current = mcp
        if (!wantsMcp(state)) {
            current?.stop()
            mcp = null
            retryAt = 0L
            lastError = null
            return
        }
        if (current != null && current.isRunning()) return
        if (current != null) {
            current.stop()
            mcp = null
        }
        if (System.currentTimeMillis() < retryAt) return
        val server = McpInstanceServer(
            port = McpInstanceServer.PORT,
            serverName = appContext.applicationInfo.loadLabel(appContext.packageManager).toString(),
            serverVersion = packageVersionName(appContext),
            tokenHash = { ExternalAccessStore(appContext).read().mcpTokenHash },
            callTool = { name, args ->
                val request = McpInstanceServer.toolToRequest(name, args)
                InstanceGateway(appContext).call(ExternalAccess.mcpCaller, request)
            },
        )
        mcp = server
        try {
            server.start()
            lastError = null
        } catch (e: Exception) {
            Log.w("ExternalRuntime", "mcp start failed", e)
            mcp = null
            lastError = e.message ?: e.javaClass.simpleName
            // Port can be held briefly by the previous server after a restart.
            retryAt = System.currentTimeMillis() + 30_000L
        }
    }

    fun mcpStatus(context: Context): McpStatus =
        mcpStatus(ExternalAccessStore(context.applicationContext).read(), mcp?.isRunning() == true, lastError)

    internal fun mcpStatus(state: ExternalAccessState, listening: Boolean, error: String?): McpStatus = when {
        !state.mcpEnabled -> McpStatus.Off
        !state.enabled -> McpStatus.ServiceDisabled
        wantsMcp(state) && listening -> McpStatus.Listening
        else -> McpStatus.Failed(error.orEmpty())
    }

    private fun packageVersionName(context: Context): String = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                context.packageName,
                PackageManager.PackageInfoFlags.of(0),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0)
        }
        info.versionName.orEmpty()
    } catch (e: Exception) {
        ""
    }

    private fun wantsMcp(state: ExternalAccessState): Boolean =
        state.enabled && state.mcpEnabled && state.mcpTokenHash.isNotEmpty() &&
            ExternalAccess.mcpCaller in state.approved

    fun newToken(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
