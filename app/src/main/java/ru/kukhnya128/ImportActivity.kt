package ru.kukhnya128

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import ru.kukhnya128.core.KeyParser
import ru.kukhnya128.core.ProfileStore

/**
 * Тонкая активность приёма ключа: тап по файлу .kukhnya, "Поделиться" из
 * мессенджера, ссылка ключа, QR-картинка. Добавляет ключ в ProfileStore.
 */
class ImportActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = findKey()
        if (link == null) {
            toast("Не нашёл ключ в файле")
        } else {
            val item = ProfileStore.addOrSelect(this, link)
            if (item != null) toast("Добавлено: " + item.name)
            else toast("Ключ не распознан")
        }
        val i = Intent(this, MainActivity::class.java)
        i.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        startActivity(i)
        finish()
    }

    private fun findKey(): String? {
        val intent = intent ?: return null
        intent.getStringExtra(Intent.EXTRA_TEXT)?.let { raw ->
            KeyParser.extractFirst(raw)?.let { return it }
        }
        val uris = ArrayList<Uri>()
        intent.data?.let { uris.add(it) }
        @Suppress("DEPRECATION")
        (intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))?.let { uris.addAll(it) }
        @Suppress("DEPRECATION")
        intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)?.let { uris.add(it) }
        intent.clipData?.let { c ->
            for (n in 0 until c.itemCount) c.getItemAt(n).uri?.let { uris.add(it) }
        }
        for (u in uris) {
            val bytes = readBytes(u) ?: continue
            QrScan.fromBytes(bytes)?.let { return it }
        }
        return null
    }

    private fun readBytes(u: Uri): ByteArray? = try {
        if (u.scheme == "file") u.path?.let { java.io.File(it).readBytes() }
        else contentResolver.openInputStream(u)?.use { it.readBytes() }
    } catch (_: Exception) {
        null
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}
