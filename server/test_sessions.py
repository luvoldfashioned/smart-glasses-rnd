from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from datetime import datetime, timedelta, timezone
import sqlite3
import time

from threading import Barrier, Event
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient

import main
import prompts
import storage

pytestmark = pytest.mark.usefixtures("local_auth")


def test_list_tomorrow_routines_selects_active_next_weekday(tmp_path):
    db = tmp_path / "test.db"
    sunday = datetime(2026, 12, 20, 21)
    monday = storage.create_routine("월요일 스트레칭", "아침", weekdays=[0], db_path=db)
    recurring = storage.create_routine("산책", "저녁", weekdays=[6, 0], db_path=db)
    storage.create_routine("일요일 독서", weekdays=[6], db_path=db)
    storage.create_routine("중단한 월요일 루틴", weekdays=[0], enabled=False, db_path=db)
    storage.mark_routines_completed([recurring["routine_id"]], "2026-12-20", db_path=db)

    tomorrow = storage.list_tomorrow_routines(sunday, db_path=db)

    assert [item["routine_id"] for item in tomorrow] == [monday["routine_id"], recurring["routine_id"]]
    assert tomorrow[1]["last_completed_date"] == "2026-12-20"
    assert tomorrow[1]["completed_today"] is False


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
    storage.upsert_turn(session_id, 1, "손주 동우와 식물원 갈 거야.", "즐거운 시간 보내시겠어요.")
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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    assert res.json() == {"token": "auth_tokens/fake-token", "injected_note_ids": []}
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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "[가족이 남긴 메모]" in instruction
    assert "(아드님) 금요일 저녁에 찾아뵐게요." in instruction


def test_only_selected_family_notes_are_marked_delivered(tmp_path):
    db = tmp_path / "test.db"
    notes = [storage.create_family_note(str(i), db_path=db) for i in range(4)]
    selected = storage.list_family_notes(limit=3, db_path=db)
    ids = [note["note_id"] for note in selected]
    remaining = {note["note_id"] for note in notes} - set(ids)

    assert storage.mark_family_notes_delivered([], db) == 0
    assert storage.mark_family_notes_delivered(ids, db) == 3
    assert storage.mark_family_notes_delivered(ids, db) == 0
    assert {n["note_id"] for n in storage.list_family_notes(db_path=db)} == remaining


def test_complete_session_marks_only_injected_family_note_ids_when_more_than_three_pending(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    n1 = client.post("/v1/family-notes", json={"author": "딸", "content": "가장 오래된 메모"}).json()
    time.sleep(0.01)
    n2 = client.post("/v1/family-notes", json={"author": "딸", "content": "두 번째 메모"}).json()
    time.sleep(0.01)
    n3 = client.post("/v1/family-notes", json={"author": "아들", "content": "세 번째 메모"}).json()
    time.sleep(0.01)
    n4 = client.post("/v1/family-notes", json={"author": "아들", "content": "네 번째 최신 메모"}).json()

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    token_res = client.post("/v1/live-tokens")
    assert token_res.status_code == 200
    injected_ids = token_res.json()["injected_note_ids"]
    assert injected_ids == [n1["note_id"], n2["note_id"], n3["note_id"]]

    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "가장 오래된 메모" in instruction
    assert "네 번째 최신 메모" not in instruction

    sid = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid}/turns/1",
        json={"user_text": "네, 알겠어요.", "assistant_text": "메모 전해드렸어요."},
    )
    monkeypatch.setattr(
        main,
        "_analyze_turns",
        lambda *args, **kwargs: ("가족 메모 3건 전달.", [], [], list(injected_ids), False),
    )
    completed = client.post(
        f"/v1/sessions/{sid}/complete",
        json={"delivered_note_ids": injected_ids},
    )
    assert completed.status_code == 200

    pending = client.get("/v1/family-notes").json()["notes"]
    assert [n["note_id"] for n in pending] == [n4["note_id"]]
    assert pending[0]["delivered_at"] is None

    sid2 = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid2}/turns/1",
        json={"user_text": "안녕", "assistant_text": "안녕하세요"},
    )
    completed2 = client.post(
        f"/v1/sessions/{sid2}/complete",
        json={"delivered_note_ids": []},
    )
    assert completed2.status_code == 200
    still_pending = client.get("/v1/family-notes").json()["notes"]
    assert [n["note_id"] for n in still_pending] == [n4["note_id"]]


def test_complete_session_keeps_notes_pending_when_candidate_ids_omitted(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    prior_note = client.post("/v1/family-notes", json={"author": "딸", "content": "아침 약 꼭 드세요."}).json()
    time.sleep(0.01)
    session_id = client.post("/v1/sessions").json()["session_id"]
    time.sleep(0.01)
    later_note = client.post("/v1/family-notes", json={"author": "아들", "content": "주말에 손주랑 갈게요."}).json()

    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "오늘 날씨 어때?", "assistant_text": "오늘은 맑고 쌀쌀합니다."},
    )
    monkeypatch.setattr(
        main,
        "_analyze_turns",
        lambda *args, **kwargs: ("오늘 날씨 이야기를 나눔.", [], [], [], False),
    )
    completed = client.post(f"/v1/sessions/{session_id}/complete")
    assert completed.status_code == 200

    pending = client.get("/v1/family-notes").json()["notes"]
    assert {n["note_id"] for n in pending} == {prior_note["note_id"], later_note["note_id"]}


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

    for idx in range(5):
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


def test_delete_memory_fact_excludes_linked_session_summary_from_live_token_while_keeping_history(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    s1 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "치과_예약",
                "content": "치과 예약 오후 3시",
                "status": "예정",
                "event_at": "2026-12-18T15:00",
            }
        ],
    )
    storage.upsert_turn(s1, 1, "내일 오후 3시에 치과 예약이 있어.", "알겠습니다.")
    client.post(f"/v1/sessions/{s1}/complete", json={"summary": "내일 오후 3시 치과 예약이 있음."})
    time.sleep(0.01)

    s2 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s2,
        [{"category": "preference", "fact_key": "좋아하는_음식", "content": "국수를 좋아하심", "status": "완료"}],
    )
    storage.upsert_turn(s2, 1, "오늘 점심에 국수 먹었어.", "맛있게 드셨네요.")
    client.post(f"/v1/sessions/{s2}/complete", json={"summary": "오늘 점심에 국수를 드심."})

    facts = client.get("/v1/memory-facts").json()["facts"]
    dental_fact = next(f for f in facts if f["fact_key"] == "치과_예약")
    monkeypatch.setattr(main, "_find_related_session_ids_to_exclude", lambda *args, **kwargs: [])
    assert client.delete(f"/v1/memory-facts/{dental_fact['fact_id']}").status_code == 200

    sessions = client.get("/v1/sessions").json()["sessions"]
    assert {s["session_id"] for s in sessions} == {s1, s2}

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "치과 예약" not in instruction
    assert "오늘 점심에 국수를 드심." in instruction
    assert "[이전 대화 기억]의 요약 내용과 다르면" in instruction


def test_delete_memory_fact_auto_excludes_echo_session_summaries(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    s1 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "나들이_일정",
                "content": "12월 17일 공원 나들이를 취소하고 실내에 머물기로 함",
                "status": "예정",
                "event_at": "2026-12-17",
                "place": "공원",
            }
        ],
    )
    storage.upsert_turn(s1, 1, "공원 나들이 취소하고 집에 있을래.", "편히 쉬세요.")
    client.post(f"/v1/sessions/{s1}/complete", json={"summary": "12월 17일 공원 나들이를 취소하고 실내에 머물기로 함."})
    time.sleep(0.01)

    s2 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(s2, 1, "내일 일정이 뭐야?", "실내에서 휴식하기로 하셨어요.")
    client.post(
        f"/v1/sessions/{s2}/complete",
        json={"summary": "어르신이 내일 일정을 물었고, 말벗이 실내에서 휴식하기로 했다고 안내함."},
    )
    time.sleep(0.01)

    s3 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(s3, 1, "12월 17일에 은행 가야 해.", "기억해 두겠습니다.")
    client.post(f"/v1/sessions/{s3}/complete", json={"summary": "12월 17일 은행 방문 예정."})

    captured = {}

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["exclude_contents"] = kwargs["contents"]
            return SimpleNamespace(text='{"excluded_session_ids":["' + s2 + '","unknown-id"]}')

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return SimpleNamespace(name="auth_tokens/fake-token")

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    fact_id = client.get("/v1/memory-facts").json()["facts"][0]["fact_id"]
    deleted = client.delete(f"/v1/memory-facts/{fact_id}")
    assert deleted.status_code == 200
    assert deleted.json() == {"deleted": True}
    assert s2 in captured["exclude_contents"]
    assert s1 not in captured["exclude_contents"]

    sessions = client.get("/v1/sessions").json()["sessions"]
    assert {s["session_id"] for s in sessions} == {s1, s2, s3}

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "실내에 머물기로 함" not in instruction
    assert "실내에서 휴식하기로" not in instruction
    assert "12월 17일 은행 방문 예정." in instruction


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
    storage.mark_family_notes_delivered([note["note_id"]])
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


def test_opening_greeting_turn_zero_saved_without_inflating_turn_count_or_delivery(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "")
    client = TestClient(main.app)

    note = client.post("/v1/family-notes", json={"content": "저녁에 들를게요", "author": "딸"}).json()
    time.sleep(0.01)
    session_id = client.post("/v1/sessions").json()["session_id"]

    res_greeting = client.put(
        f"/v1/sessions/{session_id}/turns/0",
        json={"user_text": "", "assistant_text": "안녕하세요 어르신, 따님이 저녁에 들르신대요."},
    )
    assert res_greeting.status_code == 200
    assert client.get("/v1/sessions").json()["sessions"][0]["turn_count"] == 0
    assert [t["turn_no"] for t in client.get(f"/v1/sessions/{session_id}").json()["turns"]] == [0]

    monkeypatch.setattr(
        main,
        "_analyze_turns",
        lambda *args, **kwargs: ("안부 전달", [], [], [note["note_id"]], False),
    )
    assert client.post(
        f"/v1/sessions/{session_id}/complete",
        json={"delivered_note_ids": [note["note_id"]]},
    ).status_code == 200
    pending_notes = client.get("/v1/family-notes").json()["notes"]
    assert [n["note_id"] for n in pending_notes] == [note["note_id"]]

    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "응 고마워", "assistant_text": "네, 좋은 시간 보내세요."},
    )
    assert client.post(
        f"/v1/sessions/{session_id}/complete",
        json={"delivered_note_ids": [note["note_id"]]},
    ).status_code == 200
    assert client.get("/v1/sessions").json()["sessions"][0]["turn_count"] == 1
    assert [t["turn_no"] for t in client.get(f"/v1/sessions/{session_id}").json()["turns"]] == [0, 1]
    assert client.get("/v1/family-notes").json()["notes"] == []


def test_build_live_system_instruction_separates_memory_facts_and_family_note_sources():
    instruction = prompts.build_live_system_instruction(
        summaries=["어제 산책을 다녀오심."],
        family_notes=[{"author": "딸", "content": "내일 약속 있는 거 잊지 마세요"}],
        memory_facts=[
            {"category": "schedule", "status": "예정", "content": "오후 3시에 일정이 있음"}
        ],
    )
    assert "가족이 알려줬다고 바꾸어 말하지 마세요" in instruction
    assert "가족이 말한 것처럼 합치거나" in instruction


def test_build_live_system_instruction_includes_current_korean_time():
    instruction = prompts.build_live_system_instruction(
        summaries=[],
        current_time=datetime(2026, 12, 16, 14, 40),
    )
    assert "[현재 시각]" in instruction
    assert "2026년 12월 16일 (수) 오후 2시 40분" in instruction


def test_build_live_system_instruction_includes_current_weather():
    instruction = prompts.build_live_system_instruction(
        summaries=[],
        current_weather="서울 기준: 맑음, 기온 5.0°C (체감 3.0°C)",
    )
    assert "[현재 날씨]" in instruction
    assert "서울 기준: 맑음, 기온 5.0°C (체감 3.0°C)" in instruction


def test_get_current_weather_summary_formats_three_day_forecast(monkeypatch):
    class FakeResp:
        def raise_for_status(self):
            return None

        def json(self):
            return {
                "current": {"temperature_2m": 4.9, "apparent_temperature": 2.8, "weather_code": 53},
                "daily": {
                    "time": ["2026-12-16", "2026-12-17", "2026-12-18"],
                    "weather_code": [53, 0, 2],
                    "temperature_2m_min": [1.2, -2.4, -0.8],
                    "temperature_2m_max": [7.1, 4.8, 6.2],
                    "precipitation_probability_max": [60, 10, 20],
                },
            }

    monkeypatch.setattr(main, "_weather_cache", {})
    monkeypatch.setattr(main.httpx, "get", lambda *args, **kwargs: FakeResp())
    summary = main._get_current_weather_summary()
    assert summary is not None
    assert "서울 기준 현재: 이슬비, 기온 4.9°C (체감 2.8°C)" in summary
    assert "오늘(12/16): 이슬비, 최저 1°C / 최고 7°C, 강수확률 60%" in summary
    assert "내일(12/17): 맑음, 최저 -2°C / 최고 5°C, 강수확률 10%" in summary
    assert "모레(12/18): 구름 많음, 최저 -1°C / 최고 6°C, 강수확률 20%" in summary


