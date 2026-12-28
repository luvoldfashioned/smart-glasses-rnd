"""Authenticated API integration against disposable PostgreSQL."""
import asyncio
import os
from types import SimpleNamespace
from uuid import uuid4

import httpx
from fastapi import HTTPException
from fastapi.testclient import TestClient
import psycopg
import pytest

import family_access
import main
import storage


def test_family_access_isolates_storage_and_live_context(monkeypatch):
    url = os.getenv("SSUDAM_TEST_POSTGRES_URL")
    if not url:
        pytest.skip("Set SSUDAM_TEST_POSTGRES_URL to a disposable PostgreSQL database.")
    monkeypatch.setenv("SSUDAM_DATABASE_URL", url)
    monkeypatch.setenv("SSUDAM_AUTH_MODE", "supabase")
    monkeypatch.setenv("SSUDAM_SUPABASE_URL", "https://test.example")
    monkeypatch.setenv("SSUDAM_SUPABASE_PUBLISHABLE_KEY", "test-key")
    monkeypatch.setenv("GEMINI_API_KEY", "test-key")
    user_a, caregiver_a, user_b, stranger = (uuid4() for _ in range(4))
    family_a, family_b = uuid4(), uuid4()
    for user, family in ((user_a, family_a), (caregiver_a, family_a), (user_b, family_b)):
        family_access.grant_membership(url, user, family)

    async def verify(token, _url, _key):
        users = {"a": user_a, "caregiver": caregiver_a, "b": user_b, "stranger": stranger}
        if token not in users:
            raise HTTPException(401, "Invalid or expired access token.")
        return users[token]

    class FakeGemini:
        def __init__(self, **_kwargs):
            self.auth_tokens = SimpleNamespace(create=lambda **_: SimpleNamespace(name="fake-token"))

        def __enter__(self):
            return self

        def __exit__(self, *_):
            return False

    monkeypatch.setattr(family_access, "verify_user", verify)
    monkeypatch.setattr(main.genai, "Client", FakeGemini)
    monkeypatch.setattr(main, "_get_current_weather_summary", lambda **_: None)
    a = {"Authorization": "Bearer a"}
    caregiver = {"Authorization": "Bearer caregiver"}
    b = {"Authorization": "Bearer b"}
    with TestClient(main.app) as client:
        assert client.get("/health").status_code == 200
        assert client.get("/logs", headers=caregiver).status_code == 404
        assert client.post("/v1/live-tokens").status_code == 401
        assert client.get("/v1/sessions", headers={"Authorization": "Bearer expired"}).status_code == 401
        assert client.get("/v1/sessions", headers={"Authorization": "Bearer stranger"}).status_code == 403
        assert client.get("/v1/sessions", headers={**b, "X-Family-ID": str(family_a)}).status_code == 403
        session_response = client.post("/v1/sessions", headers=a)
        assert session_response.status_code == 201
        session = session_response.json()["session_id"]
        session_path = f"/v1/sessions/{session}"
        assert client.get(session_path, headers=caregiver).status_code == 200
        assert client.get(session_path, headers=b).status_code == 404
        assert client.delete(session_path, headers=b).status_code == 404
        assert client.get("/v1/sessions", headers=b).json()["total"] == 0
        for family, label in ((family_a, "A schedule"), (family_b, "B schedule")):
            scope = family_access.family_scope.set(family)
            try:
                storage.upsert_memory_facts(None, [{"category": "schedule", "fact_key": "common",
                                                    "content": label, "status": "예정"}])
            finally:
                family_access.family_scope.reset(scope)
        assert [item["content"] for item in client.get("/v1/memory-facts", headers=a).json()["facts"]] == ["A schedule"]
        assert [item["content"] for item in client.get("/v1/memory-facts", headers=b).json()["facts"]] == ["B schedule"]

        note_response = client.post("/v1/family-notes", headers=caregiver, json={"content": "Family A only"})
        assert note_response.status_code == 201
        note = note_response.json()["note_id"]
        assert client.delete(f"/v1/family-notes/{note}", headers=b).status_code == 404
        live_a = client.post("/v1/live-tokens", headers=a)
        live_b = client.post("/v1/live-tokens", headers=b)
        assert live_a.status_code == live_b.status_code == 200
        assert live_a.json()["injected_note_ids"] == [note]
        assert live_b.json()["injected_note_ids"] == []
        with psycopg.connect(url) as conn:
            conn.execute("DELETE FROM ssudam_access.memberships WHERE user_id = %s", (caregiver_a,))
        assert client.get(session_path, headers=caregiver).status_code == 403


