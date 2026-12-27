"""Build the CPU-only anonymizer model. No model downloads at service startup."""

import sys
from pathlib import Path

import onnx
import torch
from onnxruntime.quantization import QuantType, quantize_dynamic
from transformers import AutoModelForTokenClassification, AutoTokenizer

MODEL = "Davlan/xlm-roberta-base-ner-hrl"
REVISION = "253f557bd8249b8515114cfd7f71974fe5fa4d2f"


class WordEmbeddings(torch.nn.Module):
    """Quantize the large vocabulary before export to bound build-time memory."""

    def __init__(self, weights):
        super().__init__()
        low, high = torch.aminmax(weights)
        self.scale = float((high - low) / 255)
        self.zero = round(-float(low) / self.scale)
        self.register_buffer("weight", torch.empty_like(weights, dtype=torch.uint8))
        for dst, src in zip(self.weight.split(4096), weights.split(4096)):
            dst.copy_((src / self.scale).round().add_(self.zero).clamp_(0, 255))

    def forward(self, ids):
        return (self.weight[ids].float() - self.zero) * self.scale


class Ner(torch.nn.Module):
    def __init__(self):
        super().__init__()
        self.ner = AutoModelForTokenClassification.from_pretrained(
            MODEL, revision=REVISION, use_safetensors=True, attn_implementation="eager"
        )

        weights = self.ner.get_input_embeddings().weight.detach()
        self.ner.set_input_embeddings(WordEmbeddings(weights))

    def forward(self, input_ids, attention_mask):
        return self.ner(input_ids=input_ids, attention_mask=attention_mask).logits


def build(output: Path):
    output.mkdir(parents=True, exist_ok=True)
    tokenizer = AutoTokenizer.from_pretrained(MODEL, revision=REVISION, use_fast=True)
    tokenizer.backend_tokenizer.save(str(output / "tokenizer.json"))
    sample = tokenizer("A short sentence about Alex.", return_tensors="pt")
    torch.onnx.export(
        Ner().eval(),
        (sample.input_ids, sample.attention_mask),
        "fp.onnx",
        input_names=["ids", "mask"],
        output_names=["logits"],
        dynamic_axes={key: {0: "batch", 1: "sequence"} for key in ("ids", "mask", "logits")},
        opset_version=17,
        dynamo=False,
    )
    quantize_dynamic(
        "fp.onnx", "int8.onnx", weight_type=QuantType.QInt8, op_types_to_quantize=["MatMul", "Gather"]
    )
    # External weights reduce peak memory while each worker loads the model.
    onnx.save_model(
        onnx.load("int8.onnx"), output / "model.onnx", save_as_external_data=True,
        all_tensors_to_one_file=True, location="weights.bin", size_threshold=2048,
    )
    (output / "NOTICE").write_text(
        f"XLM-R NER by Davlan, converted to ONNX INT8 for Akto.\n"
        f"https://huggingface.co/{MODEL}/tree/{REVISION}\n"
        "Academic Free License 3.0, https://spdx.org/licenses/AFL-3.0.html\n"
    )


if __name__ == "__main__":
    build(Path(sys.argv[1]))
