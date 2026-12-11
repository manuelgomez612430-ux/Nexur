"""
Identidad sonora GoMezMart: sonidos sintetizados desde cero (sin muestras de terceros).

Timbre propio: "campana morada" = FM suave (cuerpo tipo marimba) + parcial de vidrio,
con una cola corta de reverberación. Todos los sonidos usan notas de la misma
armonía (Re mayor abierta: Re, Fa#, La, Si, Mi), así suenan como una familia.

Uso: python3 gen.py OUT_DIR
"""
import sys
import wave
import numpy as np

SR = 44100
rng = np.random.default_rng(20261211)  # semilla fija: mismo resultado en cada corrida

NOTE = {
    "F5": 698.46, "D5": 587.33, "FS5": 739.99, "A5": 880.00, "B5": 987.77,
    "D6": 1174.66, "E6": 1318.51, "FS6": 1479.98, "A6": 1760.00,
    "B6": 1975.53, "D7": 2349.32, "E7": 2637.02, "FS7": 2959.96,
}


def buf(seconds):
    return np.zeros(int(SR * seconds))


def bell(f, dur=0.9, amp=1.0, bright=1.0, decay=5.5):
    """Campana morada: FM cálida + parcial inarmónico tipo marimba + brillo de vidrio."""
    t = np.arange(int(SR * dur)) / SR
    attack = np.minimum(1.0, t / 0.003)
    env = attack * np.exp(-t * decay)
    index = 2.0 * bright * np.exp(-t * 9.0)
    body = np.sin(2 * np.pi * f * t + index * np.sin(2 * np.pi * f * t))
    warm = 0.5 * np.sin(2 * np.pi * f * 1.0017 * t + 0.6 * index * np.sin(2 * np.pi * f * t))
    marimba = 0.22 * np.sin(2 * np.pi * f * 2.76 * t) * np.exp(-t * 16.0)
    glass = 0.10 * bright * np.sin(2 * np.pi * f * 4.07 * t) * np.exp(-t * 26.0)
    return amp * env * (body + warm + marimba + glass) / 1.6


