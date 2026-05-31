package com.github.khetaghub.dbinspector

class DbInspector private constructor(
    private val connector: DatabaseInspector,
) : DatabaseInspector by connector {

    companion object {
        fun connect(config: DbInspectorConfig): DbInspector = DbInspector(
            when (config) {
                is PostgresInspectorConfig -> PostgresDatabaseInspector(
                    jdbcUrl = config.jdbcUrl,
                    username = config.username,
                    password = config.password,
                )
            },
        )

        fun wrap(connector: DatabaseInspector): DbInspector = DbInspector(connector)
    }
}

