from datetime import datetime
import os

from dotenv import load_dotenv
from fastapi import FastAPI, HTTPException
from google import genai
from google.genai import types
from pydantic import BaseModel

from prompts import CompanionReply, SENIOR_COMPANION_SYSTEM_PROMPT

load_dotenv()

app = FastAPI(title="Smart Glasses Companion API")

conversation_logs: list[dict] = []


class UserMessageRequest(BaseModel):
    user_text: str


@app.get("/health")
def health_check():
    return {"status": "ok", "time": datetime.now().isoformat()}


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
