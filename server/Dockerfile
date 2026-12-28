FROM python:3.12-slim
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 SSUDAM_AUTH_MODE=supabase SSUDAM_REQUIRE_AUTH=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt \
    && useradd --no-create-home --uid 10001 ssudam
COPY main.py database.py family_access.py prompts.py storage.py ./
USER 10001
CMD ["sh", "-c", "exec uvicorn main:app --host 0.0.0.0 --port \"${PORT:-8080}\""]