def test_get_current_weather_summary_uses_device_coordinates_and_city(monkeypatch):
    captured = {}

    class FakeResp:
        def raise_for_status(self):
            return None

        def json(self):
            return {
                "current": {"temperature_2m": 3.2, "apparent_temperature": 1.0, "weather_code": 0},
                "daily": {
                    "time": ["2026-12-16"],
                    "weather_code": [0],
                    "temperature_2m_min": [-1.0],
                    "temperature_2m_max": [6.0],
                    "precipitation_probability_max": [0],
                },
            }

    def fake_get(url, params=None, timeout=None):
        captured["params"] = params
        return FakeResp()

    monkeypatch.setattr(main, "_weather_cache", {})
    monkeypatch.setattr(main.httpx, "get", fake_get)
    summary = main._get_current_weather_summary(lat=37.4021, lon=127.1086, city="성남시")
    assert captured["params"]["latitude"] == "37.40"
    assert captured["params"]["longitude"] == "127.11"
    assert summary is not None
    assert summary.startswith("성남시 기준 현재: 맑음")


def test_init_db_migrates_legacy_memory_facts_table(tmp_path):
    db_file = tmp_path / "legacy.db"
    with closing(sqlite3.connect(db_file)) as conn, conn:
        conn.execute(
            """
            CREATE TABLE sessions (
                id TEXT PRIMARY KEY,
                started_at TEXT NOT NULL,
                ended_at TEXT,
                summary TEXT NOT NULL DEFAULT ''
            )
            """
        )
        conn.execute(
            """
            CREATE TABLE memory_facts (
                id TEXT PRIMARY KEY,
                session_id TEXT,
                category TEXT NOT NULL,
                fact_key TEXT NOT NULL,
                content TEXT NOT NULL,
                status TEXT NOT NULL DEFAULT '미확인',
                updated_at TEXT NOT NULL,
                UNIQUE(category, fact_key)
            )
            """
        )

    storage.init_db(db_file)
    with closing(sqlite3.connect(db_file)) as conn:
        cols = {row[1] for row in conn.execute("PRAGMA table_info(memory_facts)").fetchall()}
        session_cols = {row[1] for row in conn.execute("PRAGMA table_info(sessions)").fetchall()}
    assert {"event_at", "place"}.issubset(cols)
    assert {"memory_excluded", "completed_turn_no"} <= session_cols

    session = storage.create_session(db_path=db_file)
    saved = storage.upsert_memory_facts(
        session["session_id"],
        [
            {
                "category": "schedule",
                "fact_key": "주민센터_방문",
                "content": "내일 오전 10시 주민센터 방문",
                "status": "예정",
                "event_at": "2026-12-17T10:00",
                "place": "주민센터",
            }
        ],
        db_path=db_file,
    )
    assert len(saved) == 1
    listed = storage.list_memory_facts(db_path=db_file)
    assert listed[0]["event_at"] == "2026-12-17T10:00"
    assert listed[0]["place"] == "주민센터"


