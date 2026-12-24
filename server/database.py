"""PostgreSQL connection for the shared storage SQL."""
from uuid import UUID

import psycopg
from psycopg.pq import TransactionStatus
from psycopg.rows import dict_row

from family_access import family_schema


class PostgresConnection:
    def __init__(self, database_url: str, family_id: UUID | None = None):
        self._conn = psycopg.connect(database_url, row_factory=dict_row, prepare_threshold=None, connect_timeout=5)
        try:
            # Preserve SQLite's serialized storage operations, including multi-query snapshots.
            # Held only while doing database work, never while calling the AI.
            if family_id is None:
                self._conn.execute("SELECT pg_advisory_xact_lock(1937012084)")
                self._conn.execute("SET LOCAL search_path TO public")
            else:
                schema = family_schema(family_id)
                self._conn.execute(
                    "SELECT pg_advisory_xact_lock(1937012084, hashtext(%s))", (schema,)
                )
                self._conn.execute(
                    "SELECT set_config('search_path', %s, true)", (schema,)
                )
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