def shimmer(dur=0.35, amp=0.15, decay=14.0):
    """Brillo de monedas: ruido filtrado hacia agudos con caída rápida."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    noise = rng.standard_normal(n)
    hp = np.diff(np.diff(noise, prepend=0), prepend=0)  # paso alto simple (2 veces)
    hp /= np.max(np.abs(hp)) + 1e-9
    # modulación granular, suena a destellos y no a soplido
    grains = (np.sin(2 * np.pi * 37 * t) > 0.2).astype(float) * 0.6 + 0.4
    return amp * hp * np.exp(-t * decay) * grains


def glide(f0, f1, dur=0.08, amp=0.8):
    """Pop ascendente (mensaje enviado)."""
    n = int(SR * dur)
    t = np.arange(n) / SR
    f = f0 * (f1 / f0) ** (t / dur)
    phase = 2 * np.pi * np.cumsum(f) / SR
    env = np.minimum(1.0, t / 0.002) * np.exp(-t * 38.0)
    return amp * env * np.sin(phase)


def place(out, sig, at):
    i = int(SR * at)
    end = min(len(out), i + len(sig))
    out[i:end] += sig[: end - i]
    return out


def reverb(x, wet=0.16, length=0.55, decay=0.16):
    n = int(SR * length)
    t = np.arange(n) / SR
    ir = rng.standard_normal(n) * np.exp(-t / decay)
    k = 24  # suaviza la cola (más oscura, menos siseo)
    ir = np.convolve(ir, np.ones(k) / k, mode="same")
    ir /= np.sqrt(np.sum(ir ** 2)) + 1e-9
    size = len(x) + n
    nfft = 1 << (size - 1).bit_length()
    y = np.fft.irfft(np.fft.rfft(x, nfft) * np.fft.rfft(ir, nfft), nfft)[:size]
    dry = np.concatenate([x, np.zeros(n)])
    return dry + wet * y


def finish(x, peak_db=-1.0, tail_db=-60.0):
    x = x - np.mean(x)
    # recorta silencio final
    thr = np.max(np.abs(x)) * 10 ** (tail_db / 20)
    idx = np.where(np.abs(x) > thr)[0]
    x = x[: (idx[-1] + 1) if len(idx) else len(x)]
    fade = int(SR * 0.04)
    x[-fade:] *= np.linspace(1, 0, fade) ** 2
    x[: int(SR * 0.001)] *= np.linspace(0, 1, int(SR * 0.001))
    x = x / (np.max(np.abs(x)) + 1e-9) * 10 ** (peak_db / 20)
    return x


def save(path, x):
    data = (np.clip(x, -1, 1) * 32767).astype("<i2")
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(data.tobytes())


# ---------------------------------------------------------------- notificaciones
def notif_mensaje():
    o = buf(1.0)
    place(o, bell(NOTE["A5"], 0.6, 0.75, bright=0.7, decay=7), 0.0)
    place(o, bell(NOTE["D6"], 0.8, 1.0, bright=0.8, decay=6), 0.09)
    return finish(reverb(o, wet=0.12))


def notif_pedido():
    o = buf(1.3)
    for at, n, a in [(0.0, "D5", 0.7), (0.085, "FS5", 0.75), (0.17, "A5", 0.85), (0.28, "D6", 1.0)]:
        place(o, bell(NOTE[n], 0.9, a, bright=1.0, decay=5.5), at)
    return finish(reverb(o))


def notif_venta():
    o = buf(1.2)
    place(o, bell(NOTE["D5"], 0.5, 0.45, bright=0.6, decay=9), 0.0)
    place(o, bell(NOTE["B6"], 0.6, 0.9, bright=1.4, decay=8), 0.0)
    place(o, bell(NOTE["E7"], 0.9, 1.0, bright=1.4, decay=5.5), 0.07)
    place(o, shimmer(0.45, 0.22), 0.06)
    place(o, bell(NOTE["D7"], 0.5, 0.35, bright=1.2, decay=9), 0.22)
    place(o, bell(NOTE["FS7"], 0.5, 0.25, bright=1.2, decay=10), 0.30)
    return finish(reverb(o, wet=0.14))


def logo(o, start=0.0, amp=1.0):
    """Firma sonora GoMezMart: Re - La - Fa# abiertos y un destello en La."""
    for at, n, a in [(0.0, "D5", 0.75), (0.11, "A5", 0.85), (0.22, "FS6", 1.0)]:
        place(o, bell(NOTE[n], 1.2, a * amp, bright=0.9, decay=3.8), start + at)
    place(o, bell(NOTE["A6"], 1.2, 0.55 * amp, bright=1.3, decay=4.5), start + 0.36)
    place(o, shimmer(0.4, 0.08 * amp, decay=10), start + 0.36)
    return o


def notif_comunicado():
    o = buf(2.0)
    logo(o)
    return finish(reverb(o, wet=0.2))


def notif_aviso():
    o = buf(1.3)
    place(o, bell(NOTE["D6"], 1.0, 0.8, bright=0.5, decay=4.5), 0.0)
    place(o, bell(NOTE["A6"], 1.0, 0.45, bright=0.5, decay=4.5), 0.0)
    place(o, bell(NOTE["FS6"], 1.0, 0.6, bright=0.6, decay=5), 0.14)
    return finish(reverb(o, wet=0.18))


def notif_recordatorio():
    o = buf(1.5)
    place(o, bell(NOTE["FS6"], 0.7, 1.0, bright=0.8, decay=7), 0.0)
    place(o, bell(NOTE["D6"], 0.7, 0.85, bright=0.8, decay=7), 0.15)
    place(o, bell(NOTE["FS6"], 0.7, 0.9, bright=0.8, decay=7), 0.42)
    place(o, bell(NOTE["D6"], 0.9, 0.75, bright=0.8, decay=5), 0.57)
    return finish(reverb(o, wet=0.14))


