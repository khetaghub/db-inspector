package com.github.khetaghub.dbinspector

interface DatabaseInspector {

    fun getSchemas(): List<String>

    fun getSchema(schemaName: String): DatabaseSchema

    fun getTableInfo(schemaName: String, tableName: String): TableInfo

    fun getIndexes(schemaName: String): List<TableIndexInfo>

    fun getIndexes(schemaName: String, tableName: String): List<TableIndexInfo>

    fun validateSql(sql: String): SqlValidationResult

    fun explainSql(sql: String): ExplainResult

    fun explainAnalyzeSql(sql: String, timeoutMs: Long): ExplainResult

    fun executeQuery(sql: String, timeoutMs: Long): QueryResult

}
