package com.quetwo.intellilucee.editor

import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.ui.Messages
import com.intellij.xdebugger.XDebuggerManager
import com.quetwo.intellilucee.debugger.CFMLDapDebugProcess

class CFMLProfileThisDocumentAction : AnAction() {
    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        val editor = event.getData(CommonDataKeys.EDITOR) ?: return
        val file = event.getData(CommonDataKeys.VIRTUAL_FILE) ?: return
        val process = activeLuceeDebugProcess(project) ?: return

        process.profileController.start(file.path, editor.document.modificationStamp).thenAccept {
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) {
                    Messages.showInfoMessage(
                        project,
                        "Profiling is active. Execute this document to collect its completed request.",
                        "Lucee Profiling"
                    )
                }
            }
        }
    }

    override fun update(event: AnActionEvent) {
        val project = event.project
        val editor = event.getData(CommonDataKeys.EDITOR)
        val file = event.getData(CommonDataKeys.VIRTUAL_FILE)
        val process = project?.let(::activeLuceeDebugProcess)
        val isCfml = file?.extension?.lowercase() in setOf("cfm", "cfml", "cfc", "cfs")
        event.presentation.isEnabledAndVisible = process != null && editor != null && isCfml && !process.profileController.isCapturing
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

class CFMLCancelProfileAction : AnAction() {
    override fun actionPerformed(event: AnActionEvent) {
        val project = event.project ?: return
        activeLuceeDebugProcess(project)?.profileController?.cancel()
    }

    override fun update(event: AnActionEvent) {
        val project = event.project
        val file = event.getData(CommonDataKeys.VIRTUAL_FILE)
        val process = project?.let(::activeLuceeDebugProcess)
        val isCfml = file?.extension?.lowercase() in setOf("cfm", "cfml", "cfc", "cfs")
        event.presentation.isEnabledAndVisible = process != null && file != null && isCfml &&
            process.profileController.isCapturingDocument(file.path)
    }

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT
}

private fun activeLuceeDebugProcess(project: com.intellij.openapi.project.Project): CFMLDapDebugProcess? =
    XDebuggerManager.getInstance(project).currentSession?.debugProcess as? CFMLDapDebugProcess