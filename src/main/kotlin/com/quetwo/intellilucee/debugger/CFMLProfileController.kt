package com.quetwo.intellilucee.debugger

import com.google.gson.JsonObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class CFMLProfileController @JvmOverloads constructor(
    private val dapClient: CFMLDapClient,
    private val pathTransforms: List<PathTransform> = emptyList(),
    private val pollIntervalMillis: Long = 500,
    private val snapshotTimeoutMillis: Long = 5_000,
    private val onResultChanged: (String) -> Unit = {},
    private val onError: (String) -> Unit = {},
    private val onWarning: (String) -> Unit = {}
) : AutoCloseable {

    private data class PendingSnapshot(
        val correlationId: String,
        var responseReceived: Boolean = false,
        var event: CFMLProfileEvent? = null,
        var timeout: ScheduledFuture<*>? = null
    )

    private data class Capture(
        val generation: Long,
        val targetPath: String,
        val documentModificationStamp: Long,
        var captureId: String? = null,
        var pending: PendingSnapshot? = null,
        var pollTask: ScheduledFuture<*>? = null,
        var lossWarningShown: Boolean = false
    )

    private val lock = Any()
    private val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "CFML-Profile-Poller").apply { isDaemon = true }
    }

    private var generation = 0L
    private var activeCapture: Capture? = null
    private var lastResult: CFMLProfileResult? = null
    @Volatile
    private var closed = false

    val isCapturing: Boolean
        get() = synchronized(lock) { activeCapture != null }

    init {
        dapClient.onProfile = ::receiveProfileEvent
    }

    fun isCapturingDocument(path: String): Boolean = synchronized(lock) {
        activeCapture?.let { profilePathsMatch(it.targetPath, path, pathTransforms) } ?: false
    }

    fun resultFor(path: String, documentModificationStamp: Long): CFMLProfileResult? {
        var invalidatedPath: String? = null
        val result = synchronized(lock) {
            val current = lastResult ?: return null
            if (!profilePathsMatch(current.targetPath, path, pathTransforms)) return null
            if (current.documentModificationStamp != documentModificationStamp) {
                lastResult = null
                invalidatedPath = current.targetPath
                null
            } else {
                current
            }
        }
        invalidatedPath?.let(onResultChanged)
        return result
    }

    fun start(targetPath: String, documentModificationStamp: Long): CompletableFuture<String> {
        if (targetPath.isBlank()) {
            return CompletableFuture.failedFuture(IllegalArgumentException("A document path is required for profiling"))
        }

        var previousCaptureId: String? = null
        var previousPath: String? = null
        val token: Long
        synchronized(lock) {
            if (closed) return CompletableFuture.failedFuture(IllegalStateException("Profiling is no longer available"))
            previousCaptureId = activeCapture?.captureId
            previousPath = activeCapture?.targetPath ?: lastResult?.targetPath
            activeCapture?.pending?.timeout?.cancel(false)
            activeCapture?.pollTask?.cancel(false)
            token = ++generation
            activeCapture = Capture(token, targetPath, documentModificationStamp)
            lastResult = null
        }

        previousCaptureId?.let { stopCapture(it, reportError = false) }
        previousPath?.let(onResultChanged)
        if (previousPath?.let { !profilePathsMatch(it, targetPath, pathTransforms) } != false) {
            onResultChanged(targetPath)
        }

        val started = CompletableFuture<String>()
        val request = try {
            dapClient.profileStart()
        } catch (error: Exception) {
            failCapture(token, error)
            started.completeExceptionally(error)
            return started
        }
        request.whenComplete { response, error ->
            if (error != null) {
                failCapture(token, error)
                started.completeExceptionally(unwrap(error))
                return@whenComplete
            }

            val captureId = response.body?.get("captureId")?.asStringOrNull()?.takeIf { it.isNotBlank() }
            if (captureId == null) {
                val failure = IOException("The DAP server did not return a profiling capture ID")
                failCapture(token, failure)
                started.completeExceptionally(failure)
                return@whenComplete
            }

            val stale = synchronized(lock) {
                val capture = activeCapture
                if (!closed && capture?.generation == token) {
                    capture.captureId = captureId
                    false
                } else {
                    true
                }
            }
            if (stale) {
                stopCapture(captureId, reportError = false)
                started.completeExceptionally(CancellationException("Profiling was canceled before it started"))
            } else {
                started.complete(captureId)
                scheduleSnapshot(token, 0)
            }
        }
        return started
    }

    fun cancel() {
        val capture: Capture?
        var path: String? = null
        synchronized(lock) {
            capture = activeCapture
            path = capture?.targetPath ?: lastResult?.targetPath
            capture?.pending?.timeout?.cancel(false)
            capture?.pollTask?.cancel(false)
            activeCapture = null
            lastResult = null
            generation++
        }
        capture?.captureId?.let { stopCapture(it, reportError = true) }
        path?.let(onResultChanged)
    }

    private fun receiveProfileEvent(body: JsonObject?) {
        val event = CFMLProfileEvent.fromJson(body) ?: return
        var completedSnapshot: Pair<Long, CFMLProfileEvent>? = null
        synchronized(lock) {
            val capture = activeCapture ?: return
            if (capture.captureId != event.captureId) return
            val pending = capture.pending ?: return
            if (pending.correlationId != event.correlationId) return
            pending.event = event
            if (pending.responseReceived) {
                pending.timeout?.cancel(false)
                capture.pending = null
                completedSnapshot = capture.generation to event
            }
        }
        completedSnapshot?.let { processSnapshot(it.first, it.second) }
    }

    private fun scheduleSnapshot(token: Long, delayMillis: Long) {
        val task = try {
            scheduler.schedule({ sendSnapshot(token) }, delayMillis, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            return
        }
        synchronized(lock) {
            val capture = activeCapture
            if (capture?.generation == token) {
                capture.pollTask = task
            } else {
                task.cancel(false)
            }
        }
    }

    private fun sendSnapshot(token: Long) {
        val captureAndPending = synchronized(lock) {
            val capture = activeCapture ?: return
            val captureId = capture.captureId ?: return
            if (capture.generation != token || capture.pending != null) return
            val pending = PendingSnapshot(UUID.randomUUID().toString())
            capture.pending = pending
            capture to (captureId to pending)
        }
        val capture = captureAndPending.first
        val captureId = captureAndPending.second.first
        val pending = captureAndPending.second.second

        val timeout = scheduler.schedule({
            val timedOut = synchronized(lock) {
                val current = activeCapture
                current?.generation == token && current.pending === pending
            }
            if (timedOut) failCapture(token, IOException("Timed out waiting for a Lucee profiling snapshot event"))
        }, snapshotTimeoutMillis, TimeUnit.MILLISECONDS)
        synchronized(lock) {
            if (activeCapture?.generation == token && capture.pending === pending) {
                pending.timeout = timeout
            } else {
                timeout.cancel(false)
            }
        }

        val request = try {
            dapClient.profileSnapshot(captureId, pending.correlationId)
        } catch (error: Exception) {
            timeout.cancel(false)
            failCapture(token, error)
            return
        }
        request.whenComplete { response, error ->
            if (error != null) {
                timeout.cancel(false)
                failCapture(token, error)
            } else if (response.command != "lucee/profileSnapshot") {
                timeout.cancel(false)
                failCapture(token, IOException("Unexpected response to Lucee profiling snapshot"))
            } else {
                snapshotResponseReceived(token, pending)
            }
        }
    }

    private fun snapshotResponseReceived(token: Long, expected: PendingSnapshot) {
        var completedSnapshot: CFMLProfileEvent? = null
        synchronized(lock) {
            val capture = activeCapture ?: return
            val pending = capture.pending ?: return
            if (capture.generation != token || pending !== expected) return
            pending.responseReceived = true
            if (pending.event != null) {
                pending.timeout?.cancel(false)
                capture.pending = null
                completedSnapshot = pending.event
            }
        }
        completedSnapshot?.let { processSnapshot(token, it) }
    }

    private fun processSnapshot(token: Long, event: CFMLProfileEvent) {
        val capture = synchronized(lock) {
            activeCapture?.takeIf { it.generation == token && it.captureId == event.captureId }
        } ?: return

        val matchingRequest = event.requests.firstOrNull { request ->
            request.lines.any { line ->
                val sourcePath = line.sourcePath
                sourcePath != null && profilePathsMatch(sourcePath, capture.targetPath, pathTransforms)
            }
        }

        if (matchingRequest == null) {
            var reportDataLoss = false
            synchronized(lock) {
                val current = activeCapture
                val truncatedRequests = event.requests.count { it.linesTruncated }
                if (current?.generation == token &&
                    (event.evictedRequests > 0 || truncatedRequests > 0) &&
                    !current.lossWarningShown
                ) {
                    current.lossWarningShown = true
                    reportDataLoss = true
                }
            }
            if (reportDataLoss) {
                val details = mutableListOf<String>()
                if (event.evictedRequests > 0) details.add("${event.evictedRequests} completed request(s) were evicted")
                if (event.requests.any { it.linesTruncated }) details.add("one or more request line lists were truncated")
                onWarning("Lucee profiling data is incomplete: ${details.joinToString("; ")}; the target document may be among the lost data.")
            }
            scheduleSnapshot(token, pollIntervalMillis)
            return
        }

        val result = CFMLProfileResult(
            targetPath = capture.targetPath,
            documentModificationStamp = capture.documentModificationStamp,
            lines = matchingRequest.lines.mapNotNull { line ->
                val sourcePath = line.sourcePath ?: return@mapNotNull null
                if (!profilePathsMatch(sourcePath, capture.targetPath, pathTransforms)) {
                    return@mapNotNull null
                }
                line.copy(sourcePath = PathMapper.toIdePath(sourcePath, pathTransforms))
            },
            evictedRequests = event.evictedRequests,
            linesTruncated = matchingRequest.linesTruncated
        )

        val captureId = synchronized(lock) {
            val current = activeCapture
            if (current?.generation != token) return
            current.pending?.timeout?.cancel(false)
            current.pollTask?.cancel(false)
            activeCapture = null
            lastResult = result
            current.captureId
        }
        captureId?.let { stopCapture(it, reportError = true) }
        onResultChanged(capture.targetPath)
        if (result.evictedRequests > 0 || result.linesTruncated) {
            val details = mutableListOf<String>()
            if (result.evictedRequests > 0) details.add("${result.evictedRequests} completed request(s) were evicted")
            if (result.linesTruncated) details.add("the target request's line records were truncated")
            onWarning("Lucee profiling data is incomplete: ${details.joinToString("; ")}.")
        }
    }

    private fun failCapture(token: Long, error: Throwable) {
        val capture = synchronized(lock) {
            val current = activeCapture
            if (current?.generation != token) return
            current.pending?.timeout?.cancel(false)
            current.pollTask?.cancel(false)
            activeCapture = null
            lastResult = null
            current
        }
        capture.captureId?.let { stopCapture(it, reportError = false) }
        onResultChanged(capture.targetPath)
        onError(unwrap(error).message ?: "Lucee profiling failed")
    }

    private fun stopCapture(captureId: String, reportError: Boolean) {
        val request = try {
            dapClient.profileStop(captureId)
        } catch (error: Exception) {
            if (reportError) onError(unwrap(error).message ?: "Could not stop Lucee profiling")
            return
        }
        request.whenComplete { _, error ->
            if (reportError && error != null) onError(unwrap(error).message ?: "Could not stop Lucee profiling")
        }
    }

    private fun unwrap(error: Throwable): Throwable =
        if ((error is CompletionException || error is java.util.concurrent.ExecutionException) && error.cause != null) {
            unwrap(error.cause!!)
        } else {
            error
        }

    override fun close() {
        val capture: Capture?
        synchronized(lock) {
            if (closed) return
            closed = true
            capture = activeCapture
            capture?.pending?.timeout?.cancel(false)
            capture?.pollTask?.cancel(false)
            activeCapture = null
            lastResult = null
            generation++
        }
        capture?.captureId?.let { stopCapture(it, reportError = false) }
        capture?.targetPath?.let(onResultChanged)
        scheduler.shutdownNow()
    }
}