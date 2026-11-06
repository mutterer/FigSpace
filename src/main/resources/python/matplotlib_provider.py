import base64
import io

def _fig_space_debug(message):
    if figSpaceDebug:
        task.update(message="[Fig_Space Matplotlib Python] " + message)


import sys
_fig_space_debug("Python=" + sys.version + "; executable=" + sys.executable)
_fig_space_debug("Importing appose, numpy, pandas and matplotlib")

import appose
import numpy  # required dependency for the managed environment
import pandas  # required dependency for the managed environment
import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt

_fig_space_debug("Imports complete; matplotlib=" + matplotlib.__version__
                 + "; backend=" + str(matplotlib.get_backend())
                 + "; numpy=" + numpy.__version__ + "; pandas=" + pandas.__version__)

panelW = max(1, int(panelW))
panelH = max(1, int(panelH))
figureDpi = max(1.0, float(figureDpi))

plt.close("all")
plt.figure()

_fig_space_debug("Executing user code")

__USER_CODE__

_fig_space_debug("User code completed; figure numbers=" + str(plt.get_fignums()))

figure = matplotlib.pyplot.gcf()
figure.set_dpi(figureDpi)
figure.set_size_inches(panelW / figureDpi, panelH / figureDpi)

_fig_space_debug("Rendering PNG; size=" + str(figure.get_size_inches())
                 + "; DPI=" + str(figure.dpi) + "; axes=" + str(len(figure.axes)))

buffer = io.BytesIO()
figure.savefig(buffer, format="png", dpi=figureDpi, bbox_inches="tight")
buffer.seek(0)

task.outputs["image_base64"] = base64.b64encode(buffer.getvalue()).decode("ascii")

_fig_space_debug("PNG output assigned; bytes=" + str(buffer.getbuffer().nbytes))
_fig_space_debug("Rendering SVG")

svg_buffer = io.StringIO()
figure.savefig(svg_buffer, format="svg", dpi=figureDpi, bbox_inches="tight")
svg_text = svg_buffer.getvalue()
svg_start = svg_text.find("<svg")
if svg_start >= 0:
	svg_text = svg_text[svg_start:]
task.outputs["svg_fragment"] = svg_text

_fig_space_debug("SVG output assigned; characters=" + str(len(svg_text)) + "; task script complete")
