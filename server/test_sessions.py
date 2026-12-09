from contextlib import closing
import sqlite3

from fastapi.testclient import TestClient

import main


def test_create_session_persists_to_sqlite(tmp_path, monkeypatch):
    db_file = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db_file))
    client = TestClient(main.app)

    response = client.post("/v1/sessions")

    assert response.status_code == 201
    data = response.json()
    assert data["session_id"]
    assert data["started_at"]

    with closing(sqlite3.connect(db_file)) as conn:
        rows = conn.execute("SELECT id, started_at, ended_at, summary FROM sessions").fetchall()
    assert rows == [(data["session_id"], data["started_at"], None, "")]


def test_upsert_turn_is_idempotent_and_preserves_order(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]

    res_turn2 = client.put(
        f"/v1/sessions/{session_id}/turns/2",
        json={"user_text": "두 번째 질문", "assistant_text": "두 번째 답변"},
    )
    res_turn1 = client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "첫 질문", "assistant_text": "첫 답변"},
    )
    res_turn1_retry = client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "첫 질문(수정)", "assistant_text": "첫 답변(수정)"},
    )

    assert res_turn2.status_code == 200
    assert res_turn1.status_code == 200
    assert res_turn1_retry.status_code == 200

    detail = client.get(f"/v1/sessions/{session_id}")
    assert detail.status_code == 200
    turns = detail.json()["turns"]
    assert [t["turn_no"] for t in turns] == [1, 2]
    assert turns[0]["user_text"] == "첫 질문(수정)"
    assert turns[0]["assistant_text"] == "첫 답변(수정)"


def test_upsert_turn_unknown_session_returns_404(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    response = client.put(
        "/v1/sessions/unknown-id/turns/1",
        json={"user_text": "안녕", "assistant_text": "안녕하세요"},
    )
    assert response.status_code == 404


def test_list_sessions_returns_turn_count(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(f"/v1/sessions/{session_id}/turns/1", json={"user_text": "1", "assistant_text": "a"})
    client.put(f"/v1/sessions/{session_id}/turns/2", json={"user_text": "2", "assistant_text": "b"})

    listing = client.get("/v1/sessions")
    assert listing.status_code == 200
    sessions = listing.json()["sessions"]
    assert len(sessions) == 1
    assert sessions[0]["session_id"] == session_id
    assert sessions[0]["turn_count"] == 2
