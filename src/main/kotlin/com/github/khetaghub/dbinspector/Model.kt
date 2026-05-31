package com.github.khetaghub.dbinspector

data class DatabaseSchema(
    val tables: List<TableInfo>,
)

data class TableInfo(
    val schemaName: String,
    val name: String,
    val columns: List<ColumnInfo>,
    val primaryKeyColumns: List<String>,
    val foreignKeys: List<ForeignKeyInfo>,
)

data class ColumnInfo(
    val name: String,
    val typeName: String,
    val nullable: Boolean,
)

data class ForeignKeyInfo(
    val name: String,
    val columns: List<String>,
    val referencedSchema: String,
    val referencedTable: String,
    val referencedColumns: List<String>,
)

data class TableIndexInfo(
    val schemaName: String,
    val tableName: String,
    val name: String,
    val columns: List<String>,
    val unique: Boolean,
    val primary: Boolean,
)

data class SqlValidationResult(
    val valid: Boolean,
    val errorMessage: String? = null,
)

data class ExplainResult(
    val planLines: List<String>,
    val analyzed: Boolean,
) {
    val planText: String = planLines.joinToString("\n")
}

data class QueryResult(
    val columns: List<String>,
    val rows: List<Map<String, Any?>>,
    val rowCount: Int,
    val truncated: Boolean,
    val executionMs: Long,
)
