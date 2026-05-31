package com.github.khetaghub.dbinspector

import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil

class PostgresDatabaseInspector(
    private val jdbcUrl: String,
    private val username: String,
    private val password: String,
) : DatabaseInspector {

    override fun getSchemas(): List<String> = withConnection("read database schemas") { connection ->
        connection.metaData.schemas.use { resultSet ->
            buildList {
                while (resultSet.next()) {
                    val schema = resultSet.getString("TABLE_SCHEM")
                    if (schema !in SYSTEM_SCHEMAS && !schema.startsWith("pg_")) add(schema)
                }
            }.sorted()
        }
    }

    override fun getSchema(schemaName: String): DatabaseSchema = withConnection("read database schema '$schemaName'") {
        connection -> DatabaseSchema(getTableNames(connection, schemaName).map { getTableInfo(connection, schemaName, it) })
    }

    override fun getTableInfo(schemaName: String, tableName: String): TableInfo =
        withConnection("read table '$schemaName.$tableName'") { connection ->
            getTableInfo(connection, schemaName, tableName)
        }

    override fun getIndexes(schemaName: String): List<TableIndexInfo> =
        withConnection("read indexes for schema '$schemaName'") { connection ->
            getTableNames(connection, schemaName).flatMap { tableName ->
                getIndexes(connection, schemaName, tableName)
            }.sortedWith(compareBy(TableIndexInfo::tableName, TableIndexInfo::name))
        }

    override fun getIndexes(schemaName: String, tableName: String): List<TableIndexInfo> =
        withConnection("read indexes for table '$schemaName.$tableName'") { connection ->
            getIndexes(connection, schemaName, tableName)
        }

    override fun validateSql(sql: String): SqlValidationResult {
        val normalizedSql = normalizeSingleStatement(sql)
        return try {
            withConnection("validate SQL") { connection ->
                connection.createStatement().use { statement ->
                    statement.execute("PREPARE db_connector_validation AS $normalizedSql")
                    statement.execute("DEALLOCATE db_connector_validation")
                }
            }
            SqlValidationResult(valid = true)
        } catch (exception: DbConnectorException) {
            SqlValidationResult(valid = false, errorMessage = exception.cause?.message ?: exception.message)
        }
    }

    override fun explainSql(sql: String): ExplainResult {
        val normalizedSql = requireReadOnlyStatement(sql)
        return withConnection("explain SQL") { connection ->
            ExplainResult(executePlan(connection, "EXPLAIN $normalizedSql"), analyzed = false)
        }
    }

    override fun explainAnalyzeSql(sql: String, timeoutMs: Long): ExplainResult {
        val normalizedSql = requireReadOnlyStatement(sql)
        return readOnlyTransaction("explain and analyze SQL", timeoutMs) { connection ->
            ExplainResult(
                executePlan(connection, "EXPLAIN (ANALYZE, BUFFERS, FORMAT TEXT) $normalizedSql"),
                analyzed = true,
            )
        }
    }

    override fun executeQuery(sql: String, timeoutMs: Long): QueryResult {
        val normalizedSql = requireReadOnlyStatement(sql)
        val started = System.nanoTime()
        return readOnlyTransaction("run SELECT", timeoutMs) { connection ->
            connection.prepareStatement("SELECT * FROM ($normalizedSql) AS db_connector_query LIMIT ?").use { statement ->
                statement.queryTimeout = seconds(timeoutMs)
                statement.setInt(1, MAX_RESULT_ROWS + 1)
                statement.executeQuery().use { resultSet ->
                    val metadata = resultSet.metaData
                    val columns = (1..metadata.columnCount).map(metadata::getColumnLabel)
                    val rows = buildList {
                        while (resultSet.next()) {
                            add(columns.mapIndexed { index, column -> column to jdbcValue(resultSet, index + 1) }.toMap())
                        }
                    }
                    val truncated = rows.size > MAX_RESULT_ROWS
                    QueryResult(
                        columns = columns,
                        rows = if (truncated) rows.dropLast(1) else rows,
                        rowCount = minOf(rows.size, MAX_RESULT_ROWS),
                        truncated = truncated,
                        executionMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started),
                    )
                }
            }
        }
    }

    private fun getTableNames(connection: Connection, schemaName: String): List<String> =
        connection.metaData.getTables(connection.catalog, schemaName, "%", arrayOf("TABLE")).use { resultSet ->
            buildList { while (resultSet.next()) add(resultSet.getString("TABLE_NAME")) }.sorted()
        }

    private fun getIndexes(connection: Connection, schemaName: String, tableName: String): List<TableIndexInfo> {
        requireTable(connection, schemaName, tableName)
        val primaryKeyNames = getPrimaryKeys(connection, schemaName, tableName).mapTo(mutableSetOf()) { it.indexName }
        val indexes = linkedMapOf<String, MutableIndex>()
        connection.metaData.getIndexInfo(connection.catalog, schemaName, tableName, false, false).use { resultSet ->
            while (resultSet.next()) {
                val indexName = resultSet.getString("INDEX_NAME") ?: continue
                if (resultSet.getShort("TYPE") == DatabaseMetaData.tableIndexStatistic) continue
                val index = indexes.getOrPut(indexName) {
                    MutableIndex(indexName, !resultSet.getBoolean("NON_UNIQUE"), indexName in primaryKeyNames)
                }
                resultSet.getString("COLUMN_NAME")?.let { columnName ->
                    index.columns += resultSet.getShort("ORDINAL_POSITION").toInt() to columnName
                }
            }
        }
        return indexes.values.map { index ->
            TableIndexInfo(
                schemaName,
                tableName,
                index.name,
                index.columns.sortedBy { it.first }.map { it.second },
                index.unique,
                index.primary,
            )
        }.sortedBy { it.name }
    }

    private fun getTableInfo(connection: Connection, schemaName: String, tableName: String): TableInfo {
        requireTable(connection, schemaName, tableName)
        val primaryKeys = getPrimaryKeys(connection, schemaName, tableName)
        val foreignKeys = linkedMapOf<String, MutableForeignKey>()
        connection.metaData.getImportedKeys(connection.catalog, schemaName, tableName).use { resultSet ->
            while (resultSet.next()) {
                val name = resultSet.getString("FK_NAME")
                val foreignKey = foreignKeys.getOrPut(name) {
                    MutableForeignKey(name, resultSet.getString("PKTABLE_SCHEM"), resultSet.getString("PKTABLE_NAME"))
                }
                val sequence = resultSet.getShort("KEY_SEQ").toInt()
                foreignKey.columns += sequence to resultSet.getString("FKCOLUMN_NAME")
                foreignKey.referencedColumns += sequence to resultSet.getString("PKCOLUMN_NAME")
            }
        }
        val columns = connection.metaData.getColumns(connection.catalog, schemaName, tableName, "%").use { resultSet ->
            buildList {
                while (resultSet.next()) {
                    add(ColumnInfo(resultSet.getString("COLUMN_NAME"), resultSet.getString("TYPE_NAME"),
                        resultSet.getInt("NULLABLE") == DatabaseMetaData.columnNullable))
                }
            }
        }
        return TableInfo(schemaName, tableName, columns, primaryKeys.sortedBy { it.sequence }.map { it.columnName },
            foreignKeys.values.map { foreignKey ->
                ForeignKeyInfo(foreignKey.name, foreignKey.columns.sortedBy { it.first }.map { it.second },
                    foreignKey.referencedSchema, foreignKey.referencedTable,
                    foreignKey.referencedColumns.sortedBy { it.first }.map { it.second })
            }.sortedBy { it.name })
    }

    private fun requireTable(connection: Connection, schemaName: String, tableName: String) {
        val exists = connection.metaData.getTables(connection.catalog, schemaName, tableName, arrayOf("TABLE")).use { it.next() }
        if (!exists) throw DbConnectorException("Table '$schemaName.$tableName' does not exist")
    }

    private fun getPrimaryKeys(connection: Connection, schemaName: String, tableName: String): List<PrimaryKey> =
        connection.metaData.getPrimaryKeys(connection.catalog, schemaName, tableName).use { resultSet ->
            buildList {
                while (resultSet.next()) {
                    add(PrimaryKey(resultSet.getString("COLUMN_NAME"), resultSet.getShort("KEY_SEQ").toInt(),
                        resultSet.getString("PK_NAME")))
                }
            }
        }

    private fun executePlan(connection: Connection, statementSql: String): List<String> =
        connection.createStatement().use { statement -> statement.executeQuery(statementSql).use { it.readFirstColumn() } }

    private fun ResultSet.readFirstColumn(): List<String> = buildList { while (next()) add(getString(1)) }

    private fun <T> readOnlyTransaction(action: String, timeoutMs: Long, block: (Connection) -> T): T {
        invalidArgumentUnless(timeoutMs in 1..MAX_TIMEOUT_MS) { "timeoutMs must be between 1 and $MAX_TIMEOUT_MS" }
        return try {
            withConnection(action) { connection ->
                connection.isReadOnly = true
                connection.autoCommit = false
                try {
                    connection.createStatement().use { it.execute("SET TRANSACTION READ ONLY") }
                    connection.prepareStatement("SELECT set_config('statement_timeout', ?, true)").use { statement ->
                        statement.setString(1, timeoutMs.toString())
                        statement.executeQuery().use { it.next() }
                    }
                    block(connection).also { connection.rollback() }
                } finally {
                    runCatching { connection.rollback() }
                }
            }
        } catch (exception: DbConnectorException) {
            val cause = exception.cause
            if (cause is SQLException && cause.sqlState == QUERY_CANCELLED_SQL_STATE) {
                throw DbConnectorTimeoutException("$action exceeded timeout of $timeoutMs ms", cause)
            }
            throw exception
        }
    }

    private fun requireReadOnlyStatement(sql: String): String {
        val normalized = normalizeSingleStatement(sql)
        rejectQueryIf(containsComment(normalized)) { "SQL comments are not allowed" }
        val tokens = unquotedTokens(normalized)
        rejectQueryIf(tokens.firstOrNull() !in setOf("select", "with")) { "Only SELECT or WITH read-only queries are allowed" }
        val forbidden = tokens.filter { it in FORBIDDEN_KEYWORDS }.distinct()
        rejectQueryIf(forbidden.isNotEmpty()) { "Forbidden SQL keyword(s): ${forbidden.joinToString(", ")}" }
        return normalized
    }

    private fun normalizeSingleStatement(sql: String): String {
        val normalized = sql.trim().removeSuffix(";").trim()
        invalidArgumentUnless(normalized.isNotEmpty()) { "SQL must not be blank" }
        rejectQueryIf(';' in normalized) { "Only one SQL statement is allowed" }
        return normalized
    }

    private fun rejectQueryIf(condition: Boolean, message: () -> String) {
        if (condition) throw DbConnectorQueryRejectedException(message())
    }

    private fun invalidArgumentUnless(condition: Boolean, message: () -> String) {
        if (!condition) throw DbConnectorInvalidArgumentException(message())
    }

    private fun containsComment(sql: String): Boolean = scanUnquoted(sql) { text, index ->
        (text[index] == '-' && text.getOrNull(index + 1) == '-') ||
            (text[index] == '/' && text.getOrNull(index + 1) == '*')
    }

    private fun unquotedTokens(sql: String): List<String> {
        val clean = StringBuilder()
        var quote: Char? = null
        var index = 0
        while (index < sql.length) {
            val char = sql[index]
            if (quote != null) {
                if (char == quote && sql.getOrNull(index + 1) == quote) index++ else if (char == quote) quote = null
                clean.append(' ')
            } else if (char == '\'' || char == '"') {
                quote = char
                clean.append(' ')
            } else clean.append(char)
            index++
        }
        return Regex("[A-Za-z_][A-Za-z0-9_$]*").findAll(clean).map { it.value.lowercase(Locale.ROOT) }.toList()
    }

    private fun scanUnquoted(sql: String, match: (String, Int) -> Boolean): Boolean {
        var quote: Char? = null
        var index = 0
        while (index < sql.length) {
            val char = sql[index]
            if (quote != null) {
                if (char == quote && sql.getOrNull(index + 1) == quote) index++ else if (char == quote) quote = null
            } else if (char == '\'' || char == '"') quote = char else if (match(sql, index)) return true
            index++
        }
        return false
    }

    private fun jdbcValue(resultSet: ResultSet, index: Int): Any? {
        val value = resultSet.getObject(index) ?: return null
        return when (resultSet.metaData.getColumnType(index)) {
            Types.ARRAY -> (value as java.sql.Array).array
            Types.BINARY, Types.VARBINARY, Types.LONGVARBINARY -> "<binary>"
            else -> when (value) {
                is Number, is Boolean, is String -> value
                else -> value.toString()
            }
        }
    }

    private fun seconds(timeoutMs: Long): Int = ceil(timeoutMs / 1000.0).toInt().coerceAtLeast(1)

    private fun <T> withConnection(action: String, block: (Connection) -> T): T =
        try {
            DriverManager.getConnection(jdbcUrl, username, password).use(block)
        } catch (exception: SQLException) {
            throw DbConnectorException("Failed to $action: ${exception.message}", exception)
        }

    private data class PrimaryKey(val columnName: String, val sequence: Int, val indexName: String)
    private data class MutableIndex(val name: String, val unique: Boolean, val primary: Boolean,
        val columns: MutableList<Pair<Int, String>> = mutableListOf())
    private data class MutableForeignKey(val name: String, val referencedSchema: String, val referencedTable: String,
        val columns: MutableList<Pair<Int, String>> = mutableListOf(),
        val referencedColumns: MutableList<Pair<Int, String>> = mutableListOf())

    private companion object {
        const val QUERY_CANCELLED_SQL_STATE = "57014"
        const val MAX_RESULT_ROWS = 10_000
        const val MAX_TIMEOUT_MS = 60_000L
        val SYSTEM_SCHEMAS = setOf("information_schema")
        val FORBIDDEN_KEYWORDS = setOf("insert", "update", "delete", "merge", "drop", "alter", "truncate",
            "create", "grant", "revoke", "copy", "call", "do", "into")
    }
}