def test_list_memory_facts_priority_sort_and_coalesce_update(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    sid = storage.create_session()["session_id"]

    storage.upsert_memory_facts(
        sid,
        [{"category": "meal", "fact_key": "아침_식사", "content": "아침 식사함", "status": "완료"}],
    )
    time.sleep(0.01)
    storage.upsert_memory_facts(
        sid,
        [{"category": "schedule", "fact_key": "미정_외출", "content": "이번 주 외출 예정", "status": "예정"}],
    )
    time.sleep(0.01)
    storage.upsert_memory_facts(
        sid,
        [{"category": "medication", "fact_key": "점심_약", "content": "점심 약 확인 필요", "status": "미확인"}],
    )
    time.sleep(0.01)
    storage.upsert_memory_facts(
        sid,
        [
            {
                "category": "schedule",
                "fact_key": "먼_일정",
                "content": "다음 주 치과 검진",
                "status": "예정",
                "event_at": "2026-12-22T14:00",
                "place": "치과",
            }
        ],
    )
    time.sleep(0.01)
    storage.upsert_memory_facts(
        sid,
        [
            {
                "category": "schedule",
                "fact_key": "가까운_일정",
                "content": "내일 가병원 방문",
                "status": "예정",
                "event_at": "2026-12-17T10:00",
                "place": "가병원",
            }
        ],
    )

    keys_in_order = [
        f["fact_key"]
        for f in storage.list_memory_facts(now=datetime(2026, 12, 16, 15, 0))
    ]
    assert keys_in_order == ["가까운_일정", "먼_일정", "점심_약", "미정_외출", "아침_식사"]

    updated = storage.upsert_memory_facts(
        sid,
        [
            {
                "category": "schedule",
                "fact_key": "가까운_일정",
                "content": "내일 가병원 오전 11시 방문",
                "status": "예정",
                "event_at": "2026-12-17T11:00",
                "place": None,
            }
        ],
    )
    assert updated[0]["place"] == "가병원"
    assert updated[0]["event_at"] == "2026-12-17T11:00"


def test_list_memory_facts_puts_past_scheduled_behind_upcoming_without_auto_completing(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    sid = storage.create_session()["session_id"]
    ref_now = datetime(2026, 12, 17, 11, 0)

    storage.upsert_memory_facts(
        sid,
        [{"category": "meal", "fact_key": "아침_식사", "content": "아침 식사함", "status": "완료"}],
    )
    storage.upsert_memory_facts(
        sid,
        [{"category": "schedule", "fact_key": "미정_외출", "content": "이번 주 외출 예정", "status": "예정"}],
    )
    for idx in range(1, 11):
        storage.upsert_memory_facts(
            sid,
            [
                {
                    "category": "schedule",
                    "fact_key": f"과거_{idx:02d}",
                    "content": f"지난 일정 {idx}",
                    "status": "예정",
                    "event_at": f"2026-12-{idx:02d}T10:00",
                }
            ],
        )
    storage.upsert_memory_facts(
        sid,
        [
            {
                "category": "schedule",
                "fact_key": "오늘_아침_지남",
                "content": "오늘 오전 9시 산책",
                "status": "예정",
                "event_at": "2026-12-17T09:00",
            },
            {
                "category": "schedule",
                "fact_key": "오늘_종일",
                "content": "오늘 동창 모임",
                "status": "예정",
                "event_at": "2026-12-17",
            },
            {
                "category": "schedule",
                "fact_key": "오늘_오후",
                "content": "오늘 오후 2시 안과",
                "status": "예정",
                "event_at": "2026-12-17T14:00",
            },
            {
                "category": "schedule",
                "fact_key": "내일_병원",
                "content": "내일 오전 10시 가병원",
                "status": "예정",
                "event_at": "2026-12-18T10:00",
            },
            {
                "category": "medication",
                "fact_key": "점심_약",
                "content": "점심 약 확인 필요",
                "status": "미확인",
            },
        ],
    )

    top_ten = storage.list_memory_facts(limit=10, now=ref_now)
    top_keys = [f["fact_key"] for f in top_ten]
    assert top_keys[:6] == [
        "오늘_종일",
        "오늘_오후",
        "내일_병원",
        "점심_약",
        "오늘_아침_지남",
        "과거_10",
    ]

    past_facts = [f for f in top_ten if f["fact_key"] == "오늘_아침_지남" or f["fact_key"].startswith("과거_")]
    assert past_facts
    assert all(f["status"] == "예정" for f in past_facts)

    all_facts = storage.list_memory_facts(limit=20, now=ref_now)
    assert [f["fact_key"] for f in all_facts][-2:] == ["미정_외출", "아침_식사"]


def test_memory_fact_event_at_place_extraction_patch_and_live_token(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "내일 오후 3시에 가병원 가야 해", "assistant_text": "네, 기억해 둘게요."},
    )
    client.put(
        f"/v1/sessions/{session_id}/turns/2",
        json={"user_text": "내일 먹여 있었지.", "assistant_text": "내일 종이접기 모임이 있으시군요."},
    )

    fake_json = (
        '{"summary":"내일 오후 3시 가병원 방문 예정.",'
        '"facts":[{"category":"schedule","fact_key":"가병원_방문","content":"가병원 방문",'
        '"status":"예정","event_at":"2026-12-17T15:00","place":"가병원",'
        '"user_evidence":"내일 오후 3시에 가병원 가야 해","evidence_turn":1,"evidence_kind":"statement"},'
        '{"category":"schedule","fact_key":"종이접기","content":"종이접기 모임",'
        '"status":"예정","user_evidence":"내일 종이접기 모임이 있으시군요."},'
        '{"category":"schedule","fact_key":"산책","content":"저녁 산책 예정","status":"예정"}]}'
    )

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return SimpleNamespace(name="auth_tokens/fake-token")

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(text=fake_json)

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    captured = {}
    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    completed = client.post(f"/v1/sessions/{session_id}/complete").json()
    assert len(completed["facts"]) == 1
    assert len(client.get("/v1/memory-facts").json()["facts"]) == 1
    fact = completed["facts"][0]
    assert fact["event_at"] == "2026-12-17T15:00"
    assert fact["place"] == "가병원"
    fact_id = fact["fact_id"]

    invalid = client.patch(f"/v1/memory-facts/{fact_id}", json={"event_at": "내일"})
    assert invalid.status_code == 422

    patched = client.patch(
        f"/v1/memory-facts/{fact_id}",
        json={"event_at": "2026-12-18 09:30", "place": "서울대병원"},
    )
    assert patched.status_code == 200
    assert patched.json()["event_at"] == "2026-12-18T09:30"
    assert patched.json()["place"] == "서울대병원"

    res_token = client.post("/v1/live-tokens")
    assert res_token.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "2026-12-18T09:30 · 서울대병원" in instruction

    cleared = client.patch(
        f"/v1/memory-facts/{fact_id}",
        json={"event_at": "", "place": ""},
    )
    assert cleared.status_code == 200
    assert cleared.json()["event_at"] is None
    assert cleared.json()["place"] is None


def test_schedule_remind_computes_relative_timing_for_today_and_tomorrow():
    now = datetime(2026, 12, 17, 8, 0)
    instruction = prompts.build_live_system_instruction(
        summaries=["어제 주민센터 약속을 말씀하심."],
        memory_facts=[
            {
                "category": "schedule",
                "status": "예정",
                "content": "내일 오전 10시 주민센터 방문",
                "event_at": "2026-12-17T10:00",
                "place": "주민센터",
            },
            {
                "category": "schedule",
                "status": "예정",
                "content": "모레 치과 검진",
                "event_at": "2026-12-18T14:00",
                "place": "치과",
            },
        ],
        current_time=now,
    )
    assert "(오늘 · 약 2시간 뒤 · 2026-12-17T10:00 · 주민센터)" in instruction
    assert "(내일 · 2026-12-18T14:00 · 치과)" in instruction
    assert "오늘 예정된 일정(특히 곧 다가오는 일정)은 첫 인사나 대화 초반에 자연스럽게 챙겨 알려 드리세요" in instruction


def test_routine_crud_weekday_validation_and_manual_toggle(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    assert client.post("/v1/routines", json={"title": "   "}).status_code == 422
    assert client.post("/v1/routines", json={"title": "운동", "weekdays": []}).status_code == 422
    assert client.post("/v1/routines", json={"title": "운동", "weekdays": [7]}).status_code == 422

    created = client.post(
        "/v1/routines",
        json={"title": "혈압약 복용", "time_of_day": "아침", "weekdays": [2, 0, 4, 0]},
    )
    assert created.status_code == 201
    routine = created.json()
    assert routine["weekdays"] == [0, 2, 4]
    assert routine["enabled"] is True
    assert routine["completed_today"] is False

    patched = client.patch(
        f"/v1/routines/{routine['routine_id']}",
        json={"title": "아침 혈압약", "completed_today": True, "weekdays": [1, 3, 5]},
    )
    assert patched.status_code == 200
    assert patched.json()["title"] == "아침 혈압약"
    assert patched.json()["weekdays"] == [1, 3, 5]
    assert patched.json()["completed_today"] is True

    paused = client.patch(
        f"/v1/routines/{routine['routine_id']}",
        json={"enabled": False, "completed_today": False},
    )
    assert paused.status_code == 200
    assert paused.json()["enabled"] is False
    assert paused.json()["completed_today"] is False

    assert client.delete(f"/v1/routines/{routine['routine_id']}").json() == {"deleted": True}
    assert client.delete(f"/v1/routines/{routine['routine_id']}").status_code == 404


def test_due_routines_filter_by_weekday_time_slot_and_live_token_injection(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    wednesday_morning = datetime(2026, 12, 16, 8, 30)  # weekday == 2 (Wed)
    r_due = storage.create_routine("혈압약 복용", "아침", [2, 4], today_str="2026-12-16")
    storage.create_routine("저녁 스트레칭", "저녁", [2], today_str="2026-12-16")
    storage.create_routine("목요 경로당", "아침", [3], today_str="2026-12-16")

    due = storage.list_due_routines(wednesday_morning)
    assert [r["routine_id"] for r in due] == [r_due["routine_id"]]

    storage.mark_routines_completed([r_due["routine_id"]], "2026-12-16")
    assert storage.list_due_routines(wednesday_morning) == []

    today_weekday = datetime.now().weekday()
    client.post(
        "/v1/routines",
        json={"title": "물 한 잔 마시기", "time_of_day": "언제나", "weekdays": [today_weekday]},
    )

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "[오늘 챙길 루틴]" in instruction
    assert "[언제나] 물 한 잔 마시기" in instruction


def test_complete_session_marks_confirmed_routine_completed_today(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    today_weekday = datetime.now().weekday()
    routine = client.post(
        "/v1/routines",
        json={"title": "아침 혈압약", "time_of_day": "언제나", "weekdays": [today_weekday]},
    ).json()

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "응 아침 혈압약 벌써 먹었어.", "assistant_text": "잘 챙기셨어요."},
    )

    captured = {}
    fake_json = (
        '{"summary":"아침 혈압약을 복용하셨음.",'
        '"facts":[],"completed_routine_ids":["' + routine["routine_id"] + '"]}'
    )

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["contents"] = kwargs["contents"]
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
    assert routine["routine_id"] in captured["contents"]
    assert completed.json()["completed_routine_ids"] == [routine["routine_id"]]

    listed = client.get("/v1/routines").json()["routines"]
    assert listed[0]["completed_today"] is True


def test_upcoming_today_routines_injected_separately_from_due_routines(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    wednesday_afternoon = datetime(2026, 12, 16, 15, 45)
    r_lunch = storage.create_routine("점심 약 챙기기", "점심", [2], today_str="2026-12-16")
    r_evening = storage.create_routine("저녁 산책", "저녁", [2], today_str="2026-12-16")

    due = storage.list_due_routines(wednesday_afternoon)
    upcoming = storage.list_upcoming_today_routines(wednesday_afternoon)
    assert [r["routine_id"] for r in due] == [r_lunch["routine_id"]]
    assert [r["routine_id"] for r in upcoming] == [r_evening["routine_id"]]

    instruction = prompts.build_live_system_instruction(
        summaries=[],
        current_time=wednesday_afternoon,
        due_routines=due,
        upcoming_routines=upcoming,
    )
    assert "[오늘 챙길 루틴]" in instruction
    assert "[점심] 점심 약 챙기기" in instruction
    assert "[오늘 이따가 예정된 루틴]" in instruction
    assert "[저녁] 저녁 산책" in instruction
    assert "매 턴 반복하지 마세요" in instruction

    upcoming_only_instruction = prompts.build_live_system_instruction(
        summaries=[],
        current_time=wednesday_afternoon,
        due_routines=[],
        upcoming_routines=upcoming,
        family_notes=[],
    )
    assert "첫 인사에서" in upcoming_only_instruction


def test_live_token_omits_completed_routines_and_completed_meal_medication_facts(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    today_weekday = datetime.now().weekday()
    done_routine = client.post(
        "/v1/routines",
        json={"title": "점심 약", "time_of_day": "언제나", "weekdays": [today_weekday]},
    ).json()
    client.patch(f"/v1/routines/{done_routine['routine_id']}", json={"completed_today": True})

    sid = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        sid,
        [
            {"category": "medication", "fact_key": "점심_약", "content": "오늘 점심 약을 챙겨 먹음", "status": "완료"},
            {"category": "preference", "fact_key": "선호_음식", "content": "김치전을 좋아하심", "status": "완료"},
            {"category": "schedule", "fact_key": "가병원_방문", "content": "내일 가병원 방문", "status": "예정", "place": "가병원"},
        ],
    )
    assert len(client.get("/v1/memory-facts").json()["facts"]) == 3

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "점심 약" not in instruction
    assert "[오늘 이미 완료한 루틴]" not in instruction
    assert "김치전을 좋아하심" in instruction
    assert "내일 가병원 방문" in instruction


def test_weather_endpoint_returns_condition_and_is_day(monkeypatch):
    client = TestClient(main.app)

    def make_fake_get(code: int, is_day: int):
        class FakeResp:
            def raise_for_status(self):
                return None

            def json(self):
                return {
                    "current": {
                        "temperature_2m": 3.5,
                        "apparent_temperature": 1.0,
                        "weather_code": code,
                        "is_day": is_day,
                    },
                    "daily": {"time": [], "weather_code": [], "temperature_2m_min": [], "temperature_2m_max": []},
                }

        return lambda *args, **kwargs: FakeResp()

    monkeypatch.setattr(main, "_weather_cache", {})
    monkeypatch.setattr(main.httpx, "get", make_fake_get(53, 1))
    rain_res = client.get("/v1/weather?lat=37.64&lon=127.05&city=서울특별시").json()
    assert rain_res["available"] is True
    assert rain_res["condition"] == "RAIN"
    assert rain_res["is_day"] is True
    assert rain_res["city"] == "서울특별시"

    monkeypatch.setattr(main, "_weather_cache", {})
    monkeypatch.setattr(main.httpx, "get", make_fake_get(73, 0))
    snow_res = client.get("/v1/weather").json()
    assert snow_res["available"] is True
    assert snow_res["condition"] == "SNOW"
    assert snow_res["is_day"] is False


def test_complete_session_intersects_completed_routine_ids_with_today_pending(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    today_weekday = datetime.now().weekday()
    other_weekday = (today_weekday + 1) % 7

    r_pending = client.post(
        "/v1/routines",
        json={"title": "오늘 할 약", "time_of_day": "언제나", "weekdays": [today_weekday]},
    ).json()
    r_other_day = client.post(
        "/v1/routines",
        json={"title": "내일 할 산책", "time_of_day": "언제나", "weekdays": [other_weekday]},
    ).json()
    r_disabled = client.post(
        "/v1/routines",
        json={"title": "꺼둔 루틴", "time_of_day": "언제나", "weekdays": [today_weekday], "enabled": False},
    ).json()
    r_done = client.post(
        "/v1/routines",
        json={"title": "이미 마친 약", "time_of_day": "언제나", "weekdays": [today_weekday]},
    ).json()
    client.patch(f"/v1/routines/{r_done['routine_id']}", json={"completed_today": True})

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "오늘 할 약 먹었어.", "assistant_text": "잘 챙기셨어요."},
    )

    returned_ids = [
        r_pending["routine_id"],
        r_other_day["routine_id"],
        r_disabled["routine_id"],
        r_done["routine_id"],
        "unknown-id",
    ]
    fake_json = (
        '{"summary":"루틴 확인.",'
        '"facts":[],'
        '"completed_routine_ids":[' + ",".join(f'"{rid}"' for rid in returned_ids) + "]}"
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
    assert completed.json()["completed_routine_ids"] == [r_pending["routine_id"]]

    by_id = {r["routine_id"]: r for r in client.get("/v1/routines").json()["routines"]}
    assert by_id[r_pending["routine_id"]]["completed_today"] is True
    assert by_id[r_other_day["routine_id"]]["completed_today"] is False
    assert by_id[r_disabled["routine_id"]]["completed_today"] is False
    assert by_id[r_done["routine_id"]]["completed_today"] is True


def test_complete_session_marks_only_actually_spoken_injected_family_notes(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    n0 = client.post("/v1/family-notes", json={"author": "보호자", "content": "택배 문 앞에 뒀어요"}).json()
    time.sleep(0.01)
    n1 = client.post("/v1/family-notes", json={"author": "아들", "content": "저녁에 전화할게요"}).json()
    time.sleep(0.01)
    n2 = client.post("/v1/family-notes", json={"author": "아들", "content": "따뜻하게 입으세요"}).json()
    time.sleep(0.01)
    n3 = client.post("/v1/family-notes", json={"author": "아들", "content": "물 자주 드세요"}).json()

    sid = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid}/turns/1",
        json={
            "user_text": "응 고마워.",
            "assistant_text": "아드님이 물 자주 드시고 따뜻하게 입으시라고 메모 남기셨어요.",
        },
    )

    captured = {}
    returned_note_ids = [n3["note_id"], n2["note_id"], n0["note_id"], "unknown-id"]
    fake_json = (
        '{"summary":"12월 17일 가족 메모 2건을 전달함.",'
        '"facts":[],'
        '"completed_routine_ids":[],'
        '"delivered_note_ids":[' + ",".join(f'"{nid}"' for nid in returned_note_ids) + "]}"
    )

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["contents"] = kwargs["contents"]
            return SimpleNamespace(text=fake_json)

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    completed = client.post(
        f"/v1/sessions/{sid}/complete",
        json={"delivered_note_ids": [n3["note_id"], n2["note_id"], n1["note_id"]]},
    )
    assert completed.status_code == 200
    assert "절대 날짜" in prompts.SESSION_ANALYSIS_SYSTEM_PROMPT
    assert "- N1: (아들) 저녁에 전화할게요" in captured["contents"]
    assert "- N2: (아들) 따뜻하게 입으세요" in captured["contents"]
    assert "- N3: (아들) 물 자주 드세요" in captured["contents"]
    assert "택배 문 앞에 뒀어요" not in captured["contents"]

    pending = client.get("/v1/family-notes").json()["notes"]
    assert {n["note_id"] for n in pending} == {n1["note_id"], n0["note_id"]}


def test_live_prompt_includes_soft_slot_filling_guidance():
    assert "한 번에 한 가지만 부드럽게" in prompts.LIVE_COMPANION_SYSTEM_PROMPT
    assert "더 캐묻지 말고" in prompts.LIVE_COMPANION_SYSTEM_PROMPT


def test_get_recent_session_memories_returns_up_to_five_with_timestamps(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    for idx in range(1, 7):
        sid = storage.create_session()["session_id"]
        storage.complete_session(sid, f"세션 요약 {idx}")

    memories = storage.get_recent_session_memories(limit=5)
    assert len(memories) == 5
    assert [m["summary"] for m in memories] == [
        "세션 요약 6",
        "세션 요약 5",
        "세션 요약 4",
        "세션 요약 3",
        "세션 요약 2",
    ]
    assert all(m["started_at"] and m["ended_at"] for m in memories)


def test_build_live_system_instruction_adapts_greeting_by_elapsed_time():
    now = datetime(2026, 12, 16, 17, 30)

    just_now_instruction = prompts.build_live_system_instruction(
        summaries=[
            {
                "summary": "아까 파전 이야기를 하셨습니다.",
                "started_at": "2026-12-16T17:20:00",
                "ended_at": "2026-12-16T17:25:00",
            }
        ],
        current_time=now,
    )
    assert "[12월 16일 (수) · 약 5분 전] 아까 파전 이야기를 하셨습니다." in just_now_instruction
    assert "[첫 인사 방향]" in just_now_instruction
    assert "금방 다시 오셨네요" in just_now_instruction

    same_day_instruction = prompts.build_live_system_instruction(
        summaries=[
            {
                "summary": "점심에 된장찌개를 드셨습니다.",
                "started_at": "2026-12-16T15:10:00",
                "ended_at": "2026-12-16T15:30:00",
            }
        ],
        current_time=now,
    )
    assert "[12월 16일 (수) · 오늘 · 약 2시간 전]" in same_day_instruction
    assert "같은 날 조금 전" in same_day_instruction

    two_days_ago_instruction = prompts.build_live_system_instruction(
        summaries=[
            {
                "summary": "이틀 전 산책을 다녀오셨습니다.",
                "started_at": "2026-12-14T10:00:00",
                "ended_at": "2026-12-14T10:15:00",
            }
        ],
        current_time=now,
    )
    assert "[12월 14일 (월) · 그저께]" in two_days_ago_instruction
    assert "매번 같은 표현이 반복되지 않게" in two_days_ago_instruction


def test_live_prompt_includes_proactive_continuation_and_greeting_priority(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    sid = storage.create_session()["session_id"]
    storage.upsert_turn(sid, 1, "오늘 산책 다녀왔어.", "상쾌하셨겠어요.")
    storage.complete_session(sid, "어르신이 산책 이야기를 하셨습니다.")

    captured = {}

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return type("Token", (), {"name": "ephemeral-token-proactive"})()

    class FakeClient:
        def __init__(self, api_key, http_options):
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "상대가 시작한 이야기에 먼저 공감하며 반응하세요" in instruction
    assert "질문 없는 따뜻한 공감도 괜찮으며" in instruction
    assert "가장 적절한 1가지만 꺼내세요" in instruction
    assert "같은 새 일정에 대한 확인 질문은 한 번만" in instruction
    assert "확인된 일정이 없으면 없다고 안내하세요" in instruction

    weather_instruction = prompts.build_live_system_instruction(
        summaries=[],
        current_weather="서울 기준: 이슬비, 기온 4.8°C",
    )
    assert "날씨나 비 이야기를 반복하지 마세요" in weather_instruction


def test_excluded_memory_does_not_take_one_of_five_slots(tmp_path):
    db = tmp_path / "test.db"
    for idx in range(6):
        sid = storage.create_session(db)["session_id"]
        storage.complete_session(sid, str(idx), db)

    storage.exclude_sessions_from_memory([sid], db)

    memories = storage.get_recent_session_memories(db_path=db)
    assert {item["summary"] for item in memories} == {"0", "1", "2", "3", "4"}
    assert storage.get_session(sid, db)["summary"] == "5"


def test_live_token_injects_tomorrow_routines_separately(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    storage.create_routine("저녁 산책", "저녁", weekdays=[3])
    storage.create_routine("금요 스트레칭", "언제나", weekdays=[4])
    storage.create_routine("비활성 루틴", "아침", weekdays=[4], enabled=False)

    class FrozenDateTime(datetime):
        @classmethod
        def now(cls, tz=None):
            return datetime(2026, 12, 17, 14, 0)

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

    monkeypatch.setattr(main, "datetime", FrozenDateTime)
    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction

    assert "[오늘 이따가 예정된 루틴]" in instruction
    assert "[내일 예정된 루틴]" in instruction
    assert "비활성 루틴" not in instruction

    upcoming_section, tomorrow_section = instruction.split("[내일 예정된 루틴]", maxsplit=1)
    assert "저녁 산책" in upcoming_section
    assert "금요 스트레칭" not in upcoming_section
    assert "금요 스트레칭" in tomorrow_section


def test_rejected_schedule_in_summary_falls_back_and_is_not_reinjected(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={
            "user_text": "요즘 추워요.",
            "assistant_text": "내일 치과에 가세요.",
        },
    )

    fake_json = (
        '{"summary":"치과 예약 예정",'
        '"facts":[{"category":"schedule","fact_key":"치과_예약",'
        '"content":"치과에 방문","status":"예정",'
        '"user_evidence":"내일 치과에 가세요."}]}'
    )

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(text=fake_json)

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return SimpleNamespace(name="auth_tokens/fake-token")

    captured = {}

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    completed = client.post(f"/v1/sessions/{session_id}/complete").json()
    assert completed["facts"] == []
    assert storage.get_recent_session_memories() == []
    saved = client.get(f"/v1/sessions/{session_id}").json()
    assert len(saved["turns"]) == 1

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "치과" not in instruction


def test_fallback_summary_never_uses_assistant_only_text(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    client = TestClient(main.app)

    session_id = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{session_id}/turns/0",
        json={"user_text": "", "assistant_text": "어르신 안녕하세요."},
    )
    client.put(
        f"/v1/sessions/{session_id}/turns/1",
        json={"user_text": "", "assistant_text": "내일 도예 모임이 있어요."},
    )

    completed = client.post(f"/v1/sessions/{session_id}/complete").json()
    assert completed["summary"] == ""
    assert storage.get_recent_session_memories() == []
    saved = client.get(f"/v1/sessions/{session_id}").json()
    assert len(saved["turns"]) == 2


def test_question_and_invalid_turn_schedule_candidates_are_blocked(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    sid_blocked = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid_blocked}/turns/0",
        json={"user_text": "", "assistant_text": "안녕하세요 어르신."},
    )
    client.put(
        f"/v1/sessions/{sid_blocked}/turns/1",
        json={"user_text": "내일 뭐 하기로 했어?", "assistant_text": "내일 도예 모임이 있어요."},
    )
    client.put(
        f"/v1/sessions/{sid_blocked}/turns/2",
        json={"user_text": "병원에 갈까 생각 중이야.", "assistant_text": "천천히 정하셔도 돼요."},
    )

    blocked_json = (
        '{"summary":"내일 도예 모임 예정.",'
        '"facts":['
        '{"category":"schedule","fact_key":"도예_모임","content":"도예 모임","status":"예정",'
        '"user_evidence":"내일 뭐 하기로 했어?","evidence_turn":1,"evidence_kind":"question"},'
        '{"category":"schedule","fact_key":"첫인사_오류","content":"첫인사 일정","status":"예정",'
        '"user_evidence":"안녕하세요 어르신.","evidence_turn":0,"evidence_kind":"statement"},'
        '{"category":"schedule","fact_key":"없는턴","content":"없는턴 일정","status":"예정",'
        '"user_evidence":"내일 뭐 하기로 했어?","evidence_turn":99,"evidence_kind":"statement"},'
        '{"category":"schedule","fact_key":"병원_불확실","content":"병원 방문","status":"예정",'
        '"user_evidence":"병원에 갈까 생각 중이야.","evidence_turn":2,"evidence_kind":"uncertain"}'
        ']}'
    )

    sid_ok = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid_ok}/turns/1",
        json={"user_text": "내일 오후 2시에 치과 가야 해.", "assistant_text": "네, 기억해 둘게요."},
    )
    ok_json = (
        '{"summary":"12월 23일 오후 2시 치과 방문 예정.",'
        '"facts":[{"category":"schedule","fact_key":"치과_방문","content":"12월 23일 치과 방문",'
        '"status":"예정","event_at":"2026-12-23T14:00",'
        '"user_evidence":"내일 오후 2시에 치과 가야 해.","evidence_turn":1,"evidence_kind":"statement"}]}'
    )

    responses = iter([blocked_json, ok_json])

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(text=next(responses))

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    res_blocked = client.post(f"/v1/sessions/{sid_blocked}/complete").json()
    assert res_blocked["facts"] == []
    assert storage.get_recent_session_memories() == []

    res_ok = client.post(f"/v1/sessions/{sid_ok}/complete").json()
    assert len(res_ok["facts"]) == 1
    assert res_ok["facts"][0]["fact_key"] == "치과_방문"
    assert len(storage.get_recent_session_memories()) == 1


def test_schedule_key_collision_does_not_overwrite_or_leak_place(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    s1 = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "tomorrow_outing",
                "content": "치과 진료",
                "status": "예정",
                "event_at": "2026-12-23T10:00",
                "place": "서울",
            }
        ],
    )

    s2 = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{s2}/turns/1",
        json={"user_text": "모레 도서관 가야 해.", "assistant_text": "네, 기억해 둘게요."},
    )
    new_schedule_json = (
        '{"summary":"12월 24일 도서관 방문 예정.",'
        '"facts":[{"category":"schedule","fact_key":"tomorrow_outing","content":"도서관 방문",'
        '"status":"예정","event_at":"2026-12-24","place":null,'
        '"evidence_turn":1,"evidence_kind":"statement"}]}'
    )

    s3 = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{s3}/turns/1",
        json={"user_text": "치과 진료 오후 3시로 바꿨어.", "assistant_text": "네, 바뀐 시간 기억할게요."},
    )
    correction_json = (
        '{"summary":"치과 진료를 오후 3시로 변경.",'
        '"facts":[{"category":"schedule","fact_key":"tomorrow_outing","content":"치과 진료 오후 3시",'
        '"status":"예정","event_at":"2026-12-23T15:00","place":null,'
        '"evidence_turn":1,"evidence_kind":"correction"}]}'
    )

    responses = iter([new_schedule_json, correction_json])

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(text=next(responses))

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    client.post(f"/v1/sessions/{s2}/complete")
    facts_after_new = client.get("/v1/memory-facts").json()["facts"]
    assert len(facts_after_new) == 2
    by_content = {f["content"]: f for f in facts_after_new}
    assert by_content["치과 진료"]["place"] == "서울"
    assert by_content["도서관 방문"]["place"] is None

    client.post(f"/v1/sessions/{s3}/complete")
    facts_after_fix = client.get("/v1/memory-facts").json()["facts"]
    assert len(facts_after_fix) == 2
    by_content_fix = {f["content"]: f for f in facts_after_fix}
    assert by_content_fix["치과 진료 오후 3시"]["place"] == "서울"
    assert by_content_fix["도서관 방문"]["place"] is None


