"""PostgreSQL connection with lightweight pooling for the shared storage SQL."""
from queue import Empty, LifoQueue
from threading import Lock
from uuid import UUID

import psycopg
from psycopg.pq import TransactionStatus
from psycopg.rows import dict_row

from family_access import family_schema

_MAX_IDLE_PER_URL = 6
_pool_lock = Lock()
_pools: dict[str, LifoQueue] = {}


def _get_pool(database_url: str) -> LifoQueue:
    with _pool_lock:
        pool = _pools.get(database_url)
        if pool is None:
            pool = LifoQueue(maxsize=_MAX_IDLE_PER_URL)
            _pools[database_url] = pool
        return pool


def _acquire_raw_conn(database_url: str):
    pool = _get_pool(database_url)
    while True:
        try:
            conn = pool.get_nowait()
        except Empty:
            return psycopg.connect(
                database_url,
                row_factory=dict_row,
                prepare_threshold=None,
                connect_timeout=5,
            )
        if conn.closed or conn.broken:
            try:
                conn.close()
            except Exception:
                pass
            continue
        return conn


def _release_raw_conn(database_url: str, conn) -> None:
    if conn is None:
        return
    try:
        if conn.closed or conn.broken:
            conn.close()
            return
        if conn.info.transaction_status != TransactionStatus.IDLE:
            conn.rollback()
    except Exception:
        try:
            conn.close()
        except Exception:
            pass
        return
    pool = _get_pool(database_url)
    try:
        pool.put_nowait(conn)
    except Exception:
        try:
            conn.close()
        except Exception:
            pass


class PostgresConnection:
    def __init__(self, database_url: str, family_id: UUID | None = None):
        self._database_url = database_url
        self._closed = False
        self._conn = _acquire_raw_conn(database_url)
        try:
            # Preserve SQLite's serialized storage operations, including multi-query snapshots.
            # Held only while doing database work, never while calling the AI.
            self._prepare_scope(family_id)
        except psycopg.OperationalError:
            # Stale pooled connection: discard and retry once with a fresh connection.
            try:
                self._conn.close()
            except Exception:
                pass
            self._conn = psycopg.connect(
                database_url,
                row_factory=dict_row,
                prepare_threshold=None,
                connect_timeout=5,
            )
            try:
                self._prepare_scope(family_id)
            except BaseException:
                self._conn.close()
                raise
        except BaseException:
            _release_raw_conn(self._database_url, self._conn)
            raise

    def _prepare_scope(self, family_id: UUID | None) -> None:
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
        if self._closed:
            return
        self._closed = True
        _release_raw_conn(self._database_url, self._conn)
