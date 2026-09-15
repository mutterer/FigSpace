import base64
import io
import json
import os
import sys

import napari
from PIL import Image
from qtpy.QtCore import QEvent, QObject, QTimer
from qtpy.QtGui import QAction, QKeySequence
from qtpy.QtWidgets import QApplication, QPushButton


def _json_value(value):
    if value is None or isinstance(value, (bool, int, float, str)):
        return value
    if hasattr(value, "tolist"):
        return _json_value(value.tolist())
    if isinstance(value, (list, tuple)):
        return [_json_value(item) for item in value]
    if isinstance(value, dict):
        return {str(key): _json_value(item) for key, item in value.items()}
    if hasattr(value, "value"):
        return _json_value(value.value)
    if hasattr(value, "name"):
        return str(value.name)
    return str(value)


def _read_attr(owner, name):
    try:
        return _json_value(getattr(owner, name))
    except Exception:
        return None


def _capture_state(viewer):
    state = {
        "theme": _read_attr(viewer, "theme"),
        "camera": {},
        "dims": {},
        "grid": {},
        "scale_bar": {},
        "axes": {},
        "layers": [],
    }
    for name in ("center", "zoom", "angles", "perspective"):
        state["camera"][name] = _read_attr(viewer.camera, name)
    for name in ("current_step", "order", "axis_labels", "ndisplay"):
        state["dims"][name] = _read_attr(viewer.dims, name)
    for name in ("enabled", "stride", "shape"):
        state["grid"][name] = _read_attr(viewer.grid, name)
    for name in ("visible", "colored", "ticks", "position", "font_size", "unit"):
        state["scale_bar"][name] = _read_attr(viewer.scale_bar, name)
    for name in ("visible", "colored", "dashed", "labels", "arrows"):
        state["axes"][name] = _read_attr(viewer.axes, name)

    layer_attributes = (
        "name", "visible", "opacity", "blending", "scale", "translate",
        "rotate", "shear", "affine", "colormap", "contrast_limits", "gamma",
        "interpolation2d", "interpolation3d", "rendering", "depiction",
        "iso_threshold", "attenuation", "projection_mode", "selected_label",
        "brush_size", "contour", "n_edit_dimensions", "mode", "symbol",
        "size", "face_color", "border_color", "edge_color",
    )
    for layer in viewer.layers:
        layer_state = {"type": layer.__class__.__name__}
        for name in layer_attributes:
            value = _read_attr(layer, name)
            if value is not None:
                layer_state[name] = value
        state["layers"].append(layer_state)
    return state


def _set_attr(owner, name, value):
    if value is None or not hasattr(owner, name):
        return
    try:
        setattr(owner, name, value)
    except Exception:
        pass


def _restore_state(viewer, raw_state):
    if not raw_state:
        return
    try:
        state = json.loads(raw_state)
    except Exception:
        return

    _set_attr(viewer, "theme", state.get("theme"))
    for component_name in ("camera", "dims", "grid", "scale_bar", "axes"):
        component = getattr(viewer, component_name, None)
        values = state.get(component_name, {})
        if component is None or not isinstance(values, dict):
            continue
        for name, value in values.items():
            _set_attr(component, name, value)

    saved_layers = state.get("layers", [])
    for index, layer in enumerate(viewer.layers):
        if index >= len(saved_layers) or not isinstance(saved_layers[index], dict):
            break
        for name, value in saved_layers[index].items():
            if name != "type":
                _set_attr(layer, name, value)


def _resize_canvas(viewer, width, height):
    canvas = viewer.window._qt_viewer.canvas
    native = canvas.native
    window = viewer.window._qt_window
    # Resize the outer window by the measured canvas difference. Resizing the
    # canvas widget itself is immediately overridden by QMainWindow's layout.
    for _ in range(4):
        QApplication.processEvents()
        delta_w = width - native.width()
        delta_h = height - native.height()
        if abs(delta_w) <= 1 and abs(delta_h) <= 1:
            break
        window.resize(
            max(window.minimumWidth(), window.width() + delta_w),
            max(window.minimumHeight(), window.height() + delta_h),
        )
    QApplication.processEvents()


def _screenshot_png(viewer, width, height):
    # Capture the canvas at its current dimensions so the screenshot has the
    # same field of view the user composed. Passing size= here changes the
    # temporary canvas dimensions, particularly on HiDPI displays.
    rgba = viewer.screenshot(canvas_only=True, flash=False)
    image = Image.fromarray(rgba)
    if image.width > width or image.height > height:
        image.thumbnail((width, height), Image.Resampling.LANCZOS)
    output = io.BytesIO()
    image.save(output, format="PNG")
    return base64.b64encode(output.getvalue()).decode("ascii")


with open(sys.argv[1], "r", encoding="utf-8") as input_file:
    request = json.load(input_file)

source_path = os.path.abspath(os.path.expanduser(str(request.get("filePath", "")).strip()))
saved_state = str(request.get("viewState", "")).strip()
width = max(1, int(request.get("panelW", 1)))
height = max(1, int(request.get("panelH", 1)))

if not os.path.exists(source_path):
    raise FileNotFoundError("Napari source does not exist: %s" % source_path)

viewer = napari.Viewer(title="Fig Space - Napari")
if source_path.lower().endswith((".lsm", ".mdb")):
    # LSM is TIFF-based, so force Bio-Formats rather than allowing a generic
    # TIFF reader to claim it and flatten or misinterpret C/Z/T dimensions.
    viewer.open(source_path, plugin="napari-bioformats")
else:
    viewer.open(source_path)
_restore_state(viewer, saved_state)
_resize_canvas(viewer, width, height)

result = {"image": "", "state": saved_state}
closing = {"value": False}


def _capture_current_view():
    if result["image"]:
        return
    result["state"] = json.dumps(_capture_state(viewer), separators=(",", ":"))
    result["image"] = _screenshot_png(viewer, width, height)


def _send_to_fig_space():
    if closing["value"]:
        return
    closing["value"] = True
    _capture_current_view()
    QTimer.singleShot(0, viewer.close)


class _CloseListener(QObject):
    def eventFilter(self, watched, event):
        if event.type() == QEvent.Type.Close:
            _capture_current_view()
        elif event.type() == QEvent.Type.Resize:
            try:
                send_button.move(max(8, watched.width() - send_button.width() - 18), 8)
            except NameError:
                pass
        return False


qt_window = viewer.window._qt_window
close_listener = _CloseListener(qt_window)
qt_window.installEventFilter(close_listener)

send_button = QPushButton("Send current view to Fig Space", qt_window)
send_button.setToolTip("Capture this view and return it to the selected Fig Space panel")
send_button.adjustSize()
send_button.move(max(8, qt_window.width() - send_button.width() - 18), 8)
send_button.raise_()
send_button.show()
send_button.clicked.connect(_send_to_fig_space)

send_action = QAction("Send current view to Fig Space", qt_window)
send_action.setShortcut(QKeySequence("Ctrl+Return"))
send_action.triggered.connect(_send_to_fig_space)
qt_window.addAction(send_action)

napari.run()

if not result["image"]:
    raise RuntimeError("Napari closed before the current view could be captured")

with open(sys.argv[2], "w", encoding="utf-8") as output_file:
    json.dump(
        {"image_base64": result["image"], "view_state": result["state"]},
        output_file,
        separators=(",", ":"),
    )
