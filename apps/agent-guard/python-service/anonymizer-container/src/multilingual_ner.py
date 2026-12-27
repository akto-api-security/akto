"""Non-English PERSON and ORGANIZATION recognition for the anonymizer."""

import json
import re
from pathlib import Path

import numpy as np
import onnxruntime as ort
from lingua import Language, LanguageDetectorBuilder
from presidio_analyzer import RecognizerResult
from tokenizers import Tokenizer

# BIO labels from the pinned Davlan checkpoint. Presidio handles structured PII.
_LABELS = {3: "PERSON", 4: "PERSON", 5: "ORGANIZATION", 6: "ORGANIZATION"}
# Presidio's word boundaries miss ASCII emails next to Japanese or Chinese text.
_EMAIL = re.compile(r"[a-zA-Z0-9._%+-]{1,64}@[a-zA-Z0-9.-]{1,253}\.[a-zA-Z]{2,63}")


def _language_sample(text: str) -> str:
    # Request metadata and JSON keys can drown out a short non-English prompt.
    if text.lstrip().startswith("{"):
        try:
            obj = json.loads(text)
        except (ValueError, RecursionError):
            return text
        for key in ("text", "prompt", "body", "response"):
            if isinstance(obj.get(key), str) and obj[key]:
                return obj[key]
        messages = obj.get("messages")
        if isinstance(messages, list) and messages and isinstance(messages[-1], dict):
            content = messages[-1].get("content")
            if isinstance(content, str):
                return content
    return text


class MultilingualNER:
    def __init__(self, directory: Path):
        self.detector = LanguageDetectorBuilder.from_all_languages().with_low_accuracy_mode().build()
        self.tokenizer = Tokenizer.from_file(str(directory / "tokenizer.json"))
        self.tokenizer.enable_truncation(max_length=512, stride=32)
        options = ort.SessionOptions()
        options.intra_op_num_threads = 4
        options.inter_op_num_threads = 1
        options.add_session_config_entry("session.intra_op.allow_spinning", "0")
        self.session = ort.InferenceSession(
            str(directory / "model.onnx"), options, providers=["CPUExecutionProvider"]
        )

    def non_english(self, text: str, language: str) -> bool:
        code = language.strip().lower().replace("_", "-").split("-")[0]
        if code not in ("", "auto", "und"):
            return code != "en"
        sample = _language_sample(text)[:2000]
        scores = self.detector.compute_language_confidence_values(sample)
        # Only English vs non-English matters. Two non-English languages may
        # split the vote even when English is very unlikely.
        if not scores or scores[0].value == 0 or scores[0].language == Language.ENGLISH:
            return False
        english = next(s.value for s in scores if s.language == Language.ENGLISH)
        return scores[0].value > 0.5 or english < 0.001

    def recognize(
        self, text: str, entities: list[str] | None, results: list[RecognizerResult]
    ) -> list[RecognizerResult]:
        allowed = set(entities or ("PERSON", "ORGANIZATION", "EMAIL_ADDRESS"))
        if "EMAIL_ADDRESS" in allowed and "@" in text:
            results = list(results)
            emails = [r for r in results if r.entity_type == "EMAIL_ADDRESS"]
            for match in _EMAIL.finditer(text):
                if not any(r.start <= match.start() and match.end() <= r.end for r in emails):
                    results.append(RecognizerResult("EMAIL_ADDRESS", *match.span(), 1.0))
        if not allowed.intersection(_LABELS.values()):
            return results

        encoding = self.tokenizer.encode(text)
        spans = []
        for window in [encoding, *encoding.overflowing]:
            ids = np.asarray([window.ids], dtype=np.int64)
            logits = self.session.run(None, {"ids": ids, "mask": np.ones_like(ids)})[0][0]
            probs = np.exp(logits - logits.max(axis=1, keepdims=True))
            probs /= probs.sum(axis=1, keepdims=True)
            current = None
            for (start, end), label, score in zip(window.offsets, probs.argmax(1), probs.max(1)):
                entity = _LABELS.get(label)
                if entity not in allowed or end <= start:
                    current = None
                    continue
                while start < end and text[start].isspace():
                    start += 1
                if start == end:
                    continue
                if (label in (4, 6) and current and current.entity_type == entity
                        and not text[current.end:start].strip()):
                    current.end = end
                    current.score = max(current.score, float(score))
                else:
                    current = RecognizerResult(entity, start, end, float(score))
                    spans.append(current)

        # Presidio has already applied its score threshold. Keep unmatched spaCy
        # detections and use the full extent of overlapping same-type detections.
        kept = []
        for result in results:
            if (result.entity_type in ("PERSON", "ORGANIZATION")
                    and (result.recognition_metadata or {}).get("recognizer_name") == "SpacyRecognizer"):
                spans.append(result)
            else:
                kept.append(result)

        # Group by type so a different label cannot interrupt an overlapping run.
        merged = []
        for span in sorted(spans, key=lambda r: (r.entity_type, r.start, r.end)):
            if merged and span.start < merged[-1].end and span.entity_type == merged[-1].entity_type:
                previous = merged[-1]
                merged[-1] = RecognizerResult(
                    span.entity_type, previous.start, max(previous.end, span.end),
                    max(previous.score, span.score),
                )
            else:
                merged.append(span)
        return kept + sorted(merged, key=lambda r: (r.start, r.end))
