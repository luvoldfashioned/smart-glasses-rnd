import pytest


@pytest.fixture
def local_auth(monkeypatch):
    """Opt in only for tests that intentionally run the local API."""
    for name in ("K_SERVICE", "SSUDAM_REQUIRE_AUTH", "SSUDAM_SUPABASE_URL",
                 "SSUDAM_SUPABASE_PUBLISHABLE_KEY", "SSUDAM_DATABASE_URL"):
        monkeypatch.delenv(name, raising=False)
    monkeypatch.setenv("SSUDAM_AUTH_MODE", "local")
