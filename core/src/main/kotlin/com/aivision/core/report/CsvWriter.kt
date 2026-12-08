package com.aivision.core.report

object CsvWriter {
    fun write(tables: List<Table>, out: Appendable) {
        out.append('﻿') // lets Excel detect UTF-8
        tables.forEachIndexed { index, table ->
            if (index > 0) out.append("\r\n")
            line(out, listOf(table.title))
            line(out, table.header)
            table.rows.forEach { line(out, it) }
        }
    }

    fun line(out: Appendable, values: List<Any>) {
        values.forEachIndexed { i, v ->
            if (i > 0) out.append(',')
            out.append(escape(v))
        }
        out.append("\r\n")
    }

    fun escape(value: Any): String {
        var s = value.toString()
        // Stop spreadsheet programs from running text (such as a filename) as a formula.
        if (value is String && s.length > 1 && s[0] in "=+-@") s = "'$s"
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${s.replace("\"", "\"\"")}\"" else s
    }
}