# ---------------------------------------------------------------- dentro de la app
def app_escaneo():
    o = buf(0.3)
    place(o, bell(NOTE["A6"], 0.25, 1.0, bright=1.2, decay=22), 0.0)
    return finish(o, peak_db=-4.0)


def app_error():
    o = buf(0.6)
    place(o, bell(NOTE["A5"], 0.35, 0.9, bright=0.3, decay=12), 0.0)
    place(o, bell(NOTE["F5"], 0.45, 1.0, bright=0.3, decay=9), 0.11)
    return finish(reverb(o, wet=0.08), peak_db=-5.0)


def app_enviado():
    o = buf(0.3)
    place(o, glide(520, 1250, 0.09, 1.0), 0.0)
    place(o, bell(NOTE["D7"], 0.15, 0.25, bright=0.6, decay=30), 0.045)
    return finish(o, peak_db=-8.0)


def app_exito():
    o = buf(0.9)
    for at, n, a in [(0.0, "D6", 0.75), (0.06, "FS6", 0.85), (0.12, "A6", 1.0)]:
        place(o, bell(NOTE[n], 0.6, a, bright=1.0, decay=7.5), at)
    return finish(reverb(o, wet=0.14), peak_db=-4.0)


def app_dinero():
    o = buf(0.8)
    place(o, bell(NOTE["B6"], 0.4, 0.85, bright=1.4, decay=11), 0.0)
    place(o, bell(NOTE["E7"], 0.6, 1.0, bright=1.4, decay=8), 0.06)
    place(o, shimmer(0.3, 0.2, decay=18), 0.05)
    return finish(reverb(o, wet=0.1), peak_db=-4.0)


def app_estado():
    o = buf(0.7)
    place(o, bell(NOTE["FS6"], 0.45, 0.8, bright=0.8, decay=9), 0.0)
    place(o, bell(NOTE["A6"], 0.55, 1.0, bright=0.8, decay=8), 0.08)
    return finish(reverb(o, wet=0.12), peak_db=-5.0)


def app_celebracion():
    o = buf(2.6)
    logo(o)
    # acorde que florece
    for n, a in [("D5", 0.35), ("A5", 0.3), ("D6", 0.3), ("FS6", 0.25)]:
        place(o, bell(NOTE[n], 1.8, a, bright=0.5, decay=2.2), 0.5)
    # cascada de destellos
    for i, n in enumerate(["D7", "B6", "A6", "FS6", "E7", "D7"]):
        place(o, bell(NOTE[n], 0.4, 0.28 - i * 0.02, bright=1.3, decay=12), 0.55 + i * 0.075)
    place(o, shimmer(0.7, 0.08, decay=5), 0.5)
    return finish(reverb(o, wet=0.22), peak_db=-2.5)


SOUNDS = {
    "gm_notif_mensaje": notif_mensaje,
    "gm_notif_pedido": notif_pedido,
    "gm_notif_venta": notif_venta,
    "gm_notif_comunicado": notif_comunicado,
    "gm_notif_aviso": notif_aviso,
    "gm_notif_recordatorio": notif_recordatorio,
    "gm_app_escaneo": app_escaneo,
    "gm_app_error": app_error,
    "gm_app_enviado": app_enviado,
    "gm_app_exito": app_exito,
    "gm_app_dinero": app_dinero,
    "gm_app_estado": app_estado,
    "gm_app_celebracion": app_celebracion,
}

if __name__ == "__main__":
    out = sys.argv[1]
    for name, fn in SOUNDS.items():
        x = fn()
        save(f"{out}/{name}.wav", x)
        print(f"{name}: {len(x) / SR:.2f} s")
