package com.nasmusicdrop.app.data

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Registro de diagnóstico local con rotación simple (máx. ~512 KB entre archivo activo y respaldo)
 * y redacción automática de contraseñas y tokens en URLs.
 */
object AppLog {

    private const val MAX_FILE_BYTES = 256L * 1024L
    private const val LOG_DIR = "logs"
    private const val LOG_FILE = "musicdrop.log"
    private const val BACKUP_FILE = "musicdrop.log.1"
    private val lock = Any()
    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    private val secretParamRegex = Regex(
        """(?i)(password|passwd|pwd|token|pot|sig|signature|lsig|key|auth)=([^&\s]+)"""
    )

    internal fun redact(raw: String): String {
        return raw.replace(secretParamRegex) { mr -> "${mr.groupValues[1]}=[REDACTED]" }
    }

    fun i(context: Context, tag: String, message: String) {
        val clean = redact(message)
        Log.i(tag, clean)
        append(context, "I", tag, clean)
    }

    fun w(context: Context, tag: String, message: String, error: Throwable? = null) {
        val detail = if (error != null) "$message | ${error.javaClass.simpleName}: ${error.message}" else message
        val clean = redact(detail)
        Log.w(tag, clean)
        append(context, "W", tag, clean)
    }

    fun e(context: Context, tag: String, message: String, error: Throwable? = null) {
        val detail = if (error != null) "$message | ${error.javaClass.simpleName}: ${error.message}" else message
        val clean = redact(detail)
        Log.e(tag, clean)
        append(context, "E", tag, clean)
    }

    private fun append(context: Context, level: String, tag: String, message: String) {
        synchronized(lock) {
            try {
                val dir = File(context.filesDir, LOG_DIR).apply { mkdirs() }
                val file = File(dir, LOG_FILE)
                if (file.exists() && file.length() > MAX_FILE_BYTES) {
                    val backup = File(dir, BACKUP_FILE)
                    if (backup.exists()) backup.delete()
                    file.renameTo(backup)
                }
                val ts = dateFmt.format(Date())
                file.appendText("$ts [$level/$tag] $message\n", Charsets.UTF_8)
            } catch (_: Exception) {}
        }
    }

    fun getLogFile(context: Context): File? {
        val f = File(File(context.filesDir, LOG_DIR), LOG_FILE)
        return if (f.exists() && f.length() > 0L) f else null
    }

    fun buildShareIntent(context: Context): Intent? {
        val f = getLogFile(context) ?: return null
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
