package com.quetwo.intellilucee.debugger

import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class CFMLProfileLineSpan(
    val sourcePath: String?,
    val startLine: Int,
    val endLine: Int,
    val count: Long,
    val durationNanos: Long
)

data class CFMLProfileRequest(
    val lines: List<CFMLProfileLineSpan>,
    val linesTruncated: Boolean
)

data class CFMLProfileEvent(
    val captureId: String,
    val correlationId: String,
    val requests: List<CFMLProfileRequest>,
    val evictedRequests: Int
) {
    companion object {
        fun fromJson(json: JsonObject?): CFMLProfileEvent? {
            json ?: return null
            val captureId = json.get("captureId")?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val correlationId = json.get("correlationId")?.asStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val requests = json.getAsJsonArray("requests")?.mapNotNull { element ->
                if (!element.isJsonObject) return@mapNotNull null
                val request = element.asJsonObject
                val lines = request.getAsJsonArray("lines")?.mapNotNull { lineElement ->
                    if (!lineElement.isJsonObject) return@mapNotNull null
                    val line = lineElement.asJsonObject
                    val sourcePath = line.getAsJsonObject("source")?.get("path")?.asStringOrNull()
                    CFMLProfileLineSpan(
                        sourcePath = sourcePath,
                        startLine = line.get("startLine")?.asIntOrNull() ?: 0,
                        endLine = line.get("endLine")?.asIntOrNull() ?: 0,
                        count = line.get("count")?.asLongOrNull() ?: 0L,
                        durationNanos = line.get("durationNanos")?.asLongOrNull() ?: 0L
                    )
                } ?: emptyList()
                CFMLProfileRequest(
                    lines = lines,
                    linesTruncated = request.get("linesTruncated")?.asBooleanOrNull() ?: false
                )
            } ?: emptyList()
            return CFMLProfileEvent(
                captureId,
                correlationId,
                requests,
                (json.get("evictedRequests")?.asIntOrNull() ?: 0).coerceAtLeast(0)
            )
        }

        fun parse(json: String): CFMLProfileEvent? = try {
            fromJson(JsonParser.parseString(json).asJsonObject)
        } catch (_: Exception) {
            null
        }
    }
}

data class CFMLProfileResult(
    val targetPath: String,
    val documentModificationStamp: Long,
    val lines: List<CFMLProfileLineSpan>,
    val evictedRequests: Int,
    val linesTruncated: Boolean
)

internal fun profilePathsMatch(firstPath: String, secondPath: String, pathTransforms: List<PathTransform> = emptyList()): Boolean {
    if (firstPath.isBlank() || secondPath.isBlank()) return false
    val first = normalizeProfilePath(PathMapper.toIdePath(firstPath, pathTransforms))
    val second = normalizeProfilePath(PathMapper.toIdePath(secondPath, pathTransforms))
    val ignoreCase = isWindowsProfilePath(first) || isWindowsProfilePath(second)
    return first.equals(second, ignoreCase = ignoreCase)
}

private fun normalizeProfilePath(path: String): String = path.replace('\\', '/').trimEnd('/').ifEmpty { "/" }

private fun isWindowsProfilePath(path: String): Boolean =
    (path.length >= 2 && path[1] == ':' && path[0].isLetter()) || path.startsWith("//")