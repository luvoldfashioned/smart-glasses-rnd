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
)

load_dotenv()

app = FastAPI(title="Smart Glasses Companion API")

conversation_logs: list[dict] = []


class UserMessageRequest(BaseModel):
    user_text: str


class TurnUpsertRequest(BaseModel):
    user_text: str = ""
    assistant_text: str = ""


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


@app.post("/v1/live-tokens")
def create_live_token(response: Response):
    api_key = os.getenv("GEMINI_API_KEY")
    if not api_key or api_key == "your_api_key_here":
        raise HTTPException(status_code=503, detail="GEMINI_API_KEY is not configured.")

    try:
        with genai.Client(api_key=api_key, http_options={"api_version": "v1beta"}) as client:
            token = client.auth_tokens.create(
                config=types.CreateAuthTokenConfig(
                    uses=1,
                    live_connect_constraints=types.LiveConnectConstraints(
                        model="gemini-3.8-live",
                        config=types.LiveConnectConfig(
                            response_modalities=["AUDIO"],
                            speech_config=types.SpeechConfig(language_code="ko-KR"),
                            system_instruction=LIVE_COMPANION_SYSTEM_PROMPT,
                            input_audio_transcription=types.AudioTranscriptionConfig(),
                            output_audio_transcription=types.AudioTranscriptionConfig(),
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
