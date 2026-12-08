"""Make the official fixed-size YOLOX ONNX export accept any input size that is a multiple of 32."""
import onnx, sys
src, dst = sys.argv[1], sys.argv[2]
m = onnx.load(src)
g = m.graph
dims = g.input[0].type.tensor_type.shape.dim
dims[2].dim_param = "height"; dims[3].dim_param = "width"
out = g.output[0].type.tensor_type.shape.dim
out[1].dim_param = "anchors"
del g.value_info[:]
onnx.checker.check_model(m)
onnx.save(m, dst)
