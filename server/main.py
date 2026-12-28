from datetime import date, datetime
import logging
import os
import time
from threading import Lock
from typing import Literal
from weakref import WeakValueDictionary
from uuid import UUID

from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException, Request, Response
from fastapi.concurrency import run_in_threadpool
from fastapi.responses import JSONResponse
from google import genai
from google.genai import errors, types
import httpx
from httpx import RequestError
from pydantic import BaseModel

import psycopg

import family_access
import storage
from prompts import (
    CompanionReply,
    LIVE_COMPANION_SYSTEM_PROMPT,
    MEMORY_EXCLUSION_SYSTEM_PROMPT,
    MemoryExclusionResult,
    SENIOR_COMPANION_SYSTEM_PROMPT,
    SESSION_ANALYSIS_SYSTEM_PROMPT,
    SessionAnalysis,
    WEEKDAY_LABELS_KO,
    build_live_system_instruction,
)

load_dotenv()
logger = logging.getLogger("uvicorn.error")

SUMMARY_MODEL = "gemini-3.5-flash-lite"
LIVE_VOICE_NAME = "Sulafat"
LIVE_TOKEN_FAMILY_NOTE_LIMIT = 3
END_CONVERSATION_TOOL = types.Tool(
    function_declarations=[
        types.FunctionDeclaration(
            name="end_conversation",
            description=(
                "어르신이 대화를 그만두고 싶어하거나 식사·외출·휴식·방문자 등으로 "
                "대화를 마칠 의사를 분명히 밝혔을 때 호출합니다. "
                "호출과 함께 따뜻한 작별 인사를 한 문장 말해 주세요."
            ),
            behavior=types.Behavior.NON_BLOCKING,
        )
    ]
)

app = FastAPI(title="Smart Glasses Companion API")


@app.middleware("http")
async def require_family_access(request: Request, call_next):
    mode = os.getenv("SSUDAM_AUTH_MODE", "local")
    require_auth = (
        bool(os.getenv("K_SERVICE"))
        or os.getenv("SSUDAM_REQUIRE_AUTH", "").strip().lower() in ("1", "true", "yes")
        or bool(os.getenv("SSUDAM_SUPABASE_URL") or os.getenv("SSUDAM_SUPABASE_PUBLISHABLE_KEY"))
        or bool(request.headers.get("X-Forwarded-For") or request.headers.get("X-Forwarded-Proto"))
    )
    if require_auth and mode != "supabase":
        return JSONResponse({"detail": "Cloud authentication unavailable."}, status_code=503)
    if mode == "local" or request.url.path == "/health":
        return await call_next(request)
    if not request.url.path.startswith("/v1/"):
        return JSONResponse({"detail": "Not found."}, status_code=404)

    database_url = os.getenv("SSUDAM_DATABASE_URL")
    auth_url = os.getenv("SSUDAM_SUPABASE_URL", "").rstrip("/")
    publishable_key = os.getenv("SSUDAM_SUPABASE_PUBLISHABLE_KEY")
    if mode != "supabase" or not database_url or not auth_url.startswith("https://") or not publishable_key:
        return JSONResponse({"detail": "Family authentication unavailable."}, status_code=503)

    scheme, _, token = request.headers.get("Authorization", "").partition(" ")
    if scheme.lower() != "bearer" or not token or any(ch.isspace() for ch in token):
        return JSONResponse({"detail": "Access token required."}, status_code=401,
                            headers={"WWW-Authenticate": "Bearer"})
    header = request.headers.get("X-Family-ID")
    try:
        requested = UUID(header) if header is not None else None
    except ValueError:
        return JSONResponse({"detail": "Invalid family ID."}, status_code=400)
    try:
        user_id = await family_access.verify_user(token, auth_url, publishable_key)
        family_id = await run_in_threadpool(family_access.resolve_family, database_url, user_id, requested)
    except HTTPException as exc:
        headers = {"WWW-Authenticate": "Bearer"} if exc.status_code == 401 else None
        return JSONResponse({"detail": exc.detail}, status_code=exc.status_code, headers=headers)
    except psycopg.Error:
        return JSONResponse({"detail": "Family access service unavailable."}, status_code=503)

    scope = family_access.family_scope.set(family_id)
    try:
        return await call_next(request)
    finally:
        family_access.family_scope.reset(scope)


conversation_logs: list[dict] = []
WEATHER_CACHE_TTL_SECONDS = 600.0
_weather_cache: dict[tuple[str, str, str], tuple[float, dict]] = {}


def _classify_wmo_condition(code: int) -> str:
    if code == 0:
        return "SUNNY"
    if code in (1, 2, 3, 45, 48):
        return "CLOUDY"
    if code in (71, 73, 75, 77, 85, 86):
        return "SNOW"
    if (51 <= code <= 67) or (80 <= code <= 82) or (95 <= code <= 99):
        return "RAIN"
    return "CLOUDY"


