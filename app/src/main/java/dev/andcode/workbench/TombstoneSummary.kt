package dev.andcode.workbench

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads only bounded, privacy-filtered fields from Android's tombstone protobuf. */
internal object TombstoneSummary {
    private const val MAX_BYTES = 4 * 1024 * 1024
    internal const val MAX_SUMMARY_CHARS = 65536
    internal const val MAX_THREADS = 8
    private const val CRITICAL_FRAMES = 96
    private const val OTHER_FRAMES = 48
    private data class Field(val number: Int, val wire: Int, val value: Long = 0, val bytes: ByteArray = byteArrayOf())
    private data class Parsed(val fields: List<Field>, val malformed: Boolean)
    private data class Frame(val symbol: String, val image: String, val buildId: String, val relativePc: Long?, val offset: Long?)
    private data class ThreadInfo(val id: Long, val name: String, val frames: List<Frame>)

    fun read(input: InputStream): String? {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var size = 0
        input.use { source ->
            while (true) {
                val count = source.read(buffer)
                if (count < 0) break
                size += count
                if (size > MAX_BYTES) return null
                output.write(buffer, 0, count)
            }
        }
        return summarize(output.toByteArray())
    }

    internal fun summarize(data: ByteArray): String? {
        if (data.isEmpty() || data.size > MAX_BYTES) return null
        val tombstone = fields(data)
        if (tombstone.malformed) return null
        val arch = tombstone.fields.firstOrNull { it.number == 1 && it.wire == 0 }?.value?.let(::architecture)
        val signal = tombstone.fields.firstOrNull { it.number == 10 && it.wire == 2 }?.bytes?.let(::fields)
        val signalName = signal?.fields?.firstOrNull { it.number == 2 && it.wire == 2 }
            ?.bytes?.let(::ascii)?.takeIf { it in SIGNALS }
        val signalCode = signal?.fields?.firstOrNull { it.number == 4 && it.wire == 2 }
            ?.bytes?.let(::ascii)?.takeIf { it in SIGNAL_CODES }
        val pid = tombstone.fields.firstOrNull { it.number == 5 && it.wire == 0 }?.value
        val crashingTid = tombstone.fields.firstOrNull { it.number == 6 && it.wire == 0 }?.value
        val abortMessage = tombstone.fields.firstOrNull { it.number == 14 && it.wire == 2 }
            ?.bytes?.toString(Charsets.UTF_8)
        val abortCategory = abortMessage?.let(DiagnosticText::nativeCategory)
        val causes = tombstone.fields.filter { it.number == 15 && it.wire == 2 }
            .mapNotNull { causeText(it.bytes) }.distinct().take(4)
        val threads = tombstone.fields.filter { it.number == 16 && it.wire == 2 }
            .mapNotNull { threadEntry(it.bytes) }
        // Do not let low-numbered idle threads displace a second aborting/suspending ART thread.
        fun priority(thread: ThreadInfo): Int = when {
            thread.id == crashingTid -> 0
            thread.id == pid || thread.name == "main" -> 1
            thread.frames.any { it.symbol.contains("Runtime::Abort") || it.symbol.contains("SuspendAll") || it.symbol.contains("GetOatQuickMethodHeader") } -> 2
            thread.name == "RenderThread" -> 3
            thread.frames.any { it.image == "libart.so" } -> 4
            else -> 5
        }
        val selectedThreads = threads.sortedWith(compareBy<ThreadInfo> { priority(it) }.thenBy { it.id }).take(MAX_THREADS)

        val summary = buildString {
            append("native_tombstone arch=").append(arch ?: "unknown")
            signalName?.let { append(" signal=").append(it) }
            signalCode?.let { append(" code=").append(it) }
            crashingTid?.let { append(" crashingTid=").append(it) }
            abortCategory?.let { append(" abort=").append(it) }
            append('\n')
            NativeCrashText.append(this, "abortMessage", abortMessage)
            causes.forEachIndexed { index, cause ->
                DiagnosticText.nativeCategory(cause)?.let { append("cause=").append(it).append('\n') }
                NativeCrashText.append(this, "causeMessage${index + 1}", cause)
            }
            var truncated = false
            var shownThreads = 0
            for (thread in selectedThreads) {
                if (length > MAX_SUMMARY_CHARS - 2048) { truncated = true; break }
                shownThreads++
                append("thread tid=").append(thread.id)
                if (thread.name.isNotBlank()) append(" name=").append(thread.name)
                append(" totalFrames=").append(thread.frames.size).append('\n')
                val limit = if (priority(thread) <= 2) CRITICAL_FRAMES else OTHER_FRAMES
                var shown = 0
                for ((index, frame) in thread.frames.take(limit).withIndex()) {
                    val line = buildString {
                        append(" #").append(index).append(' ').append(frame.symbol.ifBlank { "<unknown>" })
                        frame.relativePc?.let { append(" relPc=0x").append(it.toULong().toString(16)) }
                        frame.offset?.let { append(" offset=").append(it) }
                        if (frame.image.isNotBlank()) append(" [").append(frame.image).append(']')
                        if (frame.buildId.isNotBlank()) append(" buildId=").append(frame.buildId)
                        append('\n')
                    }
                    if (length + line.length > MAX_SUMMARY_CHARS - 512) { truncated = true; break }
                    append(line)
                    shown++
                }
                if (shown < thread.frames.size) append(" framesOmitted=").append(thread.frames.size - shown).append('\n')
                if (truncated) break
            }
            if (threads.size > shownThreads) append("threadsOmitted=").append(threads.size - shownThreads).append('\n')
            if (truncated) append("summaryTruncated=true\n")
        }
        return summary.takeIf {
            signalName != null || !abortMessage.isNullOrBlank() || causes.isNotEmpty() ||
                selectedThreads.any { thread -> thread.frames.isNotEmpty() }
        }
    }

