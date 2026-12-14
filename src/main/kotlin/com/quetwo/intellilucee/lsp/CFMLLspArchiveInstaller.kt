package com.quetwo.intellilucee.lsp

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.pathString

internal object CFMLLspArchiveInstaller
{
    private const val INSTALLATIONS_DIRECTORY = "installations"

    internal data class CachedExecutable(val path: Path, val legacy: Boolean)

    fun installArchive(
        lspDirectory: Path,
        archiveName: String,
        expectedExecutableName: String,
        windows: Boolean,
        download: (Path) -> Unit
    ): Path
    {
        Files.createDirectories(lspDirectory)
        val archive = Files.createTempFile(lspDirectory, "clif-archive-", "-$archiveName")
        try
        {
            download(archive)
            val digest = sha256(archive)
            val installationsDirectory = lspDirectory.resolve(INSTALLATIONS_DIRECTORY)
            Files.createDirectories(installationsDirectory)
            val installation = installationsDirectory.resolve("$expectedExecutableName-$digest")
            if (Files.isDirectory(installation))
            {
                return findExecutable(installation, expectedExecutableName, windows)
                    ?: error("CFML LSP executable was not found in existing installation ${installation.pathString}")
            }

            val stagingDirectory = Files.createTempDirectory(installationsDirectory, ".staging-")
            try
            {
                extractArchive(archive, archiveName, stagingDirectory)
                val stagedExecutable = findExecutable(stagingDirectory, expectedExecutableName, windows)
                    ?: error("CFML LSP executable was not found after extraction in ${stagingDirectory.pathString}")
                if (!windows)
                {
                    stagedExecutable.toFile().setExecutable(true)
                }

                publish(stagingDirectory, installation)
                return findExecutable(installation, expectedExecutableName, windows)
                    ?: error("CFML LSP executable was not found in published installation ${installation.pathString}")
            }
            finally
            {
                deleteRecursively(stagingDirectory)
            }
        }
        finally
        {
            Files.deleteIfExists(archive)
        }
    }

    fun findCachedExecutable(
        lspDirectory: Path,
        legacyDirectory: Path?,
        executableNames: List<String>,
        windows: Boolean
    ): CachedExecutable?
    {
        for (name in executableNames)
        {
            val direct = lspDirectory.resolve(name)
            if (direct.isRegularFile())
            {
                return CachedExecutable(direct, legacy = false)
            }
        }

        val installationsDirectory = lspDirectory.resolve(INSTALLATIONS_DIRECTORY)
        if (Files.isDirectory(installationsDirectory))
        {
            val installations = Files.list(installationsDirectory).use { paths ->
                paths.filter { Files.isDirectory(it) }
                    .sorted(compareByDescending { Files.getLastModifiedTime(it).toMillis() })
                    .toList()
            }
            for (name in executableNames)
            {
                for (installation in installations)
                {
                    val executable = findExecutable(installation, name, windows)
                    if (executable != null)
                    {
                        return CachedExecutable(executable, legacy = false)
                    }
                }
            }
        }

        if (legacyDirectory != null)
        {
            for (name in executableNames)
            {
                val legacy = legacyDirectory.resolve(name)
                if (legacy.isRegularFile())
                {
                    return CachedExecutable(legacy, legacy = true)
                }
            }
        }

        return null
    }

    private fun publish(stagingDirectory: Path, installation: Path)
    {
        try
        {
            Files.move(stagingDirectory, installation, StandardCopyOption.ATOMIC_MOVE)
        }
        catch (_: AtomicMoveNotSupportedException)
        {
            try
            {
                Files.move(stagingDirectory, installation)
            }
            catch (exception: IOException)
            {
                if (!Files.isDirectory(installation))
                {
                    throw exception
                }
            }
        }
        catch (exception: IOException)
        {
            if (!Files.isDirectory(installation))
            {
                throw exception
            }
        }
    }

    private fun sha256(path: Path): String
    {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true)
            {
                val count = input.read(buffer)
                if (count < 0)
                {
                    break
                }
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun extractArchive(archive: Path, archiveName: String, destination: Path)
    {
        when
        {
            archiveName.endsWith(".zip", ignoreCase = true) -> extractZipArchive(archive, destination)
            archiveName.endsWith(".tar.gz", ignoreCase = true) -> extractTarGzArchive(archive, destination)
            else -> error("Unsupported archive format for CFML LSP: $archiveName")
        }
    }

    private fun extractZipArchive(archive: Path, destination: Path)
    {
        ZipInputStream(Files.newInputStream(archive)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null)
            {
                val target = destination.resolve(entry.name).normalize()
                if (!target.startsWith(destination))
                {
                    error("Blocked archive entry outside destination: ${entry.name}")
                }
                if (entry.isDirectory)
                {
                    Files.createDirectories(target)
                }
                else
                {
                    target.parent?.let { Files.createDirectories(it) }
                    Files.copy(zip, target, StandardCopyOption.REPLACE_EXISTING)
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
    }

    private fun extractTarGzArchive(archive: Path, destination: Path)
    {
        TarArchiveInputStream(GZIPInputStream(Files.newInputStream(archive))).use { tar ->
            var entry = tar.nextEntry
            while (entry != null)
            {
                val target = destination.resolve(entry.name).normalize()
                if (!target.startsWith(destination))
                {
                    error("Blocked archive entry outside destination: ${entry.name}")
                }
                if (entry.isDirectory)
                {
                    Files.createDirectories(target)
                }
                else
                {
                    target.parent?.let { Files.createDirectories(it) }
                    Files.copy(tar, target, StandardCopyOption.REPLACE_EXISTING)
                }
                entry = tar.nextEntry
            }
        }
    }

    private fun findExecutable(directory: Path, expectedName: String, windows: Boolean): Path?
    {
        val direct = directory.resolve(expectedName)
        if (direct.isRegularFile())
        {
            return direct
        }

        Files.walk(directory).use { paths ->
            return paths
                .filter { it.isRegularFile() }
                .filter { it.fileName.toString().equals(expectedName, ignoreCase = windows) }
                .findFirst()
                .orElse(null)
        }
    }

    private fun deleteRecursively(directory: Path)
    {
        if (!Files.exists(directory))
        {
            return
        }
        Files.walk(directory).use { paths ->
            paths.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
        }
    }
}