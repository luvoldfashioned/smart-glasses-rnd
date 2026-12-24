"""Verify Supabase identities and resolve their server-managed family membership."""
from contextvars import ContextVar
import os
from uuid import UUID

import httpx
import psycopg
from fastapi import HTTPException
from psycopg import sql

family_scope: ContextVar[UUID | None] = ContextVar("family_scope", default=None)


def family_schema(family_id: UUID) -> str:
    return f"ssudam_family_{family_id.hex}"


async def verify_user(token: str, auth_url: str, publishable_key: str) -> UUID:
    try:
        async with httpx.AsyncClient(timeout=5) as client:
            response = await client.get(
                f"{auth_url}/auth/v1/user",
                headers={"Authorization": f"Bearer {token}", "apikey": publishable_key},
            )
    except httpx.RequestError as exc:
        raise HTTPException(503, "Authentication service unavailable.") from exc
    if response.status_code in (401, 403):
        raise HTTPException(401, "Invalid or expired access token.")
    if response.status_code != 200:
        raise HTTPException(503, "Authentication service unavailable.")
    try:
        return UUID(response.json()["id"])
    except (KeyError, TypeError, ValueError, AttributeError) as exc:
        raise HTTPException(503, "Invalid authentication service response.") from exc


def resolve_family(database_url: str, user_id: UUID, requested: UUID | None) -> UUID:
    with psycopg.connect(database_url, connect_timeout=5, prepare_threshold=None) as conn:
        if requested is None:
            rows = conn.execute(
                "SELECT family_id FROM ssudam_access.memberships WHERE user_id = %s LIMIT 2",
                (user_id,),
            ).fetchall()
        else:
            rows = conn.execute(
                "SELECT family_id FROM ssudam_access.memberships WHERE user_id = %s AND family_id = %s",
                (user_id, requested),
            ).fetchall()
    if not rows:
        raise HTTPException(403, "Family access denied.")
    if len(rows) > 1:
        raise HTTPException(400, "Select a family with X-Family-ID.")
    return rows[0][0]


def grant_membership(database_url: str, user_id: UUID, family_id: UUID) -> None:
    """Provision a family and membership from a trusted operator process."""
    with psycopg.connect(database_url, connect_timeout=5, prepare_threshold=None) as conn:
        conn.execute("SELECT pg_advisory_xact_lock(1937012084, 0)")
        conn.execute("CREATE SCHEMA IF NOT EXISTS ssudam_access")
        conn.execute("""
            CREATE TABLE IF NOT EXISTS ssudam_access.memberships (
                user_id UUID NOT NULL,
                family_id UUID NOT NULL,
                PRIMARY KEY (user_id, family_id)
            )
        """)
        conn.execute(sql.SQL("CREATE SCHEMA IF NOT EXISTS {}").format(
            sql.Identifier(family_schema(family_id))
        ))
        conn.execute(
            "INSERT INTO ssudam_access.memberships VALUES (%s, %s) ON CONFLICT DO NOTHING",
            (user_id, family_id),
        )


if __name__ == "__main__":
    import argparse

    parser = argparse.ArgumentParser(description="Grant a Supabase user access to a family.")
    parser.add_argument("user_id", type=UUID)
    parser.add_argument("family_id", type=UUID)
    args = parser.parse_args()
    grant_membership(os.environ["SSUDAM_DATABASE_URL"], args.user_id, args.family_id)
