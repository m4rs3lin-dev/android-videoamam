"""Необязательный сервер распознавания для приложения «ХАЙЛАЙТ».

Принимает только звук (WAV 16 кГц моно), возвращает слова с таймингами и удаляет
временный файл сразу после обработки. Запускайте только за HTTPS (см. README.md).
"""
import hmac
import os
import tempfile

from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.concurrency import run_in_threadpool
from faster_whisper import WhisperModel

TOKEN = os.environ.get("HIGHLIGHT_TOKEN", "")
if len(TOKEN) < 16:
    raise SystemExit("Задайте HIGHLIGHT_TOKEN (не короче 16 символов)")

MAX_BYTES = 25 * 1024 * 1024  # приложение шлёт куски по 5 минут (~10 МБ)
model = WhisperModel(os.environ.get("WHISPER_MODEL", "small"), device=os.environ.get("WHISPER_DEVICE", "auto"), compute_type="int8")
app = FastAPI(docs_url=None, redoc_url=None)


def transcribe_file(path: str, language: str):
    segments, _ = model.transcribe(path, language=language, word_timestamps=True, vad_filter=True)
    return [
        {"w": w.word.strip(), "s": round(w.start, 3), "e": round(w.end, 3), "p": round(w.probability, 3)}
        for seg in segments
        for w in (seg.words or [])
    ]


@app.post("/transcribe")
async def transcribe(request: Request, language: str = "ru", authorization: str = Header("")):
    if not hmac.compare_digest(authorization.encode(), f"Bearer {TOKEN}".encode()):
        raise HTTPException(401, "bad token")
    if not (language.isalpha() and len(language) <= 3):
        raise HTTPException(400, "bad language")
    language = {"kz": "kk"}.get(language, language)
    size = 0
    fd, path = tempfile.mkstemp(suffix=".wav")
    try:
        with os.fdopen(fd, "wb") as f:
            async for chunk in request.stream():
                size += len(chunk)
                if size > MAX_BYTES:
                    raise HTTPException(413, "too large")
                f.write(chunk)
        return {"words": await run_in_threadpool(transcribe_file, path, language)}
    finally:
        os.remove(path)
