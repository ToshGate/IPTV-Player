package com.tosh.iptvplayer.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher

/**
 * Opens the system file picker without ever crashing the app: some devices (Android TV boxes in
 * particular) ship without one, and launching it there throws ActivityNotFoundException. Falls
 * back to [fallback] (GET_CONTENT), which ordinary file manager apps usually answer.
 */
internal fun Context.pickFile(
    launcher: ActivityResultLauncher<Array<String>>,
    fallback: ActivityResultLauncher<String>,
    types: Array<String> = arrayOf("*/*")
) {
    try {
        launcher.launch(types)
    } catch (e: ActivityNotFoundException) {
        try {
            fallback.launch("*/*")
        } catch (e2: ActivityNotFoundException) {
            Toast.makeText(
                this,
                "Este dispositivo não tem um seletor de ficheiros. Instala um gestor de ficheiros e tenta outra vez.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
