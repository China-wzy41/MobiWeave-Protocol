package com.mobiweave.phone.data

/** 旧库没有来源证据：原样保留记录，迁移后记 UNKNOWN，绝不猜测为 REAL。 */
internal object MessageStoreSchema {
    val CREATE_MESSAGES = """
CREATE TABLE messages (
    source_id       INTEGER NOT NULL,
    boot_counter    INTEGER NOT NULL,
    sequence        INTEGER NOT NULL,
    board_name      TEXT    NOT NULL DEFAULT '-',
    sender_id       INTEGER NOT NULL,
    receiver_id     INTEGER NOT NULL,
    destination_id  INTEGER NOT NULL,
    priority        INTEGER NOT NULL,
    age_ms          INTEGER NOT NULL,
    lifetime_ms     INTEGER NOT NULL,
    hop_count       INTEGER NOT NULL,
    hop_limit       INTEGER NOT NULL,
    payload_type    INTEGER NOT NULL,
    payload         BLOB    NOT NULL,
    received_at     INTEGER NOT NULL,
    source_kind TEXT NOT NULL DEFAULT 'UNKNOWN',
    PRIMARY KEY (source_id, boot_counter, sequence, board_name, source_kind)
)
    """.trimIndent()

    val UPGRADE_TO_3 = listOf(
        "ALTER TABLE messages RENAME TO messages_before_source",
        CREATE_MESSAGES,
        "INSERT INTO messages (source_id, boot_counter, sequence, board_name, sender_id, receiver_id, destination_id, priority, age_ms, lifetime_ms, hop_count, hop_limit, payload_type, payload, received_at, source_kind) SELECT source_id, boot_counter, sequence, board_name, sender_id, receiver_id, destination_id, priority, age_ms, lifetime_ms, hop_count, hop_limit, payload_type, payload, received_at, 'UNKNOWN' FROM messages_before_source",
        "DROP TABLE messages_before_source",
        "CREATE INDEX idx_messages_received ON messages(received_at)",
        "CREATE INDEX idx_messages_type ON messages(payload_type, received_at)",
        "ALTER TABLE acks ADD COLUMN source_kind TEXT NOT NULL DEFAULT 'UNKNOWN'",
    )
}
