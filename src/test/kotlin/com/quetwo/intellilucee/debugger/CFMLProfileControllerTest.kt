package com.quetwo.intellilucee.debugger

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(JUnit4::class)
class CFMLProfileControllerTest {

    private fun sendDapFrame(output: PipedOutputStream, json: String) {
        val bytes = json.toByteArray(StandardCharsets.UTF_8)
        output.write("Content-Length: ${bytes.size}\r\n\r\n".toByteArray(StandardCharsets.US_ASCII))
        output.write(bytes)
        output.flush()
    }

    private fun readDapFrame(input: InputStream): JsonObject {
        var contentLength = -1
        while (true) {
            val line = readLine(input) ?: throw IllegalStateException("DAP stream closed before a message")
            if (line.isEmpty()) break
            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = line.substringAfter(':').trim().toInt()
            }
        }
        require(contentLength >= 0) { "DAP message has no Content-Length" }
        val body = ByteArray(contentLength)
        var total = 0
        while (total < contentLength) {
            val read = input.read(body, total, contentLength - total)
            if (read < 0) throw IllegalStateException("DAP stream closed in the middle of a message")
            total += read
        }
        return JsonParser.parseString(String(body, StandardCharsets.UTF_8)).asJsonObject
    }

    private fun readLine(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val value = input.read()
            if (value < 0) return if (bytes.size() == 0) null else String(bytes.toByteArray(), StandardCharsets.US_ASCII)
            if (value == '\n'.code) return String(bytes.toByteArray(), StandardCharsets.US_ASCII)
            if (value != '\r'.code) bytes.write(value)
        }
    }

    private fun response(request: JsonObject, serverSequence: Int, body: String = "{}") =
        """{"seq":$serverSequence,"type":"response","request_seq":${request.get("seq").asInt},"command":"${request.get("command").asString}","success":true,"body":$body}"""

    @Test
    fun testCaptureCorrelatesSnapshotAndIgnoresUnrelatedMessages() {
        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientOut)
        val client = CFMLDapClient(customInputStream = clientIn, customOutputStream = clientOut)
        val resultLatch = CountDownLatch(1)
        val error = AtomicReference<String?>()
        val result = AtomicReference<CFMLProfileResult?>()
        lateinit var controller: CFMLProfileController
        controller = CFMLProfileController(
            client,
            listOf(PathTransform("/ide", "/remote")),
            pollIntervalMillis = 10,
            snapshotTimeoutMillis = 2_000,
            onResultChanged = { path ->
                controller.resultFor(path, 42L)?.let {
                    result.set(it)
                    resultLatch.countDown()
                }
            },
            onError = error::set
        )
        client.startListening()

        val started = controller.start("/ide/index.cfm", 42L)
        val startRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileStart", startRequest.get("command").asString)
        assertTrue(startRequest.getAsJsonObject("arguments").entrySet().isEmpty())
        sendDapFrame(serverOut, response(startRequest, 100, """{"captureId":"capture-1"}"""))
        assertEquals("capture-1", started.get(5, TimeUnit.SECONDS))

        val snapshotRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileSnapshot", snapshotRequest.get("command").asString)
        val snapshotArguments = snapshotRequest.getAsJsonObject("arguments")
        assertEquals("capture-1", snapshotArguments.get("captureId").asString)
        val correlationId = snapshotArguments.get("correlationId").asString
        assertTrue(correlationId.isNotBlank())

        val unrelatedFuture = client.sendRequest("threads")
        val unrelatedRequest = readDapFrame(serverIn)
        assertEquals("threads", unrelatedRequest.get("command").asString)
        sendDapFrame(serverOut, response(unrelatedRequest, 101, """{"threads":[]}"""))
        assertTrue(unrelatedFuture.get(5, TimeUnit.SECONDS).success)

        sendDapFrame(
            serverOut,
            """{"seq":102,"type":"event","event":"lucee/profile","body":{"captureId":"other-capture","correlationId":"$correlationId","requests":[]}}"""
        )
        sendDapFrame(
            serverOut,
            """{"seq":103,"type":"event","event":"lucee/profile","body":{"captureId":"capture-1","correlationId":"$correlationId","evictedRequests":1,"requests":[{"requestId":"request-1","threadId":1,"lines":[{"source":{"path":"/remote/index.cfm"},"startLine":4,"endLine":4,"count":2,"durationNanos":1500000},{"source":{"path":"/remote/include.cfm"},"startLine":8,"endLine":9,"count":1,"durationNanos":9000000}],"queries":[{"sql":"SELECT secret_value"}]}]}}"""
        )
        assertNull(result.get())
        sendDapFrame(serverOut, response(snapshotRequest, 104))

        assertTrue(resultLatch.await(5, TimeUnit.SECONDS))
        assertNull(error.get())
        assertEquals("/ide/index.cfm", result.get()?.lines?.single()?.sourcePath)
        assertEquals(4, result.get()?.lines?.single()?.startLine)
        assertEquals(1_500_000L, result.get()?.lines?.single()?.durationNanos)
        assertEquals(1, result.get()?.evictedRequests)
        assertFalse(result.get().toString().contains("SELECT"))

        val stopRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileStop", stopRequest.get("command").asString)
        assertEquals("capture-1", stopRequest.getAsJsonObject("arguments").get("captureId").asString)
        sendDapFrame(serverOut, response(stopRequest, 105))

        controller.close()
        client.close()
    }

    @Test
    fun testStartFailureIsReported() {
        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientOut)
        val client = CFMLDapClient(customInputStream = clientIn, customOutputStream = clientOut)
        val errorLatch = CountDownLatch(1)
        val reportedError = AtomicReference<String?>()
        val controller = CFMLProfileController(client, onError = {
            reportedError.set(it)
            errorLatch.countDown()
        })
        client.startListening()

        val started = controller.start("/ide/index.cfm", 1L)
        val startRequest = readDapFrame(serverIn)
        sendDapFrame(
            serverOut,
            """{"seq":100,"type":"response","request_seq":${startRequest.get("seq").asInt},"command":"lucee/profileStart","success":false,"message":"Profiling is not supported in agent mode"}"""
        )

        try {
            started.get(5, TimeUnit.SECONDS)
            throw AssertionError("Expected the profile start request to fail")
        } catch (expected: ExecutionException) {
            assertTrue(expected.cause is DapException)
        }
        assertTrue(errorLatch.await(5, TimeUnit.SECONDS))
        assertTrue(reportedError.get()?.contains("not supported") == true)
        assertFalse(controller.isCapturing)

        controller.close()
        client.close()
    }

    @Test
    fun testSnapshotFailureStopsCaptureAndIsReported() {
        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientOut)
        val client = CFMLDapClient(customInputStream = clientIn, customOutputStream = clientOut)
        val errorLatch = CountDownLatch(1)
        val reportedError = AtomicReference<String?>()
        val controller = CFMLProfileController(
            client,
            pollIntervalMillis = 10,
            onError = {
                reportedError.set(it)
                errorLatch.countDown()
            }
        )
        client.startListening()

        val started = controller.start("/ide/index.cfm", 1L)
        val startRequest = readDapFrame(serverIn)
        sendDapFrame(serverOut, response(startRequest, 100, """{"captureId":"capture-snapshot-error"}"""))
        assertEquals("capture-snapshot-error", started.get(5, TimeUnit.SECONDS))

        val snapshotRequest = readDapFrame(serverIn)
        sendDapFrame(
            serverOut,
            """{"seq":101,"type":"response","request_seq":${snapshotRequest.get("seq").asInt},"command":"lucee/profileSnapshot","success":false,"message":"Could not copy request profile data"}"""
        )
        assertTrue(errorLatch.await(5, TimeUnit.SECONDS))
        assertTrue(reportedError.get()?.contains("Could not copy") == true)
        assertFalse(controller.isCapturing)

        val stopRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileStop", stopRequest.get("command").asString)
        assertEquals("capture-snapshot-error", stopRequest.getAsJsonObject("arguments").get("captureId").asString)
        sendDapFrame(serverOut, response(stopRequest, 102))

        controller.close()
        client.close()
    }

    @Test
    fun testCancelStopsCaptureAndIgnoresLateSnapshot() {
        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientOut)
        val client = CFMLDapClient(customInputStream = clientIn, customOutputStream = clientOut)
        val controller = CFMLProfileController(
            client,
            pollIntervalMillis = 10,
            snapshotTimeoutMillis = 2_000
        )
        client.startListening()

        val started = controller.start("/ide/index.cfm", 7L)
        val startRequest = readDapFrame(serverIn)
        sendDapFrame(serverOut, response(startRequest, 100, """{"captureId":"capture-cancel"}"""))
        assertEquals("capture-cancel", started.get(5, TimeUnit.SECONDS))
        val snapshotRequest = readDapFrame(serverIn)
        val correlationId = snapshotRequest.getAsJsonObject("arguments").get("correlationId").asString

        controller.cancel()
        assertFalse(controller.isCapturing)
        val stopRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileStop", stopRequest.get("command").asString)
        sendDapFrame(serverOut, response(stopRequest, 101))
        sendDapFrame(
            serverOut,
            """{"seq":102,"type":"event","event":"lucee/profile","body":{"captureId":"capture-cancel","correlationId":"$correlationId","requests":[{"lines":[{"source":{"path":"/ide/index.cfm"},"startLine":1,"endLine":1,"count":1,"durationNanos":1000}]}]}}"""
        )
        sendDapFrame(serverOut, response(snapshotRequest, 103))
        Thread.sleep(100)
        assertNull(controller.resultFor("/ide/index.cfm", 7L))

        controller.close()
        client.close()
    }
    @Test
    fun testCancelBeforeStartResponseStopsLateCapture() {
        val serverOut = PipedOutputStream()
        val clientIn = PipedInputStream(serverOut)
        val clientOut = PipedOutputStream()
        val serverIn = PipedInputStream(clientOut)
        val client = CFMLDapClient(customInputStream = clientIn, customOutputStream = clientOut)
        val controller = CFMLProfileController(client)
        client.startListening()
        val started = controller.start("/ide/index.cfm", 7L)
        val startRequest = readDapFrame(serverIn)
        controller.cancel()
        assertFalse(controller.isCapturing)
        sendDapFrame(serverOut, response(startRequest, 100, """{"captureId":"late-capture"}"""))
        try {
            started.get(5, TimeUnit.SECONDS)
            throw AssertionError("Expected the late profile start to be canceled")
        } catch (_: java.util.concurrent.CancellationException) {
        } catch (_: ExecutionException) {
        }
        val stopRequest = readDapFrame(serverIn)
        assertEquals("lucee/profileStop", stopRequest.get("command").asString)
        assertEquals("late-capture", stopRequest.getAsJsonObject("arguments").get("captureId").asString)
        sendDapFrame(serverOut, response(stopRequest, 101))
        controller.close()
        client.close()
    }
}