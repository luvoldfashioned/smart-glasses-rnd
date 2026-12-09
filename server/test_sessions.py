from contextlib import closing
import sqlite3

from fastapi.testclient import TestClient

from types import SimpleNamespace

import main
import prompts
import storage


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


def test_complete_and_delete_controls_recent_summaries(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]

    completed = client.post(
        f"/v1/sessions/{session_id}/complete",
        json={"summary": "비 오는 날 파전을 좋아함."},
    )
    assert completed.status_code == 200
    assert completed.json()["summary"] == "비 오는 날 파전을 좋아함."
    assert storage.get_recent_summaries() == ["비 오는 날 파전을 좋아함."]

    deleted = client.delete(f"/v1/sessions/{session_id}")
    assert deleted.status_code == 200
    assert deleted.json() == {"deleted": True}
    assert client.get(f"/v1/sessions/{session_id}").status_code == 404
    assert storage.get_recent_summaries() == []


def test_complete_session_uses_fallback_without_api_key(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "")
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "내일 손주랑 식물원에 갈 거예요.", "assistant_text": "즐거운 시간 보내세요."},
    )

    completed = client.post(f"/v1/sessions/{session_id}/complete")
    assert completed.status_code == 200
    assert completed.json()["summary"] == "내일 손주랑 식물원에 갈 거예요."


def test_live_token_injects_recent_summaries(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]
    client.post(f"/v1/sessions/{session_id}/complete", json={"summary": "손주 동우와 식물원 예정."})

    captured = {}

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return SimpleNamespace(name="auth_tokens/fake-token")

    class FakeClient:
        def __init__(self, **kwargs):
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    assert res.json() == {"token": "auth_tokens/fake-token"}
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert captured["config"].live_connect_constraints.config.input_audio_transcription.language_codes == ["ko-KR"]
    assert "손주 동우와 식물원 예정." in instruction
    assert (
        captured["config"]
        .live_connect_constraints.config.speech_config.voice_config.prebuilt_voice_config.voice_name
        == main.LIVE_VOICE_NAME
    )


def test_build_live_system_instruction_switches_first_greeting_and_memory():
    first_instruction = prompts.build_live_system_instruction([])
    assert "[첫 인사 안내]" in first_instruction
    assert "[이전 대화 기억]" not in first_instruction

    memory_instruction = prompts.build_live_system_instruction(
        ["치과 예약을 오후 3시로 변경", "치과 예약 오후 2시", "치과 예약 오후 2시"]
    )
    assert "[이전 대화 기억]" in memory_instruction
    assert "최근 세션부터 시간 역순" in memory_instruction
    assert "1. 치과 예약을 오후 3시로 변경\n2. 치과 예약 오후 2시\n3. 치과 예약 오후 2시" in memory_instruction
    assert "[첫 인사 안내]" not in memory_instruction
