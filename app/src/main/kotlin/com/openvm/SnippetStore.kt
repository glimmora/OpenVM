package com.openvm

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class SnippetEntity(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val command: String,
    val variablesString: String = ""
)

object SnippetStore {
    private const val PREFS_NAME = "OpenVMSnippetPrefs"
    private const val PREF_SNIPPETS = "snippets_v1"

    /**
     * Generic defaults — no distro known, so NO package-manager commands are
     * offered (never a hardcoded Debian `apt update` for everyone).
     */
    fun defaultSnippets(): List<SnippetEntity> = defaultSnippets(null)

    /**
     * Distro-aware defaults via [PackageManagerRegistry]: the "Update Packages" /
     * "Install Firefox" snippets use the distro's REAL package manager
     * (pacman -Syu, xbps-install, dnf, apk add, …).
     */
    fun defaultSnippets(distroId: String?): List<SnippetEntity> {
        val pm = PackageManagerRegistry.forDistro(distroId)
        val updateCmd = pm?.updateCmd
        val installCmd = pm?.installCmd
        val tinyPkg = pm?.tinyPkg
        val firefox = pm?.let { PackageManagerRegistry.firefoxPkg(it.id) }
        return buildList {
            if (updateCmd != null) {
                add(SnippetEntity("snip_pm_update", "Update Packages", updateCmd))
            }
            if (installCmd != null) {
                if (firefox != null) {
                    add(SnippetEntity("snip_pm_firefox", "Install Firefox", "$installCmd $firefox"))
                }
                if (tinyPkg != null) {
                    add(SnippetEntity("snip_pm_tiny", "Install a Tiny Package ($tinyPkg)", "$installCmd $tinyPkg"))
                }
            }
            add(SnippetEntity("snip_htop", "System Status", "htop"))
            add(SnippetEntity("snip_df", "Disk Usage", "df -h"))
            add(SnippetEntity("snip_ls", "List Files", "ls -la"))
            add(SnippetEntity("snip_pyhttp", "Python HTTP Server", "python3 -m http.server {{port}}", "port"))
            add(SnippetEntity("snip_ip", "Public IP", "curl -s ifconfig.me"))
            add(SnippetEntity("snip_pstree", "Process Tree", "pstree -p"))
        }
    }

    fun loadSnippets(context: Context): List<SnippetEntity> =
        loadSnippets(context, resolveActiveDistro(context))

    /** [distroId] picks the package-manager snippets for that distro (null = generic). */
    fun loadSnippets(context: Context, distroId: String?): List<SnippetEntity> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(PREF_SNIPPETS, null)
            ?: return defaultSnippets(distroId).also { saveSnippets(context, it) }
        return try {
            val arr = JSONArray(raw)
            if (arr.length() == 0) return defaultSnippets(distroId)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        SnippetEntity(
                            id = obj.optString("id", UUID.randomUUID().toString()),
                            title = obj.optString("title"),
                            command = obj.optString("command"),
                            variablesString = obj.optString("variablesString")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            defaultSnippets(distroId)
        }
    }

    /** Best guess for the Terminal's distro: latest installed container. */
    private fun resolveActiveDistro(context: Context): String? = try {
        ContainerManager(context).getContainers()
            .filter { it.isInstalled }
            .maxByOrNull { it.createdAt }
            ?.distro
    } catch (_: Exception) {
        null
    }

    fun saveSnippets(context: Context, snippets: List<SnippetEntity>) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val arr = JSONArray()
        for (s in snippets) {
            arr.put(JSONObject().apply {
                put("id", s.id)
                put("title", s.title)
                put("command", s.command)
                put("variablesString", s.variablesString)
            })
        }
        prefs.edit().putString(PREF_SNIPPETS, arr.toString()).apply()
    }

    fun addSnippet(context: Context, title: String, command: String, variables: String): SnippetEntity {
        val list = loadSnippets(context).toMutableList()
        val newSnippet = SnippetEntity(
            id = "snip_${UUID.randomUUID()}",
            title = title,
            command = command,
            variablesString = variables
        )
        list.add(0, newSnippet)
        saveSnippets(context, list)
        return newSnippet
    }

    fun deleteSnippet(context: Context, id: String) {
        val list = loadSnippets(context).filter { it.id != id }
        saveSnippets(context, list)
    }
}