    private fun threadEntry(entryBytes: ByteArray): ThreadInfo? {
        val entry = fields(entryBytes)
        if (entry.malformed) return null
        val id = entry.fields.firstOrNull { it.number == 1 && it.wire == 0 }?.value ?: return null
        val threadBytes = entry.fields.firstOrNull { it.number == 2 && it.wire == 2 }?.bytes ?: return null
        val thread = fields(threadBytes)
        if (thread.malformed) return null
        val name = thread.fields.firstOrNull { it.number == 2 && it.wire == 2 }?.bytes?.let(::safeLabel).orEmpty()
        val frames = thread.fields.filter { it.number == 4 && it.wire == 2 }.mapNotNull { frame(it.bytes) }
        return ThreadInfo(id, name, frames)
    }

    private fun frame(frameBytes: ByteArray): Frame? {
        val frame = fields(frameBytes)
        if (frame.malformed) return null
        val symbol = frame.fields.firstOrNull { it.number == 4 && it.wire == 2 }
            ?.bytes?.let(::safeSymbol).orEmpty()
        val path = frame.fields.firstOrNull { it.number == 6 && it.wire == 2 }
            ?.bytes?.let(::ascii).orEmpty()
        val image = path.substringAfterLast('/')
            .filter { it.isLetterOrDigit() || it in "._+-[]" }.take(100)
        val buildId = frame.fields.firstOrNull { it.number == 8 && it.wire == 2 }
            ?.bytes?.let(::ascii)?.takeIf { it.length in 8..64 && it.all { c -> c.isDigit() || c.lowercaseChar() in 'a'..'f' } }.orEmpty()
        val relativePc = frame.fields.firstOrNull { it.number == 1 && it.wire == 0 }?.value
        val offset = frame.fields.firstOrNull { it.number == 5 && it.wire == 0 }?.value
        return if (symbol.isBlank() && image.isBlank() && buildId.isBlank() && relativePc == null) null else Frame(symbol, image, buildId, relativePc, offset)
    }

