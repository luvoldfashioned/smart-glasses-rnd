from contextlib import closing
from datetime import datetime, timezone
import os
from pathlib import Path
import sqlite3
from uuid import uuid4

DEFAULT_DB_PATH = Path(__file__).resolve().parent / "ssudam.db"


def get_db_path() -> Path:
    return Path(os.getenv("SSUDAM_DB_PATH", str(DEFAULT_DB_PATH)))


def _connect(db_path: Path | None = None) -> sqlite3.Connection:
    conn = sqlite3.connect(db_path or get_db_path())
    conn.row_factory = sqlite3.Row
    conn.execute("PRAGMA foreign_keys = ON")
    return conn


def init_db(db_path: Path | None = None) -> None:
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            """
            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY,
                started_at TEXT NOT NULL,
                ended_at TEXT,
                summary TEXT NOT NULL DEFAULT ''
            )
            """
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
                created_at TEXT NOT NULL,
                delivered_at TEXT
            )
            """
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
                updated_at TEXT NOT NULL,
                UNIQUE(category, fact_key),
                FOREIGN KEY (session_id) REFERENCES sessions(id) ON DELETE CASCADE
            )
            """
        )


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


def get_session(session_id: str, db_path: Path | None = None) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        session = conn.execute(
            "SELECT id, started_at, ended_at, summary FROM sessions WHERE id = ?",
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
        "turns": [dict(row) for row in turn_rows],
    }


def list_sessions(limit: int = 20, db_path: Path | None = None) -> list[dict]:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            """
            SELECT
                s.id AS session_id,
                s.started_at,
                s.ended_at,
                s.summary,
                COALESCE(SUM(CASE WHEN t.turn_no >= 1 THEN 1 ELSE 0 END), 0) AS turn_count
            FROM sessions s
            LEFT JOIN turns t ON t.session_id = s.id
            GROUP BY s.id
            ORDER BY s.started_at DESC
            LIMIT ?
            """,
            (limit,),
        ).fetchall()
    return [dict(row) for row in rows]


def complete_session(session_id: str, summary: str, db_path: Path | None = None) -> dict | None:
    init_db(db_path)
    ended_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute(
            "UPDATE sessions SET ended_at = ?, summary = ? WHERE id = ?",
            (ended_at, summary, session_id),
        )
        if cursor.rowcount == 0:
            return None
    return {"session_id": session_id, "ended_at": ended_at, "summary": summary}


def delete_session(session_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM sessions WHERE id = ?", (session_id,))
    return cursor.rowcount > 0


def get_recent_summaries(limit: int = 3, db_path: Path | None = None) -> list[str]:
    init_db(db_path)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            "SELECT summary FROM sessions WHERE summary != '' ORDER BY started_at DESC LIMIT ?",
            (limit,),
        ).fetchall()
    return [row["summary"] for row in rows]


def create_family_note(
    content: str,
    author: str = "가족",
    db_path: Path | None = None,
) -> dict:
    init_db(db_path)
    note_id = str(uuid4())
    created_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        conn.execute(
            "INSERT INTO family_notes (id, author, content, created_at) VALUES (?, ?, ?, ?)",
            (note_id, author, content, created_at),
        )
    return {
        "note_id": note_id,
        "author": author,
        "content": content,
        "created_at": created_at,
        "delivered_at": None,
    }


