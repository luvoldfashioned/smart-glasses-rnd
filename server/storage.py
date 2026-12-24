from contextlib import closing, contextmanager
from datetime import date, datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
from uuid import uuid4

from database import PostgresConnection
from family_access import family_scope

DEFAULT_DB_PATH = Path(__file__).resolve().parent / "ssudam.db"
_UNSET = object()
_EVENT_AT_RE = re.compile(r"\d{4}-\d{2}-\d{2}(?:T\d{2}:\d{2})?")
ROUTINE_TIME_SLOTS = ("아침", "점심", "저녁", "언제나")
_ROUTINE_TIME_ORDER = {"아침": 0, "점심": 1, "저녁": 2, "언제나": 3}


def normalize_weekdays(weekdays: list[int] | None) -> list[int]:
    if weekdays is None:
        return [0, 1, 2, 3, 4, 5, 6]
    cleaned: set[int] = set()
    for day in weekdays:
        if isinstance(day, bool) or not isinstance(day, int) or day < 0 or day > 6:
            raise ValueError("weekdays must contain integers from 0 to 6.")
        cleaned.add(day)
    if not cleaned:
        raise ValueError("weekdays must not be empty.")
    return sorted(cleaned)


def _serialize_weekdays(days: list[int]) -> str:
    return ",".join(str(d) for d in days)


def _parse_weekdays(raw: str) -> list[int]:
    return [int(part) for part in raw.split(",") if part.strip().isdigit()]


def _is_time_slot_due(time_of_day: str, hour: int) -> bool:
    if time_of_day == "아침":
        return 5 <= hour < 15
    if time_of_day == "점심":
        return 11 <= hour < 17
    if time_of_day == "저녁":
        return 17 <= hour <= 23
    return True


def _is_time_slot_upcoming(time_of_day: str, hour: int) -> bool:
    if time_of_day == "아침":
        return hour < 5
    if time_of_day == "점심":
        return hour < 11
    if time_of_day == "저녁":
        return hour < 17
    return False


_KST = timezone(timedelta(hours=9))
_ISO_DATE_RE = re.compile(r"\d{4}-\d{2}-\d{2}")


def normalize_iso_date(value: str | None) -> str | None:
    cleaned = _normalize_optional_text(value)
    if cleaned is None:
        return None
    if not _ISO_DATE_RE.fullmatch(cleaned):
        raise ValueError("Date must be YYYY-MM-DD.")
    date.fromisoformat(cleaned)
    return cleaned


def _utc_iso_to_kst_date(raw: str | None) -> str | None:
    if not raw:
        return None
    cleaned = raw.strip()
    if cleaned.endswith("Z"):
        cleaned = f"{cleaned[:-1]}+00:00"
    try:
        parsed = datetime.fromisoformat(cleaned)
    except ValueError:
        return cleaned[:10] if len(cleaned) >= 10 else None
    if parsed.tzinfo is None:
        return parsed.strftime("%Y-%m-%d")
    return parsed.astimezone(_KST).strftime("%Y-%m-%d")


def _matches_date_range(
    target_date: str | None,
    date_from: str | None,
    date_to: str | None,
) -> bool:
    if not date_from and not date_to:
        return True
    if not target_date:
        return False
    if date_from and target_date < date_from:
        return False
    if date_to and target_date > date_to:
        return False
    return True


def _row_to_routine(row: sqlite3.Row, today_str: str) -> dict:
    last_completed = row["last_completed_date"]
    return {
        "routine_id": row["id"],
        "title": row["title"],
        "time_of_day": row["time_of_day"],
        "weekdays": _parse_weekdays(row["weekdays"]),
        "enabled": bool(row["enabled"]),
        "last_completed_date": last_completed,
        "completed_today": last_completed == today_str,
        "created_at": row["created_at"],
    }


def _normalize_optional_text(value: str | None) -> str | None:
    if value is None:
        return None
    cleaned = value.strip()
    return cleaned or None


def normalize_event_at(value: str | None) -> str | None:
    cleaned = _normalize_optional_text(value)
    if cleaned is None:
        return None
    if len(cleaned) == 16 and cleaned[10] == " ":
        cleaned = f"{cleaned[:10]}T{cleaned[11:]}"
    if not _EVENT_AT_RE.fullmatch(cleaned):
        raise ValueError("Invalid event_at format.")
    datetime.fromisoformat(cleaned)
    return cleaned


def get_db_path() -> Path:
    return Path(os.getenv("SSUDAM_DB_PATH", str(DEFAULT_DB_PATH)))


def _connect(db_path: Path | None = None) -> sqlite3.Connection | PostgresConnection:
    database_url = os.getenv("SSUDAM_DATABASE_URL")
    family_id = family_scope.get()
    if family_id is not None:
        if not database_url or db_path is not None:
            raise RuntimeError("Family storage requires the configured PostgreSQL database.")
        return PostgresConnection(database_url, family_id)
    if os.getenv("SSUDAM_AUTH_MODE", "local") != "local" and db_path is None:
        raise RuntimeError("Authenticated storage requires a family scope.")
    if db_path is None and database_url:
        return PostgresConnection(database_url)
    conn = sqlite3.connect(db_path or get_db_path())
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    return conn


def _columns(conn, table: str) -> set[str]:
    if isinstance(conn, PostgresConnection):
        rows = conn.execute(
            "SELECT column_name AS name FROM information_schema.columns "
            "WHERE table_schema = current_schema() AND table_name = ?", (table,)
        )
    else:
        rows = conn.execute(f"PRAGMA table_info({table})")
    return {row["name"] for row in rows.fetchall()}


def _begin(conn, *, write: bool = True) -> None:
    # PostgreSQL connections already own a transaction-scoped advisory lock.
    if not isinstance(conn, PostgresConnection):
        conn.execute("BEGIN IMMEDIATE" if write else "BEGIN")


_initialized_pg_scopes: set[tuple[str, str | None]] = set()


def reset_init_cache() -> None:
    _initialized_pg_scopes.clear()


