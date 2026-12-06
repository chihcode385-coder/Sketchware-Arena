package com.example.ubuntuterminal

import android.app.Application
import com.example.ubuntuterminal.setup.Installer
import java.io.File

/**
 * Custom [Application] entry point: starts the dapi bridge as early as
 * possible - before any activity or service exists - so that not even the
 * most aggressive OEM service killer (ColorOS et al.) can leave a running
 * terminal without the bridge.
 */
class UbuntuApp : Application() {
    override fun onCreate() {
        super.onCreate()
        onAppCreate(this)
    }

    companion object {
        @Volatile
        private var started = false

        /**
         * Embedded in Sketchware there's no UbuntuApp: the terminal's MainActivity / service
         * call this instead (once per process).
         */
        @JvmStatic
        fun onAppCreate(app: android.content.Context) {
            if (started) return
            started = true
            val ctx = app.applicationContext
            AndroidApiBridge.start(ctx)
            cleanStaleImages(ctx)
        }

        private fun cleanStaleImages(ctx: android.content.Context) {
            runCatching {
                val stale = File(ctx.cacheDir, "fmt/fmt.img")
                if (stale.isFile && System.currentTimeMillis() - stale.lastModified() > 30 * 60 * 1000L)
                    stale.delete()
                File(Installer.rootfsDir(ctx), "tmp/fmt.img").delete()
            }
        }
    }
}
