package tiiehenry.android.app.snapshot.main.timeline

import android.content.Context
import android.text.format.DateFormat
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 时间线日期按界面语言取格式，不写死中文的「年/月/日」。
 * 语言取自 [Context] 的当前配置，而不是进程默认 [Locale]。
 */
internal object TimelineDateFormats {
    /** 日期分组标题，如「2026年11月7日」/「Nov 7, 2026」。 */
    const val SKELETON_FULL_DATE = "yMMMd"

    /** 热力图月初标签，如「11月」/「Nov」。 */
    const val SKELETON_MONTH = "MMM"

    /** 热力图日期与自定义 Chip，如「11/7」。 */
    const val SKELETON_MONTH_DAY = "Md"

    fun formatter(context: Context, skeleton: String): DateTimeFormatter {
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
        return DateTimeFormatter.ofPattern(pattern, locale)
    }
}
