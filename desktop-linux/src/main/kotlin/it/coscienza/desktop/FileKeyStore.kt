package it.coscienza.desktop

import it.coscienza.core.Json
import it.coscienza.core.KeyProvider
import it.coscienza.core.jMap
import it.coscienza.core.jStr
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Chiavi API in un file leggibile solo dal tuo utente (permessi 600 su Linux, ACL del solo proprietario su Windows). Non sono cifrate: sul PC non c'è un
 * equivalente del Keystore Android, la protezione è quella dei permessi del file. Le variabili d'ambiente
 * GEMINI_API_KEY e GROQ_API_KEY, se presenti, hanno la precedenza.
 */
class FileKeyStore(private val file: File, private val env: (String) -> String? = { System.getenv(it) }) : KeyProvider {
    private val keys = HashMap<String, String>()

    init {
        try {
            if (file.exists()) Json.parse(file.readText(Charsets.UTF_8)).jMap()?.forEach { (k, v) -> v.jStr()?.takeIf { it.isNotBlank() }?.let { keys[k] = it } }
        } catch (e: Exception) {
            // file illeggibile: si riparte senza chiavi, il file non viene toccato finché non se ne salva una nuova
        }
    }

    override fun key(provider: String): String? =
        env("${provider.uppercase()}_API_KEY")?.takeIf { it.isNotBlank() } ?: synchronized(this) { keys[provider] }

    fun has(provider: String): Boolean = !key(provider).isNullOrBlank()

    fun fromEnvironment(provider: String): Boolean = !env("${provider.uppercase()}_API_KEY").isNullOrBlank()

    @Synchronized
    fun put(provider: String, value: String) {
        if (value.isBlank()) keys.remove(provider) else keys[provider] = value.trim()
        val tmp = File(file.path + ".tmp")
        tmp.delete()
        file.parentFile?.mkdirs()
        try {
            Files.createFile(tmp.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } catch (e: UnsupportedOperationException) {
            tmp.createNewFile()
        }
        restrictToOwner(tmp)
        tmp.writeText(Json.stringify(LinkedHashMap<String, Any?>(keys), true), Charsets.UTF_8)
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Windows (niente permessi Unix): lettura e scrittura solo per l'utente proprietario, con le ACL NTFS. Best effort. */
    private fun restrictToOwner(f: File) {
        try {
            val view = Files.getFileAttributeView(f.toPath(), java.nio.file.attribute.AclFileAttributeView::class.java) ?: return
            val owner = view.owner
            val entry = java.nio.file.attribute.AclEntry.newBuilder()
                .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                .setPrincipal(owner)
                .setPermissions(java.nio.file.attribute.AclEntryPermission.values().toSet())
                .build()
            view.acl = listOf(entry)
        } catch (e: Exception) { /* file system senza ACL o permessi insufficienti: restano quelli della cartella */ }
    }
}
