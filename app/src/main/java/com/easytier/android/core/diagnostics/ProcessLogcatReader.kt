package com.easytier.android.core.diagnostics

import android.os.Build
import android.os.Process
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicLong

/** 诊断日志数据源页签。 */
enum class LogSourceTab {
    APP_EVENTS,
    SYSTEM_LOGCAT,
}

/**
 * 进程 logcat 输出行解析器（适配 `logcat -v threadtime` 格式）。
 *
 * 标准格式示例：
 * `12-26 14:22:08.412  1234  5678 E easytier_core: peer handshake timeout`
 */
object ProcessLogcatParser {
    private const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
    private const val ONE_HOUR_MS = 3_600_000L
    private const val ONE_HOUR_MINUS_ONE_MS = 3_599_999L
    private const val ONE_MINUTE_MS = 60_000L
    private const val ONE_SECOND_MS = 1_000L
    private const val INVALID_YEAR = Int.MIN_VALUE
    private const val FALLBACK_TAG = "logcat"

    private class TimestampResolverState {
        var timeZone: TimeZone = TimeZone.getDefault()
        val calendar: Calendar = Calendar.getInstance(timeZone)

        var yearBoundsValid: Boolean = false
        var cachedYear: Int = 0
        var cachedYearStartMs: Long = 0L
        var cachedYearEndMs: Long = 0L

        var hourCacheValid: Boolean = false
        var cachedHourYear: Int = 0
        var cachedHourMonth: Int = 0
        var cachedHourDay: Int = 0
        var cachedHourOfDay: Int = 0
        var cachedHourBaseMs: Long = 0L

        fun syncTimeZone(currentTimeZone: TimeZone) {
            if (timeZone != currentTimeZone) {
                timeZone = currentTimeZone
                calendar.timeZone = currentTimeZone
                yearBoundsValid = false
                hourCacheValid = false
            }
        }
    }

    private val timestampResolverState =
        object : ThreadLocal<TimestampResolverState>() {
            override fun initialValue(): TimestampResolverState = TimestampResolverState()
        }

    // MM-DD HH:MM:SS.mmm PID TID LEVEL TAG: MESSAGE
    private val THREADTIME_REGEX =
        Regex(
            """^(\d{2})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})\.(\d{3})\s+\d+\s+\d+\s+([VDIWEFA])\s+(.+?)\s*:\s?(.*)$""",
        )

    /**
     * 解析单行 `logcat -v threadtime` 文本并通过 [LogRedactor] 脱敏。
     *
     * 空行与缓冲区边界头（`--------- beginning of ...`）返回 `null`。
     */
    fun parseLine(
        line: String,
        id: Long,
        sortedSecrets: List<String>,
        secretSet: Set<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): DiagnosticLogEntry? {
        if (line.isBlank() || line.startsWith("--------- ")) {
            return null
        }
        val match = THREADTIME_REGEX.matchEntire(line)
        if (match == null) {
            val redactedFallback =
                LogRedactor.redactPreSorted(
                    input = line.trim(),
                    sortedSecrets = sortedSecrets,
                    maxLength = LogRedactor.MAX_LINE_LENGTH,
                )
            return DiagnosticLogEntry.createSanitized(
                id = id,
                timestampMs = nowMs,
                level = DiagnosticLogLevel.INFO,
                tag = FALLBACK_TAG,
                message = redactedFallback,
                sanitizedSecrets = secretSet,
            )
        }

        val month = match.groupValues[1].toIntOrNull() ?: return null
        val day = match.groupValues[2].toIntOrNull() ?: return null
        val hour = match.groupValues[3].toIntOrNull() ?: return null
        val minute = match.groupValues[4].toIntOrNull() ?: return null
        val second = match.groupValues[5].toIntOrNull() ?: return null
        val millis = match.groupValues[6].toIntOrNull() ?: return null
        val levelChar = match.groupValues[7].firstOrNull() ?: 'I'
        val rawTag = match.groupValues[8].trim().ifEmpty { FALLBACK_TAG }
        val rawMessage = match.groupValues[9]

        val timestampMs =
            resolveTimestampMs(
                month = month,
                day = day,
                hour = hour,
                minute = minute,
                second = second,
                millis = millis,
                nowMs = nowMs,
            )
        val level = mapLevel(levelChar)
        val sanitizedMessage =
            LogRedactor.redactPreSorted(
                input = rawMessage,
                sortedSecrets = sortedSecrets,
                maxLength = LogRedactor.MAX_LINE_LENGTH,
            )

        return DiagnosticLogEntry.createSanitized(
            id = id,
            timestampMs = timestampMs,
            level = level,
            tag = rawTag,
            message = sanitizedMessage,
            sanitizedSecrets = secretSet,
        )
    }