def test_active_routine_mention_blocked_but_special_event_and_completion_preserved(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    tue = storage.create_routine("화요 독서", "언제나", weekdays=[1])
    wed = storage.create_routine("수요 스트레칭", "언제나", weekdays=[2])
    storage.create_routine("중단된 산책", "저녁", weekdays=[2], enabled=False)

    class FrozenDateTime(datetime):
        @classmethod
        def now(cls, tz=None):
            return datetime(2026, 12, 22, 14, 0)

    sid = client.post("/v1/sessions").json()["session_id"]
    client.put(
        f"/v1/sessions/{sid}/turns/1",
        json={"user_text": "내일은 수요 스트레칭 하는 날이지.", "assistant_text": "네, 내일 예정되어 있어요."},
    )
    client.put(
        f"/v1/sessions/{sid}/turns/2",
        json={"user_text": "목요일엔 친구랑 스트레칭하고 내일 남산 공원에서도 스트레칭할 거야.", "assistant_text": "네, 기억해 둘게요."},
    )

    captured = {}
    fake_json = (
        '{"summary":"내일 수요 스트레칭을 확인하고 목요일 친구와의 스트레칭 및 남산 공원 일정을 이야기함.",'
        '"facts":['
        f'{{"category":"schedule","fact_key":"수요_스트레칭","content":"수요 스트레칭 예정","status":"예정","event_at":"2026-12-23","place":null,"evidence_turn":1,"evidence_kind":"statement","related_routine_id":"{wed["routine_id"]}","routine_relation":"routine_mention"}},'
        f'{{"category":"schedule","fact_key":"목요_친구_스트레칭","content":"목요일 친구와 스트레칭","status":"예정","event_at":"2026-12-24","place":null,"evidence_turn":2,"evidence_kind":"statement","related_routine_id":"{wed["routine_id"]}","routine_relation":"routine_mention"}},'
        f'{{"category":"schedule","fact_key":"남산_스트레칭","content":"남산 공원 스트레칭","status":"예정","event_at":"2026-12-23","place":"남산 공원","evidence_turn":2,"evidence_kind":"statement","related_routine_id":"{wed["routine_id"]}","routine_relation":"routine_mention"}}'
        '],'
        f'"completed_routine_ids":["{wed["routine_id"]}"]}}'
    )

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["contents"] = kwargs["contents"]
            return SimpleNamespace(text=fake_json)

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main, "datetime", FrozenDateTime)
    monkeypatch.setattr(main.genai, "Client", FakeClient)

    completed = client.post(f"/v1/sessions/{sid}/complete").json()
    assert wed["routine_id"] in captured["contents"]
    assert tue["routine_id"] in captured["contents"]
    assert "중단된 산책" not in captured["contents"]

    saved_keys = {f["fact_key"] for f in completed["facts"]}
    assert "수요_스트레칭" not in saved_keys
    assert saved_keys == {"목요_친구_스트레칭", "남산_스트레칭"}

    routines_after = {r["routine_id"]: r for r in storage.list_routines(today_str="2026-12-22")}
    assert routines_after[wed["routine_id"]]["completed_today"] is False
    assert len(storage.get_recent_session_memories()) == 1


def test_same_day_concrete_schedule_key_updates_in_place_while_different_day_splits(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    s1 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 23일 병원 방문",
                "status": "예정",
                "event_at": "2026-12-23",
                "evidence_kind": "statement",
            }
        ],
    )
    s2 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s2,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 23일 오후 3시 병원 방문",
                "status": "예정",
                "event_at": "2026-12-23T15:00",
                "evidence_kind": "statement",
            }
        ],
    )
    facts_same_day = storage.list_memory_facts(category="schedule")
    assert len(facts_same_day) == 1
    assert facts_same_day[0]["fact_key"] == "병원_방문"
    assert facts_same_day[0]["event_at"] == "2026-12-23T15:00"

    s3 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s3,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 24일 병원 방문",
                "status": "예정",
                "event_at": "2026-12-24",
                "evidence_kind": "statement",
            }
        ],
    )
    facts_diff_day = storage.list_memory_facts(category="schedule")
    assert len(facts_diff_day) == 2
    assert "'루틴', '보호자님이 설정해 주신'" in prompts.LIVE_COMPANION_SYSTEM_PROMPT


def test_returning_visit_separated_from_excluded_summaries(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    # 1. 최초 방문 → 첫 만남 안내
    client.post("/v1/live-tokens")
    inst1 = captured["config"].live_connect_constraints.config.system_instruction
    assert "아직 이전 대화 기록이 없습니다" in inst1

    # 2. 첫인사만 종료한 세션(user_text 비어 있음) → 첫 만남 안내 유지
    s_greet = storage.create_session()["session_id"]
    storage.upsert_turn(s_greet, 0, "", "안녕하세요 어르신.")
    storage.complete_session(s_greet, "")
    client.post("/v1/live-tokens")
    inst2 = captured["config"].live_connect_constraints.config.system_instruction
    assert "아직 이전 대화 기록이 없습니다" in inst2

    # 3. 실제 사용자 발화가 있는 세션 1건이 memory_excluded=1 + 친구_만남 일정 1건
    s_excluded = storage.create_session()["session_id"]
    storage.upsert_turn(s_excluded, 1, "내일 친구 만나기로 했어.", "좋으시겠어요.")
    storage.complete_session(s_excluded, "비밀 제외 요약 문장입니다.")
    storage.exclude_sessions_from_memory([s_excluded])
    storage.upsert_memory_facts(
        s_excluded,
        [
            {
                "category": "schedule",
                "fact_key": "친구_만남",
                "content": "12월 23일 친구 만남 예정",
                "status": "예정",
                "event_at": "2026-12-23",
            }
        ],
    )

    client.post("/v1/live-tokens")
    inst3 = captured["config"].live_connect_constraints.config.system_instruction
    assert "아직 이전 대화 기록이 없습니다" not in inst3
    assert "[첫 인사 방향]" in inst3
    assert "비밀 제외 요약 문장입니다." not in inst3
    assert "친구 만남" in inst3

    # 4. 과거 허용 요약(이틀 전) + 최신 제외 세션(방금 전) → 과거 요약은 유지하되 인사는 최신 유효 시각 기준
    now = datetime(2026, 12, 22, 16, 0)
    inst4 = prompts.build_live_system_instruction(
        summaries=[
            {
                "summary": "이틀 전 산책 이야기를 하셨습니다.",
                "started_at": "2026-12-20T10:00:00",
                "ended_at": "2026-12-20T10:15:00",
            }
        ],
        current_time=now,
        last_interaction_at="2026-12-22T15:55:00",
    )
    assert "이틀 전 산책 이야기를 하셨습니다." in inst4
    assert "금방 다시 오셨네요" in inst4


def test_family_note_speaker_mapping_and_natural_prompt_rules():
    assert "내일 예정된 스트레칭" not in prompts.LIVE_COMPANION_SYSTEM_PROMPT
    instruction = prompts.build_live_system_instruction(
        summaries=[],
        family_notes=[
            {"author": "딸", "content": "저녁 여섯 시에 전화드릴게요."},
            {"author": "아들", "content": "주말에 들를게요."},
            {"author": "민지", "content": "과일 보내드렸어요."},
        ],
    )
    assert "저녁 여섯 시에 전화하신대요" not in instruction
    assert "(따님) 저녁 여섯 시에 전화드릴게요." in instruction
    assert "(아드님) 주말에 들를게요." in instruction
    assert "(민지) 과일 보내드렸어요." in instruction
    assert "자연스러운 간접화법으로 전해 주세요" in instruction


def test_same_day_distinct_times_split_without_place_leak_while_correction_updates(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    s1 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 23일 오전 9시 가병원 진료",
                "status": "예정",
                "event_at": "2026-12-23T09:00",
                "place": "가병원",
                "evidence_kind": "statement",
            }
        ],
    )
    # 같은 날 서로 다른 구체 시각(15:00) 신규 statement → 별도 일정으로 분리 + 이전 장소 미승계
    s2 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s2,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 23일 오후 3시 별도 진료",
                "status": "예정",
                "event_at": "2026-12-23T15:00",
                "place": None,
                "evidence_kind": "statement",
            }
        ],
    )
    facts_after_split = storage.list_memory_facts(category="schedule")
    assert len(facts_after_split) == 2
    by_time = {f["event_at"]: f for f in facts_after_split}
    assert by_time["2026-12-23T09:00"]["place"] == "가병원"
    assert by_time["2026-12-23T15:00"]["place"] is None

    # 기존 09:00 일정에 대한 명시적 correction → 기존 행만 갱신 + 가병원 보존
    s3 = storage.create_session()["session_id"]
    storage.upsert_memory_facts(
        s3,
        [
            {
                "category": "schedule",
                "fact_key": "병원_방문",
                "content": "12월 23일 오전 10시 가병원 진료",
                "status": "예정",
                "event_at": "2026-12-23T10:00",
                "place": None,
                "evidence_kind": "correction",
            }
        ],
    )
    facts_after_correction = storage.list_memory_facts(category="schedule")
    assert len(facts_after_correction) == 2
    by_time_fix = {f["event_at"]: f for f in facts_after_correction}
    assert by_time_fix["2026-12-23T10:00"]["place"] == "가병원"
    assert by_time_fix["2026-12-23T15:00"]["place"] is None


