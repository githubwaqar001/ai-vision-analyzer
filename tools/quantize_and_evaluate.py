"""Reference YOLOX pre/post-processing, int8 quantisation and a small accuracy check on COCO128.

Usage: quantize_and_evaluate.py quantise <float.onnx> <int8.onnx>
       quantize_and_evaluate.py <input size> <model.onnx>...
Calibration uses the first 96 images, so the last 32 are the ones quantisation never saw.
"""
import glob, os, sys, time, numpy as np, onnx, onnxruntime as ort, cv2
from onnxruntime.quantization import quantize_static, CalibrationDataReader, QuantFormat, QuantType, CalibrationMethod
from onnxruntime.quantization.shape_inference import quant_pre_process

ROOT = os.environ.get("COCO128_ROOT", ".")  # folder containing data/coco/coco128 or coco128/
CLASSES = [0, 1, 2, 3, 5, 7]  # person bicycle car motorcycle bus truck
IMAGES = sorted(glob.glob(f"{ROOT}/**/coco128/images/train2017/*.jpg", recursive=True))

def preprocess(img, size):
    r = min(size / img.shape[0], size / img.shape[1])
    pad = np.full((size, size, 3), 114, np.uint8)
    nh, nw = int(img.shape[0] * r), int(img.shape[1] * r)
    pad[:nh, :nw] = cv2.resize(img, (nw, nh), interpolation=cv2.INTER_LINEAR)
    return pad.transpose(2, 0, 1)[None].astype(np.float32), r

def decode(out, size, r, conf, iou=0.5):
    grids, strides = [], []
    for s in (8, 16, 32):
        n = size // s
        xv, yv = np.meshgrid(np.arange(n), np.arange(n))
        grids.append(np.stack((xv, yv), 2).reshape(-1, 2)); strides.append(np.full((n * n, 1), s))
    g, s = np.concatenate(grids), np.concatenate(strides)
    xy = (out[:, :2] + g) * s; wh = np.exp(out[:, 2:4]) * s
    scores = out[:, 4:5] * out[:, 5:]
    cls = scores.argmax(1); sc = scores.max(1)
    keep = (sc >= conf) & np.isin(cls, CLASSES)
    boxes = np.concatenate([xy - wh / 2, xy + wh / 2], 1)[keep] / r
    cls, sc = cls[keep], sc[keep]
    res = []
    for c in np.unique(cls):
        idx = np.where(cls == c)[0]
        idx = idx[np.argsort(-sc[idx])]
        while len(idx):
            i = idx[0]; res.append((int(c), float(sc[i]), boxes[i]))
            rest = idx[1:]
            idx = rest[iou_mat(boxes[i:i+1], boxes[rest])[0] <= iou] if len(rest) else rest
    return res

def iou_mat(a, b):
    lt = np.maximum(a[:, None, :2], b[None, :, :2]); rb = np.minimum(a[:, None, 2:], b[None, :, 2:])
    inter = np.prod(np.clip(rb - lt, 0, None), 2)
    area = lambda x: np.prod(x[:, 2:] - x[:, :2], 1)
    return inter / (area(a)[:, None] + area(b)[None] - inter + 1e-9)

def labels(path, w, h):
    p = path.replace("/images/", "/labels/").replace(".jpg", ".txt")
    out = []
    if os.path.exists(p):
        for line in open(p):
            c, cx, cy, bw, bh = map(float, line.split()[:5])
            out.append((int(c), np.array([(cx - bw / 2) * w, (cy - bh / 2) * h, (cx + bw / 2) * w, (cy + bh / 2) * h])))
    return out

def evaluate(model, size):
    sess = ort.InferenceSession(model, providers=["CPUExecutionProvider"])
    dets = {c: [] for c in CLASSES}; gts = {c: {} for c in CLASSES}; t = 0.0
    for i, p in enumerate(IMAGES):
        img = cv2.imread(p); x, r = preprocess(img, size)
        t0 = time.time(); out = sess.run(None, {"images": x})[0][0]; t += time.time() - t0
        for c, b in labels(p, img.shape[1], img.shape[0]):
            if c in CLASSES: gts[c].setdefault(i, []).append(b)
        for c, s, b in decode(out, size, r, 0.01, 0.65):
            dets[c].append((s, i, b))
    aps = {}
    for c in CLASSES:
        npos = sum(len(v) for v in gts[c].values())
        if not npos: continue
        used, tp = {}, []
        for s, i, b in sorted(dets[c], key=lambda d: -d[0]):
            g = gts[c].get(i, [])
            ok = 0
            if g:
                ious = iou_mat(b[None], np.stack(g))[0]
                for j in np.argsort(-ious):
                    if ious[j] < 0.5: break
                    if (i, j) not in used: used[(i, j)] = 1; ok = 1; break
            tp.append(ok)
        tp = np.cumsum(tp); fp = np.arange(1, len(tp) + 1) - tp
        rec = tp / npos; prec = tp / np.maximum(tp + fp, 1)
        aps[c] = (float(np.mean([prec[rec >= v].max() if np.any(rec >= v) else 0 for v in np.linspace(0, 1, 101)])), npos)
    return aps, 1000 * t / len(IMAGES)

class Reader(CalibrationDataReader):
    def __init__(self, size): self.it = iter(IMAGES[:96]); self.size = size
    def get_next(self):
        p = next(self.it, None)
        return None if p is None else {"images": preprocess(cv2.imread(p), self.size)[0]}

def quantise(src, dst, size=416):
    pre = "/tmp/pre.onnx"
    from onnx import version_converter
    onnx.save(version_converter.convert_version(onnx.load(src), 13), "/tmp/op13.onnx")  # per-channel Q/DQ needs opset 13
    quant_pre_process("/tmp/op13.onnx", pre, skip_symbolic_shape=True)
    m = onnx.load(pre)
    # keep the final prediction layers and everything after them in float: quantising them destroys box precision
    inits = {i.name: i for i in m.graph.initializer}
    pred = {n.name for n in m.graph.node if n.op_type == "Conv" and n.input[1] in inits and inits[n.input[1]].dims[0] in (1, 4, 80) and inits[n.input[1]].dims[2] == 1}
    outs = {o for n in m.graph.node if n.name in pred for o in n.output}
    exclude = set(pred)
    for n in m.graph.node:  # graph is topologically sorted
        if any(i in outs for i in n.input):
            exclude.add(n.name); outs.update(n.output)
    print("excluding", len(exclude), "nodes; prediction convs", len(pred))
    quantize_static(pre, dst, Reader(size), quant_format=QuantFormat.QDQ, per_channel=True,
                    activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8,
                    nodes_to_exclude=list(exclude), calibrate_method=CalibrationMethod.MinMax)

if __name__ == "__main__":
    if sys.argv[1] == "quantise": quantise(sys.argv[2], sys.argv[3])
    else:
        for model in sys.argv[2:]:
            size = int(sys.argv[1])
            aps, ms = evaluate(model, size)
            m50 = np.mean([a for a, _ in aps.values()])
            print(f"{os.path.basename(model):28s} size={size} mAP50={m50:.3f} " + " ".join(f"{c}:{a:.2f}({n})" for c, (a, n) in aps.items()) + f"  {ms:.0f}ms {os.path.getsize(model)/1e6:.1f}MB")
