package com.github.khetaghub.dbinspector

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.postgresql.PostgreSQLContainer
import java.sql.DriverManager
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@Testcontainers(disabledWithoutDocker = true)
class PostgresDbConnectorTest {

    private val connector = PostgresDatabaseInspector(
        jdbcUrl = postgres.jdbcUrl,
        username = postgres.username,
        password = postgres.password,
    )

    @Test
    fun `creates postgres connector through database client facade`() {
        val config = PostgresInspectorConfig(
            jdbcUrl = postgres.jdbcUrl,
            username = postgres.username,
            password = postgres.password,
        )
        val database = DbInspector.connect(config)

        assertTrue("public" in database.getSchemas())
        assertEquals(1, database.executeQuery("SELECT 1 AS value", timeoutMs = 1_000).rowCount)
    }

    @Test
    fun `returns full database schema`() {
        val schema = connector.getSchema("public")

        assertEquals(listOf("customers", "orders"), schema.tables.map { it.name })
        assertEquals(listOf("id"), schema.tables.single { it.name == "customers" }.primaryKeyColumns)
        assertEquals(
            "customers",
            schema.tables.single { it.name == "orders" }.foreignKeys.single().referencedTable,
        )
    }

    @Test
    fun `returns available schemas and reads another schema`() {
        assertTrue(connector.getSchemas().containsAll(listOf("public", "reporting")))
        assertEquals(listOf("daily_totals"), connector.getSchema("reporting").tables.map { it.name })
        assertEquals("reporting", connector.getTableInfo("reporting", "daily_totals").schemaName)
        assertTrue(connector.getIndexes("reporting", "daily_totals").single { it.primary }.columns == listOf("report_date"))
    }

    @Test
    fun `returns table columns keys and nullability`() {
        val orders = connector.getTableInfo("public", "orders")

        assertEquals("public", orders.schemaName)
        assertEquals(listOf("id"), orders.primaryKeyColumns)
        assertFalse(orders.columns.single { it.name == "total" }.nullable)
        assertTrue(orders.columns.single { it.name == "notes" }.nullable)
        assertEquals("numeric", orders.columns.single { it.name == "total" }.typeName)

        val customerForeignKey = orders.foreignKeys.single()
        assertEquals(listOf("customer_id"), customerForeignKey.columns)
        assertEquals("customers", customerForeignKey.referencedTable)
        assertEquals(listOf("id"), customerForeignKey.referencedColumns)
    }

    @Test
    fun `returns regular unique and primary indexes`() {
        val customerIndexes = connector.getIndexes("public", "customers")
        val orderIndexes = connector.getIndexes("public", "orders")

        assertTrue(customerIndexes.single { it.name == "customers_email_uidx" }.unique)
        assertTrue(customerIndexes.single { it.name == "customers_pkey" }.primary)
        assertEquals(
            listOf("status", "created_at"),
            orderIndexes.single { it.name == "orders_status_created_at_idx" }.columns,
        )
    }

    @Test
    fun `returns indexes for full schema`() {
        val indexes = connector.getIndexes("public")

        assertTrue(indexes.any {
            it.schemaName == "public" && it.tableName == "customers" && it.name == "customers_email_uidx" && it.unique
        })
        assertTrue(indexes.any {
            it.tableName == "orders" && it.name == "orders_status_created_at_idx" &&
                it.columns == listOf("status", "created_at")
        })
    }

    @Test
    fun `validates correct SQL without executing data changes`() {
        val result = connector.validateSql("UPDATE orders SET status = 'CANCELLED' WHERE id = 1")

        assertTrue(result.valid)
        assertEquals("PENDING", orderStatus(1))
    }

    @Test
    fun `returns validation error for invalid SQL`() {
        val result = connector.validateSql("SELECT missing_column FROM orders")

        assertFalse(result.valid)
        assertNotNull(result.errorMessage)
        assertTrue(result.errorMessage.contains("missing_column"))
    }

