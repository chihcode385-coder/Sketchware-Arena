package top.niunaijun.blackboxa.view.main

import android.app.Activity
import android.app.ProgressDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import top.niunaijun.blackbox.BlackBoxCore
import java.io.File

/**
 * Added for Sketchware Arena ("Run As Emulator"): receives an APK (content:// Uri with a read
 * grant, or a file path in the "apk_path" extra), installs / updates it inside the virtual
 * environment and launches it directly.
 */
@Suppress("DEPRECATION")
class RunApkActivity : Activity() {

    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val userId = intent.getIntExtra(EXTRA_USER_ID, 0)
        val data: Uri? = intent.data
        val path: String? = intent.getStringExtra(EXTRA_APK_PATH)
        if (data == null && path.isNullOrEmpty()) {
            Toast.makeText(this, "No APK to run", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val progress = ProgressDialog(this).apply {
            setMessage("Installing in BlackBox…")
            setCancelable(false)
            show()
        }

        Thread {
            var error: String? = null
            var packageName: String? = null
            try {
                val apk = File(filesDir, "sketchware_run/run.apk")
                apk.parentFile?.mkdirs()
                if (data != null) {
                    contentResolver.openInputStream(data).use { input ->
                        requireNotNull(input) { "Can't read $data" }
                        apk.outputStream().use { output -> input.copyTo(output) }
                    }
                } else {
                    File(path!!).inputStream().use { input ->
                        apk.outputStream().use { output -> input.copyTo(output) }
                    }
                }
                val result = BlackBoxCore.get().installPackageAsUser(apk, userId)
                if (result.success) {
                    packageName = result.packageName
                } else {
                    error = result.msg ?: "Install failed"
                }
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to install APK", t)
                error = t.toString()
            }

            mainHandler.post {
                runCatching { progress.dismiss() }
                if (error != null || packageName == null) {
                    Toast.makeText(this, "BlackBox: ${error ?: "Install failed"}", Toast.LENGTH_LONG).show()
                    finish()
                    return@post
                }
                val launched = runCatching { BlackBoxCore.get().launchApk(packageName, userId) }
                    .onFailure { Log.e(TAG, "Failed to launch $packageName", it) }
                    .getOrDefault(false)
                if (!launched) {
                    Toast.makeText(this, "Installed $packageName, open it from BlackBox", Toast.LENGTH_LONG).show()
                    runCatching {
                        startActivity(Intent(this, MainActivity::class.java)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
                finish()
            }
        }.start()
    }

    companion object {
        private const val TAG = "RunApkActivity"
        const val ACTION_RUN_APK = "top.niunaijun.blackbox.action.RUN_APK"
        const val EXTRA_APK_PATH = "apk_path"
        const val EXTRA_USER_ID = "userId"
    }
}