def test_repeated_schedule_targets_split_row_without_overwriting_original(tmp_path):
    db = tmp_path / "repeat.db"

    def save(when, kind="statement", place=None):
        sid = storage.create_session(db_path=db)["session_id"]
        return storage.upsert_memory_facts(sid, [{
            "category": "schedule", "fact_key": "병원_방문", "status": "예정",
            "content": f"{when} 진료", "event_at": when, "place": place,
            "evidence_kind": kind,
        }], db_path=db)

    morning = save("2026-12-23T09:00", place="가병원")[0]
    assert save("2026-12-23", "confirmation")[0]["event_at"] == "2026-12-23T09:00"
    afternoon = save("2026-12-23T15:00")[0]
    for kind in ("confirmation", "statement"):
        repeated = save("2026-12-23T15:00", kind, "나병원")
        assert repeated[0]["fact_id"] == afternoon["fact_id"]
    assert not save("2026-12-23", "confirmation")
    assert not save("2026-12-23T16:00", "confirmation")
    assert not save("2026-12-23T15:00", "confirmation", "가병원")
    rows = storage.list_memory_facts(category="schedule", db_path=db)
    assert {r["fact_id"]: (r["event_at"], r["place"]) for r in rows} == {
        morning["fact_id"]: ("2026-12-23T09:00", "가병원"),
        afternoon["fact_id"]: ("2026-12-23T15:00", "나병원"),
    }
    assert storage.delete_memory_fact(morning["fact_id"], db_path=db)
    assert save("2026-12-23T15:00")[0]["fact_id"] == afternoon["fact_id"]


