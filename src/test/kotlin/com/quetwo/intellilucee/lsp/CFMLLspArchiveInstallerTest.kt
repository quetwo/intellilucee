package com.quetwo.intellilucee.lsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CFMLLspArchiveInstallerTest
{
    @Rule
    @JvmField
    val temporaryFolder = TemporaryFolder()

    @Test
    fun concurrentDownloadsPublishOneCompleteInstallation()
    {
        val archive = createZip("complete executable")
        val lspDirectory = temporaryFolder.root.toPath().resolve("release")
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try
        {
            val installs = (1..2).map {
                executor.submit<Path> {
                    assertTrue(start.await(10, TimeUnit.SECONDS))
                    install(archive, lspDirectory)
                }
            }
            start.countDown()

            val first = installs[0].get(20, TimeUnit.SECONDS)
            val second = installs[1].get(20, TimeUnit.SECONDS)
            assertEquals(first, second)
            assertEquals("complete executable", Files.readString(first))

            val publishedInstallations = Files.list(lspDirectory.resolve("installations")).use { it.toList() }
            assertEquals(1, publishedInstallations.size)
            assertFalse(publishedInstallations.single().fileName.toString().startsWith(".staging-"))
        }
        finally
        {
            executor.shutdownNow()
        }
    }

    @Test
    fun reusesExistingInstallationWithoutModifyingExecutable()
    {
        val archive = createZip("running executable")
        val lspDirectory = temporaryFolder.root.toPath().resolve("release")
        val originalExecutable = install(archive, lspDirectory)
        val originalModifiedTime = Files.getLastModifiedTime(originalExecutable)

        Files.newByteChannel(originalExecutable, StandardOpenOption.READ).use {
            val reusedExecutable = install(archive, lspDirectory)

            assertEquals(originalExecutable, reusedExecutable)
            assertEquals("running executable", Files.readString(reusedExecutable))
            assertEquals(originalModifiedTime, Files.getLastModifiedTime(reusedExecutable))
        }
    }

    @Test
    fun differentArchiveContentsUseDifferentInstallations()
    {
        val lspDirectory = temporaryFolder.root.toPath().resolve("release")
        val firstExecutable = install(createZip("release one"), lspDirectory)
        val secondExecutable = install(createZip("release two"), lspDirectory)

        assertFalse(firstExecutable.parent == secondExecutable.parent)
        assertEquals("release one", Files.readString(firstExecutable))
        assertEquals("release two", Files.readString(secondExecutable))
    }

    @Test
    fun failedExtractionDoesNotPublishPartialInstallation()
    {
        val archive = createZip("not an executable", "README.txt")
        val lspDirectory = temporaryFolder.root.toPath().resolve("release")
        var failed = false
        try
        {
            install(archive, lspDirectory)
        }
        catch (_: Exception)
        {
            failed = true
        }

        assertTrue(failed)
        val installations = Files.list(lspDirectory.resolve("installations")).use { it.toList() }
        assertTrue(installations.isEmpty())
        val remainingFiles = Files.list(lspDirectory).use { it.map { path -> path.fileName.toString() }.toList() }
        assertEquals(listOf("installations"), remainingFiles)
    }

    @Test
    fun rejectsArchiveEntriesOutsideStagingDirectory()
    {
        val archive = createZip("outside", "../outside.txt")
        val lspDirectory = temporaryFolder.root.toPath().resolve("release")
        var failed = false
        try
        {
            install(archive, lspDirectory)
        }
        catch (_: Exception)
        {
            failed = true
        }

        assertTrue(failed)
        assertFalse(Files.exists(temporaryFolder.root.toPath().resolve("outside.txt")))
        assertTrue(Files.list(lspDirectory.resolve("installations")).use { it.toList().isEmpty() })
    }

    @Test
    fun offlineLookupFindsImmutableAndLegacyCachedExecutables()
    {
        val lspRoot = temporaryFolder.root.toPath().resolve("lsp")
        val versionDirectory = lspRoot.resolve("v1")
        val installed = install(createZip("installed executable"), versionDirectory)

        val installedCache = CFMLLspArchiveInstaller.findCachedExecutable(
            versionDirectory,
            null,
            listOf("clif.exe", "cfmleditor-lsp.exe"),
            windows = true
        )
        assertNotNull(installedCache)
        assertEquals(installed, installedCache?.path)
        assertFalse(installedCache!!.legacy)

        val legacyExecutable = lspRoot.resolve("clif.exe")
        Files.writeString(legacyExecutable, "legacy executable")
        val legacyCache = CFMLLspArchiveInstaller.findCachedExecutable(
            temporaryFolder.root.toPath().resolve("missing-version"),
            lspRoot,
            listOf("clif.exe", "cfmleditor-lsp.exe"),
            windows = true
        )
        assertNotNull(legacyCache)
        assertEquals(legacyExecutable, legacyCache?.path)
        assertTrue(legacyCache!!.legacy)
    }

    @Test
    fun downloadsIntoInstallerOwnedTemporaryFile()
    {
        val content = Files.readAllBytes(createZip("downloaded executable"))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/archive.zip") { exchange ->
            exchange.sendResponseHeaders(200, content.size.toLong())
            exchange.responseBody.use { it.write(content) }
        }
        server.start()

        val lspDirectory = temporaryFolder.root.toPath().resolve("download-release")
        try
        {
            val executable = CFMLLspArchiveInstaller.installArchive(
                lspDirectory,
                "clif-windows-amd64.zip",
                "clif.exe",
                windows = true
            ) { archivePath ->
                assertTrue(Files.exists(archivePath))
                CFMLLspClientDescriptor.downloadFile(
                    "http://127.0.0.1:${server.address.port}/archive.zip",
                    archivePath
                )
            }

            assertEquals("downloaded executable", Files.readString(executable))
            assertEquals(listOf("installations"), Files.list(lspDirectory).use { paths ->
                paths.map { it.fileName.toString() }.toList()
            })
        }
        finally
        {
            server.stop(0)
        }
    }

    @Test
    fun failedHttpDownloadCleansUpInstallerTemporaryFile()
    {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/archive.zip") { exchange ->
            val content = "not found".toByteArray()
            exchange.sendResponseHeaders(404, content.size.toLong())
            exchange.responseBody.use { it.write(content) }
        }
        server.start()

        val lspDirectory = temporaryFolder.root.toPath().resolve("failed-download-release")
        try
        {
            var failure: Exception? = null
            try
            {
                CFMLLspArchiveInstaller.installArchive(
                    lspDirectory,
                    "clif-windows-amd64.zip",
                    "clif.exe",
                    windows = true
                ) { archivePath ->
                    CFMLLspClientDescriptor.downloadFile(
                        "http://127.0.0.1:${server.address.port}/archive.zip",
                        archivePath
                    )
                }
            }
            catch (exception: Exception)
            {
                failure = exception
            }

            assertNotNull(failure)
            assertTrue(Files.list(lspDirectory).use { paths ->
                paths.map { it.fileName.toString() }.toList().isEmpty()
            })
        }
        finally
        {
            server.stop(0)
        }
    }

    private fun install(archive: Path, lspDirectory: Path): Path
    {
        return CFMLLspArchiveInstaller.installArchive(
            lspDirectory,
            "clif-windows-amd64.zip",
            "clif.exe",
            windows = true
        ) { destination ->
            Files.copy(archive, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun createZip(content: String, entryName: String = "clif.exe"): Path
    {
        val archive = temporaryFolder.newFile("archive-${System.nanoTime()}.zip").toPath()
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            zip.putNextEntry(ZipEntry(entryName))
            zip.write(content.toByteArray())
            zip.closeEntry()
        }
        return archive
    }
}