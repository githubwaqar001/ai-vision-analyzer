package com.aivision.core.report

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Minimal Office Open XML workbook: one sheet per table, bold header, no external library. */
object XlsxWriter {
    fun write(tables: List<Table>, out: OutputStream) {
        val names = sheetNames(tables.map { it.title })
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, content: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            val head = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
            val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
            val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
            val type = "application/vnd.openxmlformats-officedocument.spreadsheetml"
            entry(
                "[Content_Types].xml",
                "$head<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                    "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                    "<Override PartName=\"/xl/workbook.xml\" ContentType=\"$type.sheet.main+xml\"/>" +
                    "<Override PartName=\"/xl/styles.xml\" ContentType=\"$type.styles+xml\"/>" +
                    names.indices.joinToString("") {
                        "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"$type.worksheet+xml\"/>"
                    } + "</Types>"
            )
            entry(
                "_rels/.rels",
                "$head<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"$rel/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>"
            )
            entry(
                "xl/workbook.xml",
                "$head<workbook xmlns=\"$main\" xmlns:r=\"$rel\"><sheets>" +
                    names.mapIndexed { i, n -> "<sheet name=\"${xml(n)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }
                        .joinToString("") + "</sheets></workbook>"
            )
            entry(
                "xl/_rels/workbook.xml.rels",
                "$head<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                    names.indices.joinToString("") {
                        "<Relationship Id=\"rId${it + 1}\" Type=\"$rel/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>"
                    } +
                    "<Relationship Id=\"rId${names.size + 1}\" Type=\"$rel/styles\" Target=\"styles.xml\"/></Relationships>"
            )
            entry(
                "xl/styles.xml",
                "$head<styleSheet xmlns=\"$main\"><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
                    "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>" +
                    "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>" +
                    "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>" +
                    "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>" +
                    "<cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>" +
                    "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/></cellXfs>" +
                    "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"
            )
            tables.forEachIndexed { index, table ->
                zip.putNextEntry(ZipEntry("xl/worksheets/sheet${index + 1}.xml"))
                fun put(s: String) = zip.write(s.toByteArray(Charsets.UTF_8))
                put("$head<worksheet xmlns=\"$main\">")
                put("<sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" state=\"frozen\"/></sheetView></sheetViews>")
                put("<cols>")
                for (c in table.header.indices) {
                    val longest = maxOf(table.header[c].length, table.rows.take(200).maxOfOrNull { it[c].toString().length } ?: 0)
                    put("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"${(longest + 2).coerceIn(8, 60)}\" customWidth=\"1\"/>")
                }
                put("</cols><sheetData>")
                put(row(table.header, 1))
                table.rows.forEach { put(row(it, 0)) }
                put("</sheetData></worksheet>")
                zip.closeEntry()
            }
        }
    }

    private fun row(values: List<Any>, style: Int): String = "<row>" + values.joinToString("") { v ->
        val s = if (style != 0) " s=\"$style\"" else ""
        if (v is Number && v.toDouble().isFinite()) "<c$s><v>$v</v></c>"
        else "<c$s t=\"inlineStr\"><is><t xml:space=\"preserve\">${xml(v.toString())}</t></is></c>"
    } + "</row>"

    private fun xml(s: String): String = buildString {
        for (c in s) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c < ' ' && c != '\n' && c != '\t' && c != '\r' -> {}
            else -> append(c)
        }
    }

    private fun sheetNames(titles: List<String>): List<String> {
        val used = HashSet<String>()
        return titles.map { title ->
            val base = title.filter { it !in "[]:*?/\\" }.take(28).ifBlank { "Sheet" }
            var name = base
            var n = 2
            while (!used.add(name.lowercase())) name = "$base ${n++}"
            name
        }
    }
}
