package com.quetwo.intellilucee.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.quetwo.intellilucee.settings.CFMLGlobalSettings
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

@Service(Service.Level.PROJECT)
class CFMLMcpProjectService(private val project: Project) : Disposable
{
    private val generation = AtomicLong()

    fun refresh()
    {
        val requestGeneration = generation.incrementAndGet()
        val settings = CFMLGlobalSettings.getInstance().state
        val releaseVersion = settings.lspReleaseVersion.trim().ifEmpty { CFMLLspReleaseProvider.LATEST }

        ApplicationManager.getApplication().executeOnPooledThread {
            try
            {
                if (!isCurrent(requestGeneration, releaseVersion))
                {
                    return@executeOnPooledThread
                }

                val executable = try
                {
                    CFMLLspClientDescriptor.resolveLspExecutablePath(project)
                }
                catch (exception: Exception)
                {
                    LOG.warn("Failed to resolve the CFML MCP executable for ${project.name}", exception)
                    null
                }
                if (!isCurrent(requestGeneration, releaseVersion))
                {
                    return@executeOnPooledThread
                }

                updateConfiguration(executable, requestGeneration, releaseVersion)
            }
            catch (exception: Exception)
            {
                LOG.warn("Failed to update the MCP registry for ${project.name}", exception)
            }
        }
    }

    private fun isCurrent(requestGeneration: Long, releaseVersion: String): Boolean
    {
        if (project.isDisposed || generation.get() != requestGeneration)
        {
            return false
        }

        val settings = CFMLGlobalSettings.getInstance().state
        return settings.lspReleaseVersion.trim().ifEmpty { CFMLLspReleaseProvider.LATEST } == releaseVersion
    }

    private fun updateConfiguration(
        executable: Path?,
        requestGeneration: Long,
        releaseVersion: String
    )
    {
        val configFile = Path.of(System.getProperty("user.home"))
            .resolve(".jetbrains")
            .resolve("mcp")
            .resolve("mcp.json")
        synchronized(fileLocks.computeIfAbsent(configFile) { Any() })
        {
            if (!isCurrent(requestGeneration, releaseVersion))
            {
                return
            }

            val existingJson = if (Files.isRegularFile(configFile)) Files.readString(configFile) else null
            val updatedJson = CFMLMcpConfiguration.upsert(existingJson, executable)
            if (updatedJson != null && isCurrent(requestGeneration, releaseVersion))
            {
                writeAtomically(configFile, updatedJson)
            }
        }
    }

    private fun writeAtomically(configFile: Path, content: String)
    {
        val parent = configFile.parent
        Files.createDirectories(parent)
        val temporaryFile = Files.createTempFile(parent, "mcp.json-", ".tmp")
        try
        {
            Files.writeString(temporaryFile, content, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            try
            {
                Files.move(temporaryFile, configFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            catch (_: AtomicMoveNotSupportedException)
            {
                Files.move(temporaryFile, configFile, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        finally
        {
            Files.deleteIfExists(temporaryFile)
        }
    }

    override fun dispose()
    {
        generation.incrementAndGet()
    }

    companion object
    {
        private val LOG = Logger.getInstance(CFMLMcpProjectService::class.java)
        private val fileLocks = ConcurrentHashMap<Path, Any>()

        fun refreshOpenProjects()
        {
            ProjectManager.getInstance().openProjects
                .filterNot { it.isDisposed }
                .forEach { it.getService(CFMLMcpProjectService::class.java).refresh() }
        }
    }
}

class CFMLMcpProjectActivity : com.intellij.openapi.startup.ProjectActivity
{
    override suspend fun execute(project: Project)
    {
        project.getService(CFMLMcpProjectService::class.java).refresh()
    }
}