    private fun causeText(bytes: ByteArray): String? {
        val cause = fields(bytes)
        if (cause.malformed) return null
        return cause.fields.firstOrNull { it.number == 1 && it.wire == 2 }?.bytes?.toString(Charsets.UTF_8)
    }

    private fun safeLabel(bytes: ByteArray): String {
        val name = ascii(bytes)
        return name.takeIf { it in setOf("main", "RenderThread", "hwuiTask0", "hwuiTask1", "hwuiTask2", "hwuiTask3", "HeapTaskDaemon", "FinalizerDaemon", "ReferenceQueueDaemon", "Jit thread pool", "Signal Catcher", "Profile Saver", "FinalizerWatchdogDaemon") }.orEmpty()
    }

    private fun safeSymbol(bytes: ByteArray): String = ascii(bytes)
        .filter { it.isLetterOrDigit() || it in "_.$@?<>~+-:(), *&=[]" }.take(180)

    private fun ascii(bytes: ByteArray): String = bytes.toString(Charsets.UTF_8)
        .filter { it.code in 32..126 }.take(512)

    private fun architecture(value: Long): String? = when (value) {
        0L -> "arm32"
        1L -> "arm64"
        2L -> "x86"
        3L -> "x86_64"
        4L -> "riscv64"
        else -> null
    }

    private val SIGNALS = setOf("SIGABRT", "SIGSEGV", "SIGBUS", "SIGILL", "SIGFPE", "SIGTRAP", "SIGSYS", "SIGKILL", "SIGTERM")
    private val SIGNAL_CODES = setOf("SI_USER", "SI_KERNEL", "SI_QUEUE", "SI_TKILL", "SI_LWP", "ILL_ILLOPC", "ILL_ILLOPN", "FPE_INTDIV", "FPE_INTOVF", "SEGV_MAPERR", "SEGV_ACCERR", "SEGV_BNDERR", "SEGV_PKUERR", "SEGV_MTEAERR", "SEGV_MTESERR", "BUS_ADRALN", "BUS_ADRERR", "BUS_OBJERR", "TRAP_BRKPT", "TRAP_TRACE", "SYS_SECCOMP", "SYS_USER_DISPATCH")

    private fun fields(data: ByteArray): Parsed {
        val result = ArrayList<Field>()
        var position = 0
        fun varint(): Long? {
            var value = 0L
            var shift = 0
            while (shift < 70) {
                if (position >= data.size) return null
                val byte = data[position++].toInt() and 0xff
                if (shift == 63 && byte > 1) return null
                value = value or ((byte and 0x7f).toLong() shl shift)
                if (byte < 0x80) return value
                shift += 7
            }
            return null
        }
        while (position < data.size) {
            val tag = varint() ?: return Parsed(emptyList(), true)
            val number = (tag ushr 3).toInt()
            val wire = (tag and 7).toInt()
            if (number <= 0) return Parsed(emptyList(), true)
            when (wire) {
                0 -> {
                    val value = varint() ?: return Parsed(emptyList(), true)
                    if (result.size < 4096) result += Field(number, wire, value)
                }
                1 -> {
                    if (data.size - position < 8) return Parsed(emptyList(), true)
                    position += 8
                }
                2 -> {
                    val length = varint() ?: return Parsed(emptyList(), true)
                    if (length < 0 || length > MAX_BYTES || length > data.size - position) return Parsed(emptyList(), true)
                    val end = position + length.toInt()
                    if (result.size < 4096) result += Field(number, wire, bytes = data.copyOfRange(position, end))
                    position = end
                }
                5 -> {
                    if (data.size - position < 4) return Parsed(emptyList(), true)
                    position += 4
                }
                else -> return Parsed(emptyList(), true)
            }
        }
        return Parsed(result, false)
    }
}
