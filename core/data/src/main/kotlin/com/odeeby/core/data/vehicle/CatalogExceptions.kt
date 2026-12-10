package com.odeeby.core.data.vehicle

/** Raised when a requested record is missing, or an edit is not allowed. */
class CatalogException(message: String, cause: Throwable? = null) : IllegalStateException(message, cause)

/** Raised when input is invalid before it reaches SQLite. */
class CatalogValidationException(message: String) : IllegalArgumentException(message)
