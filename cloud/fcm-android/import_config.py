"""Generate ignored Android resources from a local Firebase client download."""
import json
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

PACKAGE = "com.xiaocan.sentinel.dual"


def resources(config):
    project = config["project_info"]
    client, = [item for item in config["client"]
               if item["client_info"]["android_client_info"]["package_name"] == PACKAGE]
    values = {
        "google_app_id": client["client_info"]["mobilesdk_app_id"],
        "google_api_key": client["api_key"][0]["current_key"],
        "gcm_defaultSenderId": project["project_number"],
        "project_id": project["project_id"],
    }
    if not all(isinstance(v, str) and v.strip() for v in values.values()):
        raise ValueError("Missing Firebase configuration")
    if not values["google_app_id"].startswith("1:" + project["project_number"] + ":android:"):
        raise ValueError("Android app does not belong to sender")
    root = ET.Element("resources")
    for name, value in values.items():
        ET.SubElement(root, "string", name=name, translatable="false").text = value
    return ET.tostring(root, encoding="utf-8")


if __name__ == "__main__":
    data = resources(json.loads(Path(sys.argv[1]).read_text(encoding="utf-8")))
    target = Path(__file__).parent / "local-res/values/firebase.xml"
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.exists() and target.read_bytes() != data:
        raise SystemExit("Different local Firebase configuration already exists")
    target.write_bytes(data)
