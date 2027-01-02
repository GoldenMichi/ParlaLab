"""Convierte el corrector gramatical Unbabel/gec-t5_small (Apache 2.0) al formato de la app: exportar.py CARPETA
Necesita: pip install torch "transformers<5" sentencepiece "optimum-onnx[onnxruntime]" """
import pathlib, shutil, sys, tempfile
from huggingface_hub import snapshot_download
from onnxruntime.quantization import QuantType, quantize_dynamic
from optimum.exporters.onnx import main_export

REVISION = None
out = pathlib.Path(sys.argv[1]); out.mkdir(parents=True, exist_ok=True)
with tempfile.TemporaryDirectory() as tmp:
    source = snapshot_download("Unbabel/gec-t5_small", revision=REVISION)
    print("revisión", pathlib.Path(source).name)
    main_export(source, output=tmp, task="text2text-generation")
    for part in ("encoder", "decoder"):
        quantize_dynamic(f"{tmp}/{part}_model.onnx", out / f"{part}.bin", weight_type=QuantType.QInt8, per_channel=True, reduce_range=True)
    shutil.copy(pathlib.Path(source) / "spiece.model", out / "pieces.spm")
for f in out.iterdir(): print(f.name, f.stat().st_size)