def list_family_notes(
    include_delivered: bool = False,
    limit: int = 20,
    db_path: Path | None = None,
) -> list[dict]:
    init_db(db_path)
    where_clause = "" if include_delivered else "WHERE delivered_at IS NULL "
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT id AS note_id, author, content, created_at, delivered_at
            FROM family_notes
            {where_clause}ORDER BY created_at DESC
            LIMIT ?
            """,
            (limit,),
        ).fetchall()
    return [dict(row) for row in rows]


def delete_family_note(note_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM family_notes WHERE id = ?", (note_id,))
    return cursor.rowcount > 0


def mark_family_notes_delivered_before(
    cutoff_iso: str,
    db_path: Path | None = None,
) -> int:
    init_db(db_path)
    delivered_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute(
            """
            UPDATE family_notes
            SET delivered_at = ?
            WHERE delivered_at IS NULL AND created_at <= ?
            """,
            (delivered_at, cutoff_iso),
        )
    return cursor.rowcount


def upsert_memory_facts(
    session_id: str,
    facts: list[dict],
    db_path: Path | None = None,
) -> list[dict]:
    init_db(db_path)
    updated_at = datetime.now(timezone.utc).isoformat()
    saved: list[dict] = []
    with closing(_connect(db_path)) as conn, conn:
        for fact in facts:
            category = (fact.get("category") or "").strip()
            fact_key = (fact.get("fact_key") or "").strip()
            content = (fact.get("content") or "").strip()
            status = (fact.get("status") or "미확인").strip() or "미확인"
            if not category or not fact_key or not content:
                continue
            fact_id = str(uuid4())
            conn.execute(
                """
                INSERT INTO memory_facts (id, session_id, category, fact_key, content, status, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(category, fact_key) DO UPDATE SET
                    session_id = excluded.session_id,
                    content = excluded.content,
                    status = excluded.status,
                    updated_at = excluded.updated_at
                """,
                (fact_id, session_id, category, fact_key, content, status, updated_at),
            )
            row = conn.execute(
                """
                SELECT id AS fact_id, session_id, category, fact_key, content, status, updated_at
                FROM memory_facts
                WHERE category = ? AND fact_key = ?
                """,
                (category, fact_key),
            ).fetchone()
            if row is not None:
                saved.append(dict(row))
    return saved


def list_memory_facts(
    category: str | None = None,
    limit: int = 20,
    db_path: Path | None = None,
) -> list[dict]:
    init_db(db_path)
    where_clause = "WHERE category = ? " if category else ""
    params: tuple = (category, limit) if category else (limit,)
    with closing(_connect(db_path)) as conn:
        rows = conn.execute(
            f"""
            SELECT id AS fact_id, session_id, category, fact_key, content, status, updated_at
            FROM memory_facts
            {where_clause}ORDER BY updated_at DESC
            LIMIT ?
            """,
            params,
        ).fetchall()
    return [dict(row) for row in rows]


def delete_memory_fact(fact_id: str, db_path: Path | None = None) -> bool:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute("DELETE FROM memory_facts WHERE id = ?", (fact_id,))
    return cursor.rowcount > 0


def reset_family_note_delivery(note_id: str, db_path: Path | None = None) -> dict | None:
    init_db(db_path)
    with closing(_connect(db_path)) as conn, conn:
        cursor = conn.execute(
            "UPDATE family_notes SET delivered_at = NULL WHERE id = ?",
            (note_id,),
        )
        if cursor.rowcount == 0:
            return None
        row = conn.execute(
            "SELECT id AS note_id, author, content, created_at, delivered_at FROM family_notes WHERE id = ?",
            (note_id,),
        ).fetchone()
    return dict(row) if row is not None else None


def update_memory_fact(
    fact_id: str,
    content: str | None = None,
    status: str | None = None,
    db_path: Path | None = None,
) -> dict | None:
    init_db(db_path)
    updated_at = datetime.now(timezone.utc).isoformat()
    with closing(_connect(db_path)) as conn, conn:
        existing = conn.execute(
            "SELECT content, status FROM memory_facts WHERE id = ?",
            (fact_id,),
        ).fetchone()
        if existing is None:
            return None
        next_content = content if content is not None else existing["content"]
        next_status = status if status is not None else existing["status"]
        conn.execute(
            "UPDATE memory_facts SET content = ?, status = ?, updated_at = ? WHERE id = ?",
            (next_content, next_status, updated_at, fact_id),
        )
        row = conn.execute(
            """
            SELECT id AS fact_id, session_id, category, fact_key, content, status, updated_at
            FROM memory_facts
            WHERE id = ?
            """,
            (fact_id,),
        ).fetchone()
    return dict(row) if row is not None else None
