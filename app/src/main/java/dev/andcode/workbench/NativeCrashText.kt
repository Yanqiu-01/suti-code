package dev.andcode.workbench

import java.security.MessageDigest

/** Redacts process data while retaining useful ART, JNI, allocator and assertion diagnostics. */
internal object NativeCrashText {
    private const val MAX_INPUT = 32768
    private const val MAX_OUTPUT = 2048

    data class Summary(val text: String, val sha256: String, val redacted: Boolean, val truncated: Boolean, val reason: String? = null)

    fun summarize(raw: String?): Summary? {
        if (raw.isNullOrBlank()) return null
        val bounded = raw.take(MAX_INPUT)
        var source = credentials.replace(bounded, " [redacted] ")
        source = quoted.replace(source, " [redacted] ")
        source = urls.replace(source, " [redacted] ")
        source = absolutePaths.replace(source) { match ->
            val leaf = match.value.substringAfterLast('/')
            if (sourceLocation.matches(leaf)) " $leaf " else " [redacted] "
        }
        // CHECK operands are source-level symbols; retain the condition, never the evaluated values.
        val spansRedacted = source != bounded
        val conditions = linkedMapOf<String, String>()
        source = checkExpression.replace(source) { m ->
            val left = m.groupValues[1]
            if (left.length <= 160 && conditionOperand.matches(left) &&
                listOf("private", "secret", "token", "prompt", "password").none { it in left.lowercase() }) {
                val key = "NATIVECHECK${conditions.size}"
                conditions[key] = "Check failed: $left ${m.groupValues[2]} ${m.groupValues[3]}"
                " $key "
            } else " [redacted] "
        }
        val result = buildString {
            var index = 0
            while (index < source.length) {
                val c = source[index]
                if (c.isLetter() || c == '_') {
                    var end = index + 1
                    while (end < source.length && (source[end].isLetterOrDigit() || source[end] in "_:.<>~$")) end++
                    val token = source.substring(index, end)
                    append(conditions[token] ?: if (keep(token)) token else "[redacted]")
                    index = end
                } else if (c.isDigit()) {
                    var end = index + 1
                    while (end < source.length && (source[end].isLetterOrDigit() || source[end] == 'x' || source[end] == 'X')) end++
                    val value = source.substring(index, end)
                    append(if (value.length <= 4 && value.all(Char::isDigit)) value else "[value]")
                    index = end
                } else {
                    if (c in " \t\r\n:;=!?<>()[].,+*/&|%-#") append(c)
                    else if (!c.isWhitespace()) append(' ')
                    index++
                }
            }
        }.replace(Regex("\\s+"), " ")
            .replace(Regex("(?:\\[redacted]\\s*){2,}"), "[redacted] ")
            .trim().ifBlank { "[redacted]" }
        val clipped = result.take(MAX_OUTPUT)
        val fingerprint = MessageDigest.getInstance("SHA-256")
            .digest(clipped.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return Summary(clipped, fingerprint, "[redacted]" in clipped || "[value]" in clipped || spansRedacted,
            raw.length > MAX_INPUT || result.length > MAX_OUTPUT,
            when {
                "上下文接近设定容量" in bounded -> "context_budget_exceeded"
                "读取行列范围无效" in bounded -> "invalid_page_range"
                "起始行列超出文件范围" in bounded -> "page_start_out_of_range"
                else -> null
            })
    }

    fun append(out: StringBuilder, label: String, raw: String?) {
        val summary = summarize(raw)
        if (summary == null) {
            out.append(label).append("=unavailable\n")
            return
        }
        out.append(label).append('=').append(summary.text).append('\n')
        summary.reason?.let { out.append(label).append("Reason=").append(it).append('\n') }
        out.append(label).append("Sha256=").append(summary.sha256).append('\n')
        if (summary.redacted) out.append(label).append("Redacted=true\n")
        if (summary.truncated) out.append(label).append("Truncated=true\n")
    }

    private fun keep(token: String): Boolean {
        val normalized = token.trimEnd(':', '.').lowercase()
        if (normalized == "redacted" || normalized in words) return true
        val namespace = token.substringBefore("::", "").lowercase()
        if (namespace in nativeNamespaces && "::" in token) return token.length <= 240
        if (token.trimEnd(':', '.') in knownSymbols || sourceLocation.matches(token)) return true
        if (managedSymbol.matches(token.trimEnd(':', '.')) && token.length <= 240) return true
        return false
    }

    private val credentials = Regex(
        "(?i)\\b(?:bearer\\s+\\S+|(?:authorization|api[-_]?key|access[-_]?token|password|secret)\\s*[:=]\\s*(?:\"[^\"]*\"|'[^']*'|\\S+))"
    )
    private val quoted = Regex("\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'")
    private val urls = Regex("(?i)\\b(?:https?|wss?)://\\S+|\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b")
    private val absolutePaths = Regex("(?<![A-Za-z0-9])/(?:[^\\s<>\"'()]+)")
    private val sourceLocation = Regex("[A-Za-z_][A-Za-z0-9_.-]*\\.(?:cc|cpp|c|h|hpp|java|kt):[0-9]{1,7}")
    private val checkExpression = Regex(
        "(?i)\\bCheck failed:\\s*([A-Za-z_][A-Za-z0-9_:.()]*?)\\s*(==|!=|<=|>=|<|>)\\s*(nullptr|null|true|false|0|-1)(?![A-Za-z0-9_])"
    )
    private val conditionOperand = Regex("(?i)(?:[A-Za-z_][A-Za-z0-9_]*::)*(?:[A-Za-z_]*)(?:header|method|code|entry|quick|oat|thread|state|self|size|length|index|count|runtime|object|jni|class|pointer|ptr|mutex)[A-Za-z0-9_:.()]*")
    private val managedSymbol = Regex("(?:java|javax|kotlin|kotlinx|dev\\.andcode|android|androidx)\\.[A-Za-z_$][A-Za-z0-9_.$<>]*")
    private val nativeNamespaces = setOf("art", "android", "std", "unwindstack", "scudo", "bionic", "libc", "debuggerd")
    private val knownSymbols = setOf(
        "JNI", "ART", "Android", "GetOatQuickMethodHeader", "OatQuickMethodHeader", "ArtMethod", "Runtime", "Abort",
        "FORTIFY", "Scudo", "SIGABRT", "SIGSEGV", "SIGBUS", "SIGILL", "SIGFPE", "Check",
        "pthread_mutex_lock", "pthread_mutex_unlock", "abort", "terminating", "uncaught"
    )
    private val words = setOf(
        "a", "an", "the", "this", "that", "for", "from", "to", "of", "in", "on", "at", "with", "without", "by",
        "is", "was", "were", "has", "have", "had", "not", "no", "null", "nullptr", "true", "false", "and", "or", "as",
        "it", "be", "been", "being", "expected", "actual", "found", "find", "unable", "cannot", "could", "failed", "failure",
        "fatal", "error", "check", "assertion", "assert", "crash", "while", "during", "because", "due", "abort", "aborted", "aborting", "runtime", "thread", "threads",
        "suspension", "suspend", "suspended", "timed", "timeout", "out", "waiting", "lock", "mutator", "runnable", "native",
        "managed", "stack", "dump", "dumping", "recursive", "detected", "unexpected", "invalid", "valid", "missing", "unknown",
        "entry", "point", "method", "methods", "header", "headers", "oat", "quick", "jit", "code", "cache", "compiled",
        "compilation", "compiling", "interpreter", "interpreted", "class", "object", "obj", "reference", "references", "deleted",
        "stale", "local", "global", "weak", "strong", "handle", "pointer", "address", "pc", "sp", "lr", "size", "length",
        "offset", "count", "capacity", "limit", "bytes", "memory", "allocation", "allocate", "allocator", "heap", "space", "free",
        "freed", "double", "use", "after", "corrupt", "corrupted", "corruption", "mismatch", "exhausted", "overflow", "underflow",
        "alignment", "unaligned", "access", "invalidated", "current", "previous", "return", "returning", "got", "jni", "application",
        "detected", "error", "in", "thread", "application", "failed", "check", "exception", "should", "must", "never", "always",
        "pending", "throwing", "new", "cast", "message", "arm", "arm64", "x86", "process", "pid", "tid", "signal", "code", "build", "id", "file", "line", "source",
        "mutex", "destroyed", "pthread", "condition", "variable", "already", "owner", "current", "thread", "equal", "greater", "less",
        "than", "minimum", "maximum", "requires", "required", "version", "unsupported", "cannot", "use", "created", "initialized",
        "registered", "attached", "detached", "class", "loader", "dex", "method", "quick", "entrypoint", "entrypoints", "header",
        "artmethod", "oatquickmethodheader", "scudo", "fortify", "checkfailed", "runtimeerror", "debug", "assertionfailed"
    )
}
