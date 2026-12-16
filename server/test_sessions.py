from contextlib import closing
import sqlite3
import time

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


def test_family_note_crud_and_validation(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    empty_res = client.post("/v1/family-notes", json={"author": "딸", "content": "   "})
    assert empty_res.status_code == 422

    created = client.post("/v1/family-notes", json={"author": "딸", "content": "오늘 오후 3시에 전화드릴게요."})
    assert created.status_code == 201
    note = created.json()
    assert note["author"] == "딸"
    assert note["delivered_at"] is None

    listing = client.get("/v1/family-notes")
    assert listing.status_code == 200
    assert [n["note_id"] for n in listing.json()["notes"]] == [note["note_id"]]

    deleted = client.delete(f"/v1/family-notes/{note['note_id']}")
    assert deleted.status_code == 200
    assert deleted.json() == {"deleted": True}
    assert client.get("/v1/family-notes").json()["notes"] == []
    assert client.delete(f"/v1/family-notes/{note['note_id']}").status_code == 404


def test_live_token_injects_pending_family_notes(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)
    client.post("/v1/family-notes", json={"author": "아들", "content": "금요일 저녁에 찾아뵐게요."})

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
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "[가족이 남긴 메모]" in instruction
    assert "(아들) 금요일 저녁에 찾아뵐게요." in instruction


def test_complete_session_marks_prior_notes_delivered_and_keeps_new_notes(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    prior_note = client.post("/v1/family-notes", json={"author": "딸", "content": "아침 약 꼭 드세요."}).json()
    time.sleep(0.01)
    session_id = client.post("/v1/sessions").json()["session_id"]
    time.sleep(0.01)
    later_note = client.post("/v1/family-notes", json={"author": "아들", "content": "주말에 손주랑 갈게요."}).json()

    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "네, 알겠어요.", "assistant_text": "따님이 아침 약 꼭 드시라고 남기셨어요."},
    )
    completed = client.post(f"/v1/sessions/{session_id}/complete", json={"summary": "가족 메모 전달 완료."})
    assert completed.status_code == 200

    pending = client.get("/v1/family-notes").json()["notes"]
    assert [n["note_id"] for n in pending] == [later_note["note_id"]]
    assert pending[0]["delivered_at"] is None

    all_notes = client.get("/v1/family-notes?include_delivered=true").json()["notes"]
    by_id = {n["note_id"]: n for n in all_notes}
    assert by_id[prior_note["note_id"]]["delivered_at"] is not None
    assert by_id[later_note["note_id"]]["delivered_at"] is None


def test_memory_facts_upsert_persists_across_unrelated_sessions(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    s1 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [{"category": "schedule", "fact_key": "치과_예약", "content": "치과 예약 오후 2시", "status": "예정"}],
    )
    client.post(f"/v1/sessions/{s1}/complete", json={"summary": "치과 예약 오후 2시."})

    s2 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s2,
        [{"category": "schedule", "fact_key": "치과_예약", "content": "치과 예약 오후 3시", "status": "예정"}],
    )
    client.post(f"/v1/sessions/{s2}/complete", json={"summary": "치과 예약을 오후 3시로 변경."})

    for idx in range(3):
        sid = client.post("/v1/sessions").json()["session_id"]
        client.post(f"/v1/sessions/{sid}/complete", json={"summary": f"무관한 일상 대화 {idx}."})

    facts = client.get("/v1/memory-facts").json()["facts"]
    assert len(facts) == 1
    assert facts[0]["fact_key"] == "치과_예약"
    assert facts[0]["content"] == "치과 예약 오후 3시"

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
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "[중요 기억·일정]" in instruction
    assert "치과 예약 오후 3시" in instruction
    assert "치과 예약 오후 2시" not in instruction


