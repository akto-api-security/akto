"""Akto anonymizer — Presidio PII redaction.

Presidio's default AnalyzerEngine() pulls en_core_web_lg (~400MB). The image
bakes en_core_web_sm instead; we configure the NLP engine explicitly so workers
never pip-download at runtime (which was failing under parallel uvicorn startup).
"""

import logging
import os
import re
import time
from contextlib import asynccontextmanager
from pathlib import Path
from typing import List, Optional

import anonymizer_diag
import spacy
from fastapi import FastAPI, Request
from presidio_analyzer import AnalyzerEngine, RecognizerResult
from presidio_analyzer.nlp_engine import NlpEngineProvider
from presidio_anonymizer import AnonymizerEngine
from presidio_anonymizer.entities import OperatorConfig
from pydantic import BaseModel

SPACY_MODEL = os.environ.get("SPACY_MODEL", "en_core_web_sm")

REDACTION_PLACEHOLDER = "[REDACTED]"

# Noisy spaCy/keyword recognizers (no format validation) that misfire on ordinary text.
EXCLUDED_ENTITY_TYPES = {"DATE_TIME", "NRP", "LOCATION"}

SCORE_THRESHOLD = 0.4

# File and text formats. The models tag them as organisations or people, but they are neither.
FORMAT_TERMS = (
    "PDF", "OCR", "CSV", "TSV", "JSON", "XML", "YAML", "TOML", "HTML", "CSS", "SQL",
    "DOC", "DOCX", "XLS", "XLSX", "PPT", "PPTX", "TXT", "RTF", "ODT",
    "PNG", "JPG", "JPEG", "GIF", "TIFF", "BMP", "SVG", "ZIP",
    "ASCII", "UTF-8", "UTF-16", "Unicode", "Base64", "Markdown",
)
# Each term as listed, in capitals or in lower case, so a name such as "Tiff" is still masked.
_FORMAT_TERM = re.compile(
    r"(?<![A-Za-z0-9])(?:%s)s?(?![A-Za-z0-9])"
    % "|".join(map(re.escape, {form for t in FORMAT_TERMS for form in (t, t.upper(), t.lower())}))
)


def _keep_format_terms(text: str, results: list) -> list:
    """Cut format names out of name detections; the rest of each detection stays masked."""
    kept = []
    for result in results:
        span = text[result.start:result.end]
        terms = [m.span() for m in _FORMAT_TERM.finditer(span)]
        if result.entity_type not in ("PERSON", "ORGANIZATION") or not terms:
            kept.append(result)
            continue
        edges = [0, *(edge for term in terms for edge in term), len(span)]
        for low, high in zip(edges[::2], edges[1::2]):
            rest = re.search(r"\w(?:.*\w)?", span[low:high], re.DOTALL)
            if rest:
                kept.append(RecognizerResult(
                    result.entity_type, result.start + low + rest.start(),
                    result.start + low + rest.end(), result.score,
                ))
    return kept


def _build_analyzer() -> AnalyzerEngine:
    if not spacy.util.is_package(SPACY_MODEL):
        raise RuntimeError(
            f"spaCy model {SPACY_MODEL!r} is not installed. "
            "Bake it into the image at build time (see Dockerfile); "
            "runtime pip download is not supported."
        )
    nlp_configuration = {
        "nlp_engine_name": "spacy",
        "models": [{"lang_code": "en", "model_name": SPACY_MODEL}],
    }
    nlp_engine = NlpEngineProvider(nlp_configuration=nlp_configuration).create_engine()
    return AnalyzerEngine(nlp_engine=nlp_engine, supported_languages=["en"])


@asynccontextmanager
async def lifespan(_: FastAPI):
    anonymizer_diag.configure_process_logging()
    anonymizer_diag.log_startup_banner(spacy_model=SPACY_MODEL)
    yield


app = FastAPI(title="Akto Anonymizer Service", version="1.0.0", lifespan=lifespan)

analyzer = _build_analyzer()
anonymizer = AnonymizerEngine()
multilingual = None
if os.getenv("ANONYMIZER_MULTILINGUAL_ENABLED", "false").lower() == "true":
    from multilingual_ner import MultilingualNER

    multilingual = MultilingualNER(Path(os.getenv("ANONYMIZER_MODEL_DIR", "/app/model")))


@app.middleware("http")
async def anonymize_inflight_middleware(request: Request, call_next):
    if request.url.path != "/anonymize":
        return await call_next(request)
    anonymizer_diag.track_inflight(entering=True)
    try:
        return await call_next(request)
    finally:
        anonymizer_diag.track_inflight(entering=False)


class AnonymizeRequest(BaseModel):
    text: str
    language: str = "auto"
    entities: Optional[List[str]] = None


class EntityHit(BaseModel):
    entity_type: str
    start: int
    end: int
    score: float


class AnonymizeResponse(BaseModel):
    sanitized_text: str
    entities_found: List[EntityHit]


@app.get("/health")
def health():
    return {
        "ok": True,
        "spacy_model": SPACY_MODEL,
        "pid": os.getpid(),
        "inflight": anonymizer_diag.inflight_count(),
        "diagnostics": anonymizer_diag.diagnostics_enabled(),
        "log_level": logging.getLevelName(anonymizer_diag.resolve_log_level()),
    }


@app.post("/anonymize", response_model=AnonymizeResponse)
def anonymize(req: AnonymizeRequest, request: Request):
    started = time.perf_counter()
    client = request.client.host if request.client else None

    analyze_start = time.perf_counter()
    results = analyzer.analyze(
        text=req.text,
        language="en",  # Existing Presidio pattern recognizers are registered under en.
        entities=req.entities,
        score_threshold=SCORE_THRESHOLD,
    )
    # Drop noisy types unless the caller explicitly asked for specific entities.
    if not req.entities:
        results = [r for r in results if r.entity_type not in EXCLUDED_ENTITY_TYPES]
    if multilingual is not None:
        try:
            if multilingual.non_english(req.text, req.language):
                results = multilingual.recognize(req.text, req.entities, results)
        except Exception:
            # The worker passes through raw text on an HTTP error. Keep Presidio protection.
            logging.error("Multilingual recognition failed, retaining Presidio results")
    results = _keep_format_terms(req.text, results)
    analyze_ms = (time.perf_counter() - analyze_start) * 1000

    anonymize_start = time.perf_counter()
    anonymized = anonymizer.anonymize(
        text=req.text,
        analyzer_results=results,
        operators={
            "DEFAULT": OperatorConfig("replace", {"new_value": REDACTION_PLACEHOLDER})
        },
    )
    anonymize_ms = (time.perf_counter() - anonymize_start) * 1000
    total_ms = (time.perf_counter() - started) * 1000

    anonymizer_diag.log_anonymize_complete(
        text_len=len(req.text),
        entity_count=len(results),
        analyze_ms=analyze_ms,
        anonymize_ms=anonymize_ms,
        total_ms=total_ms,
        client=client,
    )

    return AnonymizeResponse(
        sanitized_text=anonymized.text,
        entities_found=[
            EntityHit(
                entity_type=r.entity_type,
                start=r.start,
                end=r.end,
                score=r.score,
            )
            for r in results
        ],
    )
