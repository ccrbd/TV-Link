package com.tvlink.tv

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One subtitle line: shown from [start] to [end] (ms). [text] keeps simple <i>, <b>, <u> and <font color> tags. */
class Cue(val start: Long, val end: Long, val text: String)

/** Reads subtitle files: SubRip (.srt), WebVTT, SubStation (.ass, .ssa) and MicroDVD (.sub, .txt). */
object SubText {

    /** The text of a file in the encoding it most likely has. */
    fun decode(b: ByteArray): String {
        fun at(i: Int) = b.getOrNull(i)?.toInt()?.and(0xFF) ?: -1
        return when {
            at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> String(b, 3, b.size - 3, Charsets.UTF_8)
            at(0) == 0xFF && at(1) == 0xFE -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
            at(0) == 0xFE && at(1) == 0xFF -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
            else -> try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString()
            } catch (e: Exception) {
                // Old Western files. Files in other old encodings will look wrong, as in most players.
                String(b, runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1))
            }
        }
    }

    fun parse(b: ByteArray, kind: String): List<Cue> = parse(decode(b), kind)

    fun parse(s: String, kind: String): List<Cue> {
        val t = s.replace("\r\n", "\n").replace('\r', '\n')
        val cues = when {
            t.trimStart().startsWith("WEBVTT") -> timed(t)
            kind == "ass" || kind == "ssa" || t.contains("[Events]") -> ass(t)
            Regex("^\\s*\\{\\d+\\}\\{\\d*\\}", RegexOption.MULTILINE).containsMatchIn(t.take(2000)) -> microDvd(t)
            else -> timed(t)
        }
        return cues.filter { it.end > it.start && it.text.isNotBlank() }.sortedBy { it.start }
    }

    private val TIME = Regex("(?:(\\d+):)?(\\d{1,2}):(\\d{1,2})[,.](\\d{1,3})")
    private fun ms(m: MatchResult): Long {
        val (h, mi, se, f) = m.destructured
        val frac = f.padEnd(3, '0').take(3).toLong()
        return ((h.ifEmpty { "0" }.toLong() * 60 + mi.toLong()) * 60 + se.toLong()) * 1000 + frac
    }

    /** SubRip and WebVTT: a line with "start --> end", then the text up to an empty line. */
    private fun timed(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        val lines = t.split('\n')
        var i = 0
        while (i < lines.size) {
            val l = lines[i]
            val arrow = l.indexOf("-->")
            if (arrow < 0) { i++; continue }
            val a = TIME.find(l.substring(0, arrow)); val b = TIME.find(l.substring(arrow + 3))
            i++
            val text = StringBuilder()
            while (i < lines.size && lines[i].isNotBlank()) {
                if (lines[i].contains("-->") && TIME.containsMatchIn(lines[i])) break
                if (text.isNotEmpty()) text.append('\n')
                text.append(lines[i]); i++
            }
            if (a != null && b != null) out.add(Cue(ms(a), ms(b), clean(text.toString())))
        }
        return out
    }

    /** Keeps the few tags a TV can show and drops the rest. */
    private fun clean(s: String): String = s
        .replace(Regex("<(\\d{2}:)?\\d{2}:\\d{2}\\.\\d{3}>"), "") // WebVTT karaoke times
        .replace(Regex("</?(c|v|lang|ruby|rt|span)(\\.[^ >]*)?( [^>]*)?>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("\\{\\\\[^}]*\\}"), "") // SubStation codes that some .srt files carry
        .replace(Regex("\\{/?[ibu]\\}", RegexOption.IGNORE_CASE)) { m -> "<" + m.value.trim('{', '}') + ">" }
        .trim()

    /** SubStation Alpha: "Dialogue:" lines in the [Events] part, the text being the last field. */
    private fun ass(t: String): List<Cue> {
        val out = ArrayList<Cue>()
        var fields = listOf("layer", "start", "end", "style", "name", "marginl", "marginr", "marginv", "effect", "text")
        var events = false
        for (raw in t.split('\n')) {
            val l = raw.trim()
            if (l.startsWith("[")) { events = l.equals("[Events]", true); continue }
            if (!events) continue
            if (l.startsWith("Format:", true)) { fields = l.substringAfter(':').split(',').map { it.trim().lowercase() }; continue }
            if (!l.startsWith("Dialogue:", true)) continue
            val v = l.substringAfter(':').split(',', limit = fields.size).map { it.trim() }
            if (v.size < fields.size) continue
            val a = TIME.find(v[fields.indexOf("start")]) ?: continue
            val b = TIME.find(v[fields.indexOf("end")]) ?: continue
            var text = v[fields.indexOf("text").takeIf { it >= 0 } ?: (v.size - 1)]
            // Italic and bold codes become tags, every other code (place, colour, karaoke, drawing) goes.
            text = text.replace(Regex("\\{[^}]*\\}")) { m ->
                val c = m.value
                buildString {
                    if (c.contains("\\i1")) append("<i>"); if (c.contains("\\i0")) append("</i>")
                    if (c.contains("\\b1")) append("<b>"); if (c.contains("\\b0")) append("</b>")
                }
            }.replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
            if (text.isNotBlank()) out.add(Cue(ms(a), ms(b), text.trim()))
        }
        return out
    }

    /** MicroDVD: "{first frame}{last frame}text|second line". The first line may give the frame rate. */
    private fun microDvd(t: String): List<Cue> {
        val re = Regex("^\\s*\\{(\\d+)\\}\\{(\\d*)\\}(.*)$")
        val out = ArrayList<Cue>()
        var fps = 23.976
        for (l in t.split('\n')) {
            val m = re.find(l) ?: continue
            val a = m.groupValues[1].toLong(); val b = m.groupValues[2].toLongOrNull() ?: (a + 72)
            val text = m.groupValues[3]
            if (a <= 1 && b <= 1) { text.trim().toDoubleOrNull()?.takeIf { it in 5.0..120.0 }?.let { fps = it }; continue }
            val clean = text.replace(Regex("\\{[^}]*\\}"), "").replace('|', '\n').trim()
            out.add(Cue((a * 1000 / fps).toLong(), (b * 1000 / fps).toLong(), clean))
        }
        return out
    }

    /** The lines to show at [t] ms. Cues are sorted by start. */
    fun at(cues: List<Cue>, t: Long): String {
        if (cues.isEmpty()) return ""
        // The first cue that could still be showing: none lasts longer than a few minutes.
        var lo = 0; var hi = cues.size
        val from = t - 600_000
        while (lo < hi) { val mid = (lo + hi) / 2; if (cues[mid].start < from) lo = mid + 1 else hi = mid }
        val sb = StringBuilder()
        for (k in lo until cues.size) {
            val c = cues[k]
            if (c.start > t) break
            if (t < c.end) { if (sb.isNotEmpty()) sb.append('\n'); sb.append(c.text) }
        }
        return sb.toString()
    }
}
