package com.hub.core.enums;

/** Stable domain codes; transport adapters decide the corresponding HTTP status. */
public enum ErrorCode {
    INVALID_ARGUMENT,
    INVALID_PAYLOAD,
    CONTENT_HASH_MISMATCH,
    REQUIRED_FIELD_MISSING,
    INVALID_FIELD_MAPPING,
    INVALID_LINEAGE
}