def test_greeting_only_session_with_nonempty_summary_does_not_trigger_returning_greeting(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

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
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    # 케이스 A: 사용자 발화 0건 + 첫인사 1건 + 비어 있지 않은 요약 1건 → 첫 만남 유지
    s_greet = storage.create_session()["session_id"]
    storage.upsert_turn(s_greet, 0, "", "안녕하세요, 어르신.")
    storage.complete_session(s_greet, "첫인사만 진행하고 종료함.")

    assert storage.get_last_completed_user_session_ended_at() is None
    client.post("/v1/live-tokens")
    inst_a = captured["config"].live_connect_constraints.config.system_instruction
    assert "아직 이전 대화 기록이 없습니다" in inst_a
    assert "[첫 인사 방향]" not in inst_a

    # 케이스 B: 과거 유효 사용자 대화 이후 최신 첫인사 전용 세션이 추가되어도
    # storage는 과거 유효 사용자 대화 시각을 반환하고, 경과 시간도 과거 유효 대화 기준을 사용
    s_valid = storage.create_session()["session_id"]
    storage.upsert_turn(s_valid, 1, "산책 다녀왔어.", "상쾌하셨겠어요.")
    valid_ended_at = storage.complete_session(s_valid, "산책 이야기를 하셨습니다.")["ended_at"]
    time.sleep(0.01)
    s_greet_later = storage.create_session()["session_id"]
    storage.upsert_turn(s_greet_later, 0, "", "안녕하세요, 어르신.")
    storage.complete_session(s_greet_later, "첫인사만 진행하고 종료함.")
    assert storage.get_last_completed_user_session_ended_at() == valid_ended_at

    now = datetime(2026, 12, 22, 16, 30)
    inst_b = prompts.build_live_system_instruction(
        summaries=[
            {
                "summary": "첫인사만 진행하고 종료함.",
                "started_at": "2026-12-22T16:25:00",
                "ended_at": "2026-12-22T16:26:00",
            },
            {
                "summary": "이틀 전 산책 이야기를 하셨습니다.",
                "started_at": "2026-12-20T10:00:00",
                "ended_at": "2026-12-20T10:15:00",
            },
        ],
        current_time=now,
        last_interaction_at="2026-12-20T10:15:00",
    )
    assert "그저께" in inst_b
    assert "금방 다시 오셨네요" not in inst_b


def test_family_note_priority_migration_preserves_existing_rows(tmp_path):
    db = tmp_path / "legacy_notes.db"
    with sqlite3.connect(db) as conn:
        conn.execute(
            """
            CREATE TABLE family_notes (
                id TEXT PRIMARY KEY,
                author TEXT NOT NULL DEFAULT '가족',
                content TEXT NOT NULL,
                created_at TEXT NOT NULL,
                delivered_at TEXT
            )
            """
        )
        conn.execute(
            "INSERT INTO family_notes (id, author, content, created_at, delivered_at) VALUES (?, ?, ?, ?, ?)",
            ("legacy-1", "딸", "예전 메모입니다.", "2026-12-20T09:00:00+00:00", None),
        )
        conn.commit()

    storage.init_db(db)
    storage.init_db(db)
    notes = storage.list_family_notes(include_delivered=True, db_path=db)
    assert len(notes) == 1
    assert notes[0]["note_id"] == "legacy-1"
    assert notes[0]["content"] == "예전 메모입니다."
    assert notes[0]["is_priority"] is False


def test_priority_family_note_selected_before_limit_and_oldest_first(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    n1 = client.post("/v1/family-notes", json={"author": "가족", "content": "일반 메모 1"}).json()
    time.sleep(0.01)
    n2 = client.post("/v1/family-notes", json={"author": "가족", "content": "일반 메모 2"}).json()
    time.sleep(0.01)
    n3 = client.post("/v1/family-notes", json={"author": "가족", "content": "일반 메모 3"}).json()
    time.sleep(0.01)
    p1 = client.post(
        "/v1/family-notes",
        json={"author": "딸", "content": "먼저 전할 첫 소식입니다.", "deliver_on_greeting": True},
    ).json()
    time.sleep(0.01)
    conflict = client.post(
        "/v1/family-notes",
        json={"author": "아들", "content": "교체 확인 없는 둘째 소식", "is_priority": True},
    )
    assert conflict.status_code == 409
    assert p1["deliver_on_greeting"] is True
    assert n1["deliver_on_greeting"] is False

    caregiver_notes = client.get("/v1/family-notes?include_delivered=true").json()["notes"]
    assert [n["note_id"] for n in caregiver_notes] == [
        p1["note_id"], n1["note_id"], n2["note_id"], n3["note_id"],
    ]

    captured = {}

    class FakeAuthTokens:
        def create(self, config):
            captured["config"] = config
            return SimpleNamespace(name="auth_tokens/priority-token")

    class FakeClient:
        def __init__(self, **kwargs):
            self.auth_tokens = FakeAuthTokens()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda *args, **kwargs: None)

    res = client.post("/v1/live-tokens")
    assert res.status_code == 200
    assert res.json()["injected_note_ids"] == [p1["note_id"], n1["note_id"], n2["note_id"]]

    instruction = captured["config"].live_connect_constraints.config.system_instruction
    assert "[먼저 전할 가족 소식]" in instruction
    lead_section, rest_section = instruction.split("[가족이 남긴 메모]", 1)
    assert "(따님) 먼저 전할 첫 소식입니다." in lead_section
    assert "(가족) 일반 메모 1" in rest_section
    assert "(가족) 일반 메모 2" in rest_section
    assert "일반 메모 3" not in instruction

    p2 = client.post(
        "/v1/family-notes",
        json={
            "author": "아들",
            "content": "새 첫인사 소식입니다.",
            "deliver_on_greeting": True,
            "replace_greeting": True,
            "expected_greeting_id": p1["note_id"],
        },
    ).json()
    notes_after_replace = client.get("/v1/family-notes").json()["notes"]
    assert notes_after_replace[0]["note_id"] == p2["note_id"]
    assert notes_after_replace[0]["deliver_on_greeting"] is True
    assert notes_after_replace[1]["note_id"] == p1["note_id"]
    assert notes_after_replace[1]["deliver_on_greeting"] is False


def test_priority_note_stays_pending_on_no_response_partial_delivery_and_resend(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    p1 = client.post(
        "/v1/family-notes",
        json={"author": "딸", "content": "약 챙겨 드세요.", "deliver_on_greeting": True},
    ).json()
    time.sleep(0.01)
    n2 = client.post(
        "/v1/family-notes",
        json={"author": "아들", "content": "주말에 들를게요."},
    ).json()

    s_no_reply = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(s_no_reply, 0, "", "안녕하세요 어르신, 따님께서 약 챙겨 드시라고 하셨어요.")
    monkeypatch.setattr(
        main,
        "_analyze_turns",
        lambda *args, **kwargs: ("", [], [], [p1["note_id"]], False),
    )
    client.post(
        f"/v1/sessions/{s_no_reply}/complete",
        json={"delivered_note_ids": [p1["note_id"], n2["note_id"]]},
    )
    pending_after_no_reply = [n["note_id"] for n in storage.list_family_notes(include_delivered=False)]
    assert set(pending_after_no_reply) == {p1["note_id"], n2["note_id"]}

    s_one = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(s_one, 0, "", "안녕하세요 어르신, 따님께서 약 챙겨 드시라고 하셨어요.")
    storage.upsert_turn(s_one, 1, "고마워, 챙겨 먹을게.", "네 어르신.")
    client.post(
        f"/v1/sessions/{s_one}/complete",
        json={"delivered_note_ids": [p1["note_id"], n2["note_id"]]},
    )
    pending_after_one = storage.list_family_notes(include_delivered=False)
    assert [n["note_id"] for n in pending_after_one] == [n2["note_id"]]
    assert pending_after_one[0]["deliver_on_greeting"] is False

    resent = client.post(f"/v1/family-notes/{p1['note_id']}/resend")
    assert resent.status_code == 200
    assert resent.json()["deliver_on_greeting"] is False
    assert resent.json()["is_priority"] is False
    assert resent.json()["delivered_at"] is None
    assert [n["note_id"] for n in storage.list_family_notes(include_delivered=False)] == [
        n2["note_id"], p1["note_id"],
    ]


def test_analyze_turns_maps_short_family_note_alias_back_to_uuid(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    n1 = client.post(
        "/v1/family-notes",
        json={"author": "딸", "content": "오늘 저녁 여섯시에 전화드릴게요", "is_priority": True},
    ).json()
    n2 = client.post(
        "/v1/family-notes",
        json={"author": "아들", "content": "주말에 귤 사갈게요"},
    ).json()

    captured = {}

    class FakeModels:
        def generate_content(self, **kwargs):
            captured["contents"] = kwargs["contents"]
            return SimpleNamespace(
                text='{"summary":"집에서 쉬셨음.","facts":[],"completed_routine_ids":[],"delivered_note_ids":["N1"]}'
            )

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    sid = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(
        sid,
        0,
        "",
        "안녕하세요, 어르신. 오늘 저녁 여섯 시에 따님께서 전화하신다는데, 하루 어떻게 보내셨어요?",
    )
    storage.upsert_turn(sid, 1, "집에서 쉬었어.", "편안히 쉬셨군요.")

    res = client.post(
        f"/v1/sessions/{sid}/complete",
        json={"delivered_note_ids": [n1["note_id"], n2["note_id"]]},
    )
    assert res.status_code == 200
    assert f"- N1: (딸) {n1['content']}" in captured["contents"]
    assert f"- N2: (아들) {n2['content']}" in captured["contents"]
    assert n1["note_id"] not in captured["contents"]

    pending_ids = [n["note_id"] for n in storage.list_family_notes(include_delivered=False)]
    assert pending_ids == [n2["note_id"]]


def test_family_note_acknowledgement_is_not_duplicated_as_schedule_fact(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    monkeypatch.setenv("GEMINI_API_KEY", "fake-test-key")
    client = TestClient(main.app)

    n1 = client.post(
        "/v1/family-notes",
        json={"author": "딸", "content": "오늘 저녁 여섯시에 전화드릴게요", "is_priority": True},
    ).json()

    class FakeModels:
        def generate_content(self, **kwargs):
            return SimpleNamespace(
                text=(
                    '{"summary":"딸이 오늘 저녁 6시에 전화하기로 한 소식을 확인함.",'
                    '"facts":['
                    '{"category":"schedule","fact_key":"딸_전화_통화","content":"12월 22일 오후 6시 딸 전화","evidence_turn":1,"evidence_kind":"confirmation","status":"예정","event_at":"2026-12-22T18:00","related_note_id":"N1","note_relation":"note_acknowledgement"},'
                    '{"category":"schedule","fact_key":"친구_만남","content":"12월 23일 친구 만남","evidence_turn":1,"evidence_kind":"statement","status":"예정","event_at":"2026-12-23","related_note_id":"N1","note_relation":"user_followup"}'
                    '],'
                    '"completed_routine_ids":[],"delivered_note_ids":["N1"]}'
                )
            )

    class FakeClient:
        def __init__(self, **kwargs):
            self.models = FakeModels()

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

    monkeypatch.setattr(main.genai, "Client", FakeClient)

    sid = client.post("/v1/sessions").json()["session_id"]
    storage.upsert_turn(
        sid,
        0,
        "",
        "어르신, 금방 다시 뵙네요. 오늘 저녁 여섯 시에 따님께서 전화드린다고 하셨어요.",
    )
    storage.upsert_turn(sid, 1, "알았어. 내일은 친구 만나러 갈 거야.", "좋으시겠어요.")

    res = client.post(
        f"/v1/sessions/{sid}/complete",
        json={"delivered_note_ids": [n1["note_id"]]},
    )
    assert res.status_code == 200
    facts = client.get("/v1/memory-facts").json()["facts"]
    assert [f["fact_key"] for f in facts] == ["친구_만남"]
    assert storage.list_family_notes(include_delivered=False) == []
    assert len(storage.get_recent_session_memories(limit=5)) == 1


def test_memory_facts_filter_before_limit_event_date_search_and_pagination(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    sid = client.post("/v1/sessions").json()["session_id"]
    facts_payload = [
        {
            "category": "schedule",
            "fact_key": f"약속_{idx}",
            "content": f"12월 23일 일정 {idx}",
            "status": "예정",
            "event_at": "2026-12-23",
            "place": "복지관" if idx == 0 else None,
        }
        for idx in range(20)
    ]
    facts_payload.append(
        {
            "category": "meal",
            "fact_key": "점심_식사",
            "content": "12월 20일 점심에 된장찌개를 드심",
            "status": "완료",
            "event_at": "2026-12-20T12:30",
        }
    )
    storage.upsert_memory_facts(sid, facts_payload)

    # 21번째 식사 기록이 기본 LIMIT 20 전에 필터되어 조회되는지 확인
    meal_res = client.get("/v1/memory-facts?category=meal").json()
    assert meal_res["total"] == 1
    assert meal_res["has_more"] is False
    assert [f["fact_key"] for f in meal_res["facts"]] == ["점심_식사"]

    # 수정일(updated_at)이 오늘이어도 예정일(event_at) 기준으로 기간 조회
    today_res = client.get("/v1/memory-facts?date_from=2026-12-22&date_to=2026-12-22").json()
    assert today_res["total"] == 0
    tomorrow_res = client.get("/v1/memory-facts?date_from=2026-12-23&date_to=2026-12-23").json()
    assert tomorrow_res["total"] == 20

    # 검색어 q가 place / content 에 대해 페이지 제한 전에 적용되는지 확인
    place_res = client.get("/v1/memory-facts?q=복지관").json()
    assert [f["fact_key"] for f in place_res["facts"]] == ["약속_0"]

    # 페이지네이션 중복·누락 없음
    page1 = client.get("/v1/memory-facts?date_from=2026-12-23&date_to=2026-12-23&limit=12&offset=0").json()
    page2 = client.get("/v1/memory-facts?date_from=2026-12-23&date_to=2026-12-23&limit=12&offset=12").json()
    assert page1["total"] == 20 and page1["has_more"] is True
    assert page2["total"] == 20 and page2["has_more"] is False
    ids1 = {f["fact_id"] for f in page1["facts"]}
    ids2 = {f["fact_id"] for f in page2["facts"]}
    assert ids1.isdisjoint(ids2) and len(ids1 | ids2) == 20

    assert client.get("/v1/memory-facts?date_from=2026-13-01").status_code == 422


def test_sessions_query_uses_kst_date_search_and_pagination(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    s1 = storage.create_session(db)["session_id"]
    s2 = storage.create_session(db)["session_id"]
    s3 = storage.create_session(db)["session_id"]
    with sqlite3.connect(db) as conn:
        # 2026-12-22 15:30 UTC == 2026-12-23 00:30 KST
        conn.execute(
            "UPDATE sessions SET started_at = ?, summary = ? WHERE id = ?",
            ("2026-12-22T15:30:00+00:00", "자정 넘겨 산책 이야기", s1),
        )
        # 2026-12-22 14:30 UTC == 2026-12-22 23:30 KST
        conn.execute(
            "UPDATE sessions SET started_at = ?, summary = ? WHERE id = ?",
            ("2026-12-22T14:30:00+00:00", "저녁 식사 이야기", s2),
        )
        conn.execute(
            "UPDATE sessions SET started_at = ?, summary = ? WHERE id = ?",
            ("2026-12-21T03:00:00+00:00", "어제 산책 이야기", s3),
        )
        conn.commit()

    kst_23 = client.get("/v1/sessions?date_from=2026-12-23&date_to=2026-12-23").json()
    assert [s["session_id"] for s in kst_23["sessions"]] == [s1]
    kst_22 = client.get("/v1/sessions?date_from=2026-12-22&date_to=2026-12-22").json()
    assert [s["session_id"] for s in kst_22["sessions"]] == [s2]

    search_res = client.get("/v1/sessions?q=산책").json()
    assert [s["session_id"] for s in search_res["sessions"]] == [s1, s3]

    p1 = client.get("/v1/sessions?limit=2&offset=0").json()
    p2 = client.get("/v1/sessions?limit=2&offset=2").json()
    assert p1["total"] == 3 and p1["has_more"] is True
    assert p2["total"] == 3 and p2["has_more"] is False
    assert [s["session_id"] for s in p1["sessions"]] == [s1, s2]
    assert [s["session_id"] for s in p2["sessions"]] == [s3]

    assert client.get("/v1/sessions?date_to=bad-date").status_code == 422


@pytest.fixture
def note_session(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app, raise_server_exceptions=False)
    ids = [storage.create_family_note(text)["note_id"] for text in (
        "저녁에 전화드릴게요.", "주말에 들를게요.", "약 챙겨 드세요.",
    )]
    url = "/v1/sessions/" + storage.create_session()["session_id"]
    return client, url, ids


@pytest.mark.parametrize(
    "case, user_text, candidates, reported, expected",
    [
        ("omitted", "오늘 날씨 어때?", None, 0, None),
        ("empty", "응", [], 0, None),
        ("summary", "날씨 좋네", [0, 1], 0, None),
        ("greeting", None, [0], 0, None),
        ("blank", "   ", [0], 0, None),
        ("outside", "고마워", [0], 2, None),
        ("partial", "알았어", [0, 1], 0, 0),
        ("analysis-failed", "네", [0], None, None),
    ],
)
def test_note_delivery_evidence(
    note_session, monkeypatch, case, user_text, candidates, reported, expected
):
    client, url, ids = note_session
    weather = case in ("omitted", "summary")
    if not weather:
        greeting = "약 챙겨 드세요." if case == "outside" else "따님이 전화하신대요."
        assert client.put(url + "/turns/0", json={
            "user_text": "", "assistant_text": greeting,
        }).status_code == 200
    if user_text is not None:
        assert client.put(url + "/turns/1", json={
            "user_text": user_text, "assistant_text": "맑아요." if weather else "네.",
        }).status_code == 200
    result = None if reported is None else [ids[reported]]
    monkeypatch.setattr(main, "_analyze_turns", lambda *a, **kw: ("요약", [], [], result, False))
    body = None if candidates is None else {"delivered_note_ids": [ids[i] for i in candidates]}
    if case == "summary":
        body["summary"] = "수동 요약"
    assert client.post(url + "/complete", json=body).status_code == 200
    pending = {note["note_id"] for note in storage.list_family_notes()}
    assert pending == set(ids) - ({ids[expected]} if expected is not None else set())


def test_complete_retry_keeps_resend_pending(note_session, monkeypatch):
    client, url, ids = note_session
    # 참여 여부만 검사한다. 안내 뒤의 응답이나 청취를 증명하지 않는다.
    assert client.put(url + "/turns/1", json={
        "user_text": "오늘 날씨 어때?", "assistant_text": "맑아요. 따님이 전화하신대요.",
    }).status_code == 200
    monkeypatch.setattr(main, "_analyze_turns", lambda *a, **kw: ("요약", [], [], ids[:1], False))
    body = {"delivered_note_ids": ids[:1]}
    first = client.post(url + "/complete", json=body)
    assert first.status_code == 200
    assert ids[0] not in {n["note_id"] for n in storage.list_family_notes()}
    assert client.post(f"/v1/family-notes/{ids[0]}/resend").status_code == 200
    monkeypatch.setattr(main, "_analyze_turns", lambda *a, **kw: pytest.fail("재분석"))
    retry = client.post(url + "/complete", json=body)
    assert retry.status_code == 200
    assert retry.json() == first.json()
    assert ids[0] in {n["note_id"] for n in storage.list_family_notes()}


def test_complete_rolls_back_and_retries(note_session, monkeypatch):
    client, url, ids = note_session
    sid = url.split("/")[-1]
    storage.upsert_turn(sid, 1, "산책했어", "따님이 전화하신대요.")
    routine = storage.create_routine("산책")["routine_id"]
    monkeypatch.setattr(storage, "list_today_pending_routines", lambda day: [{"routine_id": routine}])
    fact = {"category": "meal", "fact_key": "lunch", "content": "국수"}
    analysis = ("요약", [fact], [routine], ids[:1], True)
    monkeypatch.setattr(main, "_analyze_turns", lambda *a, **kw: analysis)
    body = {"delivered_note_ids": ids[:1]}
    with closing(sqlite3.connect(storage.get_db_path())) as conn:
        conn.execute("""CREATE TRIGGER fail_delivery BEFORE UPDATE ON family_notes
                        BEGIN SELECT RAISE(ABORT, 'test'); END""")
        assert client.post(url + "/complete", json=body).status_code == 500
        assert storage.get_session(sid)["ended_at"] is None
        assert storage.list_memory_facts() == []
        assert conn.execute("SELECT memory_excluded FROM sessions").fetchone() == (0,)
        assert conn.execute("SELECT last_completed_date FROM routines").fetchone() == (None,)
        conn.execute("DROP TRIGGER fail_delivery")
    retry = client.post(url + "/complete", json=body)
    assert retry.status_code == 200
    assert retry.json()["completed_routine_ids"] == [routine]
    assert len(storage.list_memory_facts()) == 1
    assert len(storage.list_family_notes()) == 2


def test_concurrent_completion_writes_once(note_session, monkeypatch):
    client, url, ids = note_session
    storage.upsert_turn(url.split("/")[-1], 1, "네", "따님이 전화하신대요.")
    started, release = Event(), Event()
    calls = []

    def analyze(*args, **kwargs):
        calls.append(1)
        started.set()
        assert release.wait(10)
        return "요약", [], [], ids[:1], False

    monkeypatch.setattr(main, "_analyze_turns", analyze)
    with ThreadPoolExecutor(max_workers=2) as pool:
        def complete():
            return client.post(url + "/complete", json={"delivered_note_ids": ids[:1]})

        first = pool.submit(complete)
        assert started.wait(10)
        second = pool.submit(complete)
        release.set()
        responses = [first.result(), second.result()]
    assert all(response.status_code == 200 for response in responses)
    assert responses[0].json() == responses[1].json()
    assert len(calls) == 1


def test_independent_writers_commit_only_one_result(tmp_path):
    db = tmp_path / "shared.db"
    sid = storage.create_session(db)["session_id"]
    barrier = Barrier(2)

    def save(key):
        fact = {"category": "meal", "fact_key": key, "content": key}
        barrier.wait(timeout=10)
        return storage.complete_session(sid, key, db, turn_no=1, facts=[fact])

    with ThreadPoolExecutor(max_workers=2) as pool:
        results = list(pool.map(save, ("국수", "만두")))
    assert sorted(len(r["facts"]) for r in results) == [0, 1]
    assert results[0]["ended_at"] == results[1]["ended_at"]
    saved = storage.list_memory_facts(db_path=db)
    assert [f["content"] for f in saved] == [results[0]["summary"]]
    assert results[0]["summary"] == results[1]["summary"]


def test_option_c_migration_promotes_oldest_active_priority_only_once(tmp_path):
    db = tmp_path / "option_c_legacy.db"
    with sqlite3.connect(db) as conn:
        conn.execute(
            """
            CREATE TABLE family_notes (
                id TEXT PRIMARY KEY,
                author TEXT NOT NULL DEFAULT '가족',
                content TEXT NOT NULL,
                is_priority INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                delivered_at TEXT
            )
            """
        )
        conn.executemany(
            "INSERT INTO family_notes (id, author, content, is_priority, created_at, delivered_at) VALUES (?, ?, ?, ?, ?, ?)",
            [
                ("done-p", "딸", "이미 완료된 우선 메모", 1, "2026-12-19T01:00:00+00:00", "2026-12-19T02:00:00+00:00"),
                ("n1", "가족", "일반 1", 0, "2026-12-20T01:00:00+00:00", None),
                ("p1", "딸", "활성 우선 1", 1, "2026-12-20T02:00:00+00:00", None),
                ("p2", "아들", "활성 우선 2", 1, "2026-12-20T03:00:00+00:00", None),
            ],
        )
        conn.commit()

    storage.init_db(db)
    storage.init_db(db)

    pending = storage.list_family_notes(include_delivered=False, db_path=db)
    assert [n["note_id"] for n in pending] == ["p1", "n1", "p2"]
    assert [n["deliver_on_greeting"] for n in pending] == [True, False, False]
    assert all(n["expires_at"] is None for n in pending)

    with sqlite3.connect(db) as conn:
        flags = dict(conn.execute("SELECT id, is_priority FROM family_notes").fetchall())
    assert flags == {"done-p": 1, "n1": 0, "p1": 1, "p2": 1}

    db_none = tmp_path / "option_c_no_priority.db"
    with sqlite3.connect(db_none) as conn:
        conn.execute(
            """
            CREATE TABLE family_notes (
                id TEXT PRIMARY KEY,
                author TEXT NOT NULL DEFAULT '가족',
                content TEXT NOT NULL,
                is_priority INTEGER NOT NULL DEFAULT 0,
                created_at TEXT NOT NULL,
                delivered_at TEXT
            )
            """
        )
        conn.execute(
            "INSERT INTO family_notes VALUES ('a', '가족', '일반 A', 0, '2026-12-20T01:00:00+00:00', NULL)"
        )
        conn.commit()
    storage.init_db(db_none)
    notes_none = storage.list_family_notes(include_delivered=False, db_path=db_none)
    assert len(notes_none) == 1 and notes_none[0]["deliver_on_greeting"] is False


def test_option_c_expiry_boundaries_and_prompt_greeting_absence(tmp_path):
    db = tmp_path / "expiry.db"
    t0 = datetime(2026, 12, 23, 0, 0, tzinfo=timezone.utc)
    t_exp = datetime(2026, 12, 23, 15, 0, tzinfo=timezone.utc)

    n1 = storage.create_family_note(
        "오늘까지만 유효한 소식",
        author="딸",
        deliver_on_greeting=True,
        expires_at=t_exp.isoformat(),
        db_path=db,
        now=t0,
    )
    n2 = storage.create_family_note(
        "기한 없는 소식",
        author="아들",
        db_path=db,
        now=t0,
    )

    before = storage.list_live_family_notes(db_path=db, now=t_exp - timedelta(seconds=1))
    assert [n["note_id"] for n in before] == [n1["note_id"], n2["note_id"]]

    at_exp = storage.list_live_family_notes(db_path=db, now=t_exp)
    assert [n["note_id"] for n in at_exp] == [n2["note_id"]]
    assert at_exp[0]["deliver_on_greeting"] is False

    inst_no_greeting = prompts.build_live_system_instruction(summaries=[], family_notes=at_exp)
    assert "[먼저 전할 가족 소식]" not in inst_no_greeting
    assert "[가족이 남긴 메모]" in inst_no_greeting

    n3 = storage.create_family_note(
        "새 첫인사 소식",
        author="딸",
        deliver_on_greeting=True,
        db_path=db,
        now=t_exp + timedelta(seconds=1),
    )
    assert n3["deliver_on_greeting"] is True

    with pytest.raises(ValueError):
        storage.create_family_note("지난 기한", expires_at=t0.isoformat(), db_path=db, now=t_exp)

    with pytest.raises(ValueError):
        storage.reset_family_note_delivery(n1["note_id"], db_path=db, now=t_exp)


def test_upgrade_sessions_and_notes_together(tmp_path):
    db = tmp_path / "legacy.db"
    with closing(sqlite3.connect(db)) as conn, conn:
        conn.executescript("""
            CREATE TABLE sessions (
                id TEXT PRIMARY KEY, started_at TEXT NOT NULL, ended_at TEXT,
                summary TEXT NOT NULL DEFAULT '', memory_excluded INTEGER NOT NULL DEFAULT 0
            );
            INSERT INTO sessions VALUES ('s', '2026-01-01', '2026-01-02', '기존 요약', 1);
            CREATE TABLE family_notes (
                id TEXT PRIMARY KEY, author TEXT NOT NULL, content TEXT NOT NULL,
                is_priority INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL, delivered_at TEXT
            );
            INSERT INTO family_notes VALUES ('a', '가족', '일반', 0, '2026-01-01', NULL);
            INSERT INTO family_notes VALUES ('b', '가족', '우선', 1, '2026-01-02', NULL);
        """)
    storage.init_db(db)
    storage.init_db(db)
    assert storage.get_session("s", db)["summary"] == "기존 요약"
    assert storage.list_active_memory_sessions(db_path=db) == []
    notes = storage.list_live_family_notes(db_path=db)
    assert [(n["note_id"], n["deliver_on_greeting"]) for n in notes] == [("b", True), ("a", False)]


def test_greeting_confirmation_cannot_replace_another_note(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    url = "/v1/family-notes"

    def create(text, **options):
        return client.post(url, json={"content": text, "deliver_on_greeting": True, **options})

    first = create("A").json()["note_id"]
    conflict = create("B")
    assert conflict.status_code == 409
    assert conflict.json()["detail"]["current_note_id"] == first
    assert create("B", replace_greeting=True).status_code == 409
    approved = {"replace_greeting": True, "expected_greeting_id": first}
    third = create("C", **approved).json()["note_id"]
    stale = create("B", **approved)
    assert stale.status_code == 409
    assert stale.json()["detail"] == {"current_note_id": third, "content": "C"}
    assert [n["content"] for n in storage.list_live_family_notes()] == ["C", "A"]
    assert client.delete(f"{url}/{third}").status_code == 200
    assert create("B", **approved).status_code == 409
    assert create("B").status_code == 201


@pytest.mark.parametrize("delivered", [False, True])
@pytest.mark.parametrize("new_deadline", [None, "2099-12-31T23:30:00+09:00"])
def test_resend_expired_note_requires_explicit_deadline(tmp_path, monkeypatch, delivered, new_deadline):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    old = storage.create_family_note(
        "다시 전할 소식", deliver_on_greeting=True, expires_at="2020-01-02T00:00:00+09:00",
        now=datetime.fromisoformat("2020-01-01T12:00:00+09:00"),
    )
    if delivered:
        storage.mark_family_notes_delivered([old["note_id"]])
    newer = storage.create_family_note("다른 소식")
    url = f"/v1/family-notes/{old['note_id']}/resend"
    assert client.post(url).status_code == 422
    assert client.post(url, json={"expires_at": old["expires_at"]}).status_code == 422
    assert [n["note_id"] for n in storage.list_live_family_notes()] == [newer["note_id"]]
    result = client.post(url, json={"expires_at": new_deadline})
    assert result.status_code == 200
    note = result.json()
    assert note["expires_at"] == ("2099-12-31T14:30:00+00:00" if new_deadline else None)
    assert note["status"] == "pending" and not note["deliver_on_greeting"]
    assert [n["note_id"] for n in storage.list_live_family_notes()] == [
        newer["note_id"], old["note_id"],
    ]


def test_two_confirmations_for_one_greeting_only_one_wins(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    first = storage.create_family_note("A", deliver_on_greeting=True)
    barrier = Barrier(2)

    def replace(content):
        client = TestClient(main.app)
        barrier.wait(timeout=10)
        return client.post("/v1/family-notes", json={
            "content": content, "deliver_on_greeting": True, "replace_greeting": True,
            "expected_greeting_id": first["note_id"],
        })

    with ThreadPoolExecutor(max_workers=2) as pool:
        responses = sorted(pool.map(replace, ("B", "C")), key=lambda r: r.status_code)
    assert [r.status_code for r in responses] == [201, 409]
    winner = responses[0].json()["note_id"]
    assert responses[1].json()["detail"]["current_note_id"] == winner
    assert [(n["note_id"], n["deliver_on_greeting"]) for n in storage.list_live_family_notes()] == [
        (winner, True), (first["note_id"], False),
    ]


def test_family_notes_pending_21_pagination_matches_live_top_three(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    created_ids = []
    for idx in range(20):
        created_ids.append(
            client.post("/v1/family-notes", json={"author": "가족", "content": f"대기 {idx}"}).json()["note_id"]
        )
    greeting = client.post(
        "/v1/family-notes",
        json={"author": "딸", "content": "첫인사 지정", "deliver_on_greeting": True},
    ).json()

    expected_order = [greeting["note_id"], *created_ids]
    page1 = client.get("/v1/family-notes?status=pending&limit=20&offset=0").json()
    page2 = client.get("/v1/family-notes?status=pending&limit=20&offset=20").json()

    assert page1["total"] == 21 and page1["has_more"] is True and len(page1["notes"]) == 20
    assert page2["total"] == 21 and page2["has_more"] is False and len(page2["notes"]) == 1
    assert [n["note_id"] for n in page1["notes"] + page2["notes"]] == expected_order

    live_ids = [n["note_id"] for n in storage.list_live_family_notes(limit=3)]
    assert [n["note_id"] for n in page1["notes"][:3]] == live_ids
    assert [n["deliver_on_greeting"] for n in page1["notes"]] == [True] + [False] * 19


def test_family_notes_status_filter_expired_delivered_and_resend(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    t0 = datetime(2026, 12, 23, 0, 0, tzinfo=timezone.utc)
    t_past = datetime(2026, 12, 23, 1, 0, tzinfo=timezone.utc)
    t_now = datetime(2026, 12, 23, 2, 0, tzinfo=timezone.utc)

    n_pending = storage.create_family_note("대기 중", db_path=db, now=t0)
    n_delivered = storage.create_family_note("완료됨", db_path=db, now=t0)
    storage.mark_family_notes_delivered([n_delivered["note_id"]], db_path=db)
    n_expired = storage.create_family_note(
        "만료됨", expires_at=t_past.isoformat(), db_path=db, now=t0
    )

    pending_items, pending_total = storage.query_family_notes(status="pending", db_path=db, now=t_now)
    delivered_items, delivered_total = storage.query_family_notes(status="delivered", db_path=db, now=t_now)
    expired_items, expired_total = storage.query_family_notes(status="expired", db_path=db, now=t_now)
    all_items, all_total = storage.query_family_notes(status="all", db_path=db, now=t_now)

    assert pending_total == 1 and [n["note_id"] for n in pending_items] == [n_pending["note_id"]]
    assert delivered_total == 1 and [n["note_id"] for n in delivered_items] == [n_delivered["note_id"]]
    assert expired_total == 1 and [n["note_id"] for n in expired_items] == [n_expired["note_id"]]
    assert all_total == 3 and all_items[0]["note_id"] == n_pending["note_id"]

    # 구버전 include_delivered 호환 확인
    legacy_pending, _ = storage.query_family_notes(include_delivered=False, db_path=db, now=t_now)
    assert [n["note_id"] for n in legacy_pending] == [n_pending["note_id"]]

    # 잘못된 status/limit/offset 거절
    client = TestClient(main.app)
    assert client.get("/v1/family-notes?status=unknown").status_code == 422
    assert client.get("/v1/family-notes?limit=0").status_code == 422
    assert client.get("/v1/family-notes?offset=-1").status_code == 422


def test_reorder_family_notes_moves_21st_note_validates_atomically_and_detects_conflicts(
    tmp_path, monkeypatch
):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)

    ids = [
        client.post("/v1/family-notes", json={"author": "가족", "content": f"메모 {i}"}).json()["note_id"]
        for i in range(21)
    ]
    list_res = client.get("/v1/family-notes?status=pending&limit=25").json()
    version = list_res["queue_version"]
    assert [n["note_id"] for n in list_res["notes"]] == ids

    # 21번째를 맨 위로 이동 (첫인사 지정은 자동 생성되지 않음)
    moved_order = [ids[-1], *ids[:-1]]
    ok = client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": moved_order, "greeting_note_id": None, "version": version},
    )
    assert ok.status_code == 200
    assert [n["note_id"] for n in ok.json()["notes"]] == moved_order
    assert all(not n["deliver_on_greeting"] for n in ok.json()["notes"])
    assert [n["note_id"] for n in storage.list_live_family_notes(limit=3)] == moved_order[:3]

    new_version = ok.json()["queue_version"]
    assert new_version != version

    # 이전 버전으로 재요청 -> 409 Conflict
    stale = client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": ids, "greeting_note_id": None, "version": version},
    )
    assert stale.status_code == 409

    # 누락/중복/외부 ID/첫 행 불일치 greeting_note_id -> 422
    assert client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": moved_order[:-1], "greeting_note_id": None, "version": new_version},
    ).status_code == 422
    assert client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": [moved_order[0], *moved_order[:-1]], "greeting_note_id": None, "version": new_version},
    ).status_code == 422
    assert client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": moved_order, "greeting_note_id": moved_order[1], "version": new_version},
    ).status_code == 422

    # 첫 행 첫인사 지정 -> 다시 내릴 때 greeting_note_id=None 으로 해제
    set_greeting = client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": moved_order, "greeting_note_id": moved_order[0], "version": new_version},
    )
    assert set_greeting.status_code == 200
    assert set_greeting.json()["notes"][0]["deliver_on_greeting"] is True

    demoted = [moved_order[1], moved_order[0], *moved_order[2:]]
    cleared = client.put(
        "/v1/family-notes/order",
        json={"ordered_ids": demoted, "greeting_note_id": None, "version": set_greeting.json()["queue_version"]},
    )
    assert cleared.status_code == 200
    assert [n["note_id"] for n in cleared.json()["notes"][:2]] == [moved_order[1], moved_order[0]]
    assert all(not n["deliver_on_greeting"] for n in cleared.json()["notes"])


def test_reorder_family_notes_conflicts_when_note_expires_during_edit(tmp_path):
    db = tmp_path / "test.db"
    t0 = datetime(2026, 12, 23, 0, 0, tzinfo=timezone.utc)
    t_exp = datetime(2026, 12, 23, 1, 0, tzinfo=timezone.utc)
    n1 = storage.create_family_note("곧 만료", expires_at=t_exp.isoformat(), db_path=db, now=t0)
    n2 = storage.create_family_note("유효", db_path=db, now=t0)

    old_version = storage.get_family_note_queue_version(db_path=db, now=t0)
    with pytest.raises(storage.QueueOrderConflictError):
        storage.reorder_family_notes(
            [n2["note_id"], n1["note_id"]],
            None,
            old_version,
            db_path=db,
            now=t_exp,
        )


def test_session_bookmark_toggle_and_filter_api(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    s1 = storage.create_session(db_path=db)["session_id"]
    s2 = storage.create_session(db_path=db)["session_id"]
    storage.upsert_turn(s1, 1, "병원 다녀왔어", "고생하셨어요.", db_path=db)
    storage.upsert_turn(s2, 1, "산책했어", "좋으셨겠어요.", db_path=db)
    storage.complete_session(s1, "병원 방문 이야기", db_path=db)
    storage.complete_session(s2, "산책 이야기", db_path=db)

    missing = client.patch("/v1/sessions/unknown-id", json={"is_bookmarked": True})
    assert missing.status_code == 404

    patched = client.patch(f"/v1/sessions/{s1}", json={"is_bookmarked": True})
    assert patched.status_code == 200
    assert patched.json()["is_bookmarked"] is True

    detail = client.get(f"/v1/sessions/{s1}")
    assert detail.status_code == 200
    assert detail.json()["is_bookmarked"] is True

    only = client.get("/v1/sessions?bookmarked_only=true")
    assert only.status_code == 200
    assert only.json()["total"] == 1
    assert [s["session_id"] for s in only.json()["sessions"]] == [s1]
    assert only.json()["sessions"][0]["is_bookmarked"] is True

    unpatched = client.patch(f"/v1/sessions/{s1}", json={"is_bookmarked": False})
    assert unpatched.status_code == 200
    assert unpatched.json()["is_bookmarked"] is False
    assert client.get("/v1/sessions?bookmarked_only=true").json()["total"] == 0


def test_memory_fact_bookmark_toggle_filter_and_family_note_isolation(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    s1 = storage.create_session(db_path=db)["session_id"]
    storage.upsert_memory_facts(
        s1,
        [
            {
                "category": "schedule",
                "fact_key": "내과_진료",
                "content": "내일 오전 10시 내과 진료",
                "status": "예정",
                "event_at": "2026-12-24T10:00",
                "place": "가내과",
            },
            {
                "category": "meal",
                "fact_key": "점심_식사",
                "content": "점심에 된장찌개 드심",
                "status": "완료",
            },
        ],
        db_path=db,
    )
    note_a = storage.create_family_note("첫 번째 메모", db_path=db)
    note_b = storage.create_family_note("두 번째 메모", db_path=db)

    all_facts = client.get("/v1/memory-facts").json()["facts"]
    sched = next(f for f in all_facts if f["fact_key"] == "내과_진료")
    assert sched["is_bookmarked"] is False

    patched = client.patch(f"/v1/memory-facts/{sched['fact_id']}", json={"is_bookmarked": True})
    assert patched.status_code == 200
    body = patched.json()
    assert body["is_bookmarked"] is True
    assert body["content"] == "내일 오전 10시 내과 진료"
    assert body["place"] == "가내과"
    assert body["event_at"] == "2026-12-24T10:00"

    filtered = client.get("/v1/memory-facts?bookmarked_only=true&category=schedule&q=내과")
    assert filtered.status_code == 200
    assert filtered.json()["total"] == 1
    assert filtered.json()["facts"][0]["fact_id"] == sched["fact_id"]

    meal_only = client.get("/v1/memory-facts?bookmarked_only=true&category=meal")
    assert meal_only.status_code == 200
    assert meal_only.json()["total"] == 0

    live_notes = storage.list_live_family_notes(limit=3, db_path=db)
    assert [n["note_id"] for n in live_notes] == [note_a["note_id"], note_b["note_id"]]


def test_family_notes_page_version_uses_same_read_snapshot(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "notes.db"))
    client = TestClient(main.app)
    for content in ("첫째", "둘째", "셋째"):
        assert client.post("/v1/family-notes", json={"author": "보호자", "content": content}).status_code == 201
    initial = client.get("/v1/family-notes?status=pending").json()
    original_ids = [note["note_id"] for note in initial["notes"]]
    original_compute = storage._compute_queue_version
    observed = []

    def check_snapshot(conn, now_iso):
        assert conn.in_transaction
        observed.extend(row["id"] for row in conn.execute(
            "SELECT id FROM family_notes ORDER BY sort_order, created_at, id"
        ))
        return original_compute(conn, now_iso)

    monkeypatch.setattr(storage, "_compute_queue_version", check_snapshot)
    response = client.get("/v1/family-notes?status=pending").json()
    assert observed == original_ids
    assert response["queue_version"] == initial["queue_version"]


def test_routine_logs_multi_day_history_and_toggle(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    r = storage.create_routine(
        title="아침 혈압약",
        time_of_day="아침",
        weekdays=[0, 1, 2, 3, 4, 5, 6],
        today_str="2026-12-21",
        db_path=db,
    )
    rid = r["routine_id"]

    # 12/21 보호자 체크, 12/22 음성 완료, 12/23 보호자 체크 후 해제
    storage.update_routine(rid, completed_today=True, today_str="2026-12-21", db_path=db)
    storage.mark_routines_completed([rid], "2026-12-22", db_path=db)
    storage.update_routine(rid, completed_today=True, today_str="2026-12-23", db_path=db)

    all_logs = client.get("/v1/routine-logs")
    assert all_logs.status_code == 200
    assert all_logs.json()["total"] == 3
    dates_sources = [(l["completed_date"], l["source"]) for l in all_logs.json()["logs"]]
    assert dates_sources == [
        ("2026-12-23", "caregiver"),
        ("2026-12-22", "voice"),
        ("2026-12-21", "caregiver"),
    ]

    # 12/23 체크 해제 시 12/22가 last_completed_date로 복원되어야 함
    undone = storage.update_routine(rid, completed_today=False, today_str="2026-12-23", db_path=db)
    assert undone["last_completed_date"] == "2026-12-22"

    range_logs = client.get("/v1/routine-logs?date_from=2026-12-22&date_to=2026-12-23")
    assert range_logs.status_code == 200
    assert range_logs.json()["total"] == 1
    assert range_logs.json()["logs"][0]["completed_date"] == "2026-12-22"

    bad = client.get("/v1/routine-logs?date_from=not-a-date")
    assert bad.status_code == 422

    # 루틴 삭제 시 이력도 연쇄 삭제
    storage.delete_routine(rid, db_path=db)
    assert client.get("/v1/routine-logs").json()["total"] == 0


def test_calendar_month_summary_and_day_detail_api(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    s1 = storage.create_session(db_path=db)["session_id"]
    storage.upsert_turn(s1, 1, "내일 내과 가야 해", "기억해 둘게요.", db_path=db)
    storage.complete_session(
        s1,
        "내일 내과 진료 일정 이야기",
        db_path=db,
        facts=[
            {
                "category": "schedule",
                "fact_key": "내과_진료",
                "content": "오전 10시 내과 진료",
                "status": "예정",
                "event_at": "2026-12-24T10:00",
                "place": "가내과",
            }
        ],
    )
    facts = storage.list_memory_facts(db_path=db)
    storage.update_memory_fact(facts[0]["fact_id"], is_bookmarked=True, db_path=db)
    r = storage.create_routine("아침 약", "아침", [0, 1, 2, 3, 4, 5, 6], today_str="2026-12-24", db_path=db)
    storage.update_routine(r["routine_id"], completed_today=True, today_str="2026-12-24", db_path=db)

    bad_month = client.get("/v1/calendar?month=2026-13")
    assert bad_month.status_code == 422
    bad_day = client.get("/v1/calendar/day?date=2026-99-99")
    assert bad_day.status_code == 422

    month_resp = client.get("/v1/calendar?month=2026-12")
    assert month_resp.status_code == 200
    days = {d["date"]: d for d in month_resp.json()["days"]}
    assert "2026-12-24" in days
    d24 = days["2026-12-24"]
    assert d24["fact_count"] == 1
    assert d24["routine_count"] == 1
    assert d24["has_bookmarked"] is True
    assert d24["has_bookmarked_fact"] is True
    assert d24["has_bookmarked_session"] is False

    day_resp = client.get("/v1/calendar/day?date=2026-12-24")
    assert day_resp.status_code == 200
    body = day_resp.json()
    assert len(body["facts"]) == 1
    assert body["facts"][0]["place"] == "가내과"
    assert len(body["routine_logs"]) == 1
    assert body["routine_logs"][0]["title"] == "아침 약"
    assert body["routine_logs"][0]["source"] == "caregiver"


def test_caregiver_manual_schedule_create_and_edit_time_tbd(tmp_path, monkeypatch):
    db = tmp_path / "test.db"
    monkeypatch.setenv("SSUDAM_DB_PATH", str(db))
    client = TestClient(main.app)

    bad_empty = client.post("/v1/memory-facts", json={"content": "   "})
    assert bad_empty.status_code == 422

    bad_date = client.post(
        "/v1/memory-facts",
        json={"content": "치과 예약", "event_at": "2026-99-99"},
    )
    assert bad_date.status_code == 422

    # 시간 미정(날짜만) 일정 직접 추가
    created_tbd = client.post(
        "/v1/memory-facts",
        json={
            "category": "schedule",
            "content": "정형외과 물리치료",
            "status": "예정",
            "event_at": "2026-12-26",
            "place": "나정형외과",
            "is_bookmarked": True,
        },
    )
    assert created_tbd.status_code == 201
    tbd_item = created_tbd.json()
    assert tbd_item["session_id"] is None
    assert tbd_item["event_at"] == "2026-12-26"
    assert tbd_item["place"] == "나정형외과"
    assert tbd_item["is_bookmarked"] is True

    # 캘린더 월간·일별 조회에 바로 반영되어야 함
    cal = client.get("/v1/calendar/day?date=2026-12-26")
    assert cal.status_code == 200
    assert len(cal.json()["facts"]) == 1
    assert cal.json()["facts"][0]["fact_id"] == tbd_item["fact_id"]

    # 시간 확정으로 수정 -> 다시 시간 미정으로 수정
    set_time = client.patch(
        f"/v1/memory-facts/{tbd_item['fact_id']}",
        json={"event_at": "2026-12-26T14:30"},
    )
    assert set_time.status_code == 200
    assert set_time.json()["event_at"] == "2026-12-26T14:30"

    back_tbd = client.patch(
        f"/v1/memory-facts/{tbd_item['fact_id']}",
        json={"event_at": "2026-12-26"},
    )
    assert back_tbd.status_code == 200
    assert back_tbd.json()["event_at"] == "2026-12-26"


def test_bookmark_preserves_original_fact_date(tmp_path, monkeypatch):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    client = TestClient(main.app)
    fact = client.post("/v1/memory-facts", json={
        "category": "meal", "content": "국수", "status": "완료"
    }).json()
    with storage.closing(storage._connect()) as conn, conn:
        conn.execute(
            "UPDATE memory_facts SET updated_at = ? WHERE id = ?",
            ("2026-10-16T11:00:00+00:00", fact["fact_id"]),
        )
    for bookmarked in (True, False):
        response = client.patch("/v1/memory-facts/" + fact["fact_id"], json={
            "is_bookmarked": bookmarked,
        })
        assert response.status_code == 200
        assert response.json()["updated_at"] == "2026-10-16T11:00:00+00:00"
        day = client.get("/v1/calendar/day?date=2026-10-16").json()
        assert len(day["facts"]) == 1
        assert day["facts"][0]["is_bookmarked"] is bookmarked


def test_routine_history_preserves_completion_title(tmp_path):
    db = tmp_path / "history.db"
    rid = storage.create_routine("아침 독서", "아침", db_path=db)["routine_id"]
    storage.mark_routines_completed([rid], "2026-10-15", db_path=db)
    storage.update_routine(rid, title="밤 산책", time_of_day="저녁", db_path=db)
    log = storage.list_routine_logs(date_from="2026-10-15", db_path=db)[0]
    assert log["title"] == "아침 독서"
    assert log["time_of_day"] == "아침"


def test_calendar_day_includes_all_matching_records(tmp_path):
    db = tmp_path / "calendar.db"
    storage.init_db(db)
    with storage.closing(storage._connect(db)) as conn, conn:
        conn.executemany(
            "INSERT INTO memory_facts(id, category, content, fact_key, event_at, updated_at) "
            "VALUES (?, 'schedule', '약속', ?, '2027-01-02', '2026-12-23T00:00:00Z')",
            [(str(i), str(i)) for i in range(101)],
        )
    assert len(storage.get_calendar_day_detail("2027-01-02", db)["facts"]) == 101
