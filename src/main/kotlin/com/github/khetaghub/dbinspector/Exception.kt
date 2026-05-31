package com.github.khetaghub.dbinspector

open class DbConnectorException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class DbConnectorTimeoutException(
    message: String,
    cause: Throwable? = null,
) : DbConnectorException(message, cause)

class DbConnectorQueryRejectedException(
    message: String,
) : DbConnectorException(message)

class DbConnectorInvalidArgumentException(
    message: String,
) : DbConnectorException(message)