def init_db(db_path: Path | None = None) -> None:
    database_url = os.getenv("SSUDAM_DATABASE_URL") if db_path is None else None
    family_id = family_scope.get() if db_path is None else None
    pg_cache_key = (
        (database_url, str(family_id) if family_id is not None else None)
        if database_url
        else None
    )
    if pg_cache_key is not None and pg_cache_key in _initialized_pg_scopes:
        return
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY,
                started_at TEXT NOT NULL,
                ended_at TEXT,
                completed_turn_no INTEGER,
                summary TEXT NOT NULL DEFAULT '',
                memory_excluded INTEGER NOT NULL DEFAULT 0,
                is_bookmarked INTEGER NOT NULL DEFAULT 0
            )
            """
        )
        session_columns = _columns(conn, "sessions")
        if not {"memory_excluded", "completed_turn_no", "is_bookmarked"} <= session_columns:
            # Multiple workers may start against the same older database.
            if not conn.in_transaction:
                _begin(conn)
            session_columns = _columns(conn, "sessions")
        if "memory_excluded" not in session_columns:
            conn.execute(
                "ALTER TABLE sessions ADD COLUMN memory_excluded INTEGER NOT NULL DEFAULT 0"
            )
        if "completed_turn_no" not in session_columns:
            # NULL on legacy sessions means an existing completion is final.
            conn.execute("ALTER TABLE sessions ADD COLUMN completed_turn_no INTEGER")
        if "is_bookmarked" not in session_columns:
            conn.execute(
                "ALTER TABLE sessions ADD COLUMN is_bookmarked INTEGER NOT NULL DEFAULT 0"
            )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS turns (
                session_id TEXT NOT NULL,
                turn_no INTEGER NOT NULL,
                user_text TEXT NOT NULL DEFAULT '',
                assistant_text TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL,
                PRIMARY KEY (session_id, turn_no),
                FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS family_notes (
                id TEXT PRIMARY KEY,
                author TEXT NOT NULL DEFAULT '가족',
                content TEXT NOT NULL,
                is_priority INTEGER NOT NULL DEFAULT 0,
                sort_order INTEGER NOT NULL DEFAULT 0,
                deliver_on_greeting INTEGER NOT NULL DEFAULT 0,
                expires_at TEXT,
                created_at TEXT NOT NULL,
                delivered_at TEXT
            )
            """
        )
        note_columns = _columns(conn, "family_notes")
        queue_columns = {"sort_order", "deliver_on_greeting", "expires_at"}
        if not (queue_columns | {"is_priority"}) <= note_columns:
            # The sessions migration may already own the write transaction.
            if not conn.in_transaction:
                _begin(conn)
            note_columns = _columns(conn, "family_notes")
        # A concurrent worker may have migrated and reordered notes while we waited.
        needs_option_c_migration = not queue_columns <= note_columns
        if "is_priority" not in note_columns:
            conn.execute(
                "ALTER TABLE family_notes ADD COLUMN is_priority INTEGER NOT NULL DEFAULT 0"
            )
        if "sort_order" not in note_columns:
            conn.execute(
                "ALTER TABLE family_notes ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0"
            )
        if "deliver_on_greeting" not in note_columns:
            conn.execute(
                "ALTER TABLE family_notes ADD COLUMN deliver_on_greeting INTEGER NOT NULL DEFAULT 0"
            )
        if "expires_at" not in note_columns:
            conn.execute("ALTER TABLE family_notes ADD COLUMN expires_at TEXT")
        if needs_option_c_migration:
            promoted_row = conn.execute(
                """
                SELECT id
                FROM family_notes
                WHERE delivered_at IS NULL AND is_priority = 1
                ORDER BY created_at ASC, id ASC
                LIMIT 1
                """
            ).fetchone()
            promoted_id = promoted_row["id"] if promoted_row is not None else None
            if promoted_id is not None:
                conn.execute(
                    "UPDATE family_notes SET deliver_on_greeting = 1 WHERE id = ?",
                    (promoted_id,),
                )
            all_rows = conn.execute(
                """
                SELECT id
                FROM family_notes
                ORDER BY
                    CASE WHEN id = ? THEN 0 ELSE 1 END ASC,
                    created_at ASC,
                    id ASC
                """,
                (promoted_id,),
            ).fetchall()
            for order_idx, row in enumerate(all_rows, start=1):
                conn.execute(
                    "UPDATE family_notes SET sort_order = ? WHERE id = ?",
                    (order_idx, row["id"]),
                )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS memory_facts (
                id TEXT PRIMARY KEY,
                session_id TEXT,
                category TEXT NOT NULL,
                fact_key TEXT NOT NULL,
                content TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT '미확인',
                event_at TEXT,
                place TEXT,
                is_bookmarked INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL,
                UNIQUE(category, fact_key),
                FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """
        )
        existing_columns = _columns(conn, "memory_facts")
        if not {"event_at", "place", "is_bookmarked"} <= existing_columns:
            if not conn.in_transaction:
                _begin(conn)
            existing_columns = _columns(conn, "memory_facts")
        if "event_at" not in existing_columns:
            conn.execute("ALTER TABLE memory_facts ADD COLUMN event_at TEXT")
        if "place" not in existing_columns:
            conn.execute("ALTER TABLE memory_facts ADD COLUMN place TEXT")
        if "is_bookmarked" not in existing_columns:
            conn.execute(
                "ALTER TABLE memory_facts ADD COLUMN is_bookmarked INTEGER NOT NULL DEFAULT 0"
            )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS routines (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                time_of_day TEXT NOT NULL DEFAULT '언제나',
                weekdays TEXT NOT NULL DEFAULT '0,1,2,3,4,5,6',
                enabled INTEGER NOT NULL DEFAULT 1,
                last_completed_date TEXT,
                created_at TEXT NOT NULL
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS routine_logs (
                routine_id TEXT NOT NULL,
                completed_date TEXT NOT NULL,
                completed_at TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'caregiver',
                title_at_completion TEXT,
                time_at_completion TEXT,
                PRIMARY KEY (routine_id, completed_date),
                FOREIGN KEY (routine_id) REFERENCES routines(id) ON DELETE CASCADE
            )
            """
        )
        log_columns = _columns(conn, "routine_logs")
        if "title_at_completion" not in log_columns:
            conn.execute("ALTER TABLE routine_logs ADD COLUMN title_at_completion TEXT")
        if "time_at_completion" not in log_columns:
            conn.execute("ALTER TABLE routine_logs ADD COLUMN time_at_completion TEXT")
        conn.execute("""
            UPDATE routine_logs
            SET title_at_completion = COALESCE(title_at_completion, (SELECT title FROM routines WHERE id = routine_id)),
                time_at_completion = COALESCE(time_at_completion, (SELECT time_of_day FROM routines WHERE id = routine_id))
            WHERE title_at_completion IS NULL OR time_at_completion IS NULL
        """)
        legacy_rows = conn.execute(
            """
            SELECT id, last_completed_date, created_at, title, time_of_day
            FROM routines
            WHERE last_completed_date IS NOT NULL AND last_completed_date != ''
            """
        ).fetchall()
        for row in legacy_rows:
            conn.execute(
                """
                INSERT INTO routine_logs (routine_id, completed_date, completed_at, source, title_at_completion, time_at_completion)
                VALUES (?, ?, ?, 'legacy', ?, ?)
                ON CONFLICT(routine_id, completed_date) DO NOTHING
                """,
                (row["id"], row["last_completed_date"], row["created_at"], row["title"], row["time_of_day"]),
            )
    if pg_cache_key is not None:
        _initialized_pg_scopes.add(pg_cache_key)


def create_session(db_path: Path | None = None) -> dict[str, str]:
    init_db(db_path)
    session_id = str(uuid4())
    started_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            "INSERT INTO sessions (id, started_at) VALUES (?, ?)",
            (session_id, started_at),
        )
    return {"session_id": session_id, "started_at": started_at}


def upsert_turn(
    session_id: str,
    turn_no: int,
    user_text: str,
    assistant_text: str,
    db_path: Path | None = None,
) -> dict | None:
    init_db(db_path)
    created_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        exists = conn.execute(
            "SELECT 1 FROM sessions WHERE id = ?",
            (session_id,),
        ).fetchone()
        if exists is None:
            return None
        conn.execute(
            """
            INSERT INTO turns (session_id, turn_no, user_text, assistant_text, created_at)
            VALUES (?, ?, ?, ?, ?)
            ON CONFLICT(session_id, turn_no) DO UPDATE SET
                user_text = excluded.user_text,
                assistant_text = excluded.assistant_text
            """,
            (session_id, turn_no, user_text, assistant_text, created_at),
        )
        row = conn.execute(
            """
            SELECT session_id, turn_no, user_text, assistant_text, created_at
            FROM turns
            WHERE session_id = ? AND turn_no = ?
            """,
            (session_id, turn_no),
        ).fetchone()
    return dict(row)


def get_session(
    session_id: str, db_path: Path | None = None, *, for_completion: bool = False
) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        session = conn.execute(
            "SELECT id, started_at, ended_at, summary, completed_turn_no, is_bookmarked FROM sessions WHERE id = ?",
            (session_id,),
        ).fetchone()
        if session is None:
            return None
        turn_rows = conn.execute(
            """
            SELECT turn_no, user_text, assistant_text, created_at
            FROM turns
            WHERE session_id = ?
            ORDER BY turn_no ASC
            """,
            (session_id,),
        ).fetchall()
    return {
        "session_id": session["id"],
        "started_at": session["started_at"],
        "ended_at": session["ended_at"],
        "summary": session["summary"],
        "is_bookmarked": bool(session["is_bookmarked"]),
        "turns": [dict(row) for row in turn_rows],
        **({"completed_turn_no": session["completed_turn_no"]} if for_completion else {}),
    }