    internal fun mapLevel(levelChar: Char): DiagnosticLogLevel =
        when (levelChar) {
            'V', 'D' -> DiagnosticLogLevel.DEBUG
            'I' -> DiagnosticLogLevel.INFO
            'W' -> DiagnosticLogLevel.WARN
            'E', 'F', 'A' -> DiagnosticLogLevel.ERROR
            else -> DiagnosticLogLevel.INFO
        }

    internal fun resolveTimestampMs(
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        millis: Int,
        nowMs: Long,
    ): Long {
        if (month !in 1..12 || day !in 1..31 || hour !in 0..23 || minute !in 0..59 || second !in 0..59 || millis !in 0..999) {
            return nowMs
        }
        val state =
            timestampResolverState.get()
                ?: TimestampResolverState().also { timestampResolverState.set(it) }
        state.syncTimeZone(TimeZone.getDefault())

        val nowYear = resolveNowYear(state, nowMs)
        if (nowYear == INVALID_YEAR) {
            return resolveWithCalendar(
                calendar = state.calendar,
                month = month,
                day = day,
                hour = hour,
                minute = minute,
                second = second,
                millis = millis,
                nowMs = nowMs,
            )
        }

        val candidateMs =
            resolveInYear(
                state = state,
                year = nowYear,
                month = month,
                day = day,
                hour = hour,
                minute = minute,
                second = second,
                millis = millis,
            )

        // 处理跨年场景（如 1 月 1 日读取 12 月 31 日的缓冲区日志）
        if (candidateMs > nowMs + ONE_DAY_MS) {
            val calendar = state.calendar
            calendar.clear()
            calendar.set(nowYear, month - 1, day, hour, minute, second)
            calendar.set(Calendar.MILLISECOND, millis)
            calendar.add(Calendar.YEAR, -1)
            return calendar.timeInMillis
        }
        return candidateMs
    }

