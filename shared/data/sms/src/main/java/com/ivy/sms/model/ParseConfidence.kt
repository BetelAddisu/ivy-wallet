package com.ivy.sms.model

/**
 * How confident the parser is in its interpretation. Drives whether the
 * resulting transaction is created directly or left pending review.
 */
enum class ParseConfidence {
    HIGH,
    MEDIUM,
    LOW
}