def _describe_wmo_code(code: int) -> str:
    if code == 0:
        return "맑음"
    if code in (1, 2, 3):
        return "구름 많음"
    if code in (45, 48):
        return "안개"
    if 51 <= code <= 57:
        return "이슬비"
    if 61 <= code <= 67:
        return "비"
    if 71 <= code <= 77:
        return "눈"
    if 80 <= code <= 82:
        return "소나기"
    if code in (85, 86):
        return "눈보라"
    if 95 <= code <= 99:
        return "천둥번개"
    return "흐림"


def _get_weather_bundle(
    lat: float | None = None,
    lon: float | None = None,
    city: str | None = None,
) -> dict | None:
    now_mono = time.monotonic()
    if lat is not None and lon is not None and -90.0 <= lat <= 90.0 and -180.0 <= lon <= 180.0:
        lat_str = f"{lat:.2f}"
        lon_str = f"{lon:.2f}"
        city_label = (city or "").strip()[:24] or "현재 위치"
    else:
        city_label = os.getenv("SSUDAM_WEATHER_CITY", "서울").strip() or "서울"
        lat_str = os.getenv("SSUDAM_WEATHER_LAT", "37.5665").strip() or "37.5665"
        lon_str = os.getenv("SSUDAM_WEATHER_LON", "126.9780").strip() or "126.9780"

    cache_key = (lat_str, lon_str, city_label)
    cached = _weather_cache.get(cache_key)
    if cached is not None and (now_mono - cached[0]) < WEATHER_CACHE_TTL_SECONDS:
        return cached[1]
    try:
        resp = httpx.get(
            "https://api.open-meteo.com/v1/forecast",
            params={
                "latitude": lat_str,
                "longitude": lon_str,
                "current": "temperature_2m,apparent_temperature,weather_code,is_day",
                "daily": "weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max",
                "forecast_days": 3,
                "timezone": "Asia/Seoul",
            },
            timeout=2.0,
        )
        resp.raise_for_status()
        payload = resp.json()
        current = payload.get("current") or {}
        temp = float(current["temperature_2m"])
        feels = float(current.get("apparent_temperature", temp))
        code = int(current["weather_code"])
        desc = _describe_wmo_code(code)
        condition = _classify_wmo_condition(code)
        is_day_raw = current.get("is_day")
        is_day = bool(int(is_day_raw)) if is_day_raw is not None else (6 <= datetime.now().hour < 18)
        lines = [f"{city_label} 기준 현재: {desc}, 기온 {temp:.1f}°C (체감 {feels:.1f}°C)"]

        daily = payload.get("daily") or {}
        dates = daily.get("time") or []
        d_codes = daily.get("weather_code") or []
        t_mins = daily.get("temperature_2m_min") or []
        t_maxs = daily.get("temperature_2m_max") or []
        pops = daily.get("precipitation_probability_max") or []
        for idx, day_label in enumerate(("오늘", "내일", "모레")):
            if idx >= len(dates) or idx >= len(d_codes) or idx >= len(t_mins) or idx >= len(t_maxs):
                break
            date_parts = str(dates[idx]).split("-")
            mm_dd = f"{int(date_parts[1])}/{int(date_parts[2])}" if len(date_parts) == 3 else str(dates[idx])
            d_desc = _describe_wmo_code(int(d_codes[idx]))
            t_min = float(t_mins[idx])
            t_max = float(t_maxs[idx])
            pop_val = pops[idx] if idx < len(pops) and pops[idx] is not None else None
            pop_suffix = f", 강수확률 {int(pop_val)}%" if pop_val is not None else ""
            lines.append(f"{day_label}({mm_dd}): {d_desc}, 최저 {t_min:.0f}°C / 최고 {t_max:.0f}°C{pop_suffix}")

        bundle = {
            "summary": "\n".join(lines),
            "condition": condition,
            "is_day": is_day,
            "temperature": round(temp, 1),
            "description": desc,
            "city": city_label,
        }
        _weather_cache[cache_key] = (now_mono, bundle)
        return bundle
    except (httpx.HTTPError, KeyError, TypeError, ValueError) as exc:
        logger.warning("Weather lookup failed (%s)", type(exc).__name__)
        return None


def _get_current_weather_summary(
    lat: float | None = None,
    lon: float | None = None,
    city: str | None = None,
) -> str | None:
    bundle = _get_weather_bundle(lat=lat, lon=lon, city=city)
    return bundle["summary"] if bundle is not None else None


class UserMessageRequest(BaseModel):
    user_text: str


class TurnUpsertRequest(BaseModel):
    user_text: str = ""
    assistant_text: str = ""


class CompleteSessionRequest(BaseModel):
    summary: str | None = None
    delivered_note_ids: list[str] | None = None