    private fun resolveNowYear(
        state: TimestampResolverState,
        nowMs: Long,
    ): Int {
        if (state.yearBoundsValid && nowMs >= state.cachedYearStartMs && nowMs < state.cachedYearEndMs) {
            return state.cachedYear
        }
        val calendar = state.calendar
        calendar.timeInMillis = nowMs
        if (calendar.get(Calendar.ERA) != GregorianCalendar.AD) {
            return INVALID_YEAR
        }
        val year = calendar.get(Calendar.YEAR)
        if (year < 1) {
            return INVALID_YEAR
        }

        calendar.clear()
        calendar.set(year, Calendar.JANUARY, 1, 0, 0, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val yearStartMs = calendar.timeInMillis

        calendar.clear()
        calendar.set(year + 1, Calendar.JANUARY, 1, 0, 0, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val nextYearStartMs = calendar.timeInMillis

        if (nowMs >= yearStartMs && nowMs < nextYearStartMs) {
            state.cachedYear = year
            state.cachedYearStartMs = yearStartMs
            state.cachedYearEndMs = nextYearStartMs
            state.yearBoundsValid = true
        } else {
            state.yearBoundsValid = false
        }
        return year
    }

    private fun resolveInYear(
        state: TimestampResolverState,
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        millis: Int,
    ): Long {
        if (
            state.hourCacheValid &&
            state.cachedHourYear == year &&
            state.cachedHourMonth == month &&
            state.cachedHourDay == day &&
            state.cachedHourOfDay == hour
        ) {
            return state.cachedHourBaseMs +
                minute * ONE_MINUTE_MS +
                second * ONE_SECOND_MS +
                millis
        }

        val calendar = state.calendar
        calendar.clear()
        calendar.set(year, month - 1, day, hour, 0, 0)
        calendar.set(Calendar.MILLISECOND, 0)
        val hourBaseMs = calendar.timeInMillis

        val timeZone = state.timeZone
        val startOffset = timeZone.getOffset(hourBaseMs)
        val endOffset = timeZone.getOffset(hourBaseMs + ONE_HOUR_MINUS_ONE_MS)
        val nextHourOffset = timeZone.getOffset(hourBaseMs + ONE_HOUR_MS)
        val prevOffset = timeZone.getOffset(hourBaseMs - 1L)
        val isUniformHour =
            calendar.get(Calendar.HOUR_OF_DAY) == hour &&
                calendar.get(Calendar.MINUTE) == 0 &&
                startOffset == endOffset &&
                startOffset == nextHourOffset &&
                startOffset == prevOffset

        if (isUniformHour) {
            state.cachedHourYear = year
            state.cachedHourMonth = month
            state.cachedHourDay = day
            state.cachedHourOfDay = hour
            state.cachedHourBaseMs = hourBaseMs
            state.hourCacheValid = true
            return hourBaseMs +
                minute * ONE_MINUTE_MS +
                second * ONE_SECOND_MS +
                millis
        }

        calendar.clear()
        calendar.set(year, month - 1, day, hour, minute, second)
        calendar.set(Calendar.MILLISECOND, millis)
        return calendar.timeInMillis
    }

    private fun resolveWithCalendar(
        calendar: Calendar,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        millis: Int,
        nowMs: Long,
    ): Long {
        calendar.timeInMillis = nowMs
        calendar.set(Calendar.MONTH, month - 1)
        calendar.set(Calendar.DAY_OF_MONTH, day)
        calendar.set(Calendar.HOUR_OF_DAY, hour)
        calendar.set(Calendar.MINUTE, minute)
        calendar.set(Calendar.SECOND, second)
        calendar.set(Calendar.MILLISECOND, millis)
        if (calendar.timeInMillis > nowMs + ONE_DAY_MS) {
            calendar.add(Calendar.YEAR, -1)
        }
        return calendar.timeInMillis
    }
}

/**
 * 线程安全的有界内存环形缓冲，用于保存按需采集的进程 logcat 条目（默认最多 4,000 条）。
 */
class ProcessLogcatBuffer(
    private val maxEntries: Int = DEFAULT_MAX_LINES,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
    }

    private val lock = Any()
    private val buffer = ArrayDeque<DiagnosticLogEntry>(minOf(maxEntries, 256))

    fun append(entry: DiagnosticLogEntry) {
        synchronized(lock) {
            if (buffer.size >= maxEntries) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
        }
    }

    fun appendAll(entries: List<DiagnosticLogEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            for (entry in entries) {
                if (buffer.size >= maxEntries) {
                    buffer.removeFirst()
                }
                buffer.addLast(entry)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            buffer.clear()
        }
    }

    fun snapshot(): List<DiagnosticLogEntry> =
        synchronized(lock) {
            buffer.toList()
        }

    companion object {
        const val DEFAULT_MAX_LINES = 4_000
    }
}

/** 按需采集当前进程 logcat 输出的流式读取器接口。 */
interface ProcessLogcatReader {
    /**
     * 在后台 I/O 线程持续读取当前进程 logcat 输出，经 [LogRedactor] 脱敏后写入 [buffer]，
     * 并在批量更新时通过 [onEntriesUpdated] 回调最新快照。
     *
     * 协程取消时立即销毁子进程并关闭流，确保零线程与文件描述符泄漏。
     */
    suspend fun stream(
        buffer: ProcessLogcatBuffer,
        knownSecretsProvider: () -> Set<String>,
        onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
    )
}

/**
 * 默认进程 logcat 读取器：执行 `logcat --pid=<pid> -v threadtime`，无需 `READ_LOGS` 权限。
 */
class DefaultProcessLogcatReader(
    private val pidProvider: () -> Int = { Process.myPid() },
    private val processStarter: (List<String>) -> java.lang.Process = { command ->
        ProcessBuilder(command)
            .redirectErrorStream(true)
            .start()
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val batchSize: Int = DEFAULT_BATCH_SIZE,
    private val flushIntervalMs: Long = DEFAULT_FLUSH_INTERVAL_MS,
) : ProcessLogcatReader {
    private val nextId = AtomicLong(1L)

    override suspend fun stream(
        buffer: ProcessLogcatBuffer,
        knownSecretsProvider: () -> Set<String>,
        onEntriesUpdated: (List<DiagnosticLogEntry>) -> Unit,
    ) {
        withContext(ioDispatcher) {
            val pid = pidProvider()
            val command = listOf("logcat", "--pid=$pid", "-v", "threadtime")
            val process = processStarter(command)
            coroutineScope {
                val cancellationWatcher =
                    launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                        try {
                            awaitCancellation()
                        } finally {
                            destroyProcessQuietly(process)
                        }
                    }
                try {
                    BufferedReader(InputStreamReader(process.inputStream, StandardCharsets.UTF_8)).use { reader ->
                        var cachedSecretSet: Set<String> = knownSecretsProvider()
                        var cachedSortedSecrets: List<String> = LogRedactor.prepareSecrets(cachedSecretSet)
                        val pending = ArrayList<DiagnosticLogEntry>(batchSize)
                        var lastFlushMs = clockMs()

                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line =
                                try {
                                    reader.readLine()
                                } catch (e: Exception) {
                                    currentCoroutineContext().ensureActive()
                                    throw e
                                } ?: break

                            val latestSecretSet = knownSecretsProvider()
                            if (latestSecretSet !== cachedSecretSet && latestSecretSet != cachedSecretSet) {
                                cachedSecretSet = latestSecretSet
                                cachedSortedSecrets = LogRedactor.prepareSecrets(latestSecretSet)
                            }

                            val nowMs = clockMs()
                            val parsed =
                                ProcessLogcatParser.parseLine(
                                    line = line,
                                    id = nextId.getAndIncrement(),
                                    sortedSecrets = cachedSortedSecrets,
                                    secretSet = cachedSecretSet,
                                    nowMs = nowMs,
                                )
                            if (parsed != null) {
                                pending.add(parsed)
                            }

                            val shouldFlush =
                                pending.isNotEmpty() &&
                                    (
                                        pending.size >= batchSize ||
                                            nowMs - lastFlushMs >= flushIntervalMs ||
                                            !reader.ready()
                                    )
                            if (shouldFlush) {
                                buffer.appendAll(pending)
                                pending.clear()
                                lastFlushMs = nowMs
                                onEntriesUpdated(buffer.snapshot())
                            }
                        }

                        if (pending.isNotEmpty()) {
                            buffer.appendAll(pending)
                            pending.clear()
                            onEntriesUpdated(buffer.snapshot())
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    cancellationWatcher.cancel()
                    destroyProcessQuietly(process)
                }
            }
        }
    }

    private fun destroyProcessQuietly(process: java.lang.Process) {
        try {
            process.destroy()
        } catch (_: Throwable) {
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && process.isAlive) {
                process.destroyForcibly()
            }
        } catch (_: Throwable) {
        }
        try {
            process.inputStream.close()
        } catch (_: Throwable) {
        }
        try {
            process.errorStream.close()
        } catch (_: Throwable) {
        }
        try {
            process.outputStream.close()
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val DEFAULT_BATCH_SIZE = 64
        private const val DEFAULT_FLUSH_INTERVAL_MS = 100L
    }
}