def set_session_bookmarked(
    session_id: str,
    is_bookmarked: bool,
    db_path: Path | None = None,
) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute(
            "UPDATE sessions SET is_bookmarked = ? WHERE id = ?",
            (int(bool(is_bookmarked)), session_id),
        )
        if cursor.rowcount == 0:
            return None
        row = conn.execute(
            """
            SELECT
                s.id AS session_id,
                s.started_at,
                s.ended_at,
                s.summary,
                s.is_bookmarked,
                COALESCE(SUM(CASE WHEN t.turn_no >= 1 THEN 1 ELSE 0 END), 0) AS turn_count
            FROM sessions s
            LEFT JOIN turns t ON t.session_id = s.id
            WHERE s.id = ?
            GROUP BY s.id
            """,
            (session_id,),
        ).fetchone()
    if row is None:
        return None
    item = dict(row)
    item["is_bookmarked"] = bool(item["is_bookmarked"])
    return item


def query_sessions(
    limit: int | None = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
    db_path: Path | None = None,
) -> tuple[list[dict], int]:
    init_db(db_path)
    norm_from = normalize_iso_date(date_from)
    norm_to = normalize_iso_date(date_to)
    needle = (q or "").strip().casefold()
    where_sql = "WHERE s.is_bookmarked = 1" if bookmarked_only else ""
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT
                s.id AS session_id,
                s.started_at,
                s.ended_at,
                s.summary,
                s.is_bookmarked,
                COALESCE(SUM(CASE WHEN t.turn_no >= 1 THEN 1 ELSE 0 END), 0) AS turn_count
            FROM sessions s
            LEFT JOIN turns t ON t.session_id = s.id
            {where_sql}
            GROUP BY s.id
            ORDER BY s.started_at DESC, s.id DESC
            """
        ).fetchall()
    filtered: list[dict] = []
    for row in rows:
        item = dict(row)
        item["is_bookmarked"] = bool(item["is_bookmarked"])
        if not _matches_date_range(_utc_iso_to_kst_date(item["started_at"]), norm_from, norm_to):
            continue
        if needle and needle not in (item["summary"] or "").casefold():
            continue
        filtered.append(item)
    total = len(filtered)
    safe_offset = max(0, offset)
    return filtered[safe_offset : None if limit is None else safe_offset + max(0, limit)], total


def list_sessions(
    limit: int = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
    db_path: Path | None = None,
) -> list[dict]:
    items, _ = query_sessions(
        limit=limit,
        offset=offset,
        date_from=date_from,
        date_to=date_to,
        q=q,
        bookmarked_only=bookmarked_only,
        db_path=db_path,
    )
    return items


@contextmanager
def _write_connection(db_path: Path | None, transaction: sqlite3.Connection | PostgresConnection | None):
    if transaction is not None:
        yield transaction  # Only the outer transaction may commit or roll back.
        return
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        yield conn


def complete_session(
    session_id: str, summary: str, db_path: Path | None = None, *,
    turn_no: int | None = None, exclude_memory: bool = False,
    facts: list[dict] | None = None, routine_ids: list[str] | None = None,
    routine_date: str | None = None, note_ids: list[str] | None = None,
) -> dict | None:
    """Commit all effects once. Only a late first user turn can extend a greeting."""
    with _write_connection(db_path, None) as conn:
        ended_at = datetime.now(timezone.utc).isoformat()
        cursor = conn.execute(
            """UPDATE sessions SET ended_at = ?, summary = ?, completed_turn_no = ?,
                       memory_excluded = CASE WHEN memory_excluded = 1 OR ? = 1 THEN 1 ELSE 0 END
               WHERE id = ? AND (ended_at IS NULL OR (completed_turn_no = 0 AND ? > 0))""",
            (ended_at, summary, turn_no, int(exclude_memory), session_id, turn_no),
        )
        if cursor.rowcount == 0:
            # Another worker may have committed while analysis was running.
            row = conn.execute(
                "SELECT ended_at, summary FROM sessions WHERE id = ?", (session_id,)
            ).fetchone()
            if row is None:
                return None
            return {"session_id": session_id, **dict(row), "facts": [], "completed_routine_ids": []}
        saved = upsert_memory_facts(session_id, facts, transaction=conn) if facts else []
        marked = []
        if routine_ids:
            if routine_date is None:
                raise ValueError("Missing completion date for routines")
            marked = mark_routines_completed(routine_ids, routine_date, transaction=conn)
        if note_ids:
            mark_family_notes_delivered(note_ids, transaction=conn)
    return {
        "session_id": session_id, "ended_at": ended_at, "summary": summary,
        "facts": saved, "completed_routine_ids": marked,
    }


def delete_session(session_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM sessions WHERE id = ?", (session_id,))
    return cursor.rowcount > 0


def get_recent_summaries(limit: int = 3, db_path: Path | None = None) -> list[str]:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            "SELECT summary FROM sessions WHERE summary != '' AND memory_excluded = 0 ORDER BY started_at DESC LIMIT ?",
            (limit,),
        ).fetchall()
    return [row["summary"] for row in rows]


def get_recent_session_memories(limit: int = 5, db_path: Path | None = None) -> list[dict]:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            """
            SELECT summary, started_at, ended_at
            FROM sessions
            WHERE summary != '' AND memory_excluded = 0
            ORDER BY started_at DESC
            LIMIT ?
            """,
            (limit,),
        ).fetchall()
    return [dict(row) for row in rows]


def get_last_completed_user_session_ended_at(db_path: Path | None = None) -> str | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        row = conn.execute(
            """
            SELECT s.ended_at
            FROM sessions s
            WHERE s.ended_at IS NOT NULL
              AND EXISTS (
                  SELECT 1
                  FROM turns t
                  WHERE t.session_id = s.id
                    AND t.turn_no > 0
                    AND TRIM(t.user_text) != ''
              )
            ORDER BY s.ended_at DESC
            LIMIT 1
            """
        ).fetchone()
    return row["ended_at"] if row is not None else None


def list_active_memory_sessions(limit: int = 10, db_path: Path | None = None) -> list[dict]:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            """
            SELECT id AS session_id, summary
            FROM sessions
            WHERE summary != '' AND memory_excluded = 0
            ORDER BY started_at DESC
            LIMIT ?
            """,
            (limit,),
        ).fetchall()
    return [dict(row) for row in rows]


def exclude_sessions_from_memory(session_ids: list[str], db_path: Path | None = None) -> int:
    init_db(db_path)
    cleaned_ids = list(
        dict.fromkeys(
            sid.strip() for sid in session_ids if isinstance(sid, str) and sid.strip()
        )
    )
    if not cleaned_ids:
        return 0
    placeholders = ",".join("?" for _ in cleaned_ids)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute(
            f"""
            UPDATE sessions
            SET memory_excluded = 1
            WHERE memory_excluded = 0 AND id IN ({placeholders})
            """,
            tuple(cleaned_ids),
        )
    return cursor.rowcount


class GreetingNoteConflictError(Exception):
    def __init__(self, current: sqlite3.Row | None):
        super().__init__("Greeting selection changed.")
        self.current_note_id = current["id"] if current else None
        self.content = current["content"] if current else None


class QueueOrderConflictError(Exception):
    """Raised when the pending family-note queue changed since the caller read it."""


def _compute_queue_version(conn: sqlite3.Connection | PostgresConnection, now_iso: str) -> str:
    rows = conn.execute(
        """
        SELECT id, sort_order, deliver_on_greeting, expires_at
        FROM family_notes
        WHERE delivered_at IS NULL
          AND (expires_at IS NULL OR expires_at > ?)
        ORDER BY sort_order ASC, created_at ASC, id ASC
        """,
        (now_iso,),
    ).fetchall()
    payload = [
        [r["id"], int(r["sort_order"]), int(r["deliver_on_greeting"]), r["expires_at"]]
        for r in rows
    ]
    digest = hashlib.sha256(json.dumps(payload, separators=(",", ":")).encode("utf-8")).hexdigest()
    return digest[:16]


def get_family_note_queue_version(
    db_path: Path | None = None,
    now: datetime | None = None,
) -> str:
    init_db(db_path)
    now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn:
        return _compute_queue_version(conn, now_iso)


def reorder_family_notes(
    ordered_ids: list[str],
    greeting_note_id: str | None,
    version: str,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> dict:
    init_db(db_path)
    cleaned_ids = [nid.strip() for nid in ordered_ids if isinstance(nid, str) and nid.strip()]
    if len(cleaned_ids) != len(ordered_ids) or len(set(cleaned_ids)) != len(cleaned_ids):
        raise ValueError("ordered_ids must contain unique non-empty note IDs.")
    target_greeting = greeting_note_id.strip() if isinstance(greeting_note_id, str) and greeting_note_id.strip() else None
    with closing(_connect(db_path)) as conn, conn:
        _begin(conn)
        now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        _clear_expired_greeting_notes(conn, now_iso)
        current_version = _compute_queue_version(conn, now_iso)
        if version != current_version:
            raise QueueOrderConflictError("Queue changed. Please refresh and try again.")
        active_rows = conn.execute(
            """
            SELECT id
            FROM family_notes
            WHERE delivered_at IS NULL
              AND (expires_at IS NULL OR expires_at > ?)
            ORDER BY sort_order ASC, created_at ASC, id ASC
            """,
            (now_iso,),
        ).fetchall()
        active_id_set = {row["id"] for row in active_rows}
        if set(cleaned_ids) != active_id_set:
            raise ValueError("ordered_ids must match all active pending note IDs exactly.")
        if target_greeting is not None:
            if not cleaned_ids or target_greeting != cleaned_ids[0]:
                raise ValueError("greeting_note_id must be null or match the first note in ordered_ids.")
        for order_idx, note_id in enumerate(cleaned_ids, start=1):
            greeting_flag = 1 if note_id == target_greeting else 0
            conn.execute(
                """
                UPDATE family_notes
                SET sort_order = ?, deliver_on_greeting = ?
                WHERE id = ?
                """,
                (order_idx, greeting_flag, note_id),
            )
        new_version = _compute_queue_version(conn, now_iso)
        updated_rows = conn.execute(
            """
            SELECT id AS note_id, author, content, sort_order, deliver_on_greeting, expires_at, created_at, delivered_at
            FROM family_notes
            WHERE delivered_at IS NULL
              AND (expires_at IS NULL OR expires_at > ?)
            ORDER BY sort_order ASC, created_at ASC, id ASC
            """,
            (now_iso,),
        ).fetchall()
    return {
        "notes": [_row_to_family_note(row, now_iso) for row in updated_rows],
        "queue_version": new_version,
    }


def normalize_expires_at(value: str | None) -> str | None:
    cleaned = _normalize_optional_text(value)
    if cleaned is None:
        return None
    if cleaned.endswith("Z"):
        cleaned = f"{cleaned[:-1]}+00:00"
    parsed = datetime.fromisoformat(cleaned)
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=_KST)
    return parsed.astimezone(timezone.utc).isoformat()


def _family_note_status(
    delivered_at: str | None,
    expires_at: str | None,
    now_iso: str,
) -> str:
    if delivered_at is not None:
        return "delivered"
    if expires_at is not None and expires_at <= now_iso:
        return "expired"
    return "pending"


def _clear_expired_greeting_notes(conn: sqlite3.Connection | PostgresConnection, now_iso: str) -> None:
    conn.execute(
        """
        UPDATE family_notes
        SET deliver_on_greeting = 0
        WHERE delivered_at IS NULL
          AND deliver_on_greeting = 1
          AND expires_at IS NOT NULL
          AND expires_at <= ?
        """,
        (now_iso,),
    )


def _row_to_family_note(row: sqlite3.Row, now_iso: str | None = None) -> dict:
    ref_iso = now_iso or datetime.now(timezone.utc).isoformat()
    delivered_at = row["delivered_at"]
    expires_at = row["expires_at"]
    deliver_on_greeting = bool(row["deliver_on_greeting"])
    return {
        "note_id": row["note_id"],
        "author": row["author"],
        "content": row["content"],
        "sort_order": int(row["sort_order"]),
        "deliver_on_greeting": deliver_on_greeting,
        "expires_at": expires_at,
        "status": _family_note_status(delivered_at, expires_at, ref_iso),
        "is_priority": deliver_on_greeting,
        "created_at": row["created_at"],
        "delivered_at": delivered_at,
    }


def create_family_note(
    content: str,
    author: str = "가족",
    is_priority: bool = False,
    deliver_on_greeting: bool | None = None,
    expires_at: str | None = None,
    replace_greeting: bool = False,
    expected_greeting_id: str | None = None,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> dict:
    init_db(db_path)
    norm_expires_at = normalize_expires_at(expires_at)
    want_greeting = bool(is_priority) if deliver_on_greeting is None else bool(deliver_on_greeting)
    note_id = str(uuid4())
    with closing(_connect(db_path)) as conn, conn:
        _begin(conn)
        now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        if norm_expires_at is not None and norm_expires_at <= now_iso:
            raise ValueError("expires_at must be in the future.")
        created_at = now_iso
        _clear_expired_greeting_notes(conn, now_iso)
        if want_greeting:
            existing_greeting = conn.execute(
                """
                SELECT id, content
                FROM family_notes
                WHERE delivered_at IS NULL
                  AND deliver_on_greeting = 1
                  AND (expires_at IS NULL OR expires_at > ?)
                LIMIT 1
                """,
                (now_iso,),
            ).fetchone()
            if existing_greeting is None and replace_greeting:
                raise GreetingNoteConflictError(None)
            if existing_greeting is not None:
                if not replace_greeting or expected_greeting_id != existing_greeting["id"]:
                    raise GreetingNoteConflictError(existing_greeting)
                conn.execute(
                    "UPDATE family_notes SET deliver_on_greeting = 0 WHERE id = ?",
                    (existing_greeting["id"],),
                )
            min_row = conn.execute(
                "SELECT MIN(sort_order) AS min_order FROM family_notes WHERE delivered_at IS NULL"
            ).fetchone()
            sort_order = (
                int(min_row["min_order"]) - 1
                if min_row is not None and min_row["min_order"] is not None
                else 1
            )
        else:
            max_row = conn.execute(
                "SELECT MAX(sort_order) AS max_order FROM family_notes WHERE delivered_at IS NULL"
            ).fetchone()
            sort_order = (
                int(max_row["max_order"]) + 1
                if max_row is not None and max_row["max_order"] is not None
                else 1
            )
        greeting_flag = 1 if want_greeting else 0
        legacy_priority_flag = 1 if is_priority else 0
        conn.execute(
            """
            INSERT INTO family_notes (
                id, author, content, is_priority, sort_order, deliver_on_greeting, expires_at, created_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                note_id,
                author,
                content,
                legacy_priority_flag,
                sort_order,
                greeting_flag,
                norm_expires_at,
                created_at,
            ),
        )
    return {
        "note_id": note_id,
        "author": author,
        "content": content,
        "sort_order": sort_order,
        "deliver_on_greeting": bool(greeting_flag),
        "expires_at": norm_expires_at,
        "status": "pending",
        "is_priority": bool(greeting_flag),
        "created_at": created_at,
        "delivered_at": None,
    }


