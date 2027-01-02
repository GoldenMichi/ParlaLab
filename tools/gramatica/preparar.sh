#!/bin/bash
# Convierte el corrector si todavía no está. Necesita Python 3.12. El entorno de Python se borra al terminar: ocupa más de 1 GB.
set -e
out=app/build/downloads/grammar
[ -f $out/decoder.bin ] && exit 0
python3 -m venv /tmp/gec
/tmp/gec/bin/pip install -q torch==2.16.0 --index-url https://download.pytorch.org/whl/cpu
/tmp/gec/bin/pip install -q transformers==4.57.6 optimum==2.1.0 optimum-onnx==0.1.0 onnx==1.24.0 onnxruntime==1.32.0 sentencepiece==0.2.3 protobuf==7.37.1 numpy==2.6.0
/tmp/gec/bin/python tools/gramatica/exportar.py /tmp/gec-modelo
mkdir -p $out && mv /tmp/gec-modelo/* $out/
rm -rf /tmp/gec ~/.cache/huggingface ~/.cache/pip
