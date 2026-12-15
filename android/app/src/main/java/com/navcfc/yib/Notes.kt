package com.navcfc.yib

/** Port of the desktop app's transcript parser and Markdown insights builder. */
object Notes {
    data class Entry(val start: String, val end: String, val text: String)

    private fun cleanTs(value: String): String {
        var v = value.trim().trim('[', ']').trim()
        v = v.split(Regex("\\s+")).firstOrNull()?.takeIf { it.isNotEmpty() } ?: v
        return v.replace(",", ".").replace("،", ".")
    }

    fun parseTranscript(raw: String): List<Entry> {
        val norm = raw.replace("\r\n", "\n").replace("\r", "\n")
        val entries = mutableListOf<Entry>()
        for (block in norm.split("\n\n")) {
            val lines = block.split("\n").map { it.trim() }
                .filter { it.isNotEmpty() && it != "WEBVTT" && !it.startsWith("NOTE") }
            val idx = lines.indexOfFirst { it.contains("-->") }
            if (idx < 0) continue
            val parts = lines[idx].split("-->")
            if (parts.size < 2) continue
            val text = lines.drop(idx + 1).joinToString(" ")
                .replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&").replace("&quot;", "\"").trim()
            if (text.isNotEmpty()) entries.add(Entry(cleanTs(parts[0]), cleanTs(parts[1]), text))
        }
        if (entries.isEmpty()) {
            val pat = Regex("^\\[?([0-9:.,]+)\\s+-->\\s+([0-9:.,]+)\\]?\\s+(.+)$")
            for (line in norm.split("\n")) {
                val m = pat.matchEntire(line.trim()) ?: continue
                val t = m.groupValues[3].trim()
                if (t.isNotEmpty()) entries.add(Entry(cleanTs(m.groupValues[1]), cleanTs(m.groupValues[2]), t))
            }
        }
        if (entries.isEmpty()) {
            norm.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { i, l ->
                entries.add(Entry(String.format("00:%02d", i), "", l))
            }
        }
        return entries
    }

    fun build(title: String, sourceUrl: String, transcriptName: String, entries: List<Entry>): String {
        val texts = entries.map { it.text }
        val sentences = texts.joinToString(" ").split(Regex("[.!?؟۔؛]"))
            .map { it.trim() }.filter { it.length > 35 }
        var picked = sentences.take(6)
        if (picked.size < 3) {
            val size = maxOf(2, entries.size / 5)
            picked = texts.chunked(size).map { it.joinToString(" ") }
        }
        val summary = if (picked.isNotEmpty()) {
            picked.take(6).joinToString("\n") { p ->
                "- " + p + (if (p.endsWith(".") || p.endsWith("؟") || p.endsWith("!")) "" else ".")
            }
        } else "Summary needs a longer transcript. Use the AI prompt below with the full timestamped text."

        val count = minOf(8, maxOf(if (entries.size < 18) 3 else 1, entries.size / 18))
        val stride = maxOf(1, entries.size / count)
        val chapters = (entries.indices step stride).map { i ->
            "[${entries[i].start}] " + entries[i].text.split(Regex("\\s+")).take(10).joinToString(" ")
        }.take(count)
        val minimum = if (entries.size < 25) 35 else 70
        val quotes = entries.filter { it.text.length in minimum..220 }
            .sortedByDescending { it.text.length }.take(8)

        val md = StringBuilder()
        md.append("# $title Insights\n\n")
        md.append("Source: ${sourceUrl.ifBlank { "Local transcript" }}\n\n")
        md.append("Transcript file: $transcriptName\n\n")
        md.append("## Summary\n\n$summary\n\n## Chapters\n\n")
        md.append(chapters.joinToString("\n") { "- $it" })
        md.append("\n\n## Pull Quotes\n\n")
        md.append(quotes.joinToString("\n") { "- [${it.start}] \"${it.text}\"" })
        md.append("\n\n## AI Refinement Prompt\n\n")
        md.append(
            "Use the timestamped transcript below to produce a concise executive summary, chapter titles, key quotes, " +
                "topic tags, and any notable timestamps. Preserve timestamps exactly when citing moments.\n\n"
        )
        md.append("## Timestamped Transcript\n\n")
        md.append(entries.joinToString("\n") { "[${it.start}] ${it.text}" })
        md.append("\n")
        return md.toString()
    }
}
