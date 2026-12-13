package com.example.virvolt.models

/**
 * Résultat du parsing
 */
data class ParsingResult(
    val success: Boolean,
    val status: ParsingStatus,
    val message: String = ""
)

/**
 * État du parsing
 */
enum class ParsingStatus {
    OK,
    INVALID_CHECKSUM,
    INVALID_LENGTH,
    UNKNOWN_COMMAND,
    OTHER
}
