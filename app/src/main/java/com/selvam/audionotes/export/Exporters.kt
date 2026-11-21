package com.selvam.audionotes.export

import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.selvam.audionotes.data.Transcript
import com.selvam.audionotes.data.formatClock
import com.selvam.audionotes.whisper.WhisperLib
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

enum class ExportFormat(val ext: String, val mime: String, val label: String) {
    TXT("txt", "text/plain", "Text (.txt)"),
    MD("md", "text/markdown", "Markdown (.md)"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "Word (.docx)"),
    PDF("pdf", "application/pdf", "PDF (.pdf)"),
    SRT("srt", "application/x-subrip", "Subtitles (.srt)"),
    VTT("vtt", "text/vtt", "Web subtitles (.vtt)"),
    JSON("json", "application/json", "JSON (.json)"),
}

object Exporters {

    fun fileName(t: Transcript, f: ExportFormat): String {
        val base = t.title.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "transcript" }
        return "$base.${f.ext}"
    }

    fun write(t: Transcript, f: ExportFormat, out: OutputStream) {
        when (f) {
            ExportFormat.TXT -> out.write(plainText(t).toByteArray())
            ExportFormat.MD -> out.write(markdown(t).toByteArray())
            ExportFormat.SRT -> out.write(srt(t).toByteArray())
            ExportFormat.VTT -> out.write(vtt(t).toByteArray())
            ExportFormat.JSON -> out.write(t.toJson().toString(2).toByteArray())
            ExportFormat.DOCX -> docx(t, out)
            ExportFormat.PDF -> pdf(t, out)
        }
    }

    private fun header(t: Transcript): List<String> {
        val date = SimpleDateFormat("d MMM yyyy, h:mm a", Locale.getDefault()).format(Date(t.createdAt))
        val lang = WhisperLib.languageDisplayName(t.language)
        val mode = if (t.translated) "translated to English from $lang" else lang
        return listOf("Length: ${formatClock(t.durationMs)}  ·  Language: $mode  ·  $date")
    }

    /** Transcript as readable paragraphs (a new paragraph every ~60 seconds). */
    fun paragraphs(t: Transcript, withTimes: Boolean): List<String> {
        val result = mutableListOf<String>()
        val sb = StringBuilder()
        var paraStart = -1L
        for (s in t.segments) {
            val text = s.text.trim()
            if (text.isEmpty()) continue
            if (paraStart < 0) paraStart = s.startMs
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(text)
            if (s.endMs - paraStart >= 60_000) {
                result += if (withTimes) "[${formatClock(paraStart)}] $sb" else sb.toString()
                sb.clear()
                paraStart = -1
            }
        }
        if (sb.isNotEmpty()) result += if (withTimes && paraStart >= 0) "[${formatClock(paraStart)}] $sb" else sb.toString()
        return result
    }

    fun notesText(t: Transcript): String = buildString {
        t.notes.forEach { sec ->
            appendLine(sec.title)
            sec.bullets.forEach { appendLine("• $it") }
            appendLine()
        }
    }.trim()

    fun plainText(t: Transcript): String = buildString {
        appendLine(t.title)
        header(t).forEach { appendLine(it) }
        appendLine()
        if (t.notes.isNotEmpty()) {
            appendLine("=== KEY NOTES ===")
            appendLine()
            appendLine(notesText(t))
            appendLine()
        }
        appendLine("=== FULL TRANSCRIPT ===")
        appendLine()
        paragraphs(t, withTimes = true).forEach { appendLine(it); appendLine() }
    }

    fun markdown(t: Transcript): String = buildString {
        appendLine("# ${t.title}")
        appendLine()
        header(t).forEach { appendLine("_${it}_") }
        appendLine()
        if (t.notes.isNotEmpty()) {
            appendLine("## Key notes")
            appendLine()
            t.notes.forEach { sec ->
                appendLine("### ${sec.title}")
                sec.bullets.forEach { appendLine("- $it") }
                appendLine()
            }
        }
        appendLine("## Full transcript")
        appendLine()
        paragraphs(t, withTimes = true).forEach { appendLine(it); appendLine() }
    }

    private fun srtTime(ms: Long) = String.format(Locale.US, "%02d:%02d:%02d,%03d", ms / 3_600_000, (ms / 60_000) % 60, (ms / 1000) % 60, ms % 1000)
    private fun vttTime(ms: Long) = srtTime(ms).replace(',', '.')

    fun srt(t: Transcript): String = buildString {
        t.segments.filter { it.text.isNotBlank() }.forEachIndexed { i, s ->
            appendLine((i + 1).toString())
            appendLine("${srtTime(s.startMs)} --> ${srtTime(s.endMs)}")
            appendLine(s.text.trim())
            appendLine()
        }
    }

    fun vtt(t: Transcript): String = buildString {
        appendLine("WEBVTT")
        appendLine()
        t.segments.filter { it.text.isNotBlank() }.forEach { s ->
            appendLine("${vttTime(s.startMs)} --> ${vttTime(s.endMs)}")
            appendLine(s.text.trim())
            appendLine()
        }
    }

    // ---------------- DOCX (minimal, valid WordprocessingML) ----------------

    private fun xml(s: String) = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it == '\r' || it >= ' ' }

    private fun docx(t: Transcript, out: OutputStream) {
        val body = StringBuilder()
        fun para(text: String, size: Int = 22, bold: Boolean = false, italic: Boolean = false, bullet: Boolean = false) {
            body.append("<w:p>")
            if (bullet) body.append("<w:pPr><w:ind w:left=\"360\" w:hanging=\"240\"/></w:pPr>")
            body.append("<w:r><w:rPr>")
            if (bold) body.append("<w:b/>")
            if (italic) body.append("<w:i/>")
            body.append("<w:sz w:val=\"$size\"/></w:rPr><w:t xml:space=\"preserve\">")
            body.append(xml(if (bullet) "•  $text" else text))
            body.append("</w:t></w:r></w:p>")
        }
        para(t.title, size = 36, bold = true)
        header(t).forEach { para(it, size = 18, italic = true) }
        if (t.notes.isNotEmpty()) {
            para("Key notes", size = 30, bold = true)
            t.notes.forEach { sec ->
                para(sec.title, size = 24, bold = true)
                sec.bullets.forEach { para(it, bullet = true) }
            }
        }
        para("Full transcript", size = 30, bold = true)
        paragraphs(t, withTimes = true).forEach { para(it) }

        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1134" w:right="1134" w:bottom="1134" w:left="1134" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr></w:body></w:document>"""
        val contentTypes = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""
        val rels = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""

        ZipOutputStream(out).use { zip ->
            fun add(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            add("[Content_Types].xml", contentTypes)
            add("_rels/.rels", rels)
            add("word/document.xml", document)
        }
    }

    // ---------------- PDF (Android's built-in PdfDocument; supports Tamil and other scripts) ----------------

    private fun pdf(t: Transcript, out: OutputStream) {
        val pageW = 595
        val pageH = 842
        val margin = 48
        val width = pageW - 2 * margin

        data class Block(val text: String, val size: Float, val bold: Boolean, val gapBefore: Float)
        val blocks = mutableListOf<Block>()
        blocks += Block(t.title, 20f, true, 0f)
        header(t).forEach { blocks += Block(it, 9f, false, 4f) }
        if (t.notes.isNotEmpty()) {
            blocks += Block("Key notes", 15f, true, 16f)
            t.notes.forEach { sec ->
                blocks += Block(sec.title, 12f, true, 10f)
                sec.bullets.forEach { blocks += Block("•  $it", 11f, false, 3f) }
            }
        }
        blocks += Block("Full transcript", 15f, true, 18f)
        paragraphs(t, withTimes = true).forEach { blocks += Block(it, 11f, false, 8f) }

        val doc = PdfDocument()
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
        var y = margin.toFloat()

        for (b in blocks) {
            val paint = TextPaint().apply {
                isAntiAlias = true
                textSize = b.size
                isFakeBoldText = b.bold
                color = android.graphics.Color.BLACK
            }
            val layout = StaticLayout.Builder.obtain(b.text, 0, b.text.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setLineSpacing(0f, 1.15f)
                .build()
            y += b.gapBefore
            var line = 0
            while (line < layout.lineCount) {
                val lineH = (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat()
                if (y + lineH > pageH - margin) {
                    doc.finishPage(page)
                    pageNo++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNo).create())
                    y = margin.toFloat()
                }
                val canvas = page.canvas
                canvas.save()
                canvas.translate(margin.toFloat(), y - layout.getLineTop(line))
                canvas.clipRect(0f, layout.getLineTop(line).toFloat(), width.toFloat(), layout.getLineBottom(line).toFloat())
                layout.draw(canvas)
                canvas.restore()
                y += lineH
                line++
            }
        }
        doc.finishPage(page)
        doc.writeTo(out)
        doc.close()
    }
}
