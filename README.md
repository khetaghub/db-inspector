# db-inspector

Kotlin library for PostgreSQL schema inspection and safe SQL analysis.

## Table of Contents

* [Features](#features)
* [Installation](#installation)
* [Usage](#usage)
  * [Connect to Database](#connect-to-database)
  * [Inspect Schema](#inspect-schema)
  * [Validate SQL](#validate-sql)
  * [Explain Query](#explain-query)
  * [Explain Analyze Query](#explain-analyze-query)
  * [Execute Query](#execute-query)
* [Safety Rules](#safety-rules)
* [Exceptions](#exceptions)

## Features

- Read database structure:
  - schemas
  - tables
  - columns
  - primary keys
  - foreign keys
  - indexes.
- Validate a single SQL statement without executing data-changing operations.
- Run `EXPLAIN` for read-only queries.
- Run `EXPLAIN ANALYZE` inside a read-only transaction with `statement_timeout`.
- Execute row-limited `SELECT` / `WITH` queries inside a read-only transaction.
- Reject comments, multiple statements, DDL, DML, `COPY`, `CALL`, and `DO` in read-only execution methods.

## Installation

The library can be added directly from GitHub via JitPack.

### Gradle Kotlin DSL

`settings.gradle.kts`

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://jitpack.io")
    }
}
```

`build.gradle.kts`

```kotlin
dependencies {
    implementation("com.github.khetaghub:db-inspector:<version>")
}
```

<details>
<summary><strong>Gradle Groovy DSL</strong></summary>

<br>

`settings.gradle`

```groovy
dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven { url 'https://jitpack.io' }
    }
}
```

`build.gradle`

```groovy
dependencies {
    implementation 'com.github.khetaghub:db-inspector:<version>'
}
```

</details>

<details>
<summary><strong>Maven</strong></summary>

<br>

```xml
<repositories>
    <repository>
        <id>jitpack.io</id>
        <url>https://jitpack.io</url>
    </repository>
</repositories>

<dependencies>
    <dependency>
        <groupId>com.github.khetaghub</groupId>
        <artifactId>db-inspector</artifactId>
        <version>&lt;version&gt;</version>
    </dependency>
</dependencies>
```

</details>

Replace `<version>` with a Git tag, release version, or commit hash from this repository.

## Usage

### Connect to Database

```kotlin
import com.github.khetaghub.dbinspector.DbInspector
import com.github.khetaghub.dbinspector.PostgresInspectorConfig

val database = DbInspector.connect(
  PostgresInspectorConfig(
    jdbcUrl = "jdbc:postgresql://localhost:5432/app",
    username = "app",
    password = "secret",
  ),
)
```

### Inspect Schema

```kotlin
val schemas = database.getSchemas()
val publicSchema = database.getSchema("public")
val orders = database.getTableInfo("public", "orders")

val schemaIndexes = database.getIndexes("public")
val tableIndexes = database.getIndexes("public", "orders")
```

### Validate SQL

`validateSql` accepts one SQL statement and uses PostgreSQL `PREPARE`, so data-changing statements such as `INSERT`, `UPDATE`, and `DELETE` are planned but not executed.

```kotlin
val validation = database.validateSql(
  "SELECT * FROM orders WHERE customer_id = 42",
)

if (validation.valid) {
  println("SQL is valid")
} else {
  println(validation.errorMessage)
}
```

### Explain Query

```kotlin
val explain = database.explainSql(
  "SELECT * FROM orders WHERE customer_id = 42",
)

println(explain.planText)
```

`explainSql` accepts only one read-only `SELECT` or `WITH` statement.

### Explain Analyze Query

```kotlin
val analyzed = database.explainAnalyzeSql(
  "SELECT * FROM orders WHERE status = 'PAID'",
  timeoutMs = 1_000,
)

println(analyzed.planText)
```

`explainAnalyzeSql` runs inside a read-only transaction and applies PostgreSQL `statement_timeout`.

### Execute Query

```kotlin
val result = database.executeQuery(
    "SELECT id, status FROM orders ORDER BY id",
    timeoutMs = 1_000,
)

println(result.columns)
println(result.rows)
println(result.rowCount)
println(result.truncated)
println(result.executionMs)
```

`executeQuery` accepts only one read-only `SELECT` or `WITH` statement. It wraps the query and applies a server-side limit of 10,000 rows. If more rows are available, `truncated` is set to `true`.

## Safety rules

For `explainSql`, `explainAnalyzeSql`, and `executeQuery`:

* only one statement is allowed;
* SQL comments are rejected;
* only `SELECT` and `WITH` statements are accepted;
* DDL and DML keywords such as `INSERT`, `UPDATE`, `DELETE`, `MERGE`, `DROP`, `ALTER`, `TRUNCATE`, `CREATE`, `COPY`, `CALL`, and `DO` are rejected;
* timed operations must use `timeoutMs` from `1` to `60_000`.

## Exceptions

Execution methods throw typed runtime exceptions:

* `DbConnectorQueryRejectedException` — unsafe or unsupported SQL.
* `DbConnectorInvalidArgumentException` — invalid arguments, for example blank SQL or invalid timeout.
* `DbConnectorTimeoutException` — PostgreSQL cancelled a timed operation.
* `DbConnectorException` — base exception for connector errors.
