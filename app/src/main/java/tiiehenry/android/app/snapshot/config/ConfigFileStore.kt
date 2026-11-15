package tiiehenry.android.app.snapshot.config

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

/** 读结果：文件不存在是缺失；已存在但读不出、内容为空或解析不出是失败。 */
internal data class ConfigRead<T>(
    val value: T?,
    val failed: Boolean,
    /** 读到的字节的内容摘要。文件不存在时为 null。不看修改时间。 */
    val version: String? = null,
)

/**
 * 配置文件读写。写入先落同目录临时文件，同步到存储后再替换原文件。
 * 任一步失败都删掉临时文件，原文件字节保持不动，并把失败抛给调用方。
 */
internal object ConfigFileStore {
    var afterTempOpened: ((File) -> Unit)? = null

    private val defaultSyncTemp: (FileOutputStream) -> Unit = { output ->
        // 关闭前同步，顺序同 AtomicFile.finishWrite。getFD() 即 Android 的 output.fd。
        output.getFD().sync()
    }

    private val defaultWriteTemp: (File, String) -> Unit = { file, content ->
        file.outputStream().use { output ->
            afterTempOpened?.invoke(file)
            output.write(content.toByteArray(Charsets.UTF_8))
            output.flush()
            syncTemp(output)
        }
    }

    private val defaultReplace: (File, File) -> Unit = { temp, target ->
        val source = temp.toPath()
        val destination = target.toPath()
        try {
            Files.move(
                source,
                destination,
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(source, destination, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    var writeTemp: (File, String) -> Unit = defaultWriteTemp
    var syncTemp: (FileOutputStream) -> Unit = defaultSyncTemp
    var replaceTemp: (File, File) -> Unit = defaultReplace

    fun resetHooks() {
        afterTempOpened = null
        writeTemp = defaultWriteTemp
        syncTemp = defaultSyncTemp
        replaceTemp = defaultReplace
    }

    fun digest(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        val builder = StringBuilder(hash.size * 2)
        for (byte in hash) {
            builder.append(String.format("%02x", byte.toInt() and 0xff))
        }
        return builder.toString()
    }

    fun digest(text: String): String = digest(text.toByteArray(Charsets.UTF_8))

    fun <T> read(file: File, parser: (String) -> T?): ConfigRead<T> {
        if (!file.exists()) return ConfigRead(value = null, failed = false, version = null)
        if (!file.isFile) return ConfigRead(value = null, failed = true, version = null)
        return try {
            val bytes = file.readBytes()
            val version = digest(bytes)
            if (bytes.isEmpty()) {
                return ConfigRead(value = null, failed = true, version = version)
            }
            val parsed = parser(bytes.toString(Charsets.UTF_8))
            if (parsed == null) {
                ConfigRead(value = null, failed = true, version = version)
            } else {
                ConfigRead(value = parsed, failed = false, version = version)
            }
        } catch (e: Exception) {
            e.printStackTrace()
            ConfigRead(value = null, failed = true, version = null)
        }
    }

    fun write(file: File, content: String) {
        val parent = file.absoluteFile.parentFile
            ?: throw IOException("Config file has no parent: $file")
        if (!parent.isDirectory && !parent.mkdirs()) {
            throw IOException("Failed to create directory: ${parent.path}")
        }
        val temp = File(parent, ".${file.name}.${UUID.randomUUID()}.tmp")
        try {
            writeTemp(temp, content)
            replaceTemp(temp, file)
        } catch (error: Exception) {
            temp.delete()
            throw error
        }
    }
}