_VALID_FAMILY_NOTE_STATUSES = {"pending", "delivered", "expired", "all"}


def query_family_notes(
    include_delivered: bool = False,
    status: str | None = None,
    limit: int = 20,
    offset: int = 0,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> tuple[list[dict], int]:
    items, total, _ = query_family_notes_with_version(
        include_delivered, status, limit, offset, db_path, now
    )
    return items, total


def query_family_notes_with_version(
    include_delivered: bool = False,
    status: str | None = None,
    limit: int = 20,
    offset: int = 0,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> tuple[list[dict], int, str]:
    init_db(db_path)
    now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
    effective_status = (
        status.strip().lower()
        if isinstance(status, str) and status.strip()
        else ("all" if include_delivered else "pending")
    )
    if effective_status not in _VALID_FAMILY_NOTE_STATUSES:
        raise ValueError("status must be one of: pending, delivered, expired, all.")
    safe_offset = max(0, offset)
    safe_limit = max(0, limit)
    with closing(_connect(db_path)) as conn:
        _begin(conn, write=False)
        if effective_status == "pending":
            where_sql = "WHERE delivered_at IS NULL AND (expires_at IS NULL OR expires_at > ?)"
            where_params: tuple = (now_iso,)
            order_sql = "ORDER BY sort_order ASC, created_at ASC, id ASC"
            order_params: tuple = ()
        elif effective_status == "delivered":
            where_sql = "WHERE delivered_at IS NOT NULL"
            where_params = ()
            order_sql = "ORDER BY delivered_at DESC, created_at DESC, id ASC"
            order_params = ()
        elif effective_status == "expired":
            where_sql = "WHERE delivered_at IS NULL AND expires_at IS NOT NULL AND expires_at <= ?"
            where_params = (now_iso,)
            order_sql = "ORDER BY expires_at DESC, created_at DESC, id ASC"
            order_params = ()
        else:
            where_sql = ""
            where_params = ()
            order_sql = """
                ORDER BY
                    CASE WHEN delivered_at IS NULL AND (expires_at IS NULL OR expires_at > ?) THEN 0 ELSE 1 END ASC,
                    CASE WHEN delivered_at IS NULL AND (expires_at IS NULL OR expires_at > ?) THEN sort_order END ASC,
                    CASE WHEN delivered_at IS NULL AND (expires_at IS NULL OR expires_at > ?) THEN created_at END ASC,
                    created_at DESC,
                    id ASC
            """
            order_params = (now_iso, now_iso, now_iso)
        total = int(
            conn.execute(
                f"SELECT COUNT(*) AS total FROM family_notes {where_sql}",
                where_params,
            ).fetchone()["total"]
        )
        rows = conn.execute(
            f"""
            SELECT id AS note_id, author, content, sort_order, deliver_on_greeting, expires_at, created_at, delivered_at
            FROM family_notes
            {where_sql}
            {order_sql}
            LIMIT ? OFFSET ?
            """,
            (*where_params, *order_params, safe_limit, safe_offset),
        ).fetchall()
        version = _compute_queue_version(conn, now_iso)
    return [_row_to_family_note(row, now_iso) for row in rows], total, version


def list_family_notes(
    include_delivered: bool = False,
    status: str | None = None,
    limit: int = 20,
    offset: int = 0,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> list[dict]:
    items, _ = query_family_notes(
        include_delivered=include_delivered,
        status=status,
        limit=limit,
        offset=offset,
        db_path=db_path,
        now=now,
    )
    return items


def list_live_family_notes(
    limit: int = 3,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> list[dict]:
    init_db(db_path)
    now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            """
            SELECT id AS note_id, author, content, sort_order, deliver_on_greeting, expires_at, created_at, delivered_at
            FROM family_notes
            WHERE delivered_at IS NULL
              AND (expires_at IS NULL OR expires_at > ?)
            ORDER BY sort_order ASC, created_at ASC, id ASC
            LIMIT ?
            """,
            (now_iso, limit),
        ).fetchall()
    return [_row_to_family_note(row, now_iso) for row in rows]


def list_pending_family_notes_by_ids(
    note_ids: list[str],
    db_path: Path | None = None,
    now: datetime | None = None,
) -> list[dict]:
    init_db(db_path)
    now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
    cleaned_ids = list(
        dict.fromkeys(
            nid.strip() for nid in note_ids if isinstance(nid, str) and nid.strip()
        )
    )
    if not cleaned_ids:
        return []
    placeholders = ",".join("?" for _ in cleaned_ids)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT id AS note_id, author, content, sort_order, deliver_on_greeting, expires_at, created_at, delivered_at
            FROM family_notes
            WHERE delivered_at IS NULL AND id IN ({placeholders})
            ORDER BY sort_order ASC, created_at ASC, id ASC
            """,
            tuple(cleaned_ids),
        ).fetchall()
    return [_row_to_family_note(row, now_iso) for row in rows]


def delete_family_note(note_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM family_notes WHERE id = ?", (note_id,))
    return cursor.rowcount > 0


def mark_family_notes_delivered(
    note_ids: list[str],
    db_path: Path | None = None,
    *, transaction: sqlite3.Connection | PostgresConnection | None = None,
) -> int:
    cleaned_ids = list(
        dict.fromkeys(
            nid.strip() for nid in note_ids if isinstance(nid, str) and nid.strip()
        )
    )
    if not cleaned_ids:
        return 0
    delivered_at = datetime.now(timezone.utc).isoformat()
    placeholders = ",".join("?" for _ in cleaned_ids)
    with _write_connection(db_path, transaction) as conn:
        cursor = conn.execute(
            f"""
            UPDATE family_notes
            SET delivered_at = ?
            WHERE delivered_at IS NULL AND id IN ({placeholders})
            """,
            (delivered_at, *cleaned_ids),
        )
    return cursor.rowcount


def mark_family_notes_delivered_before(
    cutoff_iso: str,
    limit: int | None = None,
    db_path: Path | None = None,
) -> int:
    init_db(db_path)
    delivered_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        if limit is not None:
            cursor = conn.execute(
                """
                UPDATE family_notes
                SET delivered_at = ?
                WHERE id IN (
                    SELECT id
                    FROM family_notes
                    WHERE delivered_at IS NULL AND created_at <= ?
                    ORDER BY is_priority DESC,
                             CASE WHEN is_priority = 1 THEN created_at END ASC,
                             CASE WHEN is_priority = 0 THEN created_at END DESC
                    LIMIT ?
                )
                """,
                (delivered_at, cutoff_iso, limit),
            )
        else:
            cursor = conn.execute(
                """
                UPDATE family_notes
                SET delivered_at = ?
                WHERE delivered_at IS NULL AND created_at <= ?
                """,
                (delivered_at, cutoff_iso),
            )
    return cursor.rowcount


_RELATIVE_SCHEDULE_KEY_RE = re.compile(
    r"(today|tomorrow|yesterday|오늘|내일|모레|어제)", re.IGNORECASE
)


def _schedule_target(
    conn: sqlite3.Connection | PostgresConnection, key: str, when: str | None, place: str | None, kind: str | None,
) -> tuple[str, str | None] | None:
    # Include previously split keys even if the original row has since been deleted.
    prefix = key + "_"
    rows = conn.execute(
        """SELECT fact_key, event_at, place FROM memory_facts
           WHERE category = 'schedule' AND
             (fact_key = ? OR substr(fact_key, 1, length(?)) = ?)""",
        (key, prefix, prefix),
    ).fetchall()
    rows = [
        row for row in rows
        if row["fact_key"] == key
        or re.fullmatch(r"[0-9a-f]{6}", row["fact_key"][len(prefix):])
    ]
    if not rows:
        return key, when
    if _RELATIVE_SCHEDULE_KEY_RE.search(key):
        return f"{key}_{uuid4().hex[:6]}", when
    if kind is None:
        # Legacy callers update a known key without an analysis classification.
        return key, when

    matches = []
    for row in rows:
        old = row["event_at"]
        if when and old:
            if when[:10] != old[:10]:
                continue
            if len(when) > 10 and len(old) > 10 and when != old:
                continue
        if place and row["place"] and place != row["place"]:
            continue
        matches.append(row)
    if len(matches) == 1:
        row = matches[0]
        old = row["event_at"]
        # A date-only reminder must not erase an already known time.
        return row["fact_key"], old if old and when == old[:10] else when
    if matches or kind == "confirmation":
        return None
    return f"{key}_{uuid4().hex[:6]}", when


def upsert_memory_facts(
    session_id: str,
    facts: list[dict],
    db_path: Path | None = None,
    *, transaction: sqlite3.Connection | PostgresConnection | None = None,
) -> list[dict]:
    updated_at = datetime.now(timezone.utc).isoformat()
    saved: list[dict] = []
    with _write_connection(db_path, transaction) as conn:
        for fact in facts:
            category = (fact.get("category") or "").strip()
            fact_key = (fact.get("fact_key") or "").strip()
            content = (fact.get("content") or "").strip()
            status = (fact.get("status") or "미확인").strip() or "미확인"
            evidence_kind = fact.get("evidence_kind")
            place = _normalize_optional_text(fact.get("place"))
            try:
                event_at = normalize_event_at(fact.get("event_at"))
            except ValueError:
                event_at = None
            if not category or not fact_key or not content:
                continue
            if category == "schedule" and evidence_kind != "correction":
                target = _schedule_target(conn, fact_key, event_at, place, evidence_kind)
                if target is None:
                    continue
                fact_key, event_at = target
            fact_id = str(uuid4())
            conn.execute(
                """
                INSERT INTO memory_facts (id, session_id, category, fact_key, content, status, event_at, place, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(category, fact_key) DO UPDATE SET
                    session_id = excluded.session_id,
                    content = excluded.content,
                    status = excluded.status,
                    event_at = COALESCE(excluded.event_at, memory_facts.event_at),
                    place = COALESCE(excluded.place, memory_facts.place),
                    updated_at = excluded.updated_at
                """,
                (fact_id, session_id, category, fact_key, content, status, event_at, place, updated_at),
            )
            row = conn.execute(
                """
                SELECT id AS fact_id, session_id, category, fact_key, content, status, event_at, place, updated_at
                FROM memory_facts
                WHERE category = ? AND fact_key = ?
                """,
                (category, fact_key),
            ).fetchone()
            if row is not None:
                saved.append(dict(row))
    return saved


def query_memory_facts(
    category: str | None = None,
    limit: int | None = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> tuple[list[dict], int]:
    init_db(db_path)
    norm_from = normalize_iso_date(date_from)
    norm_to = normalize_iso_date(date_to)
    needle = (q or "").strip().casefold()
    reference_now = now or datetime.now()
    today_str = reference_now.strftime("%Y-%m-%d")
    now_iso = reference_now.strftime("%Y-%m-%dT%H:%M")
    conditions: list[str] = []
    where_params: list = []
    if category:
        conditions.append("category = ?")
        where_params.append(category)
    if bookmarked_only:
        conditions.append("is_bookmarked = 1")
    where_clause = f"WHERE {' AND '.join(conditions)} " if conditions else ""
    params: tuple = (today_str, now_iso, *where_params)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            WITH ranked AS (
                SELECT
                    id AS fact_id,
                    session_id,
                    category,
                    fact_key,
                    content,
                    status,
                    event_at,
                    place,
                    is_bookmarked,
                    updated_at,
                    CASE
                        WHEN status = '예정' AND event_at IS NOT NULL AND event_at != ''
                            AND (
                                (LENGTH(event_at) = 10 AND event_at >= ?)
                                OR (LENGTH(event_at) > 10 AND event_at >= ?)
                            ) THEN 0
                        WHEN status = '미확인' THEN 1
                        WHEN status = '예정' AND event_at IS NOT NULL AND event_at != '' THEN 2
                        WHEN status = '예정' THEN 3
                        ELSE 4
                    END AS sort_rank
                FROM memory_facts
                {where_clause}
            )
            SELECT fact_id, session_id, category, fact_key, content, status, event_at, place, is_bookmarked, updated_at
            FROM ranked
            ORDER BY
                sort_rank ASC,
                CASE WHEN sort_rank = 0 THEN event_at ELSE '' END ASC,
                CASE WHEN sort_rank = 2 THEN event_at ELSE '' END DESC,
                updated_at DESC,
                fact_id DESC
            """,
            params,
        ).fetchall()
    filtered: list[dict] = []
    for row in rows:
        item = dict(row)
        item["is_bookmarked"] = bool(item["is_bookmarked"])
        target_date = (
            item["event_at"][:10]
            if item.get("event_at")
            else _utc_iso_to_kst_date(item.get("updated_at"))
        )
        if not _matches_date_range(target_date, norm_from, norm_to):
            continue
        if needle:
            haystack = " ".join(
                (item.get("content") or "", item.get("place") or "", item.get("fact_key") or "")
            ).casefold()
            if needle not in haystack:
                continue
        filtered.append(item)
    total = len(filtered)
    safe_offset = max(0, offset)
    return filtered[safe_offset : None if limit is None else safe_offset + max(0, limit)], total


def list_memory_facts(
    category: str | None = None,
    limit: int = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> list[dict]:
    items, _ = query_memory_facts(
        category=category,
        limit=limit,
        offset=offset,
        date_from=date_from,
        date_to=date_to,
        q=q,
        bookmarked_only=bookmarked_only,
        db_path=db_path,
        now=now,
    )
    return items


def get_memory_fact(fact_id: str, db_path: Path | None = None) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        row = conn.execute(
            """
            SELECT id AS fact_id, session_id, category, fact_key, content, status, event_at, place, is_bookmarked, updated_at
            FROM memory_facts
            WHERE id = ?
            """,
            (fact_id,),
        ).fetchone()
    if row is None:
        return None
    item = dict(row)
    item["is_bookmarked"] = bool(item["is_bookmarked"])
    return item


def delete_memory_fact(fact_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        existing = conn.execute(
            "SELECT session_id FROM memory_facts WHERE id = ?",
            (fact_id,),
        ).fetchone()
        if existing is None:
            return False
        conn.execute("DELETE FROM memory_facts WHERE id = ?", (fact_id,))
        if existing["session_id"]:
            conn.execute(
                "UPDATE sessions SET memory_excluded = 1 WHERE id = ?",
                (existing["session_id"],),
            )
    return True


def reset_family_note_delivery(
    note_id: str,
    expires_at: str | None | object = _UNSET,
    db_path: Path | None = None,
    now: datetime | None = None,
) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        _begin(conn)
        now_iso = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        existing = conn.execute(
            "SELECT id, expires_at FROM family_notes WHERE id = ?",
            (note_id,),
        ).fetchone()
        if existing is None:
            return None
        next_expires_at = (
            existing["expires_at"]
            if expires_at is _UNSET
            else normalize_expires_at(expires_at)
        )
        if next_expires_at is not None and next_expires_at <= now_iso:
            raise ValueError("expires_at must be in the future.")
        max_row = conn.execute(
            "SELECT MAX(sort_order) AS max_order FROM family_notes WHERE delivered_at IS NULL"
        ).fetchone()
        next_order = (
            int(max_row["max_order"]) + 1
            if max_row is not None and max_row["max_order"] is not None
            else 1
        )
        conn.execute(
            """
            UPDATE family_notes
            SET delivered_at = NULL,
                deliver_on_greeting = 0,
                sort_order = ?,
                expires_at = ?
            WHERE id = ?
            """,
            (next_order, next_expires_at, note_id),
        )
        row = conn.execute(
            "SELECT id AS note_id, author, content, sort_order, deliver_on_greeting, expires_at, created_at, delivered_at FROM family_notes WHERE id = ?",
            (note_id,),
        ).fetchone()
    return _row_to_family_note(row, now_iso) if row is not None else None


def create_memory_fact(
    category: str,
    content: str,
    status: str = "예정",
    event_at: str | None = None,
    place: str | None = None,
    is_bookmarked: bool = False,
    db_path: Path | None = None,
) -> dict:
    init_db(db_path)
    if category not in {"meal", "medication", "schedule", "preference"}:
        raise ValueError("Invalid category.")
    cleaned_content = content.strip()
    if not cleaned_content:
        raise ValueError("content must not be empty.")
    if status not in {"완료", "예정", "미확인"}:
        raise ValueError("Invalid status.")
    norm_event_at = normalize_event_at(event_at)
    norm_place = _normalize_optional_text(place)
    fact_id = str(uuid4())
    fact_key = f"manual_{uuid4().hex[:8]}"
    updated_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            """
            INSERT INTO memory_facts
                (id, session_id, category, fact_key, content, status, event_at, place, is_bookmarked, updated_at)
            VALUES (?, NULL, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                fact_id,
                category,
                fact_key,
                cleaned_content,
                status,
                norm_event_at,
                norm_place,
                int(bool(is_bookmarked)),
                updated_at,
            ),
        )
        row = conn.execute(
            """
            SELECT id AS fact_id, session_id, category, fact_key, content, status, event_at, place, is_bookmarked, updated_at
            FROM memory_facts
            WHERE id = ?
            """,
            (fact_id,),
        ).fetchone()
    item = dict(row)
    item["is_bookmarked"] = bool(item["is_bookmarked"])
    return item


def update_memory_fact(
    fact_id: str,
    content: str | None = None,
    status: str | None = None,
    event_at: str | None | object = _UNSET,
    place: str | None | object = _UNSET,
    is_bookmarked: bool | object = _UNSET,
    db_path: Path | None = None,
) -> dict | None:
    init_db(db_path)
    updated_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        _begin(conn)
        existing = conn.execute(
            "SELECT content, status, event_at, place, is_bookmarked, updated_at FROM memory_facts WHERE id = ?",
            (fact_id,),
        ).fetchone()
        if existing is None:
            return None
        next_content = content if content is not None else existing["content"]
        next_status = status if status is not None else existing["status"]
        next_event_at = existing["event_at"] if event_at is _UNSET else event_at
        next_place = existing["place"] if place is _UNSET else place
        next_bookmarked = (
            int(existing["is_bookmarked"])
            if is_bookmarked is _UNSET
            else int(bool(is_bookmarked))
        )
        if (next_content, next_status, next_event_at, next_place) == (
            existing["content"], existing["status"], existing["event_at"], existing["place"]
        ):
            updated_at = existing["updated_at"]
        conn.execute(
            """
            UPDATE memory_facts
            SET content = ?, status = ?, event_at = ?, place = ?, is_bookmarked = ?, updated_at = ?
            WHERE id = ?
            """,
            (next_content, next_status, next_event_at, next_place, next_bookmarked, updated_at, fact_id),
        )
        row = conn.execute(
            """
            SELECT id AS fact_id, session_id, category, fact_key, content, status, event_at, place, is_bookmarked, updated_at
            FROM memory_facts
            WHERE id = ?
            """,
            (fact_id,),
        ).fetchone()
    if row is None:
        return None
    item = dict(row)
    item["is_bookmarked"] = bool(item["is_bookmarked"])
    return item


def create_routine(
    title: str,
    time_of_day: str = "언제나",
    weekdays: list[int] | None = None,
    enabled: bool = True,
    today_str: str | None = None,
    db_path: Path | None = None,
) -> dict:
    init_db(db_path)
    normalized_days = normalize_weekdays(weekdays)
    if time_of_day not in ROUTINE_TIME_SLOTS:
        raise ValueError("Invalid time_of_day.")
    routine_id = str(uuid4())
    created_at = datetime.now(timezone.utc).isoformat()
    today_label = today_str or datetime.now().strftime("%Y-%m-%d")
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            """
            INSERT INTO routines (id, title, time_of_day, weekdays, enabled, last_completed_date, created_at)
            VALUES (?, ?, ?, ?, ?, NULL, ?)
            """,
            (routine_id, title, time_of_day, _serialize_weekdays(normalized_days), int(enabled), created_at),
        )
        row = conn.execute(
            """
            SELECT id, title, time_of_day, weekdays, enabled, last_completed_date, created_at
            FROM routines
            WHERE id = ?
            """,
            (routine_id,),
        ).fetchone()
    return _row_to_routine(row, today_label)


def list_routines(
    today_str: str | None = None,
    enabled_only: bool = False,
    db_path: Path | None = None,
) -> list[dict]:
    init_db(db_path)
    today_label = today_str or datetime.now().strftime("%Y-%m-%d")
    where_clause = "WHERE enabled = 1 " if enabled_only else ""
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT id, title, time_of_day, weekdays, enabled, last_completed_date, created_at
            FROM routines
            {where_clause}ORDER BY enabled DESC, created_at ASC
            """
        ).fetchall()
    items = [_row_to_routine(row, today_label) for row in rows]
    items.sort(key=lambda r: (not r["enabled"], _ROUTINE_TIME_ORDER.get(r["time_of_day"], 9), r["created_at"]))
    return items


def list_due_routines(now: datetime, db_path: Path | None = None) -> list[dict]:
    today_label = now.strftime("%Y-%m-%d")
    weekday = now.weekday()
    return [
        item
        for item in list_routines(today_str=today_label, enabled_only=True, db_path=db_path)
        if weekday in item["weekdays"]
        and not item["completed_today"]
        and _is_time_slot_due(item["time_of_day"], now.hour)
    ]


def list_upcoming_today_routines(now: datetime, db_path: Path | None = None) -> list[dict]:
    today_label = now.strftime("%Y-%m-%d")
    weekday = now.weekday()
    return [
        item
        for item in list_routines(today_str=today_label, enabled_only=True, db_path=db_path)
        if weekday in item["weekdays"]
        and not item["completed_today"]
        and _is_time_slot_upcoming(item["time_of_day"], now.hour)
    ]


def list_tomorrow_routines(now: datetime, db_path: Path | None = None) -> list[dict]:
    tomorrow = now.date() + timedelta(days=1)
    routines = list_routines(today_str=tomorrow.isoformat(), enabled_only=True, db_path=db_path)
    return [item for item in routines if tomorrow.weekday() in item["weekdays"]]


def list_completed_today_routines(now: datetime, db_path: Path | None = None) -> list[dict]:
    today_label = now.strftime("%Y-%m-%d")
    weekday = now.weekday()
    return [
        item
        for item in list_routines(today_str=today_label, enabled_only=True, db_path=db_path)
        if weekday in item["weekdays"] and item["completed_today"]
    ]


def list_today_pending_routines(today_date: date, db_path: Path | None = None) -> list[dict]:
    today_label = today_date.strftime("%Y-%m-%d")
    weekday = today_date.weekday()
    return [
        item
        for item in list_routines(today_str=today_label, enabled_only=True, db_path=db_path)
        if weekday in item["weekdays"] and not item["completed_today"]
    ]


def update_routine(
    routine_id: str,
    title: str | object = _UNSET,
    time_of_day: str | object = _UNSET,
    weekdays: list[int] | None | object = _UNSET,
    enabled: bool | object = _UNSET,
    completed_today: bool | object = _UNSET,
    today_str: str | None = None,
    db_path: Path | None = None,
) -> dict | None:
    init_db(db_path)
    today_label = today_str or datetime.now().strftime("%Y-%m-%d")
    with closing(_connect(db_path)) as conn, conn:
        existing = conn.execute(
            """
            SELECT id, title, time_of_day, weekdays, enabled, last_completed_date, created_at
            FROM routines
            WHERE id = ?
            """,
            (routine_id,),
        ).fetchone()
        if existing is None:
            return None
        next_title = existing["title"] if title is _UNSET else str(title)
        next_slot = existing["time_of_day"] if time_of_day is _UNSET else str(time_of_day)
        if next_slot not in ROUTINE_TIME_SLOTS:
            raise ValueError("Invalid time_of_day.")
        next_days = (
            existing["weekdays"]
            if weekdays is _UNSET
            else _serialize_weekdays(normalize_weekdays(weekdays))
        )
        next_enabled = existing["enabled"] if enabled is _UNSET else int(bool(enabled))
        if completed_today is _UNSET:
            next_completed = existing["last_completed_date"]
        elif completed_today:
            completed_at = datetime.now(timezone.utc).isoformat()
            conn.execute(
                """
                INSERT INTO routine_logs (routine_id, completed_date, completed_at, source, title_at_completion, time_at_completion)
                VALUES (?, ?, ?, 'caregiver', ?, ?)
                ON CONFLICT(routine_id, completed_date) DO NOTHING
                """,
                (routine_id, today_label, completed_at, next_title, next_slot),
            )
            next_completed = today_label
        else:
            conn.execute(
                "DELETE FROM routine_logs WHERE routine_id = ? AND completed_date = ?",
                (routine_id, today_label),
            )
            latest = conn.execute(
                "SELECT MAX(completed_date) AS max_date FROM routine_logs WHERE routine_id = ?",
                (routine_id,),
            ).fetchone()
            next_completed = latest["max_date"] if latest is not None else None
        conn.execute(
            """
            UPDATE routines
            SET title = ?, time_of_day = ?, weekdays = ?, enabled = ?, last_completed_date = ?
            WHERE id = ?
            """,
            (next_title, next_slot, next_days, next_enabled, next_completed, routine_id),
        )
        row = conn.execute(
            """
            SELECT id, title, time_of_day, weekdays, enabled, last_completed_date, created_at
            FROM routines
            WHERE id = ?
            """,
            (routine_id,),
        ).fetchone()
    return _row_to_routine(row, today_label) if row is not None else None


def mark_routines_completed(
    routine_ids: list[str],
    completed_date: str,
    db_path: Path | None = None,
    *, transaction: sqlite3.Connection | PostgresConnection | None = None,
) -> list[str]:
    cleaned_ids = [rid.strip() for rid in routine_ids if isinstance(rid, str) and rid.strip()]
    if not cleaned_ids:
        return []
    completed_at = datetime.now(timezone.utc).isoformat()
    marked: list[str] = []
    with _write_connection(db_path, transaction) as conn:
        for rid in dict.fromkeys(cleaned_ids):
            cursor = conn.execute(
                """
                UPDATE routines
                SET last_completed_date = ?
                WHERE id = ? AND enabled = 1 AND (last_completed_date IS NULL OR last_completed_date != ?)
                """,
                (completed_date, rid, completed_date),
            )
            if cursor.rowcount > 0:
                conn.execute(
                    """
                    INSERT INTO routine_logs (routine_id, completed_date, completed_at, source, title_at_completion, time_at_completion)
                    SELECT id, ?, ?, 'voice', title, time_of_day FROM routines WHERE id = ?
                    ON CONFLICT(routine_id, completed_date) DO NOTHING
                    """,
                    (completed_date, completed_at, rid),
                )
                marked.append(rid)
    return marked


_MONTH_RE = re.compile(r"\d{4}-(0[1-9]|1[0-2])")


def normalize_iso_month(value: str | None) -> str:
    cleaned = _normalize_optional_text(value)
    if cleaned is None or not _MONTH_RE.fullmatch(cleaned):
        raise ValueError("Month must be YYYY-MM.")
    return cleaned


def get_calendar_month_summary(
    month: str,
    db_path: Path | None = None,
) -> dict:
    init_db(db_path)
    norm_month = normalize_iso_month(month)
    year, month_num = (int(part) for part in norm_month.split("-"))
    date_from = f"{norm_month}-01"
    if month_num == 12:
        next_first = date(year + 1, 1, 1)
    else:
        next_first = date(year, month_num + 1, 1)
    date_to = (next_first - timedelta(days=1)).isoformat()

    day_map: dict[str, dict] = {}

    def _bucket(day_str: str) -> dict:
        entry = day_map.get(day_str)
        if entry is None:
            entry = {
                "date": day_str,
                "session_count": 0,
                "fact_count": 0,
                "routine_count": 0,
                "has_bookmarked": False,
                "has_bookmarked_session": False,
                "has_bookmarked_fact": False,
            }
            day_map[day_str] = entry
        return entry

    with closing(_connect(db_path)) as conn:
        session_rows = conn.execute(
            "SELECT started_at, is_bookmarked FROM sessions"
        ).fetchall()
        for row in session_rows:
            day_str = _utc_iso_to_kst_date(row["started_at"])
            if day_str and date_from <= day_str <= date_to:
                bucket = _bucket(day_str)
                bucket["session_count"] += 1
                if row["is_bookmarked"]:
                    bucket["has_bookmarked"] = True
                    bucket["has_bookmarked_session"] = True

        fact_rows = conn.execute(
            "SELECT event_at, updated_at, is_bookmarked FROM memory_facts"
        ).fetchall()
        for row in fact_rows:
            day_str = (
                row["event_at"][:10]
                if row["event_at"]
                else _utc_iso_to_kst_date(row["updated_at"])
            )
            if day_str and date_from <= day_str <= date_to:
                bucket = _bucket(day_str)
                bucket["fact_count"] += 1
                if row["is_bookmarked"]:
                    bucket["has_bookmarked"] = True
                    bucket["has_bookmarked_fact"] = True

        routine_rows = conn.execute(
            """
            SELECT completed_date
            FROM routine_logs
            WHERE completed_date >= ? AND completed_date <= ?
            """,
            (date_from, date_to),
        ).fetchall()
        for row in routine_rows:
            bucket = _bucket(row["completed_date"])
            bucket["routine_count"] += 1

    days = [day_map[k] for k in sorted(day_map.keys())]
    return {"month": norm_month, "days": days}


def get_calendar_day_detail(
    target_date: str,
    db_path: Path | None = None,
) -> dict:
    norm_date = normalize_iso_date(target_date)
    if norm_date is None:
        raise ValueError("Date must be YYYY-MM-DD.")
    sessions, _ = query_sessions(
        limit=None,
        offset=0,
        date_from=norm_date,
        date_to=norm_date,
        db_path=db_path,
    )
    facts, _ = query_memory_facts(
        limit=None,
        offset=0,
        date_from=norm_date,
        date_to=norm_date,
        db_path=db_path,
    )
    routine_logs = list_routine_logs(
        date_from=norm_date,
        date_to=norm_date,
        db_path=db_path,
    )
    return {
        "date": norm_date,
        "sessions": sessions,
        "facts": facts,
        "routine_logs": routine_logs,
    }


def list_routine_logs(
    date_from: str | None = None,
    date_to: str | None = None,
    routine_id: str | None = None,
    db_path: Path | None = None,
) -> list[dict]:
    init_db(db_path)
    norm_from = normalize_iso_date(date_from)
    norm_to = normalize_iso_date(date_to)
    conditions: list[str] = []
    params: list = []
    if norm_from:
        conditions.append("l.completed_date >= ?")
        params.append(norm_from)
    if norm_to:
        conditions.append("l.completed_date <= ?")
        params.append(norm_to)
    if routine_id and routine_id.strip():
        conditions.append("l.routine_id = ?")
        params.append(routine_id.strip())
    where_sql = f"WHERE {' AND '.join(conditions)}" if conditions else ""
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT
                l.routine_id,
                COALESCE(l.title_at_completion, r.title) AS title,
                COALESCE(l.time_at_completion, r.time_of_day) AS time_of_day,
                l.completed_date,
                l.completed_at,
                l.source
            FROM routine_logs l
            JOIN routines r ON r.id = l.routine_id
            {where_sql}
            ORDER BY l.completed_date DESC, l.completed_at DESC, l.routine_id ASC
            """,
            tuple(params),
        ).fetchall()
    return [dict(row) for row in rows]


def delete_routine(routine_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM routines WHERE id = ?", (routine_id,))
    return cursor.rowcount > 0
