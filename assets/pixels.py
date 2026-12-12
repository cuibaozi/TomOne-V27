from typing import Tuple
import numpy as np
from PIL import Image

W, H = 256, 128
EYE_CENTERS = [(64.0, 64.0), (192.0, 64.0)]

# Precompute coordinate grids for fast, crisp vectorized AA rendering
YY, XX = np.mgrid[0:H, 0:W].astype(np.float32)

def lerp_rgb(c1: Tuple[float, float, float], c2: Tuple[float, float, float], t: float) -> Tuple[float, float, float]:
    t = max(0.0, min(1.0, t))
    return (
        c1[0] + (c2[0] - c1[0]) * t,
        c1[1] + (c2[1] - c1[1]) * t,
        c1[2] + (c2[2] - c1[2]) * t,
    )

def buf_to_image(buf: np.ndarray) -> Image.Image:
    arr = np.clip(buf, 0.0, 255.0).astype(np.uint8)
    return Image.fromarray(arr)
