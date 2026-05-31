package com.github.khetaghub.dbinspector

sealed interface DbInspectorConfig

data class PostgresInspectorConfig(
    val jdbcUrl: String,
    val username: String,
    val password: String,
) : DbInspectorConfig
