from datetime import datetime
import os

from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException, Response
from google import genai
from google.genai import errors, types
from httpx import RequestError
from pydantic import BaseModel

import storage
from prompts import (
    CompanionReply,
    LIVE_COMPANION_SYSTEM_PROMPT,
    SENIOR_COMPANION_SYSTEM_PROMPT,
    SESSION_SUMMARY_SYSTEM_PROMPT,
    build_live_system_instruction,
)

load_dotenv()

SUMMARY_MODEL = "gemini-3.5-flash-lite"
LIVE_VOICE_NAME = "Sulafat"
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

conversation_logs: list[dict] = []


class UserMessageRequest(BaseModel):
    user_text: str


class TurnUpsertRequest(BaseModel):
    user_text: str = ""
    assistant_text: str = ""


class CompleteSessionRequest(BaseModel):
    summary: str | None = None


class FamilyNoteCreateRequest(BaseModel):
    content: str
    author: str = "가족"


def _fallback_summary(turns: list[dict]) -> str:
    for turn in reversed(turns):
        user_text = (turn.get("user_text") or "").strip()
        assistant_text = (turn.get("assistant_text") or "").strip()
        candidate = user_text or assistant_text
        if candidate:
            return candidate[:120]
    return ""


def _summarize_turns(turns: list[dict]) -> str:
    if not turns:
        return ""
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        return _fallback_summary(turns)

    dialogue_text = "\n".join(
        f"{t['turn_no']}턴 - 어르신: {t.get('user_text', '')} / 말벗: {t.get('assistant_text', '')}"
        for t in turns
    )
    try:
        with genai.Client(api_key=api_key) as client:
            result = client.models.generate_content(
                model=SUMMARY_MODEL,
                contents=dialogue_text,
                config=types.GenerateContentConfig(
                    system_instruction=SESSION_SUMMARY_SYSTEM_PROMPT,
                    temperature=0.2,
                ),
            )
        summary = (result.text or "").strip()
        return summary or _fallback_summary(turns)
    except (errors.APIError, RequestError):
        return _fallback_summary(turns)


@app.get("/health")
def health_check():
    return {"status": "ok", "time": datetime.now().isoformat()}


@app.post("/v1/sessions", status_code=201)
def create_session():
    return storage.create_session()


@app.put("/v1/sessions/{session_id}/turns/{turn_no}")
def upsert_session_turn(session_id: str, turn_no: int, request: TurnUpsertRequest):
    if turn_no < 1:
        raise HTTPException(status_code=422, detail="turn_no must be >= 1.")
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
def list_sessions():
    return {"sessions": storage.list_sessions()}


@app.get("/v1/sessions/{session_id}")
def get_session(session_id: str):
    session = storage.get_session(session_id)
    if session is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    return session


@app.post("/v1/sessions/{session_id}/complete")
def complete_session(session_id: str, request: CompleteSessionRequest | None = None):
    session = storage.get_session(session_id)
    if session is None:
        raise HTTPException(status_code=404, detail="Session not found.")
    if request and request.summary is not None:
        summary = request.summary.strip()
    else:
        summary = _summarize_turns(session["turns"])
    result = storage.complete_session(session_id, summary)
    if session["turns"]:
        storage.mark_family_notes_delivered_before(session["started_at"])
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
    return storage.create_family_note(content=content, author=author)


@app.get("/v1/family-notes")
def list_family_notes(include_delivered: bool = False):
    return {"notes": storage.list_family_notes(include_delivered=include_delivered)}


@app.delete("/v1/family-notes/{note_id}")
def delete_family_note(note_id: str):
    if not storage.delete_family_note(note_id):
        raise HTTPException(status_code=404, detail="Family note not found.")
    return {"deleted": True}


@app.post("/v1/live-tokens")
def create_live_token(response: Response, manual_activity: bool = False):
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        raise HTTPException(status_code=503, detail="GEMINI_API_KEY is not configured.")

    pending_notes = storage.list_family_notes(include_delivered=False, limit=3)
    system_instruction = build_live_system_instruction(
        storage.get_recent_summaries(limit=3),
        family_notes=pending_notes,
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
    return {"token": token.name}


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
