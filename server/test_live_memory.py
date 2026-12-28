import asyncio
import os

from fastapi.testclient import TestClient
from google import genai
import pytest

import main


@pytest.mark.skipif(os.getenv("SSUDAM_TEST_LIVE") != "1", reason="Calls Gemini Live")
def test_live_recalls_childhood_story(tmp_path, monkeypatch, local_auth):
    monkeypatch.setenv("SSUDAM_DB_PATH", str(tmp_path / "test.db"))
    with TestClient(main.app) as api:
        session_id = api.post("/v1/sessions").json()["session_id"]
        for turn_no, text in enumerate([
            "어릴 때 정우랑 학교 끝나면 자주 놀았어.",
            "동네 개울에서 물고기를 잡곤 했지.",
            "한 번은 신발만 흠뻑 젖어서 정우랑 한참 웃었어.",
        ], start=1):
            response = api.put(f"/v1/sessions/{session_id}/turns/{turn_no}", json={"user_text": text})
            assert response.is_success
        assert api.post(f"/v1/sessions/{session_id}/complete").is_success
        token_response = api.post("/v1/live-tokens")
        assert token_response.is_success, token_response.text
        token = token_response.json()["token"]

    async def converse():
        client = genai.Client(api_key=token, http_options={"api_version": "v1beta"})
        async with client.aio as api, api.live.connect(model="gemini-3.8-live", config={"response_modalities": ["AUDIO"]}) as live:
            for label, text in [
                ("첫 인사", "어르신이 대화를 시작하셨습니다. 안내에 맞춰 자연스러운 한국어 한 문장으로 짧게 먼저 인사해 주세요."),
                ("힌트 후 답변", "내가 어릴 때 물고기를 누구랑 어디에서 잡았다고 했지?"),
            ]:
                await live.send_realtime_input(text=text)
                fragments = []
                async for message in live.receive():
                    content = message.server_content
                    if content and content.output_transcription:
                        fragments.append(content.output_transcription.text or "")
                reply = "".join(fragments)
                print(f"{label} | {reply}")
                assert reply.strip()
            assert "정우" in reply and any(place in reply for place in ("개울", "시냇물"))

    asyncio.run(asyncio.wait_for(converse(), timeout=50))
