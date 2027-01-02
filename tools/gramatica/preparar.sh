#!/bin/bash
# Convierte el corrector si todavía no está. Necesita Python 3.12. El entorno de Python se borra al terminar: ocupa más de 1 GB.
set -e
out=app/build/downloads/grammar
[ -f $out/decoder.bin ] && exit 0
python3 -m venv /tmp/gec
/tmp/gec/bin/pip install -q torch --index-url https://download.pytorch.org/whl/cpu
/tmp/gec/bin/pip install -q "transformers<5" sentencepiece protobuf "optimum-onnx[onnxruntime]"
/tmp/gec/bin/pip freeze | grep -E "^(torch|transformers|optimum|onnx|sentencepiece|protobuf|numpy)"
/tmp/gec/bin/python tools/gramatica/exportar.py /tmp/gec-modelo
mkdir -p $out && mv /tmp/gec-modelo/* $out/
rm -rf /tmp/gec ~/.cache/huggingface ~/.cache/pip