class FamilyNoteCreateRequest(BaseModel):
    content: str
    author: str = "가족"
    is_priority: bool = False
    deliver_on_greeting: bool | None = None
    expires_at: str | None = None
    replace_greeting: bool = False
    expected_greeting_id: str | None = None


class FamilyNoteResendRequest(BaseModel):
    expires_at: str | None = None


class FamilyNoteOrderRequest(BaseModel):
    ordered_ids: list[str]
    greeting_note_id: str | None = None
    version: str


class SessionUpdateRequest(BaseModel):
    is_bookmarked: bool


class MemoryFactCreateRequest(BaseModel):
    category: Literal["meal", "medication", "schedule", "preference"] = "schedule"
    content: str
    status: Literal["완료", "예정", "미확인"] = "예정"
    event_at: str | None = None
    place: str | None = None
    is_bookmarked: bool = False


class MemoryFactUpdateRequest(BaseModel):
    content: str | None = None
    status: Literal["완료", "예정", "미확인"] | None = None
    event_at: str | None = None
    place: str | None = None
    is_bookmarked: bool | None = None


class RoutineCreateRequest(BaseModel):
    title: str
    time_of_day: Literal["아침", "점심", "저녁", "언제나"] = "언제나"
    weekdays: list[int] = [0, 1, 2, 3, 4, 5, 6]
    enabled: bool = True


class RoutineUpdateRequest(BaseModel):
    title: str | None = None
    time_of_day: Literal["아침", "점심", "저녁", "언제나"] | None = None
    weekdays: list[int] | None = None
    enabled: bool | None = None
    completed_today: bool | None = None


_ALLOWED_SCHEDULE_EVIDENCE_KINDS = {"statement", "confirmation", "correction"}


def _is_valid_schedule_evidence(fact, turns_by_no: dict[int, str]) -> bool:
    turn_no = fact.evidence_turn
    if not isinstance(turn_no, int) or turn_no <= 0:
        return False
    turn_user_text = turns_by_no.get(turn_no, "")
    if not turn_user_text:
        return False
    return fact.evidence_kind in _ALLOWED_SCHEDULE_EVIDENCE_KINDS


def _is_duplicate_active_routine_schedule(
    fact, active_routines_by_id: dict[str, dict]
) -> bool:
    if fact.category != "schedule" or fact.routine_relation != "routine_mention":
        return False
    routine_id = (fact.related_routine_id or "").strip()
    routine = active_routines_by_id.get(routine_id)
    if routine is None:
        return False
    if (fact.place or "").strip():
        return False
    raw_event = (fact.event_at or "").strip()
    if len(raw_event) >= 10:
        try:
            event_weekday = date.fromisoformat(raw_event[:10]).weekday()
            if event_weekday not in routine.get("weekdays", []):
                return False
        except ValueError:
            pass
    return True


def _is_duplicate_family_note_schedule(
    fact, note_alias_to_id: dict[str, str]
) -> bool:
    if fact.category != "schedule" or fact.note_relation != "note_acknowledgement":
        return False
    raw_note_id = (fact.related_note_id or "").strip()
    if not raw_note_id:
        return False
    return (
        raw_note_id in note_alias_to_id
        or raw_note_id in note_alias_to_id.values()
    )


def _fallback_summary(turns: list[dict]) -> str:
    for turn in reversed(turns):
        if turn.get("turn_no", 0) <= 0:
            continue
        user_text = (turn.get("user_text") or "").strip()
        if user_text:
            return user_text[:120]
    return ""


