package com.quetwo.intellilucee.lsp

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Path

internal object CFMLMcpConfiguration
{
    const val LUCEE_SERVICES_SERVER_NAME = "Lucee-Services"
    const val LUCEE_SERVICES_URL = "https://mcp.lucee-services.com/"
    const val LUCEE_PROJECT_SERVER_NAME = "Lucee-Project"

    private val gson = GsonBuilder()
        .setPrettyPrinting()
        .disableHtmlEscaping()
        .create()

    fun upsert(existingJson: String?, executable: Path?): String?
    {
        val root = parseRoot(existingJson) ?: return null
        val servers = getOrCreateServers(root) ?: return null

        var changed = false
        val servicesServer = JsonObject().apply { addProperty("url", LUCEE_SERVICES_URL) }
        if (servers.get(LUCEE_SERVICES_SERVER_NAME) != servicesServer)
        {
            servers.add(LUCEE_SERVICES_SERVER_NAME, servicesServer)
            changed = true
        }

        if (executable != null)
        {
            val projectServer = JsonObject().apply {
                addProperty("command", executable.toString())
                add("args", JsonArray().apply { add("mcp") })
            }
            if (servers.get(LUCEE_PROJECT_SERVER_NAME) != projectServer)
            {
                servers.add(LUCEE_PROJECT_SERVER_NAME, projectServer)
                changed = true
            }
        }

        return if (changed) serialize(root) else null
    }

    private fun parseRoot(existingJson: String?): JsonObject?
    {
        if (existingJson == null)
        {
            return JsonObject()
        }

        return try
        {
            JsonParser.parseString(existingJson).takeIf { it.isJsonObject }?.asJsonObject
        }
        catch (_: Exception)
        {
            null
        }
    }

    private fun getOrCreateServers(root: JsonObject): JsonObject?
    {
        val existing = root.get("mcpServers")
        if (existing != null)
        {
            return existing.takeIf { it.isJsonObject }?.asJsonObject
        }

        return JsonObject().also { root.add("mcpServers", it) }
    }

    private fun serialize(root: JsonObject): String = gson.toJson(root) + System.lineSeparator()
}