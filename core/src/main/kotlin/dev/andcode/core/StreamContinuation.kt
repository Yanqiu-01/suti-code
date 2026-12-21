package dev.andcode.core

// Use only at a retry boundary. Never deduplicate repetitions inside one model answer.
internal fun mergeContinuation(old: String, fresh: String): String {
    if (old.isEmpty() || fresh == old) return fresh
    if (fresh.isEmpty()) return old
    if (fresh.startsWith(old)) return fresh
    if (old.startsWith(fresh) && (fresh.length >= 4 || fresh.length == old.length)) return old
    if (old.length >= 8 && fresh.contains(old)) return fresh
    if (fresh.length >= 8 && old.contains(fresh)) return old
    val overlap = suffixOverlap(old, fresh)
    // A substantial tail match is continuation evidence, not a regenerated answer.
    if (overlap >= 4 && (overlap >= 16 || minOf(old.length, fresh.length) < 24))
        return old + fresh.substring(overlap)
    if (minOf(old.length, fresh.length) >= 8) {
        val a = comparisonText(old)
        val b = comparisonText(fresh)
        if (minOf(a.length,b.length) >= 6) {
            if (b.contains(a)) return fresh
            if (a.contains(b)) return old
            if (minOf(a.length,b.length) >= 20 && isRewrite(a,b)) {
                // Keep the old tail while an interrupted replay is still shorter.
                return if (b.length * 100L >= a.length * 94L) fresh else old
            }
        }
    }
    return old + fresh.substring(if (overlap >= 4) overlap else 0)
}

// KMP over the shorter length avoids quadratic scans of repeated code/indentation.
private fun suffixOverlap(a: String, b: String): Int {
    val n = minOf(a.length,b.length)
    if (n < 4) return 0
    val prefix = IntArray(n)
    var k = 0
    for (i in 1 until n) {
        while (k > 0 && b[i] != b[k]) k = prefix[k-1]
        if (b[i] == b[k]) k++
        prefix[i] = k
    }
    k = 0
    for (i in a.length-n until a.length) {
        while (k > 0 && a[i] != b[k]) k = prefix[k-1]
        if (a[i] == b[k]) k++
    }
    return k
}

private fun comparisonText(s: String) = buildString(s.length) {
    for (c in s) if (!c.isWhitespace() && c !in "，。！？、；：,.!?;：*#`“”‘’") append(c)
}

// Match ordered triples across the answer, not just its first and last sentences.
// Bound the comparison sample for very long replies and keep the original formatting.
private fun isRewrite(a: String,b: String): Boolean {
    val short = if(a.length<=b.length) a else b
    val long = if(a.length<=b.length) b else a
    if (short.length < 256 || short.length.toDouble()/long.length < .72) return false
    val sample=minOf(short.length,12_000)
    val step=maxOf(24,sample/240)
    val needle=24
    var cursor=0
    var matched=0
    var total=0
    var tailMatched=0
    for (i in 0..sample-needle step step) {
        total++
        val latest=minOf(long.length-needle,cursor+maxOf(128,step*5))
        var found=-1
        if(cursor<=latest) {
            for(j in cursor..latest) if(long.regionMatches(j,short,i,needle)) {found=j;break}
        }
        if(found>=0) {
            matched++
            if(i>=sample*2/3)tailMatched++
            cursor=found+needle
        }
    }
    // Ordered samples through the middle and the final third distinguish a
    // complete replay from two unrelated answers sharing boilerplate bookends.
    return matched.toDouble()/total>=.76 && tailMatched.toDouble()/maxOf(1,total/3)>=.42
}
