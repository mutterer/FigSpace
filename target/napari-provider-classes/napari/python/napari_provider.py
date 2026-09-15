import json
import os
import subprocess
import sys
import tempfile

import appose


request = {
    "filePath": str(filePath),
    "viewState": str(viewState),
    "panelW": int(panelW),
    "panelH": int(panelH),
}

with tempfile.TemporaryDirectory(prefix="fig-space-napari-") as temp_dir:
    runner_path = os.path.join(temp_dir, "napari_runner.py")
    input_path = os.path.join(temp_dir, "input.json")
    output_path = os.path.join(temp_dir, "output.json")

    with open(runner_path, "w", encoding="utf-8") as runner_file:
        runner_file.write(str(runnerScript))
    with open(input_path, "w", encoding="utf-8") as input_file:
        json.dump(request, input_file)

    # Appose executes task code on a worker thread. A separate interpreter is
    # required on macOS so Qt/AppKit creates the Napari window on its process's
    # true main thread.
    completed = subprocess.run(
        [sys.executable, runner_path, input_path, output_path],
        text=True,
        capture_output=True,
    )
    if completed.stdout:
        print(completed.stdout, end="")
    if completed.stderr:
        print(completed.stderr, end="", file=sys.stderr)
    if completed.returncode != 0:
        raise RuntimeError("Napari process exited with code %d" % completed.returncode)
    if not os.path.isfile(output_path):
        raise RuntimeError("Napari process returned no output")

    with open(output_path, "r", encoding="utf-8") as output_file:
        result = json.load(output_file)

task.outputs["image_base64"] = result.get("image_base64", "")
task.outputs["view_state"] = result.get("view_state", "")
