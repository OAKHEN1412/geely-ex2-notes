"""
ขั้น generative "วาดใหม่" : SD-Turbo (UNet 866M พารามิเตอร์) img2img แบบ few-step + TAESD (VAE จิ๋ว) — ลูป denoise เขียนเองเพื่อจับเวลาแยกขั้น
โหมดความแม่นยำของ UNet (สำคัญกับ GTX 16xx ที่ FP16 มีปัญหา):
  fp16  = น้ำหนัก+คำนวณ FP16         fp32 = ทั้งหมด FP32 (3.5 GB)        lw = เก็บน้ำหนัก FP16 แต่คำนวณ FP32 ทีละเลเยอร์ (layerwise casting)
"""
import time, torch, torch.nn.functional as F

PROMPT = ("third-person chase camera view behind a white car driving on a city road, clean photorealistic 3D render, "
          "sharp cars, clear lane markings, smooth asphalt, evening, high quality")


class Redraw:
    def __init__(self, mode="lw", dev="cuda", prompt=PROMPT, model="stabilityai/sd-turbo", seed=0):
        from diffusers import UNet2DConditionModel, AutoencoderTiny, EulerDiscreteScheduler
        from transformers import CLIPTextModel, CLIPTokenizer
        self.dev, self.mode = dev, mode
        tok = CLIPTokenizer.from_pretrained(model, subfolder="tokenizer")
        te = CLIPTextModel.from_pretrained(model, subfolder="text_encoder", variant="fp16", torch_dtype=torch.float32)   # บน CPU ครั้งเดียว
        with torch.no_grad():
            ids = tok(prompt, padding="max_length", max_length=tok.model_max_length, truncation=True, return_tensors="pt").input_ids
            emb = te(ids)[0]
        del te
        self.dtype = torch.float16 if mode == "fp16" else torch.float32
        unet = UNet2DConditionModel.from_pretrained(model, subfolder="unet", variant="fp16", torch_dtype=torch.float16)
        if mode == "fp32": unet = unet.to(torch.float32)
        elif mode == "lw":
            unet.enable_layerwise_casting(storage_dtype=torch.float16, compute_dtype=torch.float32)
            for m in unet.modules():                                  # เลเยอร์ norm ถูกข้ามการ cast → ยก FP32 เอง (เล็กมาก)
                if isinstance(m, (torch.nn.GroupNorm, torch.nn.LayerNorm)): m.float()
        self.unet = unet.to(dev).eval()
        self.vae = AutoencoderTiny.from_pretrained("madebyollin/taesd", torch_dtype=torch.float32).to(dev).eval()        # VAE จิ๋ว FP32 เสมอ
        self.sched = EulerDiscreteScheduler.from_pretrained(model, subfolder="scheduler")
        self.emb = emb.to(dev, self.dtype)
        self.seed = seed
        self.noise = {}

    def _noise(self, shape):
        if shape not in self.noise:                                   # noise คงที่ทุกเฟรม → ลดการกะพริบข้ามเฟรม
            g = torch.Generator("cpu").manual_seed(self.seed)
            self.noise[shape] = torch.randn(shape, generator=g).to(self.dev)
        return self.noise[shape]

    @torch.no_grad()
    def __call__(self, img, steps=1, strength=0.5, timing=None):
        """img: (1,3,H,W) RGB 0..1 (H,W หาร 64 ลงตัว)  →  (1,3,H,W) RGB 0..1
        steps = จำนวนครั้งที่รัน UNet จริง, strength = สัดส่วน noise เริ่มต้น (0..1; สูง = วาดใหม่มาก / ซื่อตรงน้อย)"""
        sync = torch.cuda.synchronize
        t0 = time.perf_counter()
        z = self.vae.encode(img.float() * 2 - 1).latents
        sync(); t1 = time.perf_counter()
        n_total = max(int(round(steps / strength)), steps)
        self.sched.set_timesteps(n_total, device=self.dev)
        ts = self.sched.timesteps[n_total - steps:]
        self.sched._step_index = None; self.sched._begin_index = n_total - steps
        x = self.sched.add_noise(z, self._noise(tuple(z.shape)), ts[:1])
        for t in ts:
            xi = self.sched.scale_model_input(x, t)
            eps = self.unet(xi.to(self.dtype), t, encoder_hidden_states=self.emb).sample.float()
            x = self.sched.step(eps, t, x).prev_sample
        sync(); t2 = time.perf_counter()
        out = (self.vae.decode(x).sample / 2 + 0.5).clamp(0, 1)
        sync(); t3 = time.perf_counter()
        if timing is not None:
            timing.setdefault("vae_enc", []).append((t1 - t0) * 1000); timing.setdefault("unet", []).append((t2 - t1) * 1000)
            timing.setdefault("vae_dec", []).append((t3 - t2) * 1000)
        return out
