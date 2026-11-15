package tiiehenry.android.app.snapshot.external

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 只接受 127.0.0.1 的 MCP JSON-RPC。令牌、总开关和目标应用范围与 Service 相同。
 * 传输是每个 POST 直接回 JSON，不支持 HTTP+SSE。
 */
class McpInstanceServer(
    private val port: Int,
    private val serverName: String,
    private val serverVersion: String,
    private val tokenHash: () -> String,
    private val callTool: (String, JSONObject) -> String,
) {
    private val running = AtomicBoolean(false)
    private var socket: ServerSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val server = try {
            ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"))
        } catch (e: Exception) {
            running.set(false)
            throw e
        }
        socket = server
        val workers = ThreadPoolExecutor(
            MAX_CLIENTS,
            MAX_CLIENTS,
            0L,
            TimeUnit.MILLISECONDS,
            ArrayBlockingQueue(MAX_QUEUED_CLIENTS),
        ) { runnable -> Thread(runnable, "instance-mcp-client").apply { isDaemon = true } }
        Thread({
            try {
                while (running.get()) {
                    val client = server.accept()
                    val acceptedAtMs = System.currentTimeMillis()
                    if (client.inetAddress?.isLoopbackAddress != true) {
                        client.close()
                        continue
                    }
                    try {
                        workers.execute { handle(client, acceptedAtMs) }
                    } catch (e: RejectedExecutionException) {
                        closeQuietly(client)
                    }
                }
            } catch (e: Exception) {
                if (running.get()) Log.w(TAG, "mcp stopped", e)
            } finally {
                workers.shutdown()
                try {
                    server.close()
                } catch (e: Exception) {
                    Log.w(TAG, "mcp close", e)
                }
                // A stopped server may already have been replaced by a new one.
                // Only the current listener may clear the shared running flag.
                if (socket === server) {
                    running.set(false)
                    socket = null
                }
            }
        }, "instance-mcp").start()
    }

    fun stop() {
        running.set(false)
        try {
            socket?.close()
        } catch (e: Exception) {
            Log.w(TAG, "mcp close", e)
        }
        socket = null
    }

    fun isRunning(): Boolean = running.get()

    // Runs on a pool thread: an uncaught exception here would kill the whole app process.
    private fun handle(client: Socket, acceptedAtMs: Long) {
        try {
            client.use { socket ->
                if (queuedClientExpired(acceptedAtMs, System.currentTimeMillis())) return@use
                serveClient(
                    input = socket.getInputStream(),
                    output = socket.getOutputStream(),
                    acceptedAtMs = acceptedAtMs,
                    armRead = { timeoutMs -> socket.soTimeout = timeoutMs },
                )
            }
        } catch (e: Exception) {
            Log.d(TAG, "mcp client dropped", e)
        }
    }

    /**
     * 处理一个连接的一次请求。从 [acceptedAtMs] 起超过 [REQUEST_BUDGET_MS] 仍没收完、
     * 断连、畸形报文和写回失败都只结束这个连接，返回 false，不向调用线程抛出。
     * 令牌在读请求体之前校验；不带 id 的通知回 202 且没有正文。
     */
    internal fun serveClient(
        input: InputStream,
        output: OutputStream,
        acceptedAtMs: Long = System.currentTimeMillis(),
        nowMs: () -> Long = System::currentTimeMillis,
        armRead: (Int) -> Unit = {},
    ): Boolean {
        fun beforeRead(): Boolean {
            val timeout = readTimeoutMillis(acceptedAtMs, nowMs()) ?: return false
            armRead(timeout)
            return true
        }
        return try {
            val header = readHeader(input, ::beforeRead) ?: return false
            val auth = header.lineSequence()
                .firstOrNull { it.startsWith("Authorization:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                .orEmpty()
            if (!tokenAccepted(auth)) {
                return writeJson(output, rpcError(null, "unauthorized"))
            }
            val length = header.lineSequence()
                .firstOrNull { it.startsWith("Content-Length:", ignoreCase = true) }
                ?.substringAfter(':')
                ?.trim()
                ?.toIntOrNull()
                ?: return false
            if (length < 0 || length > MAX_BODY_BYTES) return false
            val body = readExactly(input, length, ::beforeRead) ?: return false
            val text = String(body, Charsets.UTF_8)
            val parsed = try {
                JSONObject(text)
            } catch (e: Exception) {
                null
            }
            if (parsed != null && !parsed.has("id")) {
                return writeAccepted(output)
            }
            writeJson(output, answer(auth, text))
        } catch (e: Exception) {
            false
        }
    }

    private fun closeQuietly(client: Socket) {
        try {
            client.close()
        } catch (e: Exception) {
            Log.d(TAG, "mcp close client", e)
        }
    }

    /** Read HTTP headers as bytes; Content-Length counts bytes, not characters. */
    internal fun readHeader(input: InputStream, beforeRead: () -> Boolean = { true }): String? {
        val out = ByteArrayOutputStream()
        var matched = 0
        while (out.size() < MAX_HEADER_BYTES) {
            if (!beforeRead()) return null
            val b = input.read()
            if (b < 0) return null
            out.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> {
                    val text = out.toString(Charsets.ISO_8859_1.name())
                    return text.substringBefore("\r\n\r\n")
                }
                b == '\r'.code -> 1
                else -> 0
            }
        }
        return null
    }

    internal fun readExactly(
        input: InputStream,
        length: Int,
        beforeRead: () -> Boolean = { true },
    ): ByteArray? {
        if (length == 0) return ByteArray(0)
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            if (!beforeRead()) return null
            val n = input.read(body, read, length - read)
            if (n < 0) return null
            read += n
        }
        return body
    }

    fun answer(authorization: String, body: String): String {
        if (!tokenAccepted(authorization)) {
            return rpcError(null, "unauthorized")
        }
        val request = try {
            JSONObject(body)
        } catch (e: Exception) {
            return rpcError(null, "bad json")
        }
        val id = request.opt("id")
        return when (request.optString("method")) {
            "initialize" -> rpc(
                id,
                JSONObject()
                    .put("protocolVersion", "2024-11-05")
                    .put("capabilities", JSONObject().put("tools", JSONObject()))
                    .put(
                        "serverInfo",
                        JSONObject().put("name", serverName).put("version", serverVersion),
                    ),
            )
            "tools/list" -> rpc(id, JSONObject().put("tools", tools()))
            "tools/call" -> {
                val params = request.optJSONObject("params") ?: JSONObject()
                val name = params.optString("name")
                val args = params.optJSONObject("arguments") ?: JSONObject()
                // A tool failure must become a JSON-RPC error, not tear down the socket.
                val text = try {
                    callTool(name, args)
                } catch (e: Exception) {
                    return rpcError(id, "tool failed")
                }
                rpc(id, JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))))
            }
            else -> rpcError(id, "unknown method")
        }
    }

    private fun tokenAccepted(authorization: String): Boolean {
        val expected = tokenHash()
        if (expected.isEmpty()) return false
        val token = authorization.removePrefix("Bearer ").trim()
        return sha256(token) == expected
    }

    private fun tools(): JSONArray {
        val array = JSONArray()
        toolSpecs.forEach { array.put(tool(it)) }
        return array
    }

    private fun tool(spec: ToolSpec): JSONObject {
        val properties = JSONObject()
        spec.properties.forEach { name ->
            val type = if (name == "userId") "integer" else "string"
            properties.put(name, JSONObject().put("type", type))
        }
        val required = JSONArray()
        spec.required.forEach { required.put(it) }
        return JSONObject()
            .put("name", spec.name)
            .put("description", spec.description)
            .put(
                "inputSchema",
                JSONObject()
                    .put("type", "object")
                    .put("properties", properties)
                    .put("required", required),
            )
    }

    private fun writeJson(output: OutputStream, json: String): Boolean {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(head.toByteArray(Charsets.ISO_8859_1))
        output.write(bytes)
        output.flush()
        return true
    }

    private fun writeAccepted(output: OutputStream): Boolean {
        output.write(
            "HTTP/1.1 202 Accepted\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                .toByteArray(Charsets.ISO_8859_1),
        )
        output.flush()
        return true
    }

    private fun rpc(id: Any?, result: JSONObject): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result).toString()

    private fun rpcError(id: Any?, message: String): String =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("error", JSONObject().put("code", -32000).put("message", message)).toString()

    private data class ToolSpec(
        val name: String,
        val description: String,
        val properties: List<String>,
        val required: List<String>,
    )

    private val toolSpecs = listOf(
        ToolSpec(
            "list_instances",
            "列出目标应用在指定用户下的实例。",
            listOf("packageName", "userId", "groupId", "externalId"),
            listOf("packageName"),
        ),
        ToolSpec(
            "switch_instance",
            "请求把目标应用恢复成指定实例，用户在确认页点确认后才执行。",
            listOf("packageName", "userId", "groupId", "instanceId", "externalId"),
            listOf("packageName", "instanceId"),
        ),
        ToolSpec(
            "create_instance",
            "用目标应用的当前数据新建一份实例备份。",
            listOf("packageName", "userId", "groupId", "name", "account", "note", "externalId"),
            listOf("packageName", "name"),
        ),
        ToolSpec(
            "update_instance",
            "用目标应用的当前数据替换指定实例的备份。已绑定实例须带匹配的 externalId。",
            listOf("packageName", "userId", "groupId", "instanceId", "externalId"),
            listOf("packageName", "instanceId"),
        ),
        ToolSpec(
            "delete_instance",
            "删除指定实例及其唯一备份。已绑定实例须带匹配的 externalId。",
            listOf("packageName", "userId", "groupId", "instanceId", "externalId"),
            listOf("packageName", "instanceId"),
        ),
        ToolSpec(
            "bind_instance",
            "把调用方的 externalId 写到指定实例上。",
            listOf("packageName", "userId", "groupId", "instanceId", "externalId"),
            listOf("packageName", "instanceId", "externalId"),
        ),
        ToolSpec(
            "unbind_instance",
            "清空指定实例上属于该调用方的 externalId。",
            listOf("packageName", "userId", "groupId", "instanceId", "externalId"),
            listOf("packageName", "instanceId", "externalId"),
        ),
        ToolSpec(
            "get_operation",
            "按 operationId 查询长操作的进度。",
            listOf("operationId"),
            listOf("operationId"),
        ),
    )

    companion object {
        const val PORT = 47331
        private const val TAG = "McpInstance"
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 1024 * 1024
        private const val REQUEST_BUDGET_MS = 10_000L
        private const val MAX_CLIENTS = 4
        private const val MAX_QUEUED_CLIENTS = 16

        /**
         * 从接受连接到取出执行已经用完整次请求的期限。排队等待算在这 10 秒里。
         */
        internal fun queuedClientExpired(acceptedAtMs: Long, nowMs: Long): Boolean =
            readTimeoutMillis(acceptedAtMs, nowMs) == null

        /** 剩余不大于 0 时返回 null，调用方应关闭连接、不再读。 */
        private fun readTimeoutMillis(acceptedAtMs: Long, nowMs: Long): Int? {
            val elapsed = nowMs - acceptedAtMs
            if (elapsed >= REQUEST_BUDGET_MS) return null
            val left = (REQUEST_BUDGET_MS - elapsed).coerceAtMost(REQUEST_BUDGET_MS)
            return left.coerceAtLeast(1L).toInt()
        }

        fun sha256(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
                .joinToString("") { "%02x".format(it) }

        fun toolToRequest(name: String, args: JSONObject): String {
            val method = when (name) {
                "list_instances" -> "listInstances"
                "switch_instance" -> "switchInstance"
                "create_instance" -> "createInstance"
                "update_instance" -> "updateInstance"
                "delete_instance" -> "deleteInstance"
                "bind_instance" -> "bindInstance"
                "unbind_instance" -> "unbindInstance"
                "get_operation" -> "getOperation"
                else -> ""
            }
            return JSONObject(args.toString()).put("method", method).toString()
        }
    }
}
