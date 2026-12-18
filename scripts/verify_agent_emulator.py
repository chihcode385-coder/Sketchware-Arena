#!/usr/bin/env python3
"""Fast static checks for AI Agent persistence, ARTEMIS bridge, and emulator overlays.

This complements (does not replace) Android's Gradle compilation in CI.
"""
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
FILES = [
    "app/src/main/java/pro/sketchware/ai/agent/AiAgentActivity.java",
    "app/src/main/java/pro/sketchware/ai/agent/AgentChat.java",
    "app/src/main/java/pro/sketchware/ai/agent/AgentWorkspace.java",
    "app/src/main/java/pro/sketchware/ai/agent/ArtemisConfig.java",
    "app/src/main/java/pro/sketchware/ai/agent/ArtemisApiClient.java",
    "app/src/main/java/pro/sketchware/ai/agent/AiAgentKeepAliveService.java",
    "app/src/main/java/pro/sketchware/emulator/EmulatorBubbleService.java",
    "app/src/main/java/pro/sketchware/activities/github/CloudEmulatorActivity.java",
    "app/src/main/java/pro/sketchware/blackbox/EmbeddedBlackBox.java",
    "app/src/main/java/pro/sketchware/blackbox/EmulatorAppsActivity.java",
    "app/src/main/java/mod/khaled/logcat/LogReaderActivity.java",
    "app/src/main/java/mod/khaled/logcat/LogReaderCaptureService.java",
    "app/src/main/java/pro/sketchware/activities/logcat/LogcatActivity.java",
    "app/src/main/java/pro/sketchware/activities/logcat/LogcatCaptureService.java",
    "app/src/main/java/com/besome/sketch/editor/manage/image/ProjectImagesFragment.java",
    "app/src/main/java/com/besome/sketch/editor/manage/common/AddResourceActivity.java",
]

def fail(message):
    print(f"FAIL: {message}", file=sys.stderr)
    raise SystemExit(1)

sources = {name: (ROOT / name).read_text(encoding="utf-8") for name in FILES}
values = ROOT / "app/src/main/res/values"
values_ar = ROOT / "app/src/main/res/values-ar"
for path in (ROOT / "app/src/main/AndroidManifest.xml", values / "strings.xml", values_ar / "strings.xml"):
    try:
        ET.parse(path)
    except ET.ParseError as exc:
        fail(f"invalid XML in {path.relative_to(ROOT)}: {exc}")

def string_names(folder):
    names = set()
    for xml in folder.glob("*.xml"):
        try:
            root = ET.parse(xml).getroot()
        except ET.ParseError:
            continue
        for node in root.iter("string"):
            name = node.attrib.get("name")
            if name:
                names.add(name)
    return names

base_strings = string_names(values)
arabic_strings = string_names(values_ar)
refs = set()
for name, source in sources.items():
    refs.update(re.findall(r"R\.string\.([A-Za-z0-9_]+)", source))
# Framework-provided Android string IDs are not app resources.
framework_strings = {"cancel", "ok"}
missing_base = sorted(refs - base_strings - framework_strings)
localized_required = {
    "ai_agent_queue_title", "ai_agent_queue_message", "ai_agent_queue_add", "ai_agent_queue_replace",
    "ai_agent_interrupted_notice", "ai_agent_resume", "ai_agent_discard", "ai_agent_recovery_discarded",
    "ai_agent_resuming_task", "ai_agent_workspace_recovery_failed", "ai_agent_recovery_missing_task",
    "ai_agent_recovery_queue_message", "ai_agent_recovery_new_first",
    "ai_artemis_settings", "ai_artemis_endpoint_hint", "ai_artemis_token_hint", "ai_artemis_device_hint", "ai_artemis_profile_hint",
    "ai_artemis_host_apk_hint", "ai_artemis_path_notice", "ai_artemis_test_connection", "ai_artemis_connection_ok",
    "ai_artemis_connection_failed", "ai_artemis_token_save_failed", "ai_artemis_configure_first",
    "ai_artemis_test_dialog_note", "ai_artemis_goal_hint", "ai_artemis_default_goal",
    "ai_artemis_default_goal_with_task", "ai_artemis_submit", "ai_artemis_submitting",
    "ai_artemis_task_submitted_title", "ai_artemis_task_submitted", "ai_artemis_open_console",
    "ai_artemis_submission_failed", "ai_artemis_check_latest", "ai_artemis_checking", "ai_artemis_result_title",
    "ai_artemis_result_failed", "ai_build_try_artemis", "ai_build_try_artemis_desc",
    "emulator_bubble_permission_skip", "emulator_bubble_permission_menu", "emulator_bubble_permission_open_failed",
    "logcat_start", "logcat_stop", "logcat_ready", "logcat_ready_message", "logcat_capture_notification_title",
    "logcat_capture_notification_text", "log_reader_start_capture", "log_reader_stop_capture",
    "log_reader_capture_title", "log_reader_capture_text", "image_manager_add_source_title",
    "image_manager_add_source_subtitle", "image_manager_choose_images", "image_manager_choose_images_desc",
    "image_manager_choose_folder", "image_manager_choose_folder_desc", "image_manager_folder_no_images",
    "image_manager_folder_import_failed", "msg_keep_this_screen_open_then",
}
missing_ar = sorted(localized_required - arabic_strings)
if missing_base:
    fail("missing default string resources: " + ", ".join(missing_base))
if missing_ar:
    fail("missing Arabic string resources: " + ", ".join(missing_ar))

manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
ns = "{http://schemas.android.com/apk/res/android}"
services = {node.get(ns + "name"): node for node in manifest.iter("service")}
for service_name in (
    "pro.sketchware.ai.agent.AiAgentKeepAliveService",
    "pro.sketchware.emulator.EmulatorBubbleService",
    "mod.khaled.logcat.LogReaderCaptureService",
    "pro.sketchware.activities.logcat.LogcatCaptureService",
):
    service = services.get(service_name)
    if service is None or service.get(ns + "foregroundServiceType") != "specialUse":
        fail(f"missing foreground special-use service declaration: {service_name}")

chat = sources["app/src/main/java/pro/sketchware/ai/agent/AgentChat.java"]
activity = sources["app/src/main/java/pro/sketchware/ai/agent/AiAgentActivity.java"]
workspace = sources["app/src/main/java/pro/sketchware/ai/agent/AgentWorkspace.java"]
api = sources["app/src/main/java/pro/sketchware/ai/agent/ArtemisApiClient.java"]
config = sources["app/src/main/java/pro/sketchware/ai/agent/ArtemisConfig.java"]
emulator_apps = sources["app/src/main/java/pro/sketchware/blackbox/EmulatorAppsActivity.java"]
cloud_emulator = sources["app/src/main/java/pro/sketchware/activities/github/CloudEmulatorActivity.java"]
reader_activity = sources["app/src/main/java/mod/khaled/logcat/LogReaderActivity.java"]
reader_service = sources["app/src/main/java/mod/khaled/logcat/LogReaderCaptureService.java"]
logcat_activity = sources["app/src/main/java/pro/sketchware/activities/logcat/LogcatActivity.java"]
logcat_service = sources["app/src/main/java/pro/sketchware/activities/logcat/LogcatCaptureService.java"]
image_manager = sources["app/src/main/java/com/besome/sketch/editor/manage/image/ProjectImagesFragment.java"]
add_resource = sources["app/src/main/java/com/besome/sketch/editor/manage/common/AddResourceActivity.java"]
workflow = (ROOT / ".github/workflows/build.yml").read_text(encoding="utf-8")
checks = {
    "durable execution checkpoint": '"execution_state"' in chat and "persistExecutionState(true)" in activity,
    "durable FIFO queue": '"pending_tasks"' in chat and "queuedTasks.add(job)" in activity,
    "non-destructive workspace recovery": "resumeExisting" in workspace and "deleteRecursive(d)" in workspace,
    "ARTEMIS submit endpoint": '"/api/run"' in api and '"session_id"' in api,
    "ARTEMIS request schema fields": all(f'"{key}"' in api for key in ("locked_app_package", "app_path", "device_serial", "profile")),
    "ARTEMIS explicitly documents host-side APK path": "does not upload the APK" in values.joinpath("strings.xml").read_text(encoding="utf-8"),
    "ARTEMIS status endpoint": '"/api/status"' in api,
    "Android Keystore encrypted bearer": "AndroidKeyStore" in config and "AES/GCM/NoPadding" in config,
    "ARTEMIS TLS for bearer token": '"https".equalsIgnoreCase(protocol)' in api,
    "explicit recovery UI after process death": "showInterruptedRunActions" in activity and "resumeInterruptedRun" in activity,
    "replace-or-append FIFO UX": "ai_agent_queue_add" in activity and "ai_agent_queue_replace" in activity,
    "overlay permission recovery menu": "emulator_bubble_permission_menu" in emulator_apps and "requestPermissionIfNeeded" in emulator_apps,
    "cloud screen suppresses floating overlay": "visibleActivities" in cloud_emulator and "EmulatorBubbleService.hide(this)" in cloud_emulator,
    "Sketchware Logcat capture is explicit and foreground": "LogReaderCaptureService.start(this)" in reader_activity and "LogReaderCaptureService.stop(this)" in reader_activity and "startForeground" in reader_service,
    "Android Logcat does not auto-start on page open": "startReading()" not in logcat_activity and "LogcatCaptureService.start(this, includeWarnings)" in logcat_activity,
    "Android Logcat capture survives activity destruction": "reader.stop()" not in logcat_activity and "startForeground" in logcat_service,
    "Image Manager FAB offers image and folder import": "OptionsBottomSheet" in image_manager and "OpenDocumentTree" in image_manager and "OpenMultipleDocuments" in image_manager,
    "folder images use existing editable add-resource flow": "picked_image_paths" in image_manager and "picked_image_paths" in add_resource and "imageExtensionForMime" in image_manager,
    "AI composer uses TextInputLayout-compatible layout params": "inputLayout.addView(taskInput, new LinearLayout.LayoutParams" in activity,
    "bubble show restarts its foreground service": "ContextCompat.startForegroundService(context, intent)" in sources["app/src/main/java/pro/sketchware/emulator/EmulatorBubbleService.java"] and "if (!foregroundStarted) startForegroundNow();" in sources["app/src/main/java/pro/sketchware/emulator/EmulatorBubbleService.java"],
    "Actions builds only the app release APK": "./gradlew assembleRelease --stacktrace" in workflow and "assembleDebug" not in workflow and "app-debug.apk" not in workflow and "flutter-template:" not in workflow,
}
for label, passed in checks.items():
    if not passed:
        fail(label)
    print("OK:", label)
print(f"OK: parsed manifest and default resources; {len(localized_required)} newly added strings have Arabic translations.")
