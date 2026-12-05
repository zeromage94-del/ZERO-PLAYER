package com.zeroplayer.desktop

import com.zeroplayer.tidalsync.TidalTokens
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties

/** Guarda Client ID e sessão do TIDAL em ~/.zeroplayer/tidal.properties (somente o usuário lê). */
class DesktopStore(
    private val file: File = File(System.getProperty("user.home"), ".zeroplayer/tidal.properties"),
) {
    private val props = Properties()

    init {
        runCatching { if (file.exists()) file.inputStream().use(props::load) }
    }

    var clientId: String
        get() = props.getProperty("clientId").orEmpty()
        set(value) {
            props.setProperty("clientId", value.trim())
            save()
        }

    var libraryDir: String
        get() = props.getProperty("libraryDir").orEmpty()
        set(value) {
            props.setProperty("libraryDir", value)
            save()
        }

    var tokens: TidalTokens?
        get() {
            val access = props.getProperty("access") ?: return null
            return TidalTokens(
                accessToken = access,
                refreshToken = props.getProperty("refresh"),
                expiresAtEpochMs = props.getProperty("expires")?.toLongOrNull() ?: 0L,
                userId = props.getProperty("userId"),
                scope = props.getProperty("scope"),
            )
        }
        set(value) {
            listOf("access", "refresh", "expires", "userId", "scope").forEach(props::remove)
            if (value != null) {
                props.setProperty("access", value.accessToken)
                value.refreshToken?.let { props.setProperty("refresh", it) }
                props.setProperty("expires", value.expiresAtEpochMs.toString())
                value.userId?.let { props.setProperty("userId", it) }
                value.scope?.let { props.setProperty("scope", it) }
            }
            save()
        }

    private val historyFile = File(file.parentFile, "history.txt")

    fun history(): List<String> = runCatching { if (historyFile.exists()) historyFile.readLines().filter { it.isNotBlank() } else emptyList() }.getOrDefault(emptyList())

    fun saveHistory(paths: List<String>) {
        runCatching {
            historyFile.parentFile.mkdirs()
            historyFile.writeText(paths.joinToString("\n"))
        }
    }

    private fun save() {
        runCatching {
            file.parentFile.mkdirs()
            file.outputStream().use { props.store(it, "Zero Player") }
            runCatching { Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------")) }
        }
    }
}
