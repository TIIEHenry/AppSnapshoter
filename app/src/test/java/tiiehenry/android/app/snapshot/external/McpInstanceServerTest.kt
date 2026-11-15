package tiiehenry.android.app.snapshot.external
// 验收：AS-56.1、AS-56.2。

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketException
import java.net.SocketTimeoutException
import org.json.JSONObject

class McpInstanceServerTest {
    private val server = McpInstanceServer(
        port = 0,
        serverName = "AppSnapshoter",
        serverVersion = "1.2.3",
        tokenHash = { McpInstanceServer.sha256("token") },
        callTool = { name, args -> "$name:${args.optString("value")}" },
    )

    @Test
    fun header_reader_handles_crlf_and_returns_headers_without_terminator() {
        val header = server.readHeader(
            ByteArrayInputStream("Content-Length: 2\r\nAuthorization: Bearer token\r\n\r\n{}".toByteArray()),
        )
        assertNotNull(header)
        assertEquals("Content-Length: 2\r\nAuthorization: Bearer token", header)
    }

    @Test
    fun body_reader_uses_byte_length_for_utf8() {
        val body = """{"method":"tools/call","params":{"name":"x","arguments":{"value":"中文"}}}"""
        val bytes = body.toByteArray(Charsets.UTF_8)
        val read = server.readExactly(ByteArrayInputStream(bytes), bytes.size)
        assertNotNull(read)
        assertEquals(body, read!!.toString(Charsets.UTF_8))
    }

    @Test
    fun body_reader_rejects_truncated_body() {
        assertEquals(null, server.readExactly(ByteArrayInputStream("{}".toByteArray()), 10))
    }

    @Test
    fun tools_list_includes_operation_polling() {
        val response = JSONObject(
            server.answer(
                "Bearer token",
                """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            ),
        )
        val tools = response.getJSONObject("result").getJSONArray("tools")
        val names = buildSet {
            for (index in 0 until tools.length()) {
                add(tools.getJSONObject(index).getString("name"))
            }
        }
        assertEquals(
            setOf(
                "list_instances",
                "switch_instance",
                "create_instance",
                "update_instance",
                "delete_instance",
                "bind_instance",
                "unbind_instance",
                "get_operation",
            ),
            names,
        )
    }

    @Test
    fun get_operation_maps_to_protocol_method() {
        val request = JSONObject(
            McpInstanceServer.toolToRequest(
                "get_operation",
                JSONObject().put("operationId", "op-1"),
            ),
        )
        assertEquals("getOperation", request.getString("method"))
        assertEquals("op-1", request.getString("operationId"))
    }

    @Test
    fun tool_call_returns_text_content() {
        val response = JSONObject(
            server.answer(
                "Bearer token",
                """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_instances","arguments":{"value":"中文"}}}""",
            ),
        )
        val text = response.getJSONObject("result").getJSONArray("content")
            .getJSONObject(0)
            .getString("text")
        assertTrue(text.startsWith("list_instances:中文"))
    }

    @Test
    fun client_read_timeout_does_not_escape() {
        val input = object : InputStream() {
            override fun read(): Int = throw SocketTimeoutException("read timed out")
        }
        assertFalse(server.serveClient(input, ByteArrayOutputStream()))
    }

