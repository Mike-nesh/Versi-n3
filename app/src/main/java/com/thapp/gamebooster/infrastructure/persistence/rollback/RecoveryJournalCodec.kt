package com.thapp.gamebooster.infrastructure.persistence.rollback

import android.util.Base64

data class JournalLayout(
    val header: String,
    val columns: Int,
    val numericColumns: Set<Int> = emptySet(),
)

object RecoveryJournalCodec {

    private const val FIELD_SEPARATOR = "|"
    private const val ROW_SEPARATOR = "\n"

    fun encode(layout: JournalLayout, rows: List<List<String>>): String =
        (listOf(layout.header) + rows.map { row ->
            require(row.size == layout.columns) { "Registro incompleto; conservar y revisar" }
            row.mapIndexed { index, value ->
                if (index in layout.numericColumns) {
                    require(value.toLongOrNull() != null) { "Campo numerico invalido" }
                    value
                } else {
                    encodeText(value)
                }
            }.joinToString(FIELD_SEPARATOR)
        }).joinToString(ROW_SEPARATOR)

    fun decode(layout: JournalLayout, raw: String): List<List<String>> {
        val lines = raw.split(ROW_SEPARATOR)
        require(lines.first() == layout.header) { "Version de registro desconocida" }
        return lines.drop(1).map { line ->
            val fields = line.split(FIELD_SEPARATOR)
            require(fields.size == layout.columns) { "Registro incompleto; conservar y revisar" }
            fields.mapIndexed { index, field ->
                if (index in layout.numericColumns) {
                    require(field.toLongOrNull() != null) { "Campo numerico invalido" }
                    field
                } else {
                    decodeText(field)
                }
            }
        }
    }

    private fun encodeText(text: String): String =
        Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private fun decodeText(text: String): String =
        String(Base64.decode(text, Base64.NO_WRAP), Charsets.UTF_8)
}
