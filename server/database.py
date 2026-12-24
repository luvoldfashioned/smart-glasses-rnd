"""PostgreSQL connection for the shared storage SQL."""
import psycopg
from psycopg.pq import TransactionStatus
from psycopg.rows import dict_row


class PostgresConnection:
    def __init__(self, database_url: str):
        self._conn = psycopg.connect(database_url, row_factory=dict_row, prepare_threshold=None, connect_timeout=5)
        try:
            # Preserve SQLite's serialized storage operations, including multi-query snapshots.
            # Held only while doing database work, never while calling the AI.
            self._conn.execute("SELECT pg_advisory_xact_lock(1937012084)")
        except BaseException:
            self._conn.close()
            raise

    @property
    def in_transaction(self):
        return self._conn.info.transaction_status != TransactionStatus.IDLE

    def execute(self, sql, parameters=()):
        # Storage SQL uses question-mark bind markers, never literal question marks.
        return self._conn.execute(sql.replace("?", "%s"), parameters)

    def __enter__(self):
        self._conn.__enter__()
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        return self._conn.__exit__(exc_type, exc_value, traceback)

    def close(self):
        self._conn.close()