def _analyze_turns(
    turns: list[dict],
    existing_keys: list[str] | None = None,
    pending_routines: list[dict] | None = None,
    active_routines: list[dict] | None = None,
    injected_notes: list[dict] | None = None,
) -> tuple[str, list[dict], list[str], list[str] | None, bool]:
    if not turns:
        return "", [], [], None, False
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        return _fallback_summary(turns), [], [], None, False

    now = datetime.now()
    context_lines = [f"기준 날짜: {now.strftime('%Y-%m-%d')} ({WEEKDAY_LABELS_KO[now.weekday()]}요일)"]
    if existing_keys:
        context_lines.append(
            f"기존 fact_key 목록(같은 주제면 그대로 재사용): {', '.join(existing_keys)}"
        )
    if pending_routines:
        context_lines.append("오늘 미완료 루틴 목록(대화에서 완료 확인 시 id만 completed_routine_ids에 포함):")
        context_lines.extend(
            f"- {r['routine_id']}: {r['title']} ({r['time_of_day']})"
            for r in pending_routines
        )
    if active_routines:
        context_lines.append(
            "등록된 활성 루틴 전체 목록(일반 일정 중복 추출 방지 참고용, 완료 후보와 별개):"
        )
        for r in active_routines:
            days = ",".join(WEEKDAY_LABELS_KO[d] for d in r.get("weekdays", []) if 0 <= d <= 6)
            done_label = "오늘 완료" if r.get("completed_today") else "오늘 미완료"
            context_lines.append(
                f"- {r['routine_id']}: {r['title']} (요일={days}, 시간대={r['time_of_day']}, {done_label})"
            )
    note_alias_to_id: dict[str, str] = {}
    if injected_notes:
        context_lines.append(
            "이번 대화에 주입된 미전달 가족 메모 목록(첫인사 포함 말벗이 실제로 전한 항목의 ID만 delivered_note_ids에 포함):"
        )
        for idx, note in enumerate(injected_notes, start=1):
            alias = f"N{idx}"
            note_alias_to_id[alias] = note["note_id"]
            context_lines.append(f"- {alias}: ({note['author']}) {note['content']}")
    dialogue_text = "\n".join(
        context_lines
        + [
            (
                f"첫인사 - 말벗: {t.get('assistant_text', '')}"
                if t["turn_no"] == 0
                else f"{t['turn_no']}턴 - 어르신: {t.get('user_text', '')} / 말벗: {t.get('assistant_text', '')}"
            )
            for t in turns
        ]
    )
    for attempt in range(2):
        try:
            with genai.Client(api_key=api_key) as client:
                result = client.models.generate_content(
                    model=SUMMARY_MODEL,
                    contents=dialogue_text,
                    config=types.GenerateContentConfig(
                        system_instruction=SESSION_ANALYSIS_SYSTEM_PROMPT,
                        response_mime_type="application/json",
                        response_schema=SessionAnalysis,
                        temperature=0.2,
                    ),
                )
            parsed = SessionAnalysis.model_validate_json(result.text or "")
            summary = parsed.summary.strip() or _fallback_summary(turns)
            turns_by_no = {
                t["turn_no"]: (t.get("user_text") or "").strip()
                for t in turns
                if isinstance(t.get("turn_no"), int)
            }
            active_routines_by_id = {
                r["routine_id"]: r for r in (active_routines or [])
            }
            facts = []
            has_rejected_schedule = False
            for fact in parsed.facts:
                if _is_duplicate_active_routine_schedule(fact, active_routines_by_id):
                    continue
                if _is_duplicate_family_note_schedule(fact, note_alias_to_id):
                    continue
                if fact.category == "schedule" and not _is_valid_schedule_evidence(
                    fact, turns_by_no
                ):
                    has_rejected_schedule = True
                    continue
                fact_dict = fact.model_dump(
                    exclude={
                        "user_evidence",
                        "evidence_turn",
                        "related_routine_id",
                        "routine_relation",
                        "related_note_id",
                        "note_relation",
                    }
                )
                facts.append(fact_dict)
            resolved_delivered_note_ids = [
                note_alias_to_id.get(raw_id.strip(), raw_id.strip())
                for raw_id in parsed.delivered_note_ids
                if isinstance(raw_id, str) and raw_id.strip()
            ]
            return (
                summary,
                facts,
                parsed.completed_routine_ids,
                resolved_delivered_note_ids,
                has_rejected_schedule,
            )
        except (errors.APIError, RequestError, ValueError) as exc:
            code = getattr(exc, "code", None)
            logger.warning(
                "Session analysis attempt %d failed (%s, code=%s)",
                attempt + 1,
                type(exc).__name__,
                code,
            )
            if attempt == 0:
                time.sleep(0.5)
    return _fallback_summary(turns), [], [], None, False


def _find_related_session_ids_to_exclude(
    deleted_fact: dict,
    candidate_sessions: list[dict],
) -> list[str]:
    if not candidate_sessions:
        return []
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        return []
    fact_meta = ", ".join(
        part
        for part in (
            deleted_fact.get("category"),
            deleted_fact.get("fact_key"),
            deleted_fact.get("event_at"),
            deleted_fact.get("place"),
        )
        if part
    )
    lines = [
        f"삭제된 기억: {deleted_fact.get('content', '')} ({fact_meta})",
        "최근 대화 요약 목록:",
    ]
    lines.extend(
        f"- {item['session_id']}: {item['summary']}" for item in candidate_sessions
    )
    try:
        with genai.Client(api_key=api_key) as client:
            result = client.models.generate_content(
                model=SUMMARY_MODEL,
                contents="\n".join(lines),
                config=types.GenerateContentConfig(
                    system_instruction=MEMORY_EXCLUSION_SYSTEM_PROMPT,
                    response_mime_type="application/json",
                    response_schema=MemoryExclusionResult,
                    temperature=0.0,
                ),
            )
        parsed = MemoryExclusionResult.model_validate_json(result.text or "")
        return parsed.excluded_session_ids
    except (errors.APIError, RequestError, ValueError) as exc:
        logger.warning("Related session exclusion lookup failed (%s)", type(exc).__name__)
        return []


