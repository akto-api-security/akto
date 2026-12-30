# Keep PyTorch, Transformers and the original weights out of the runtime image.
FROM python:3.11-slim AS model-builder
WORKDIR /build
RUN pip install --no-cache-dir --index-url https://download.pytorch.org/whl/cpu torch==2.9.1
RUN pip install --no-cache-dir transformers==4.50.3 tokenizers==0.21.4 sentencepiece protobuf onnx==1.19.1 onnxruntime==1.32.0
COPY build_model.py .
RUN python build_model.py /model

FROM fedora:44 AS runtime

WORKDIR /app

# Pinned to python3.13 (not fedora's default python3/3.14) because spacy has never published a cp314 wheel.
RUN dnf update -y && dnf install -y python3.13 && dnf clean all && \
    python3.13 -m ensurepip --upgrade

COPY src/requirements.txt .
RUN python3.13 -m pip install --no-cache-dir --upgrade pip setuptools wheel \
    && python3.13 -m pip install --no-cache-dir -r requirements.txt

# Presidio defaults to en_core_web_lg; bake the small model and pin via SPACY_MODEL.
ENV SPACY_MODEL=en_core_web_sm
RUN python3.13 -m pip install --no-cache-dir \
    https://github.com/explosion/spacy-models/releases/download/en_core_web_sm-3.8.0/en_core_web_sm-3.8.0-py3-none-any.whl

COPY --from=model-builder /model /app/model
COPY src/ .

# Verify automatic language routing and ONNX inference without runtime downloads.
RUN --network=none ANONYMIZER_MULTILINGUAL_ENABLED=true python3.13 - <<'PY'
from anonymizer_service import multilingual

text = "Devuelve la llamada a Isabel del Río."
assert multilingual.non_english(text, "auto")
hits = multilingual.recognize(text, ["PERSON"], [])
assert any(text[hit.start:hit.end] == "Isabel del Río" for hit in hits)
PY

ENV PYTHONUNBUFFERED=1
ENV PORT=8093
# Avoid BLAS thread oversubscription when multiple uvicorn workers run spaCy.
ENV OMP_NUM_THREADS=1
ENV MKL_NUM_THREADS=1
ENV OPENBLAS_NUM_THREADS=1
# Runtime tuning (visible in `docker exec … env`; override in compose if needed).
ENV ANONYMIZER_WORKERS=4
ENV ANONYMIZER_LOG_LEVEL=info
ENV ANONYMIZER_DIAGNOSTICS=true
ENV ANONYMIZER_SLOW_MS=200
EXPOSE 8093

# Multiple workers so anonymization isn't pinned to one core. Each worker loads
# its own spaCy model (small); default 4, override with ANONYMIZER_WORKERS.
CMD exec python3.13 -m uvicorn anonymizer_service:app --host 0.0.0.0 --port 8093 --log-level info --workers ${ANONYMIZER_WORKERS:-4}

FROM runtime AS test
RUN python3.13 -m pip install --no-cache-dir pytest
COPY pytest.ini .
COPY tests/ ./tests/
CMD ["python3.13", "-m", "pytest", "-q"]

FROM runtime AS production
# pip stays in the test stage (it installs pytest) but is dropped here: nothing uses
# it at runtime, and its vendored setuptools metadata (70.3.0) trips CVE-2025-47273.
RUN python3.13 -m pip uninstall -y pip