def test_verify_user_uses_supabase_user_endpoint(monkeypatch):
    expected = uuid4()

    def handle(request):
        assert str(request.url) == "https://test.example/auth/v1/user"
        assert request.headers["apikey"] == "publishable"
        if request.headers["authorization"] == "Bearer expired":
            return httpx.Response(401)
        return httpx.Response(200, json={"id": str(expected)})

    client_class = httpx.AsyncClient
    monkeypatch.setattr(family_access.httpx, "AsyncClient",
                        lambda **kwargs: client_class(transport=httpx.MockTransport(handle), **kwargs))
    assert asyncio.run(family_access.verify_user("valid", "https://test.example", "publishable")) == expected
    with pytest.raises(HTTPException) as failure:
        asyncio.run(family_access.verify_user("expired", "https://test.example", "publishable"))
    assert failure.value.status_code == 401


def test_cloud_run_rejects_local_auth_mode(monkeypatch):
    monkeypatch.setenv("K_SERVICE", "ssudam-demo")
    monkeypatch.setenv("SSUDAM_AUTH_MODE", "local")
    with TestClient(main.app) as client:
        assert client.get("/health").status_code == 503
        assert client.get("/v1/sessions").status_code == 503
        assert client.get("/logs").status_code == 503


def test_require_auth_rejects_local_auth_mode_without_cloud_run(monkeypatch):
    monkeypatch.delenv("K_SERVICE", raising=False)
    monkeypatch.setenv("SSUDAM_REQUIRE_AUTH", "1")
    monkeypatch.setenv("SSUDAM_AUTH_MODE", "local")
    with TestClient(main.app) as client:
        assert client.get("/health").status_code == 503
        assert client.get("/v1/sessions").status_code == 503
        assert client.get("/logs").status_code == 503


@pytest.mark.parametrize("mode", [None, "", "invalid"])
def test_missing_or_invalid_mode_is_closed_even_without_proxy(monkeypatch, mode):
    monkeypatch.delenv("K_SERVICE", raising=False)
    monkeypatch.delenv("SSUDAM_REQUIRE_AUTH", raising=False)
    monkeypatch.delenv("SSUDAM_AUTH_MODE", raising=False)
    monkeypatch.delenv("SSUDAM_SUPABASE_URL", raising=False)
    monkeypatch.delenv("SSUDAM_SUPABASE_PUBLISHABLE_KEY", raising=False)
    if mode is not None:
        monkeypatch.setenv("SSUDAM_AUTH_MODE", mode)
    with TestClient(main.app) as client:
        assert client.get("/health").status_code == 503
        assert client.get("/v1/sessions").status_code == 503
        assert client.get("/v1/sessions", headers={"X-Forwarded-Proto": "https"}).status_code == 503
        assert client.get("/logs", headers={"X-Forwarded-For": "203.0.113.10"}).status_code == 503
    with pytest.raises(RuntimeError, match="family scope"):
        storage._connect()


def test_local_mode_rejects_supabase_settings(monkeypatch, local_auth):
    monkeypatch.setenv("SSUDAM_SUPABASE_URL", "https://auth.example.com")
    with TestClient(main.app) as client:
        assert client.get("/v1/sessions").status_code == 503
        assert client.get("/health").status_code == 503


@pytest.mark.parametrize("missing", ["SSUDAM_DATABASE_URL", "SSUDAM_SUPABASE_URL",
                                     "SSUDAM_SUPABASE_PUBLISHABLE_KEY"])
def test_incomplete_supabase_configuration_is_unhealthy(monkeypatch, missing):
    monkeypatch.setenv("SSUDAM_AUTH_MODE", "supabase")
    monkeypatch.setenv("SSUDAM_DATABASE_URL", "postgresql://test.invalid/test")
    monkeypatch.setenv("SSUDAM_SUPABASE_URL", "https://auth.example.com")
    monkeypatch.setenv("SSUDAM_SUPABASE_PUBLISHABLE_KEY", "test-key")
    monkeypatch.delenv(missing)
    with TestClient(main.app) as client:
        assert client.get("/health").status_code == 503
        assert client.get("/v1/sessions").status_code == 503
