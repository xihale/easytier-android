package com.easytier.android.core.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 诊断日志严重级别。 */
enum class DiagnosticLogLevel(
    val shortLabel: String,
    val priority: Int,
) {
    DEBUG("D", 1),
    INFO("I", 2),
    WARN("W", 3),
    ERROR("E", 4),
}

/** 日志查看器严重级别筛选模式（最小级别阈值）。 */
enum class LogSeverityFilter {
    ALL,
    WARNING,
    ERROR,
    ;

    fun matches(level: DiagnosticLogLevel): Boolean =
        when (this) {
            ALL -> true
            WARNING -> level.priority >= DiagnosticLogLevel.WARN.priority
            ERROR -> level.priority >= DiagnosticLogLevel.ERROR.priority
        }
}

/** 单条结构化诊断日志条目。 */
data class DiagnosticLogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: DiagnosticLogLevel,
    val tag: String,
    val message: String,
)

/**
 * 进程级共享、线程安全的诊断日志存储。
 *
 * 使用固定容量 [maxEntries]（默认 500）的环形队列（[ArrayDeque]）保留最新日志，
 * 写入前自动通过 [LogRedactor] 完成敏感凭据脱敏与 1024 字符单行截断。
 */
class DiagnosticLogStore(
    private val maxEntries: Int = MAX_ENTRIES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(maxEntries)
    private var nextId: Long = 1L
    private var knownSecrets: Set<String> = emptySet()

    private val _entries = MutableStateFlow<List<DiagnosticLogEntry>>(emptyList())
    val entries: StateFlow<List<DiagnosticLogEntry>> = _entries.asStateFlow()

    /**
     * 更新已知的 `networkSecret` 明文集合。
     * 新注册密钥不仅对后续写入生效，也会同步对当前缓冲中的历史条目执行二次脱敏。
     */
    fun updateKnownSecrets(secrets: Collection<String?>) {
        val cleaned = secrets.mapNotNull { it?.takeIf(String::isNotBlank) }.toSet()
        val updatedSnapshot =
            synchronized(lock) {
                if (cleaned == knownSecrets) return
                knownSecrets = cleaned
                if (cleaned.isEmpty() || buffer.isEmpty()) {
                    null
                } else {
                    var changed = false
                    for (i in 0 until buffer.size) {
                        val entry = buffer[i]
                        val redacted = LogRedactor.redact(entry.message, cleaned)
                        if (redacted != entry.message) {
                            buffer[i] = entry.copy(message = redacted)
                            changed = true
                        }
                    }
                    if (changed) buffer.toList() else null
                }
            }
        if (updatedSnapshot != null) {
            _entries.value = updatedSnapshot
        }
    }

    /** 追加一条诊断日志，超出 [maxEntries] 时淘汰最早条目。 */
    fun append(
        level: DiagnosticLogLevel,
        tag: String,
        message: String,
        timestampMs: Long = clockMs(),
    ): DiagnosticLogEntry {
        val (entry, snapshot) =
            synchronized(lock) {
                val sanitizedMessage =
                    LogRedactor.redact(
                        input = message,
                        knownSecrets = knownSecrets,
                        maxLength = LogRedactor.MAX_LINE_LENGTH,
                    )
                val sanitizedTag = tag.trim().ifEmpty { "EasyTier" }
                val created =
                    DiagnosticLogEntry(
                        id = nextId++,
                        timestampMs = timestampMs,
                        level = level,
                        tag = sanitizedTag,
                        message = sanitizedMessage,
                    )
                if (buffer.size >= maxEntries) {
                    buffer.removeFirst()
                }
                buffer.addLast(created)
                created to buffer.toList()
            }
        _entries.value = snapshot
        return entry
    }

    fun d(
        tag: String,
        message: String,
    ) {
        append(DiagnosticLogLevel.DEBUG, tag, message)
    }

    fun i(
        tag: String,
        message: String,
    ) {
        append(DiagnosticLogLevel.INFO, tag, message)
    }

    fun w(
        tag: String,
        message: String,
    ) {
        append(DiagnosticLogLevel.WARN, tag, message)
    }

    fun e(
        tag: String,
        message: String,
        throwable: Throwable? = null,
    ) {
        append(DiagnosticLogLevel.ERROR, tag, formatMessageWithThrowable(message, throwable))
    }

    /** 清空全部内存日志缓冲。 */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
        _entries.value = emptyList()
    }

    /** 获取当前日志列表快照。 */
    fun snapshot(): List<DiagnosticLogEntry> =
        synchronized(lock) {
            buffer.toList()
        }

    /** 获取当前已注册的密钥快照（供导出时二次防御性脱敏）。 */
    fun currentKnownSecrets(): Set<String> =
        synchronized(lock) {
            knownSecrets
        }

    companion object {
        const val MAX_ENTRIES = 500

        /** 将异常摘要附加到日志消息尾部（不展开完整多行堆栈，保持单条日志紧凑）。 */
        fun formatMessageWithThrowable(
            message: String,
            throwable: Throwable?,
        ): String {
            if (throwable == null) return message
            val cause =
                throwable.message
                    ?.takeIf { it.isNotBlank() }
                    ?.let { "${throwable.javaClass.simpleName}: $it" }
                    ?: throwable.javaClass.simpleName
            return if (message.isBlank()) cause else "$message ($cause)"
        }

        /** 纯函数：按严重级别与关键字（忽略大小写）筛选日志条目。 */
        fun filterEntries(
            entries: List<DiagnosticLogEntry>,
            severityFilter: LogSeverityFilter,
            query: String,
        ): List<DiagnosticLogEntry> {
            val trimmed = query.trim()
            if (severityFilter == LogSeverityFilter.ALL && trimmed.isEmpty()) {
                return entries
            }
            val tokens =
                if (trimmed.isEmpty()) {
                    emptyList()
                } else {
                    trimmed.lowercase(Locale.ROOT).split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                }
            return entries.filter { entry ->
                if (!severityFilter.matches(entry.level)) return@filter false
                if (tokens.isEmpty()) return@filter true
                val tagLower = entry.tag.lowercase(Locale.ROOT)
                val msgLower = entry.message.lowercase(Locale.ROOT)
                val levelLower = entry.level.name.lowercase(Locale.ROOT)
                tokens.all { token ->
                    tagLower.contains(token) || msgLower.contains(token) || levelLower.contains(token)
                }
            }
        }

        /** 格式化单条日志为纯文本行（用于复制和文件导出）。 */
        fun formatEntryLine(
            entry: DiagnosticLogEntry,
            additionalSecrets: Collection<String> = emptyList(),
        ): String {
            val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(entry.timestampMs))
            val safeMessage =
                LogRedactor.redact(
                    input = entry.message,
                    knownSecrets = additionalSecrets,
                    maxLength = LogRedactor.MAX_LINE_LENGTH,
                )
            return "$ts ${entry.level.shortLabel}/${entry.tag}: $safeMessage"
        }

        /** 格式化多条日志为纯文本（用于剪贴板复制）。 */
        fun formatEntries(
            entries: List<DiagnosticLogEntry>,
            additionalSecrets: Collection<String> = emptyList(),
        ): String {
            if (entries.isEmpty()) return ""
            val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            return buildString(entries.size * 96) {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) append('\n')
                    val ts = formatter.format(Date(entry.timestampMs))
                    val safeMessage =
                        LogRedactor.redact(
                            input = entry.message,
                            knownSecrets = additionalSecrets,
                            maxLength = LogRedactor.MAX_LINE_LENGTH,
                        )
                    append(ts)
                    append(' ')
                    append(entry.level.shortLabel)
                    append('/')
                    append(entry.tag)
                    append(": ")
                    append(safeMessage)
                }
            }
        }

        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