    @Test
    fun `explains select query`() {
        val result = connector.explainSql(
            "SELECT * FROM orders WHERE customer_id = 10",
        )

        assertTrue(result.planLines.isNotEmpty())
        assertTrue(result.planText.contains("orders"))
        assertFalse(result.analyzed)
    }

    @Test
    fun `explains and analyzes select query`() {
        val result = connector.explainAnalyzeSql(
            "SELECT * FROM orders WHERE status = 'PAID'",
            timeoutMs = 1_000,
        )

        assertTrue(result.planLines.isNotEmpty())
        assertTrue(result.planText.contains("actual time"))
        assertTrue(result.analyzed)
    }

    @Test
    fun `times out explain analyze query`() {
        assertThrows<DbConnectorTimeoutException> {
            connector.explainAnalyzeSql("SELECT pg_sleep(1)", timeoutMs = 50)
        }
    }

    @Test
    fun `runs select query`() {
        val result = connector.executeQuery("SELECT id, status FROM orders WHERE id <= 3 ORDER BY id", timeoutMs = 1_000)

        assertEquals(listOf("id", "status"), result.columns)
        assertEquals(3, result.rowCount)
        assertFalse(result.truncated)
        assertEquals(listOf(1L, 2L, 3L), result.rows.map { it["id"] })
    }

    @Test
    fun `applies server enforced result limit`() {
        val result = connector.executeQuery("SELECT value FROM generate_series(1, 10001) value", timeoutMs = 1_000)

        assertEquals(10_000, result.rowCount)
        assertTrue(result.truncated)
    }

    @Test
    fun `times out select query`() {
        assertThrows<DbConnectorTimeoutException> {
            connector.executeQuery("SELECT pg_sleep(1)", timeoutMs = 50)
        }
    }

    @Test
    fun `rejects delete update and insert queries`() {
        listOf(
            "DELETE FROM orders WHERE id = 1",
            "UPDATE orders SET status = 'CANCELLED' WHERE id = 1",
            "INSERT INTO orders(customer_id, status, total) VALUES (1, 'PENDING', 1.00)",
        ).forEach { sql ->
            assertThrows<DbConnectorQueryRejectedException>(sql) {
                connector.executeQuery(sql, timeoutMs = 1_000)
            }
        }

        assertEquals("PENDING", orderStatus(1))
        assertEquals(500L, orderCount())
    }

    @Test
    fun `rejects unsafe statements for explain`() {
        assertThrows<DbConnectorQueryRejectedException> {
            connector.explainAnalyzeSql("UPDATE orders SET status = 'CANCELLED'", timeoutMs = 1_000)
        }
        assertThrows<DbConnectorQueryRejectedException> {
            connector.explainSql("SELECT * INTO copied_orders FROM orders")
        }
    }

    @Test
    fun `rejects invalid query execution arguments`() {
        assertThrows<DbConnectorInvalidArgumentException> {
            connector.executeQuery("SELECT 1", timeoutMs = 0)
        }
    }

    private fun orderCount(): Long =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM orders").use { resultSet ->
                    check(resultSet.next())
                    resultSet.getLong(1)
                }
            }
        }

    @Test
    fun `throws understandable exception for unknown table`() {
        val error = assertThrows<DbConnectorException> {
            connector.getTableInfo("public", "does_not_exist")
        }

        assertTrue(error.message.orEmpty().contains("does_not_exist"))
    }

    private fun orderStatus(orderId: Long): String =
        DriverManager.getConnection(postgres.jdbcUrl, postgres.username, postgres.password).use { connection ->
            connection.prepareStatement("SELECT status FROM orders WHERE id = ?").use { statement ->
                statement.setLong(1, orderId)
                statement.executeQuery().use { resultSet ->
                    check(resultSet.next())
                    resultSet.getString("status")
                }
            }
        }

    companion object {
        @Container
        @JvmStatic
        val postgres = PostgreSQLContainer("postgres:17-alpine")
            .withDatabaseName("db_connector")
            .withUsername("test")
            .withPassword("test")
            .withInitScript("init.sql")
    }

}
