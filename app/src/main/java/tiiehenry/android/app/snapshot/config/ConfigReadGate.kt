package tiiehenry.android.app.snapshot.config

import tiiehenry.android.app.snapshot.R
import tiiehenry.android.app.snapshot.SnapshotApp

/** 配置已经读过，调用方能看出是不是读失败，以及失败的是哪些文件。 */
interface ConfigReadState {
    val readFailed: Boolean
    val readFailedFiles: List<String>
}

class ConfigReadFailedException(message: String) : IllegalStateException(message)

/**
 * 制作类操作的门禁。任一份配置读失败就抛 [ConfigReadFailedException]，
 * 消息里带失败文件名，正文来自 `config_read_failed`。
 */
object ConfigReadGate {
    /** 单测替换用户可见文案。生产路径走字符串资源。 */
    internal var messageOverride: ((String) -> String)? = null

    fun rejectIfUnreadable(vararg sources: ConfigReadState) {
        if (sources.none { it.readFailed }) return
        val names = sources
            .filter { it.readFailed }
            .flatMap { it.readFailedFiles }
            .distinct()
            .joinToString(", ")
        throw ConfigReadFailedException(userMessage(names))
    }

    internal fun resetForTest() {
        messageOverride = null
    }

    private fun userMessage(names: String): String {
        messageOverride?.let { return it(names) }
        return try {
            SnapshotApp.getInstance().getString(R.string.config_read_failed, names)
        } catch (_: Exception) {
            names
        }
    }
}
