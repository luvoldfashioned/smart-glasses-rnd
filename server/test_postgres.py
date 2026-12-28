"""Integration test against a dedicated, disposable PostgreSQL database."""
from concurrent.futures import ThreadPoolExecutor
import os
from uuid import uuid4

from fastapi.testclient import TestClient
import pytest

import main
import storage


def test_postgres_storage_integration(monkeypatch, local_auth):
    url = os.getenv("SSUDAM_TEST_POSTGRES_URL")
    if not url:
        pytest.skip("Set SSUDAM_TEST_POSTGRES_URL to a disposable PostgreSQL database.")
    monkeypatch.setenv("SSUDAM_DATABASE_URL", url)
    storage.init_db()
    client = TestClient(main.app)
    response = client.post("/v1/sessions")
    assert response.status_code == 201
    session_id = response.json()["session_id"]
    storage.upsert_turn(session_id, 1, "test", "reply")
    routine = storage.create_routine("test")
    key = str(uuid4())
    fact = {"category": "schedule", "fact_key": key, "content": "test",
            "status": "예정", "event_at": "2026-12-25"}
    with ThreadPoolExecutor(max_workers=4) as pool:
        notes = list(pool.map(lambda n: storage.create_family_note(f"test {n}"), range(4)))
    assert len({note["sort_order"] for note in notes}) == 4
    with pytest.raises(ValueError, match="Missing completion date"):
        storage.complete_session(session_id, "test", turn_no=1, facts=[fact],
                                 routine_ids=[routine["routine_id"]])
    assert storage.get_session(session_id)["ended_at"] is None
    assert not storage.query_memory_facts(q=key)[0]

    def complete(_):
        return storage.complete_session(
            session_id, "test", turn_no=1, facts=[fact],
            routine_ids=[routine["routine_id"]], routine_date="2026-12-24",
            note_ids=[notes[0]["note_id"]],
        )

    with ThreadPoolExecutor(max_workers=4) as pool:
        results = list(pool.map(complete, range(4)))
    assert sum(len(result["facts"]) for result in results) == 1
    assert len(storage.query_memory_facts(q=key)[0]) == 1
    assert storage.get_session(session_id)["summary"] == "test"
    delivered, _ = storage.query_family_notes(status="delivered")
    assert notes[0]["note_id"] in {note["note_id"] for note in delivered}
    assert storage.get_calendar_month_summary("2026-12")["days"]
