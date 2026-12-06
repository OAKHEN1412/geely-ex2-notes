"""ดาวน์โหลดน้ำหนักโมเดลสาธารณะจาก Hugging Face (เฉพาะไฟล์ที่ใช้ — รุ่น fp16 เพื่อประหยัดดิสก์ ~2.8 GB)"""
from huggingface_hub import snapshot_download
snapshot_download("depth-anything/Depth-Anything-V2-Small-hf")
snapshot_download("madebyollin/taesd", allow_patterns=["*.json", "diffusion_pytorch_model.safetensors"])
snapshot_download("stabilityai/sd-turbo", allow_patterns=[
    "model_index.json", "scheduler/*", "tokenizer/*", "text_encoder/config.json", "unet/config.json", "vae/config.json",
    "text_encoder/model.fp16.safetensors", "unet/diffusion_pytorch_model.fp16.safetensors",
    "vae/diffusion_pytorch_model.fp16.safetensors"])
print("ok")