    @Test
    fun client_reset_during_body_does_not_escape() {
        val header = "Content-Length: 10\r\nAuthorization: Bearer token\r\n\r\n".toByteArray()
        val input = object : InputStream() {
            private var index = 0
            override fun read(): Int =
                if (index < header.size) header[index++].toInt() and 0xff else throw IOException("reset")

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index < header.size) return super.read(b, off, len)
                throw IOException("reset")
            }
        }
        assertFalse(server.serveClient(input, ByteArrayOutputStream()))
    }

    @Test
    fun client_closed_before_response_does_not_escape() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()
        val request = "Content-Length: ${body.size}\r\nAuthorization: Bearer token\r\n\r\n".toByteArray() + body
        val output = object : OutputStream() {
            override fun write(b: Int) = throw SocketException("broken pipe")
        }
        assertFalse(server.serveClient(ByteArrayInputStream(request), output))
    }

    @Test
    fun complete_request_gets_http_response() {
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""".toByteArray()
        val request = "Content-Length: ${body.size}\r\nAuthorization: Bearer token\r\n\r\n".toByteArray() + body
        val output = ByteArrayOutputStream()
        assertTrue(server.serveClient(ByteArrayInputStream(request), output))
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(text.contains("get_operation"))
    }

    @Test
    fun initialize_returns_required_fields() {
        val response = JSONObject(
            server.answer(
                "Bearer token",
                """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05","capabilities":{},"clientInfo":{"name":"t","version":"0"}}}""",
            ),
        )
        val result = response.getJSONObject("result")
        assertTrue(result.get("protocolVersion") is String)
        assertEquals(0, result.getJSONObject("capabilities").getJSONObject("tools").length())
        val info = result.getJSONObject("serverInfo")
        assertEquals("AppSnapshoter", info.getString("name"))
        assertEquals("1.2.3", info.getString("version"))
    }

    @Test
    fun tools_declare_parameters() {
        val response = JSONObject(
            server.answer(
                "Bearer token",
                """{"jsonrpc":"2.0","id":1,"method":"tools/list"}""",
            ),
        )
        val tools = response.getJSONObject("result").getJSONArray("tools")
        fun tool(name: String): JSONObject {
            for (index in 0 until tools.length()) {
                val item = tools.getJSONObject(index)
                if (item.getString("name") == name) return item
            }
            error(name)
        }
        val switchSchema = tool("switch_instance").getJSONObject("inputSchema")
        val properties = switchSchema.getJSONObject("properties")
        assertTrue(properties.has("packageName"))
        assertTrue(properties.has("userId"))
        assertTrue(properties.has("instanceId"))
        assertTrue(properties.has("externalId"))
        val required = List(switchSchema.getJSONArray("required").length()) {
            switchSchema.getJSONArray("required").getString(it)
        }
        assertTrue(required.containsAll(listOf("packageName", "instanceId")))
        val operation = tool("get_operation").getJSONObject("inputSchema")
        val operationRequired = List(operation.getJSONArray("required").length()) {
            operation.getJSONArray("required").getString(it)
        }
        assertTrue(operationRequired.contains("operationId"))
        for (index in 0 until tools.length()) {
            val item = tools.getJSONObject(index)
            assertTrue(item.getString("description").isNotEmpty())
            assertTrue(item.getJSONObject("inputSchema").has("properties"))
        }
    }

    @Test
    fun notification_gets_202_without_body() {
        val body = """{"jsonrpc":"2.0","method":"notifications/initialized"}""".toByteArray()
        val request = "Content-Length: ${body.size}\r\nAuthorization: Bearer token\r\n\r\n".toByteArray() + body
        val output = ByteArrayOutputStream()
        assertTrue(server.serveClient(ByteArrayInputStream(request), output))
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.startsWith("HTTP/1.1 202"))
        val headEnd = text.indexOf("\r\n\r\n")
        assertTrue(headEnd >= 0)
        assertEquals("", text.substring(headEnd + 4))
    }

    @Test
    fun slow_header_hits_total_deadline() {
        var now = 1_000_000L
        var reads = 0
        val input = object : InputStream() {
            override fun read(): Int {
                reads += 1
                now += 9_000L
                return 'A'.code
            }
        }
        assertFalse(
            server.serveClient(
                input,
                ByteArrayOutputStream(),
                acceptedAtMs = 1_000_000L,
                nowMs = { now },
            ),
        )
        assertTrue(reads in 1..2)
    }

    @Test
    fun unauthorized_header_skips_body() {
        val header = "Content-Length: 4\r\nAuthorization: Bearer wrong\r\n\r\n".toByteArray()
        var index = 0
        var bodyRead = false
        val input = object : InputStream() {
            override fun read(): Int {
                if (index >= header.size) {
                    bodyRead = true
                    throw IOException("body")
                }
                return header[index++].toInt() and 0xff
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                bodyRead = true
                throw IOException("body")
            }
        }
        val output = ByteArrayOutputStream()
        assertTrue(server.serveClient(input, output))
        assertFalse(bodyRead)
        assertTrue(output.toString(Charsets.UTF_8.name()).contains("unauthorized"))
    }

    @Test
    fun expired_queue_entry_is_closed() {
        assertTrue(McpInstanceServer.queuedClientExpired(0L, 10_000L))
        assertFalse(McpInstanceServer.queuedClientExpired(0L, 9_999L))
    }

}
