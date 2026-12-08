"""OpenCV image helpers that support Unicode paths on Windows."""

import cv2
import numpy as np


def imread_gray(path, flags=cv2.IMREAD_GRAYSCALE):
    data = np.fromfile(path, dtype=np.uint8)
    if data.size == 0:
        return None
    return cv2.imdecode(data, flags)