@app.get("/health")
def health_check():
    return {"status": "ok", "time": datetime.now().isoformat()}


@app.post("/v1/sessions", status_code=201)
def create_session():
    return storage.create_session()


@app.put("/v1/sessions/{session_id}/turns/{turn_no}")
def upsert_session_turn(session_id: str, turn_no: int, request: TurnUpsertRequest):
    if turn_no < 0:
        raise HTTPException(status_code=422, detail="turn_no must be >= 0.")
    turn = storage.upsert_turn(
        session_id=session_id,
        turn_no=turn_no,
        user_text=request.user_text,
        assistant_text=request.assistant_text,
    )
    if turn is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    return turn


@app.get("/v1/sessions")
def list_sessions(
    limit: int = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
):
    if limit < 1 or limit > 100 or offset < 0:
        raise HTTPException(status_code=422, detail="Invalid limit or offset.")
    try:
        items, total = storage.query_sessions(
            limit=limit,
            offset=offset,
            date_from=date_from,
            date_to=date_to,
            q=q,
            bookmarked_only=bookmarked_only,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    return {
        "sessions": items,
        "total": total,
        "has_more": (offset + len(items)) < total,
    }


@app.get("/v1/sessions/{session_id}")
def get_session(session_id: str):
    session = storage.get_session(session_id)
    if session is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    return session


@app.patch("/v1/sessions/{session_id}")
def update_session(session_id: str, request: SessionUpdateRequest):
    updated = storage.set_session_bookmarked(session_id, request.is_bookmarked)
    if updated is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    return updated


# Coalesce retries per session without holding a SQLite write lock during AI calls.
_completion_locks = WeakValueDictionary()
_completion_guard = Lock()


@app.post("/v1/sessions/{session_id}/complete")
def complete_session(session_id: str, request: CompleteSessionRequest | None = None):
    with _completion_guard:
        lock = _completion_locks.setdefault(session_id, Lock())
    with lock:
        return _complete_session_once(session_id, request)


def _complete_session_once(session_id: str, request: CompleteSessionRequest | None):
    session = storage.get_session(session_id, for_completion=True)
    if session is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    turn_no = max((t["turn_no"] for t in session["turns"]), default=0)
    late_first_turn = session["completed_turn_no"] == 0 and turn_no > 0
    if session["ended_at"] is not None and not late_first_turn:
        # The arrays describe writes performed by this request only.
        return {
            "session_id": session_id, "ended_at": session["ended_at"],
            "summary": session["summary"], "facts": [], "completed_routine_ids": [],
        }
    now = datetime.now()
    if request and request.summary is not None:
        summary = request.summary.strip()
        extracted_facts: list[dict] = []
        completed_routine_ids: list[str] = []
        pending_routine_ids: set[str] = set()
        injected_notes: list[dict] = []
        verified_delivered_note_ids: list[str] | None = None
        has_rejected_schedule = False
    else:
        existing_keys = [fact["fact_key"] for fact in storage.list_memory_facts(limit=20)]
        pending_routines = storage.list_today_pending_routines(now.date())
        pending_routine_ids = {r["routine_id"] for r in pending_routines}
        active_routines = storage.list_routines(
            today_str=now.strftime("%Y-%m-%d"), enabled_only=True
        )
        injected_notes = (
            storage.list_pending_family_notes_by_ids(request.delivered_note_ids)
            if request is not None and request.delivered_note_ids is not None
            else []
        )
        (
            summary,
            extracted_facts,
            completed_routine_ids,
            verified_delivered_note_ids,
            has_rejected_schedule,
        ) = _analyze_turns(
            session["turns"],
            existing_keys=existing_keys,
            pending_routines=pending_routines,
            active_routines=active_routines,
            injected_notes=injected_notes,
        )
    valid_completed_routine_ids = [
        rid
        for rid in dict.fromkeys(
            rid.strip()
            for rid in completed_routine_ids
            if isinstance(rid, str) and rid.strip()
        )
        if rid in pending_routine_ids
    ]
    valid_delivered_note_ids = []
    # A nonempty transcript shows participation, not acknowledgement after the note.
    has_user_participation = any(
        t["turn_no"] >= 1 and (t.get("user_text") or "").strip()
        for t in session["turns"]
    )
    if (
        has_user_participation
        and request is not None
        and request.summary is None
        and request.delivered_note_ids
        and verified_delivered_note_ids is not None
    ):
        injected_id_set = {n["note_id"] for n in injected_notes}
        valid_delivered_note_ids = [
            nid
            for nid in dict.fromkeys(
                nid.strip()
                for nid in verified_delivered_note_ids
                if isinstance(nid, str) and nid.strip()
            )
            if nid in injected_id_set
        ]
    result = storage.complete_session(
        session_id, summary, turn_no=turn_no, exclude_memory=has_rejected_schedule,
        facts=extracted_facts, routine_ids=valid_completed_routine_ids,
        routine_date=now.date().isoformat(), note_ids=valid_delivered_note_ids,
    )
    if result is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    return result


@app.delete("/v1/sessions/{session_id}")
def delete_session(session_id: str):
    if not storage.delete_session(session_id):
        raise HTTPException(status_code=404, detail="Session not found.")
    return {"deleted": True}


@app.post("/v1/family-notes", status_code=201)
def create_family_note(request: FamilyNoteCreateRequest):
    content = request.content.strip()
    if not content:
        raise HTTPException(status_code=422, detail="content must not be empty.")
    author = request.author.strip() or "가족"
    try:
        return storage.create_family_note(
            content=content,
            author=author,
            is_priority=request.is_priority,
            deliver_on_greeting=request.deliver_on_greeting,
            expires_at=request.expires_at,
            replace_greeting=request.replace_greeting,
            expected_greeting_id=request.expected_greeting_id,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    except storage.GreetingNoteConflictError as exc:
        raise HTTPException(
            status_code=409,
            detail={"current_note_id": exc.current_note_id, "content": exc.content},
        ) from None


@app.get("/v1/family-notes")
def list_family_notes(
    include_delivered: bool = False,
    status: str | None = None,
    limit: int = 20,
    offset: int = 0,
):
    if limit < 1 or limit > 100 or offset < 0:
        raise HTTPException(status_code=422, detail="Invalid limit or offset.")
    try:
        items, total, version = storage.query_family_notes_with_version(
            include_delivered=include_delivered,
            status=status,
            limit=limit,
            offset=offset,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    return {
        "notes": items,
        "total": total,
        "has_more": (offset + len(items)) < total,
        "queue_version": version,
    }


@app.put("/v1/family-notes/order")
def reorder_family_notes(request: FamilyNoteOrderRequest):
    try:
        return storage.reorder_family_notes(
            ordered_ids=request.ordered_ids,
            greeting_note_id=request.greeting_note_id,
            version=request.version,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    except storage.QueueOrderConflictError as exc:
        raise HTTPException(status_code=409, detail=str(exc)) from None


@app.delete("/v1/family-notes/{note_id}")
def delete_family_note(note_id: str):
    if not storage.delete_family_note(note_id):
        raise HTTPException(status_code=404, detail="Family note not found.")
    return {"deleted": True}


@app.post("/v1/family-notes/{note_id}/resend")
def resend_family_note(note_id: str, request: FamilyNoteResendRequest | None = None):
    next_expires: str | None | object = (
        request.expires_at
        if request is not None and "expires_at" in request.model_fields_set
        else storage._UNSET
    )
    try:
        note = storage.reset_family_note_delivery(note_id, expires_at=next_expires)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    if note is None:
        raise HTTPException(status_code=404, detail="Family note not found.")
    return note


@app.get("/v1/memory-facts")
def list_memory_facts(
    category: str | None = None,
    limit: int = 20,
    offset: int = 0,
    date_from: str | None = None,
    date_to: str | None = None,
    q: str | None = None,
    bookmarked_only: bool = False,
):
    if limit < 1 or limit > 100 or offset < 0:
        raise HTTPException(status_code=422, detail="Invalid limit or offset.")
    try:
        items, total = storage.query_memory_facts(
            category=category,
            limit=limit,
            offset=offset,
            date_from=date_from,
            date_to=date_to,
            q=q,
            bookmarked_only=bookmarked_only,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    return {
        "facts": items,
        "total": total,
        "has_more": (offset + len(items)) < total,
    }


@app.post("/v1/memory-facts", status_code=201)
def create_memory_fact(request: MemoryFactCreateRequest):
    cleaned_content = request.content.strip()
    if not cleaned_content:
        raise HTTPException(status_code=422, detail="content must not be empty.")
    try:
        return storage.create_memory_fact(
            category=request.category,
            content=cleaned_content,
            status=request.status,
            event_at=request.event_at,
            place=request.place,
            is_bookmarked=request.is_bookmarked,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None


@app.patch("/v1/memory-facts/{fact_id}")
def update_memory_fact(fact_id: str, request: MemoryFactUpdateRequest):
    cleaned_content: str | None = None
    if request.content is not None:
        cleaned_content = request.content.strip()
        if not cleaned_content:
            raise HTTPException(status_code=422, detail="content must not be empty.")
    next_event_at: str | None | object = storage._UNSET
    if "event_at" in request.model_fields_set:
        try:
            next_event_at = storage.normalize_event_at(request.event_at)
        except ValueError:
            raise HTTPException(
                status_code=422,
                detail="event_at must be YYYY-MM-DD or YYYY-MM-DDTHH:MM.",
            ) from None
    next_place: str | None | object = storage._UNSET
    if "place" in request.model_fields_set:
        next_place = storage._normalize_optional_text(request.place)
    next_bookmarked: bool | object = storage._UNSET
    if "is_bookmarked" in request.model_fields_set and request.is_bookmarked is not None:
        next_bookmarked = request.is_bookmarked
    fact = storage.update_memory_fact(
        fact_id,
        content=cleaned_content,
        status=request.status,
        event_at=next_event_at,
        place=next_place,
        is_bookmarked=next_bookmarked,
    )
    if fact is None:
        raise HTTPException(status_code=404, detail="Memory fact not found.")
    return fact


@app.delete("/v1/memory-facts/{fact_id}")
def delete_memory_fact(fact_id: str):
    deleted_fact = storage.get_memory_fact(fact_id)
    if deleted_fact is None or not storage.delete_memory_fact(fact_id):
        raise HTTPException(status_code=404, detail="Memory fact not found.")
    candidates = storage.list_active_memory_sessions(limit=10)
    if candidates:
        candidate_ids = {s["session_id"] for s in candidates}
        related_ids = _find_related_session_ids_to_exclude(deleted_fact, candidates)
        valid_related_ids = [
            sid
            for sid in dict.fromkeys(
                sid.strip() for sid in related_ids if isinstance(sid, str) and sid.strip()
            )
            if sid in candidate_ids
        ]
        if valid_related_ids:
            storage.exclude_sessions_from_memory(valid_related_ids)
    return {"deleted": True}


@app.get("/v1/routines")
def list_routines():
    return {"routines": storage.list_routines()}


@app.get("/v1/routine-logs")
def list_routine_logs(
    date_from: str | None = None,
    date_to: str | None = None,
    routine_id: str | None = None,
):
    try:
        logs = storage.list_routine_logs(
            date_from=date_from,
            date_to=date_to,
            routine_id=routine_id,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    return {"logs": logs, "total": len(logs)}


@app.get("/v1/calendar")
def get_calendar_month(month: str):
    try:
        return storage.get_calendar_month_summary(month)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None


@app.get("/v1/calendar/day")
def get_calendar_day(date: str):
    try:
        return storage.get_calendar_day_detail(date)
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None


@app.post("/v1/routines", status_code=201)
def create_routine(request: RoutineCreateRequest):
    title = request.title.strip()
    if not title:
        raise HTTPException(status_code=422, detail="title must not be empty.")
    try:
        return storage.create_routine(
            title=title,
            time_of_day=request.time_of_day,
            weekdays=request.weekdays,
            enabled=request.enabled,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None


@app.patch("/v1/routines/{routine_id}")
def update_routine(routine_id: str, request: RoutineUpdateRequest):
    next_title: str | object = storage._UNSET
    if "title" in request.model_fields_set:
        if request.title is None or not request.title.strip():
            raise HTTPException(status_code=422, detail="title must not be empty.")
        next_title = request.title.strip()
    next_slot: str | object = storage._UNSET
    if "time_of_day" in request.model_fields_set:
        if request.time_of_day is None:
            raise HTTPException(status_code=422, detail="time_of_day must not be null.")
        next_slot = request.time_of_day
    next_weekdays: list[int] | object = storage._UNSET
    if "weekdays" in request.model_fields_set:
        if request.weekdays is None:
            raise HTTPException(status_code=422, detail="weekdays must not be empty.")
        try:
            next_weekdays = storage.normalize_weekdays(request.weekdays)
        except ValueError as exc:
            raise HTTPException(status_code=422, detail=str(exc)) from None
    next_enabled: bool | object = storage._UNSET
    if "enabled" in request.model_fields_set:
        if request.enabled is None:
            raise HTTPException(status_code=422, detail="enabled must not be null.")
        next_enabled = request.enabled
    next_completed: bool | object = storage._UNSET
    if "completed_today" in request.model_fields_set:
        if request.completed_today is None:
            raise HTTPException(status_code=422, detail="completed_today must not be null.")
        next_completed = request.completed_today
    try:
        routine = storage.update_routine(
            routine_id,
            title=next_title,
            time_of_day=next_slot,
            weekdays=next_weekdays,
            enabled=next_enabled,
            completed_today=next_completed,
        )
    except ValueError as exc:
        raise HTTPException(status_code=422, detail=str(exc)) from None
    if routine is None:
        raise HTTPException(status_code=404, detail="Routine not found.")
    return routine


@app.delete("/v1/routines/{routine_id}")
def delete_routine(routine_id: str):
    if not storage.delete_routine(routine_id):
        raise HTTPException(status_code=404, detail="Routine not found.")
    return {"deleted": True}


@app.get("/v1/weather")
def get_window_weather(
    lat: float | None = None,
    lon: float | None = None,
    city: str | None = None,
):
    bundle = _get_weather_bundle(lat=lat, lon=lon, city=city)
    if bundle is None:
        return {
            "available": False,
            "condition": "SUNNY",
            "is_day": 6 <= datetime.now().hour < 18,
            "temperature": None,
            "description": "",
            "city": "",
        }
    return {
        "available": True,
        "condition": bundle["condition"],
        "is_day": bundle["is_day"],
        "temperature": bundle["temperature"],
        "description": bundle["description"],
        "city": bundle["city"],
    }


@app.post("/v1/live-tokens")
def create_live_token(
    response: Response,
    manual_activity: bool = False,
    lat: float | None = None,
    lon: float | None = None,
    city: str | None = None,
):
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        raise HTTPException(status_code=503, detail="GEMINI_API_KEY is not configured.")

    now = datetime.now()
    pending_notes = storage.list_live_family_notes(
        limit=LIVE_TOKEN_FAMILY_NOTE_LIMIT,
    )
    memory_facts = [
        fact
        for fact in storage.list_memory_facts(limit=10, now=now)
        if not (fact.get("category") in ("meal", "medication") and fact.get("status") == "완료")
    ]
    due_routines = storage.list_due_routines(now)
    upcoming_routines = storage.list_upcoming_today_routines(now)
    tomorrow_routines = storage.list_tomorrow_routines(now)
    last_interaction_at = storage.get_last_completed_user_session_ended_at()
    system_instruction = build_live_system_instruction(
        storage.get_recent_session_memories(limit=5),
        family_notes=pending_notes,
        memory_facts=memory_facts,
        current_time=now,
        current_weather=_get_current_weather_summary(lat=lat, lon=lon, city=city),
        due_routines=due_routines,
        upcoming_routines=upcoming_routines,
        tomorrow_routines=tomorrow_routines,
        last_interaction_at=last_interaction_at,
    )

    try:
        with genai.Client(api_key=api_key, http_options={"api_version": "v1beta"}) as client:
            token = client.auth_tokens.create(
                config=types.CreateAuthTokenConfig(
                    uses=1,
                    live_connect_constraints=types.LiveConnectConstraints(
                        model="gemini-3.8-live",
                        config=types.LiveConnectConfig(
                            response_modalities=["AUDIO"],
                            speech_config=types.SpeechConfig(
                                language_code="ko-KR",
                                voice_config=types.VoiceConfig(
                                    prebuilt_voice_config=types.PrebuiltVoiceConfig(
                                        voice_name=LIVE_VOICE_NAME,
                                    )
                                ),
                            ),
                            system_instruction=system_instruction,
                            tools=[END_CONVERSATION_TOOL],
                            input_audio_transcription=types.AudioTranscriptionConfig(
                                language_codes=["ko-KR"],
                            ),
                            output_audio_transcription=types.AudioTranscriptionConfig(),
                            realtime_input_config=(
                                types.RealtimeInputConfig(
                                    automatic_activity_detection=types.AutomaticActivityDetection(disabled=True),
                                )
                                if manual_activity
                                else None
                            ),
                        ),
                    ),
                )
            )
    except errors.APIError as exc:
        if exc.code == 429:
            raise HTTPException(status_code=429, detail="Gemini API quota exceeded.") from None
        raise HTTPException(status_code=502, detail="Gemini Live token issuance failed.") from None
    except RequestError:
        raise HTTPException(status_code=502, detail="Could not reach Gemini API.") from None

    if not token.name:
        raise HTTPException(status_code=502, detail="Gemini returned an empty token.")

    response.headers["Cache-Control"] = "no-store"
    return {
        "token": token.name,
        "injected_note_ids": [note["note_id"] for note in pending_notes],
    }


@app.post("/chat", response_model=CompanionReply)
def chat_with_senior(request: UserMessageRequest):
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        raise HTTPException(
            status_code=500,
            detail="GEMINI_API_KEY is not configured.",
        )

    client = genai.Client(api_key=api_key)

    response = client.models.generate_content(
        model="gemini-2.5-flash",
        contents=request.user_text,
        config=types.GenerateContentConfig(
            system_instruction=SENIOR_COMPANION_SYSTEM_PROMPT,
            response_mime_type="application/json",
            response_schema=CompanionReply,
            temperature=0.4,
        ),
    )

    result = CompanionReply.model_validate_json(response.text)

    conversation_logs.append(
        {
            "timestamp": datetime.now().strftime("%Y-%m-%d %H:%M:%S"),
            "senior_said": request.user_text,
            **result.model_dump(),
        }
    )
    return result


@app.get("/logs")
def get_caregiver_logs():
    return {"count": len(conversation_logs), "logs": conversation_logs}
