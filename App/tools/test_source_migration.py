"""Run the app's actual SQL migration against SQLite without an Android device.

This checks SQL and retained rows; it does not replace Android upgrade testing.
Run: python tools/test_source_migration.py (working directory: App).
"""
from pathlib import Path
import re
import sqlite3
import unittest

SOURCE = Path(__file__).resolve().parents[1] / 'app/src/main/java/com/mobiweave/phone/data/MessageStoreSchema.kt'
TEXT = SOURCE.read_text(encoding='utf-8')
CREATE = re.search(r'CREATE_MESSAGES = """(.*?)"""', TEXT, re.S).group(1).strip()
MIGRATION = []
for line in TEXT.split('val UPGRADE_TO_3 = listOf(', 1)[1].splitlines():
    line = line.strip().rstrip(',')
    if line == 'CREATE_MESSAGES':
        MIGRATION.append(CREATE)
    elif line.startswith('"'):
        MIGRATION.append(line[1:-1])

# Frozen version-2 DDL from b54408a; independent of the new schema.
OLD_MESSAGES = """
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
    PRIMARY KEY (source_id, boot_counter, sequence, board_name)
)
"""
OLD_ACKS = """
CREATE TABLE acks (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    peer_id      INTEGER NOT NULL,
    source_id    INTEGER NOT NULL,
    boot_counter INTEGER NOT NULL,
    sequence     INTEGER NOT NULL,
    status       INTEGER NOT NULL,
    status_text  TEXT    NOT NULL,
    board_name   TEXT    NOT NULL DEFAULT '-',
    received_at  INTEGER NOT NULL
)
"""


class MigrationTests(unittest.TestCase):
    def old_db(self):
        db = sqlite3.connect(':memory:')
        db.execute(OLD_MESSAGES)
        db.execute('CREATE INDEX idx_messages_received ON messages(received_at)')
        db.execute('CREATE INDEX idx_messages_type ON messages(payload_type, received_at)')
        db.execute(OLD_ACKS)
        db.execute('CREATE TABLE sessions (id INTEGER PRIMARY KEY, started_at INTEGER)')
        db.execute('CREATE TABLE inbox_cursor (group_id INTEGER, device_id INTEGER, terminal_id TEXT, boot INTEGER, seq INTEGER)')
        db.execute('INSERT INTO messages VALUES (1,7,100,"-",1,2,2,0,1500,300000,1,6,2,?,1000)', (b'12345678',))
        db.execute("INSERT INTO acks VALUES (1,1,1,7,100,0,'ACCEPTED','-',1100)")
        db.execute('INSERT INTO sessions VALUES (1,900)')
        db.execute('INSERT INTO inbox_cursor VALUES (8,9,"phone",7,100)')
        db.commit()
        return db

    def upgrade(self, db):
        db.execute("BEGIN")  # SQLiteOpenHelper wraps onUpgrade in a transaction.
        with db:
            for sql in MIGRATION:
                db.execute(sql)

    def test_old_rows_preserved_as_unknown(self):
        db = self.old_db()
        self.upgrade(db)
        self.assertEqual([(1, 7, 100, b'12345678', 'UNKNOWN')], db.execute('SELECT source_id,boot_counter,sequence,payload,source_kind FROM messages').fetchall())
        self.assertEqual([(1,1100,'UNKNOWN')], db.execute('SELECT id,received_at,source_kind FROM acks').fetchall())

    def test_new_same_id_sources_coexist_and_deduplicate(self):
        db = self.old_db()
        self.upgrade(db)
        for source in ['REAL', 'SIM']:
            for _ in range(2):
                db.execute('INSERT OR IGNORE INTO messages SELECT source_id,boot_counter,sequence,board_name,sender_id,receiver_id,destination_id,priority,age_ms,lifetime_ms,hop_count,hop_limit,payload_type,payload,received_at,? FROM messages WHERE source_kind="UNKNOWN"', (source,))
        self.assertEqual(3, db.execute('SELECT COUNT(*) FROM messages').fetchone()[0])

    def test_cursor_sessions_and_indexes_survive(self):
        db = self.old_db()
        self.upgrade(db)
        self.assertEqual([(1,900)], db.execute('SELECT * FROM sessions').fetchall())
        self.assertEqual([(8,9,'phone',7,100)], db.execute('SELECT * FROM inbox_cursor').fetchall())
        names = {r[1] for r in db.execute('PRAGMA index_list(messages)')}
        self.assertTrue({'idx_messages_received','idx_messages_type'} <= names)

    def test_failed_upgrade_rolls_back_original_rows(self):
        db = self.old_db()
        db.execute("BEGIN")
        with self.assertRaises(sqlite3.OperationalError):
            with db:
                db.execute(MIGRATION[0])
                db.execute('INTENTIONALLY INVALID SQL')
        self.assertEqual([(1,7,100)], db.execute('SELECT source_id,boot_counter,sequence FROM messages').fetchall())

    def test_fresh_schema_accepts_all_sources(self):
        db = sqlite3.connect(':memory:')
        db.execute(CREATE)
        for source in ['REAL','SIM','UNKNOWN']:
            db.execute('INSERT INTO messages VALUES (1,7,100,"-",1,2,2,0,0,1000,1,2,2,?,1000,?)', (b'12345678',source))
        self.assertEqual(3,db.execute('SELECT COUNT(*) FROM messages').fetchone()[0])


if __name__ == '__main__':
    unittest.main(verbosity=2)
