# GitHub repository file editor (task 174)

## Behavior

- Tap a regular repository file to open a dedicated Sora editor. Folders still navigate; long press still offers download/open on GitHub and, with write access, rename/delete.
- The editor fetches current metadata from the displayed branch, then downloads that exact blob SHA. Only strict UTF-8 text up to 1 MiB is accepted. Binary/control-character files, malformed UTF-8, symlinks and submodules are rejected; the browser's download action remains available. Unknown text extensions use plain text; Java/Kotlin/XML/web/Dart receive existing syntax highlighting where supported.
- Writable repositories offer **Commit to GitHub** and a commit message. This uses GitHub's Contents API with the expected original SHA and exact branch. It does not silently overwrite a changed remote file or force-push. The next successful response SHA becomes the expected version for subsequent edits.
- Read-only repository browsing remains read-only even for the signed-in user. Server-side permissions and branch protection still apply.
- Unchanged text does not create a commit. While a request is in flight editing/save/reload/back are guarded. Failures do not advance the baseline or discard the draft. Conflict/branch-rule errors explain copying the draft before a reload. Reload requires confirmation when edits exist, and only replaces them after a successful fetch. Back warns before discarding unsaved edits.
- A ViewModel retains the draft and in-flight operation across Activity recreation without retaining Activity/View objects. This is NOT durable draft storage: OS process death, force-stop or leaving after discard can lose unsaved work.
- The browser refreshes after the editor reports a confirmed commit. Sora is released when the Activity is destroyed. The editor Activity is not exported.
- A network timeout can be ambiguous: the server might have accepted a write even though its response was lost. The UI reports that success was not confirmed; copy the draft and reload to check. Never assume a failed response proves no server change.
- No Sketchub account/publishing/UI modifications are part of this task.

## Tests

`GitHubFileEditorTest.java` compiles the **actual** `GitHubTextFile`, `GitHubClient` and `GitHubFileEditorModel`. The small `stubs/` replace only Android URI/Base64/main-thread/lifecycle plumbing for a JVM test. A real OkHttp interceptor scripts API responses, inspects exact methods/URLs/JSON, and never contacts a GitHub account. Reflection injects test dependencies into the existing final client to avoid widening production visibility.

Provide a JVM compile classpath containing Android API classes, AndroidX annotations, JSON-java, OkHttp JVM 5.5.0, Okio JVM 3.18.2 and Kotlin stdlib. Compile test stubs and the three production classes plus the test into a separate output directory. Run `pro.sketchware.activities.github.GitHubFileEditorTest` with that output directory FIRST on the runtime classpath. Do not compile the stubs into the Android application. The fixture uses Java 17 features; any Java 17+ compiler or equivalent ECJ is suitable.

Coverage: UTF-8/Arabic/emoji/BOM/CRLF/empty/trailing-newline round trips; malformed encodings, invalid surrogates, binary controls and byte/response bounds; exact branch/path encoding and pinned blobs; expected SHA and base64 uploads; repeated saves/new SHA; read-only/no-op/duplicate-save guards; HTTP 401/403/409/422 and offline failures; failed reload draft preservation; successful latest-version reload; retained model initialization.

`python tools/tests/github_editor_ui_test.py` checks source/XML wiring only. Also rerun the existing Sketchub import, clipboard and project-manager static regression checks. A compile against extracted Android/application APIs uses a generated binding stub locally; GitHub Actions is the authoritative full Android resource/binding/APK build.

## Manual device/account checklist (not executed by JVM/static tests)

1. Open a writable repo on a non-default branch containing slash/space/Unicode file names. Tap a folder and a small UTF-8 text file; check title, branch/path and text, keyboard sizing, light/dark and Arabic UI.
2. Edit, undo/redo, commit with a custom message; verify GitHub content/branch/history and repeat save. Back to browser should refresh file metadata.
3. Change the same file remotely before saving. Verify rejection, retained draft and explicit reload/discard handling. Check a protected branch, expired token, offline operation and timeout.
4. Open a searched read-only repo. Verify text selection/copy are possible, typing/paste/undo/upload are not. Try empty files, BOM and CRLF files, images/ZIPs, non-UTF-8 data, >1 MiB text, symlinks and submodules.
5. Recreate the Activity during edits/load/save. Verify no duplicate request or draft loss within the same process; exercise cancel/back/reload and repeated save. Kill the process separately to understand the documented non-durable draft limitation.

No device rendering, real account commit or live permissions test is implied by these tests.
