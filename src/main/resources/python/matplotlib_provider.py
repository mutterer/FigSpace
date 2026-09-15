import base64
import io

import appose
import numpy  # required dependency for the managed environment
import pandas  # required dependency for the managed environment
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

panelW = max(1, int(panelW))
panelH = max(1, int(panelH))
figureDpi = max(1.0, float(figureDpi))

plt.close("all")
plt.figure()

__USER_CODE__

figure = matplotlib.pyplot.gcf()
figure.set_dpi(figureDpi)
figure.set_size_inches(panelW / figureDpi, panelH / figureDpi)

buffer = io.BytesIO()
figure.savefig(buffer, format="png", dpi=figureDpi, bbox_inches="tight")
buffer.seek(0)

task.outputs["image_base64"] = base64.b64encode(buffer.getvalue()).decode("ascii")

svg_buffer = io.StringIO()
figure.savefig(svg_buffer, format="svg", dpi=figureDpi, bbox_inches="tight")
svg_text = svg_buffer.getvalue()
svg_start = svg_text.find("<svg")
if svg_start >= 0:
	svg_text = svg_text[svg_start:]
task.outputs["svg_fragment"] = svg_text
