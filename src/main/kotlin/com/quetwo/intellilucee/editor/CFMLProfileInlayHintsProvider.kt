package com.quetwo.intellilucee.editor

import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.editor.Editor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.xdebugger.XDebuggerManager
import com.quetwo.intellilucee.debugger.CFMLDapDebugProcess
import com.quetwo.intellilucee.debugger.CFMLProfileLineSpan
import com.quetwo.intellilucee.debugger.CFMLProfileResult
import com.quetwo.intellilucee.debugger.profilePathsMatch
import com.quetwo.intellilucee.psi.CFMLPsiUtil
import java.util.Locale

class CFMLProfileInlayHintsProvider : InlayHintsProvider {

    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (!CFMLPsiUtil.isCFMLFile(file)) return null
        val path = file.virtualFile?.path ?: return null
        val process = XDebuggerManager.getInstance(file.project).currentSession?.debugProcess as? CFMLDapDebugProcess
            ?: return null
        val result = process.profileController.resultFor(path, editor.document.modificationStamp) ?: return null
        val hints = buildHints(file.text, path, editor.document.modificationStamp, result)
        if (hints.isEmpty()) return null

        return object : SharedBypassCollector {
            override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
                if (element != file) return
                for (hint in hints) {
                    sink.addPresentation(
                        InlineInlayPosition(hint.offset, true),
                        null,
                        hint.tooltip,
                        HintFormat.default
                    ) {
                        text(hint.text)
                    }
                }
            }
        }
    }

    companion object {
        internal fun buildHints(
            fileText: String,
            targetPath: String,
            documentModificationStamp: Long,
            result: CFMLProfileResult
        ): List<CFMLProfileInlayHint> {
            if (result.documentModificationStamp != documentModificationStamp ||
                !profilePathsMatch(result.targetPath, targetPath)
            ) return emptyList()

            val lineStarts = mutableListOf(0)
            fileText.forEachIndexed { index, char -> if (char == '\n') lineStarts.add(index + 1) }
            return result.lines.mapNotNull { span ->
                val startLine = span.startLine
                val endLine = span.endLine
                if (span.sourcePath == null || !profilePathsMatch(span.sourcePath, targetPath) ||
                    startLine < 1 || endLine < startLine || endLine > lineStarts.size ||
                    span.count < 0 || span.durationNanos < 0
                ) return@mapNotNull null

                val lineStart = lineStarts[startLine - 1]
                val newline = fileText.indexOf('\n', lineStart)
                val offset = if (newline < 0) fileText.length else if (newline > lineStart && fileText[newline - 1] == '\r') newline - 1 else newline
                val duration = formatDuration(span.durationNanos)
                val range = if (startLine == endLine) "" else " (lines $startLine-$endLine)"
                CFMLProfileInlayHint(
                    offset,
                    "$duration inclusive / ${span.count}x$range",
                    "Inclusive Lucee execution-span duration$range; this is not an individual-statement timing."
                )
            }.sortedBy { it.offset }
        }

        private fun formatDuration(durationNanos: Long): String =
            if (durationNanos < 1_000_000L) {
                String.format(Locale.ROOT, "%.1f us", durationNanos / 1_000.0)
            } else {
                String.format(Locale.ROOT, "%.2f ms", durationNanos / 1_000_000.0)
            }
    }
}

internal data class CFMLProfileInlayHint(val offset: Int, val text: String, val tooltip: String)
