#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
奶读 (NaiDu) 官方自定义 TTS 音色包 (.nvp / .bin) 与 PyTorch (.pth) 转 ONNX 生成工坊脚本

功能一览：
  1. 调用麦克风实时录音 -> 生成奶读自定义音色包 (.nvp + 256维 speaker.bin):
     python tools/naidu_tts_maker.py mic --seconds 10 --name "我的专属声音"

  2. 导入本地音频文件 (.wav) -> 生成奶读自定义音色包 (.nvp + 256维 speaker.bin):
     python tools/naidu_tts_maker.py clone --audio sample.wav --name "旁白男声" --prompt "春风拂过山岗..."

  3. 将 VITS / Piper PyTorch 权重 (.pth + config.json) 打包为奶读可直接离线导入的 .zip (.onnx + tokens.txt):
     python tools/naidu_tts_maker.py pth2onnx --pth model.pth --config config.json --out my_voice_onnx.zip
"""

import argparse
import json
import math
import struct
import sys
import time
import wave
import zipfile
from pathlib import Path


def read_wav_mono_24k(wav_path: Path):
    with wave.open(str(wav_path), "rb") as wf:
        ch = wf.getnchannels()
        sr = wf.getframerate()
        sw = wf.getsampwidth()
        n = wf.getnframes()
        raw = wf.readframes(n)
    if sw != 2:
        raise ValueError("请提供 16-bit PCM WAV 音频（可先执行: ffmpeg -i input.mp3 -ac 1 -ar 24000 out.wav）")
    shorts = struct.unpack(f"<{n * ch}h", raw)
    mono = [sum(shorts[i:i + ch]) / (ch * 32768.0) for i in range(0, len(shorts), ch)]
    if sr != 24000 and len(mono) > 1:
        ratio = sr / 24000.0
        out_len = max(1, int(len(mono) / ratio))
        resampled = []
        for i in range(out_len):
            pos = i * ratio
            idx = min(int(pos), len(mono) - 1)
            nxt = min(idx + 1, len(mono) - 1)
            frac = pos - idx
            resampled.append(mono[idx] * (1.0 - frac) + mono[nxt] * frac)
        mono = resampled
        sr = 24000
    peak = max(0.001, max(abs(x) for x in mono))
    gain = min(6.0, 0.92 / peak)
    mono = [max(-1.0, min(1.0, x * gain)) for x in mono[: sr * 16]]
    return mono, sr


def write_wav_16bit(path: Path, samples, sr: int = 24000):
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(1)
        wf.setsampwidth(2)
        wf.setframerate(sr)
        ints = [max(-32767, min(32767, int(s * 32767.0))) for s in samples]
        wf.writeframes(struct.pack(f"<{len(ints)}h", *ints))


def compute_speaker_embedding_256(samples, sr: int = 24000):
    frame = int(sr * 0.032)
    min_lag, max_lag = max(16, sr // 360), max(32, sr // 75)
    f0s = []
    for pos in range(0, max(0, len(samples) - frame), frame):
        seg = samples[pos:pos + frame]
        e0 = sum(x * x for x in seg)
        if e0 / frame < 1e-3:
            continue
        best_lag, best_c = -1, 0.0
        for lag in range(min_lag, min(max_lag, frame - 8), 2):
            c = sum(seg[i] * seg[i + lag] for i in range(0, frame - lag, 2)) * 2.0 / e0
            if c > best_c:
                best_c, best_lag = c, lag
        if best_lag > 0 and best_c > 0.32:
            f0s.append(sr / float(best_lag))
    f0s.sort()
    pitch_hz = f0s[len(f0s) // 2] if f0s else 168.0
    pitch_mult = max(0.78, min(1.26, pitch_hz / 168.0))

    vec = [0.0] * 256
    step = max(1, (len(samples) - 256) // 32)
    valid = 0
    for f in range(32):
        base = min(f * step, max(0, len(samples) - 256))
        if base + 256 > len(samples):
            break
        valid += 1
        for k in range(128):
            omega = 2.0 * math.pi * (k + 1) / 256.0
            re = sum(samples[base + n] * math.cos(omega * n) for n in range(0, 256, 4))
            im = -sum(samples[base + n] * math.sin(omega * n) for n in range(0, 256, 4))
            mag = math.sqrt(re * re + im * im)
            vec[k] += math.log(1.0 + mag * 4.0)
            vec[128 + k] += re * 0.05
    denom = max(1, valid)
    vec = [v / denom for v in vec]
    norm = max(1e-5, math.sqrt(sum(v * v for v in vec)))
    vec = [(v / norm) * 2.5 for v in vec]
    vec[254] = pitch_hz / 200.0
    vec[255] = pitch_mult
    return vec, pitch_hz, pitch_mult


def build_nvp_pack(samples, sr: int, name: str, prompt: str, out_nvp: Path):
    vec, pitch_hz, pitch_mult = compute_speaker_embedding_256(samples, sr)
    tmp_wav = out_nvp.with_suffix(".prompt.tmp.wav")
    write_wav_16bit(tmp_wav, samples, sr)
    bin_bytes = struct.pack("<256f", *vec)
    out_nvp.with_suffix(".bin").write_bytes(bin_bytes)

    meta = {
        "id": f"voice_{int(time.time())}",
        "name": name,
        "subtitle": f"Python 工坊生成 · {len(samples)/sr:.1f}s · {int(pitch_hz)}Hz",
        "isBuiltIn": False,
        "language": "auto",
        "promptText": prompt,
        "pitchHz": pitch_hz,
        "pitchMultiplier": pitch_mult,
        "kokoroSpeakerId": 0 if pitch_hz >= 185 else 11,
        "durationSec": len(samples) / float(sr),
        "createdAt": int(time.time() * 1000),
    }
    with zipfile.ZipFile(out_nvp, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.writestr("voice_meta.json", json.dumps(meta, ensure_ascii=False, indent=2))
        zf.write(tmp_wav, "prompt.wav")
        zf.writestr("speaker.bin", bin_bytes)
    tmp_wav.unlink(missing_ok=True)
    print(f"[OK] 已生成奶读音色包: {out_nvp} 及 256 维声纹向量: {out_nvp.with_suffix('.bin')}")


def record_from_mic(seconds: int, out_wav: Path):
    try:
        import sounddevice as sd
    except ImportError:
        print("请先安装录音依赖: pip install sounddevice")
        sys.exit(1)
    sr = 24000
    print(f"开始麦克风录音 ({seconds} 秒)，请自然朗读一段句子...")
    rec = sd.rec(int(seconds * sr), samplerate=sr, channels=1, dtype="float32")
    sd.wait()
    samples = [float(x[0]) for x in rec]
    write_wav_16bit(out_wav, samples, sr)
    return samples, sr


def convert_pth_to_naidu_zip(pth_path: Path, config_path: Path, out_zip: Path):
    cfg = json.loads(config_path.read_text(encoding="utf-8"))
    symbols = cfg.get("symbols") or list((cfg.get("phoneme_id_map") or {}).keys())
    if not symbols:
        raise ValueError("config.json 中未找到 symbols 或 phoneme_id_map 词表字段")

    tokens_lines = []
    if "phoneme_id_map" in cfg:
        for sym, ids in cfg["phoneme_id_map"].items():
            if ids:
                tokens_lines.append(f"{sym} {ids[0]}")
    else:
        for idx, sym in enumerate(symbols):
            tokens_lines.append(f"{sym} {idx}")

    onnx_candidate = pth_path.with_suffix(".onnx")
    if not onnx_candidate.exists():
        print("请先使用对应训练仓库的 export_onnx.py 导出同目录 .onnx 文件，本工具将自动生成 tokens.txt 并封装为奶读离线包。")
        sys.exit(1)

    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED) as zf:
        zf.write(onnx_candidate, "model.onnx")
        zf.writestr("tokens.txt", "\n".join(tokens_lines) + "\n")
        zf.write(config_path, "model.onnx.json")
    print(f"[OK] 已生成奶读离线 ONNX 模型包: {out_zip}")


def main():
    parser = argparse.ArgumentParser(description="奶读 (NaiDu) TTS 音色克隆与 ONNX 模型打包工具")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_clone = sub.add_parser("clone", help="从 WAV 音频生成奶读 .nvp + .bin 音色包")
    p_clone.add_argument("--audio", required=True, type=Path)
    p_clone.add_argument("--name", default="自定义克隆音色")
    p_clone.add_argument("--prompt", default="")
    p_clone.add_argument("--out", default="my_cloned_voice.nvp", type=Path)

    p_mic = sub.add_parser("mic", help="调用电脑麦克风录制并生成奶读 .nvp + .bin 音色包")
    p_mic.add_argument("--seconds", default=10, type=int)
    p_mic.add_argument("--name", default="麦克风专属音色")
    p_mic.add_argument("--prompt", default="")
    p_mic.add_argument("--out", default="mic_cloned_voice.nvp", type=Path)

    p_pth = sub.add_parser("pth2onnx", help="打包 VITS / Piper 模型与词表为奶读 .zip 离线包")
    p_pth.add_argument("--pth", required=True, type=Path)
    p_pth.add_argument("--config", required=True, type=Path)
    p_pth.add_argument("--out", default="naidu_onnx_voice.zip", type=Path)

    args = parser.parse_args()
    if args.cmd == "clone":
        samples, sr = read_wav_mono_24k(args.audio)
        build_nvp_pack(samples, sr, args.name, args.prompt, args.out)
    elif args.cmd == "mic":
        tmp = Path("_mic_capture.wav")
        samples, sr = record_from_mic(args.seconds, tmp)
        build_nvp_pack(samples, sr, args.name, args.prompt, args.out)
        tmp.unlink(missing_ok=True)
    elif args.cmd == "pth2onnx":
        convert_pth_to_naidu_zip(args.pth, args.config, args.out)


if __name__ == "__main__":
    main()
