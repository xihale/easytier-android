package com.easytier.android.core.diagnostics

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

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
) {
    /** 标记该条目是否已经由 [DiagnosticLogStore] 完成正则脱敏与长度截断。 */
    @Volatile
    internal var sanitizedByStore: Boolean = false

    /** 该条目完成脱敏时所针对的已知密钥集合快照。 */
    @Volatile
    internal var sanitizedSecrets: Set<String> = emptySet()

    internal companion object {
        fun createSanitized(
            id: Long,
            timestampMs: Long,
            level: DiagnosticLogLevel,
            tag: String,
            message: String,
            sanitizedSecrets: Set<String>,
        ): DiagnosticLogEntry =
            DiagnosticLogEntry(
                id = id,
                timestampMs = timestampMs,
                level = level,
                tag = tag,
                message = message,
            ).apply {
                this.sanitizedByStore = true
                this.sanitizedSecrets = sanitizedSecrets
            }
    }
}

/**
 * 进程级共享、线程安全的诊断日志存储。
 *
 * 使用固定容量 [maxEntries]（默认 500）的环形队列（[ArrayDeque]）保留最新日志，
 * 写入前自动通过 [LogRedactor] 完成敏感凭据脱敏与 1024 字符单行截断。
 */
class DiagnosticLogStore(
    private val maxEntries: Int = MAX_ENTRIES,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val coalesceWindowMs: Long = DEFAULT_COALESCE_WINDOW_MS,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(coalesceWindowMs >= 0L) { "coalesceWindowMs must be non-negative" }
    }

    private class SecretState(
        val version: Long,
        val secretSet: Set<String>,
        val sortedSecrets: List<String>,
    )

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(maxEntries)
    private var nextId: Long = 1L

    @Volatile
    private var secretState =
        SecretState(
            version = 0L,
            secretSet = emptySet(),
            sortedSecrets = emptyList(),
        )

    @Volatile
    private var bufferVersion: Long = 0L

    @Volatile
    private var immediateVersion: Long = 0L

    private var cachedSnapshot: List<DiagnosticLogEntry> = emptyList()
    private var cachedSnapshotVersion: Long = 0L
    private val changeVersion = MutableStateFlow(0L)
    private var activeSubscribers: Int = 0

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    val entries: StateFlow<List<DiagnosticLogEntry>> =
        object : StateFlow<List<DiagnosticLogEntry>> {
            override val replayCache: List<List<DiagnosticLogEntry>>
                get() = listOf(value)

            override val value: List<DiagnosticLogEntry>
                get() = snapshot()

            override suspend fun collect(collector: FlowCollector<List<DiagnosticLogEntry>>): Nothing {
                val (initialSnapshot, initialVersion) =
                    synchronized(lock) {
                        activeSubscribers++
                        syncSnapshotLocked()
                    }
                try {
                    collector.emit(initialSnapshot)
                    var lastEmittedVersion = initialVersion
                    var lastEmitNanos = Long.MIN_VALUE
                    val coalesceWindowNanos = TimeUnit.MILLISECONDS.toNanos(coalesceWindowMs)

                    while (true) {
                        if (bufferVersion <= lastEmittedVersion) {
                            changeVersion.first { bufferVersion > lastEmittedVersion }
                        }

                        if (
                            coalesceWindowNanos > 0L &&
                            lastEmitNanos != Long.MIN_VALUE &&
                            immediateVersion <= lastEmittedVersion
                        ) {
                            val remainingNanos = (lastEmitNanos + coalesceWindowNanos) - System.nanoTime()
                            if (remainingNanos > 0L) {
                                val waitMs = maxOf(1L, (remainingNanos + NANOS_PER_MS - 1L) / NANOS_PER_MS)
                                withTimeoutOrNull(waitMs) {
                                    changeVersion.first { immediateVersion > lastEmittedVersion }
                                }
                            }
                        }

                        val nextEmission =
                            synchronized(lock) {
                                if (bufferVersion == lastEmittedVersion) {
                                    null
                                } else {
                                    syncSnapshotLocked()
                                }
                            } ?: continue

                        lastEmittedVersion = nextEmission.second
                        lastEmitNanos = System.nanoTime()
                        collector.emit(nextEmission.first)
                    }
                } finally {
                    synchronized(lock) {
                        activeSubscribers--
                    }
                }
            }
        }

    private fun syncSnapshotLocked(): Pair<List<DiagnosticLogEntry>, Long> {
        if (cachedSnapshotVersion != bufferVersion) {
            cachedSnapshot = buffer.toList()
            cachedSnapshotVersion = bufferVersion
        }
        return cachedSnapshot to bufferVersion
    }

    private fun notifyVersion(version: Long) {
        changeVersion.update { current -> if (version > current) version else current }
    }

    /**
     * 更新已知的 `networkSecret` 明文集合。
     * 新注册密钥不仅对后续写入生效，也会同步对当前缓冲中的历史条目执行二次脱敏。
     */
    fun updateKnownSecrets(secrets: Collection<String?>) {
        val prepared = LogRedactor.prepareSecrets(secrets)
        val cleanedSet = prepared.toSet()
        var versionToNotify = 0L
        var shouldNotify = false
        synchronized(lock) {
            if (cleanedSet == secretState.secretSet) return
            val nextVersion = secretState.version + 1L
            secretState =
                SecretState(
                    version = nextVersion,
                    secretSet = cleanedSet,
                    sortedSecrets = prepared,
                )
            if (prepared.isEmpty() || buffer.isEmpty()) {
                return
            }
            var changed = false
            for (i in 0 until buffer.size) {
                val entry = buffer[i]
                val redacted =
                    LogRedactor.replacePreSortedSecrets(
                        input = entry.message,
                        sortedSecrets = prepared,
                        maxLength = LogRedactor.MAX_LINE_LENGTH,
                    )
                if (redacted != entry.message) {
                    buffer[i] =
                        DiagnosticLogEntry.createSanitized(
                            id = entry.id,
                            timestampMs = entry.timestampMs,
                            level = entry.level,
                            tag = entry.tag,
                            message = redacted,
                            sanitizedSecrets = cleanedSet,
                        )
                    changed = true
                } else {
                    entry.sanitizedSecrets = cleanedSet
                }
            }
            if (changed) {
                bufferVersion++
                cachedSnapshot = buffer.toList()
                cachedSnapshotVersion = bufferVersion
                immediateVersion = bufferVersion
                versionToNotify = bufferVersion
                shouldNotify = activeSubscribers > 0
            }
        }
        if (shouldNotify) {
            notifyVersion(versionToNotify)
        }
    }

    /** 追加一条诊断日志，超出 [maxEntries] 时淘汰最早条目。 */
    fun append(
        level: DiagnosticLogLevel,
        tag: String,
        message: String,
        timestampMs: Long = clockMs(),
    ): DiagnosticLogEntry {
        val sanitizedTag = tag.trim().ifEmpty { "EasyTier" }
        var state = secretState
        var sanitizedMessage =
            LogRedactor.redactPreSorted(
                input = message,
                sortedSecrets = state.sortedSecrets,
                maxLength = LogRedactor.MAX_LINE_LENGTH,
            )

        var retries = 0
        while (true) {
            var retryState: SecretState? = null
            var created: DiagnosticLogEntry? = null
            var versionToNotify = 0L
            var shouldNotify = false

            synchronized(lock) {
                val current = secretState
                if (current.version != state.version && retries < MAX_OPTIMISTIC_REDACT_RETRIES) {
                    retryState = current
                } else {
                    if (current.version != state.version) {
                        // 极端并发下达到乐观重试上限，持锁完成脱敏以保证必然前进（避免活锁）
                        sanitizedMessage =
                            LogRedactor.redactPreSorted(
                                input = message,
                                sortedSecrets = current.sortedSecrets,
                                maxLength = LogRedactor.MAX_LINE_LENGTH,
                            )
                    }
                    val entry =
                        DiagnosticLogEntry.createSanitized(
                            id = nextId++,
                            timestampMs = timestampMs,
                            level = level,
                            tag = sanitizedTag,
                            message = sanitizedMessage,
                            sanitizedSecrets = current.secretSet,
                        )
                    if (buffer.size >= maxEntries) {
                        buffer.removeFirst()
                    }
                    buffer.addLast(entry)
                    created = entry
                    bufferVersion++
                    versionToNotify = bufferVersion
                    shouldNotify = activeSubscribers > 0
                }
            }

            val nextRetry = retryState
            if (nextRetry != null) {
                retries++
                state = nextRetry
                sanitizedMessage =
                    LogRedactor.redactPreSorted(
                        input = message,
                        sortedSecrets = state.sortedSecrets,
                        maxLength = LogRedactor.MAX_LINE_LENGTH,
                    )
                continue
            }

            if (shouldNotify) {
                notifyVersion(versionToNotify)
            }
            return created!!
        }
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
        var versionToNotify = 0L
        var shouldNotify = false
        synchronized(lock) {
            if (buffer.isEmpty() && cachedSnapshot.isEmpty()) {
                return
            }
            buffer.clear()
            bufferVersion++
            cachedSnapshot = emptyList()
            cachedSnapshotVersion = bufferVersion
            immediateVersion = bufferVersion
            versionToNotify = bufferVersion
            shouldNotify = activeSubscribers > 0
        }
        if (shouldNotify) {
            notifyVersion(versionToNotify)
        }
    }

    /** 获取当前日志列表快照。 */
    fun snapshot(): List<DiagnosticLogEntry> =
        synchronized(lock) {
            syncSnapshotLocked().first
        }

    /** 获取当前已注册的密钥快照（供导出时二次防御性脱敏）。 */
    fun currentKnownSecrets(): Set<String> = secretState.secretSet

    companion object {
        const val MAX_ENTRIES = 500
        const val DEFAULT_COALESCE_WINDOW_MS = 100L
        private const val MAX_OPTIMISTIC_REDACT_RETRIES = 2
        private const val NANOS_PER_MS = 1_000_000L

        private val FULL_TIMESTAMP_FORMATTER: ThreadLocal<SimpleDateFormat> =
            object : ThreadLocal<SimpleDateFormat>() {
                override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
            }

        private fun resolveFormattedMessage(
            entry: DiagnosticLogEntry,
            additionalSecrets: Collection<String>,
            preparedSecrets: List<String>,
        ): String {
            if (
                entry.sanitizedByStore &&
                (
                    preparedSecrets.isEmpty() ||
                        entry.sanitizedSecrets === additionalSecrets ||
                        preparedSecrets.all { it in entry.sanitizedSecrets }
                )
            ) {
                return entry.message
            }
            return LogRedactor.redactPreSorted(
                input = entry.message,
                sortedSecrets = preparedSecrets,
                maxLength = LogRedactor.MAX_LINE_LENGTH,
            )
        }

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
                    trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }
                }
            return entries.filter { entry ->
                if (!severityFilter.matches(entry.level)) return@filter false
                if (tokens.isEmpty()) return@filter true
                tokens.all { token ->
                    entry.tag.contains(token, ignoreCase = true) ||
                        entry.message.contains(token, ignoreCase = true) ||
                        entry.level.name.contains(token, ignoreCase = true)
                }
            }
        }

        /** 将多条日志直接流式格式化到 [out]（避免额外整块字符串拼接）。 */
        fun appendFormattedEntries(
            out: Appendable,
            entries: List<DiagnosticLogEntry>,
            additionalSecrets: Collection<String> = emptyList(),
        ) {
            if (entries.isEmpty()) return
            val formatter = requireNotNull(FULL_TIMESTAMP_FORMATTER.get())
            val preparedSecrets = LogRedactor.prepareSecrets(additionalSecrets)
            entries.forEachIndexed { index, entry ->
                if (index > 0) out.append('\n')
                val ts = formatter.format(Date(entry.timestampMs))
                val safeMessage = resolveFormattedMessage(entry, additionalSecrets, preparedSecrets)
                out.append(ts)
                out.append(' ')
                out.append(entry.level.shortLabel)
                out.append('/')
                out.append(entry.tag)
                out.append(": ")
                out.append(safeMessage)
            }
        }

        /** 格式化多条日志为纯文本（用于剪贴板复制）。 */
        fun formatEntries(
            entries: List<DiagnosticLogEntry>,
            additionalSecrets: Collection<String> = emptyList(),
        ): String {
            if (entries.isEmpty()) return ""
            return buildString(entries.size * 96) {
                appendFormattedEntries(
                    out = this,
                    entries = entries,
                    additionalSecrets = additionalSecrets,
                )
            }
        }

        private val WHITESPACE_REGEX = Regex("""\s+""")
    }
}
