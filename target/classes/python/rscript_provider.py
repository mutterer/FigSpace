import base64
import os
import subprocess
import tempfile

import appose


def _ensure_r_home():
    if os.environ.get("R_HOME"):
        return
    try:
        r_home = subprocess.check_output(["R", "RHOME"], text=True).strip()
        if r_home:
            os.environ["R_HOME"] = r_home
    except Exception:
        # If this fails, rpy2/rpy2plus may still resolve R through PATH.
        pass


_ensure_r_home()


def _load_r_bridge():
    try:
        import rpy2plus.robjects as ro
        return ro
    except Exception:
        import rpy2.robjects as ro
        return ro


ro = _load_r_bridge()

panelW = max(1, int(panelW))
panelH = max(1, int(panelH))
figureDpi = max(1.0, float(figureDpi))

png_file = tempfile.NamedTemporaryFile(suffix=".png", delete=False)
png_path = png_file.name
png_file.close()
svg_file = tempfile.NamedTemporaryFile(suffix=".svg", delete=False)
svg_path = svg_file.name
svg_file.close()

try:
    ro.globalenv["panelW"] = panelW
    ro.globalenv["panelH"] = panelH
    ro.globalenv["figureDpi"] = figureDpi
    ro.globalenv["figSpacePngPath"] = png_path
    ro.globalenv["figSpaceSvgPath"] = svg_path

    ro.r("png(filename=figSpacePngPath, width=panelW, height=panelH, res=figureDpi)")

    user_code = """__USER_CODE__"""
    ro.r(user_code)

    ro.r("dev.off()")

    with open(png_path, "rb") as f:
        task.outputs["image_base64"] = base64.b64encode(f.read()).decode("ascii")

    ro.r("svg(filename=figSpaceSvgPath, width=panelW/figureDpi, height=panelH/figureDpi, pointsize=12)")
    ro.r(user_code)
    ro.r("dev.off()")

    with open(svg_path, "r", encoding="utf-8") as f:
        svg_text = f.read()
        svg_start = svg_text.find("<svg")
        if svg_start >= 0:
            svg_text = svg_text[svg_start:]
        task.outputs["svg_fragment"] = svg_text
finally:
    try:
        os.remove(png_path)
    except OSError:
        pass
    try:
        os.remove(svg_path)
    except OSError:
        pass