def test_complete_session_extracts_structured_facts_and_status(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={
            "user_text": "아침에 죽을 먹었고 혈압약은 저녁에 먹을 예정이고, 점심 약은 먹었는지 모르겠어.",
            "assistant_text": "아침 식사는 하셨군요. 저녁 혈압약과 점심 약은 나중에 다시 여쭤볼게요.",
        },
    )

    fake_json = (
        '{"summary":"아침 식사를 마쳤으며 저녁 혈압약 복용 예정이다.",'
        '"facts":['
        '{"category":"meal","fact_key":"아침_식사","content":"아침에 죽을 드심","status":"완료"},'
        '{"category":"medication","fact_key":"저녁_혈압약","content":"저녁 혈압약 복용 예정","status":"예정"},'
        '{"category":"medication","fact_key":"점심_약","content":"점심 약 복용 여부 불명확","status":"미확인"}'
        "]}"
    )

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(text=fake_json)

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    completed = client.post(f"/v1/sessions/{session_id}/complete")
    assert completed.status_code == 200
    data = completed.json()
    assert len(data["facts"]) == 3

    med_facts = client.get("/v1/memory-facts?category=medication").json()["facts"]
    assert {f["status"] for f in med_facts} == {"예정", "미확인"}

    deleted = client.delete(f"/v1/memory-facts/{med_facts[0]['fact_id']}")
    assert deleted.status_code == 200
    assert deleted.json() == {"deleted": True}
    assert client.delete(f"/v1/memory-facts/{med_facts[0]['fact_id']}").status_code == 404


def test_delete_session_cascades_memory_facts(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    session_id = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        session_id,
        [{"category": "preference", "fact_key": "선호_음식", "content": "김치전을 좋아하심", "status": "완료"}],
    )
    assert len(client.get("/v1/memory-facts").json()["facts"]) == 1

    assert client.delete(f"/v1/sessions/{session_id}").status_code == 200
    assert client.get("/v1/memory-facts").json()["facts"] == []


def test_update_memory_fact_and_resend_family_note(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    note = client.post("/v1/family-notes", json={"author": "딸", "content": "약 꼭 드세요."}).json()
    session_id = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        session_id,
        [{"category": "schedule", "fact_key": "치과_예약", "content": "오늘 오후 3시 치과", "status": "예정"}],
    )
    client.put(f"/v1/sessions/{session_id}/turns/1", json={"user_text": "네", "assistant_text": "네"})
    client.post(f"/v1/sessions/{session_id}/complete", json={"summary": "요약"})
    assert client.get("/v1/family-notes").json()["notes"] == []

    resent = client.post(f"/v1/family-notes/{note['note_id']}/resend")
    assert resent.status_code == 200
    assert resent.json()["delivered_at"] is None
    assert [n["note_id"] for n in client.get("/v1/family-notes").json()["notes"]] == [note["note_id"]]
    assert client.post("/v1/family-notes/unknown-id/resend").status_code == 404

    fact_id = client.get("/v1/memory-facts").json()["facts"][0]["fact_id"]
    assert client.patch(f"/v1/memory-facts/{fact_id}", json={"content": "   "}).status_code == 422
    updated = client.patch(
        f"/v1/memory-facts/{fact_id}",
        json={"content": "내일 오후 3시 치과", "status": "완료"},
    )
    assert updated.status_code == 200
    assert updated.json()["content"] == "내일 오후 3시 치과"
    assert updated.json()["status"] == "완료"
    assert client.patch("/v1/memory-facts/unknown-id", json={"status": "완료"}).status_code == 404


def test_analyze_turns_passes_today_and_existing_fact_keys(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    s1 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [{"category": "schedule", "fact_key": "치과_예약", "content": "치과 오후 2시", "status": "예정"}],
    )

    s2 = client.post("/v1/sessions").json()["session_id"]
    client.put(f"/v1/sessions/{s2}/turns/1", json={"user_text": "3시로 바꿨어", "assistant_text": "네"})

    captured = {}

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["contents"] = kwargs["contents"]
            return SimpleNamespace(text='{"summary":"치과 시간 변경.","facts":[]}')

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    res = client.post(f"/v1/sessions/{s2}/complete")
    assert res.status_code == 200
    assert "기준 날짜:" in captured["contents"]
    assert "치과_예약" in captured["contents"]
