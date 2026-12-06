package com.example.ubuntuterminal

import androidx.core.content.FileProvider

/**
 * Own FileProvider subclass: the terminal is embedded in Sketchware, which already declares
 * androidx's FileProvider with its own authority (two <provider>s can't share a class name).
 */
class UtFileProvider : FileProvider() {
    companion object {
        fun authority(packageName: String) = "$packageName.ubuntuterminal.fileprovider"
    }
}
