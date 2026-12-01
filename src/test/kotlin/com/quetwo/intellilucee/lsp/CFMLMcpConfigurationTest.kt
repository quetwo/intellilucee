package com.quetwo.intellilucee.lsp

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path

class CFMLMcpConfigurationTest
{
    @Test
    fun upsertAddsBothServersAndPreservesOtherConfiguration()
    {
        val executable = Path.of("C:/Program Files/IntelliLucee/lsp/v1/clif.exe")
        val existing = """
            {
              "otherSetting": true,
              "mcpServers": {
                "Other": { "command": "other-server", "args": [] }
              }
            }
        """.trimIndent()

        val updated = CFMLMcpConfiguration.upsert(existing, executable)
        assertNotNull(updated)
        val root = JsonParser.parseString(updated).asJsonObject
        val servers = root.getAsJsonObject("mcpServers")
        val servicesServer = servers.getAsJsonObject(CFMLMcpConfiguration.LUCEE_SERVICES_SERVER_NAME)
        val projectServer = servers.getAsJsonObject(CFMLMcpConfiguration.LUCEE_PROJECT_SERVER_NAME)

        assertEquals(true, root.get("otherSetting").asBoolean)
        assertTrue(servers.has("Other"))
        assertEquals(CFMLMcpConfiguration.LUCEE_SERVICES_URL, servicesServer.get("url").asString)
        assertEquals(1, servicesServer.entrySet().size)
        assertEquals(executable.toString(), projectServer.get("command").asString)
        assertEquals(listOf("mcp"), projectServer.getAsJsonArray("args").map { it.asString })
        assertEquals(2, projectServer.entrySet().size)
    }

    @Test
    fun upsertRegistersRemoteServerWhenExecutableCannotBeResolved()
    {
        val updated = CFMLMcpConfiguration.upsert(null, null)

        assertNotNull(updated)
        val servers = JsonParser.parseString(updated).asJsonObject.getAsJsonObject("mcpServers")
        assertTrue(servers.has(CFMLMcpConfiguration.LUCEE_SERVICES_SERVER_NAME))
        assertFalse(servers.has(CFMLMcpConfiguration.LUCEE_PROJECT_SERVER_NAME))
    }

    @Test
    fun upsertUpdatesExecutableForSelectedRelease()
    {
        val oldExecutable = Path.of("C:/IntelliLucee/lsp/v1/clif.exe")
        val newExecutable = Path.of("C:/IntelliLucee/lsp/v2/clif.exe")
        val initial = CFMLMcpConfiguration.upsert(null, oldExecutable)
        val updated = CFMLMcpConfiguration.upsert(initial, newExecutable)

        assertNotNull(updated)
        val server = JsonParser.parseString(updated).asJsonObject
            .getAsJsonObject("mcpServers")
            .getAsJsonObject(CFMLMcpConfiguration.LUCEE_PROJECT_SERVER_NAME)
        assertEquals(newExecutable.toString(), server.get("command").asString)
    }

    @Test
    fun upsertDoesNotRewriteUnchangedConfiguration()
    {
        val executable = Path.of("C:/IntelliLucee/lsp/v1/clif.exe")
        val initial = CFMLMcpConfiguration.upsert(null, executable)

        assertNull(CFMLMcpConfiguration.upsert(initial, executable))
    }

    @Test
    fun invalidJsonIsLeftUntouched()
    {
        assertNull(CFMLMcpConfiguration.upsert("not-json", Path.of("C:/IntelliLucee/lsp/clif.exe")))
        assertNull(CFMLMcpConfiguration.upsert("{\"mcpServers\": []}", null))
    }
}