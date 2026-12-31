package ru.kukhnya128.core

import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** Ключи sing-box (vless/vmess/trojan/ss/hysteria2/tuic/wireguard) -> профиль. */
object KeyParser {

    val SCHEMES = listOf(
        "k128://",
        "vless://",
        "vmess://",
        "trojan://",
        "ss://",
        "hysteria2://",
        "hy2://",
        "tuic://",
        "wireguard://"
    )

    data class Profile(
        val number: Int,
        val title: String,
        val address: String,
        val ports: List<Int>,
        val uuid: String,
        val publicKey: String?,
        val shortId: String?,
        val sni: String?,
        val fingerprint: String,
        val flow: String?,
        val validUntil: Long?,
        val country: String?,
    ) {
        fun daysLeft(nowSec: Long = System.currentTimeMillis() / 1000): Long? =
            validUntil?.let { (it - nowSec) / 86_400 }

        fun isExpired(nowSec: Long = System.currentTimeMillis() / 1000): Boolean =
            validUntil != null && validUntil <= nowSec

        val hasNumber: Boolean get() = number > 0

        val displayCountry: String get() = title

        val validityText: String
            get() {
                val e = validUntil ?: return "доступ бессрочно"
                val d = java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.US)
                    .format(java.util.Date(e * 1000L))
                val left = daysLeft() ?: 0L
                val n = if (left > 0) " · $left дн." else ""
                return "доступ до $d$n"
            }
    }

    sealed class Result {
        data class Ok(val profile: Profile) : Result()
        data class Error(val code: String, val message: String) : Result()
    }

    const val E_NOT_VLESS = "E_NOT_VLESS"
    const val E_NO_UUID = "E_NO_UUID"
    const val E_NO_HOST = "E_NO_HOST"
    const val E_BAD_K128 = "E_BAD_K128"
    const val E_WRONG_PRODUCT = "E_WRONG_PRODUCT"
    const val E_BAD_SIGNATURE = "E_BAD_SIGNATURE"
    private const val K128_PRODUCT = "kukhnya128"
    private const val K128_SECRET = "3d60540a678f4611dcd6025c69387158e1100bcc536df7580459be74f1cd632d"

    private val NUM = Regex("№\\s*(\\d{1,3})")
    private val UUID_RE =
        Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    fun isSupported(raw: String): Boolean {
        val t = raw.trim()
        return SCHEMES.any { t.startsWith(it, ignoreCase = true) }
    }

    private fun containsAnyScheme(text: String): Boolean =
        SCHEMES.any { text.contains(it, ignoreCase = true) }

    fun extractFirst(raw: String): String? {
        var bestIdx = -1
        for (scheme in SCHEMES) {
            val i = raw.indexOf(scheme, ignoreCase = true)
            if (i >= 0 && (bestIdx < 0 || i < bestIdx)) bestIdx = i
        }
        if (bestIdx < 0) return null
        return raw.substring(bestIdx).lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    }

    fun extractAll(rawText: String): List<String> {
        var text = rawText.trim()
        if (!containsAnyScheme(text) && text.length > 20) {
            val decoded = decodeBase64Text(text)
            if (decoded != null && containsAnyScheme(decoded)) text = decoded
        }
        return text.lineSequence()
            .map { it.trim() }
            .filter { isSupported(it) }
            .toList()
    }

    fun parse(raw: String): Result {
        val text = raw.trim()
        val low = text.lowercase()
        return when {
            low.startsWith("k128://") -> parseK128(text)
            low.startsWith("vless://") -> parseVless(text)
            low.startsWith("vmess://") -> parseVmess(text)
            low.startsWith("ss://") -> parseShadowsocks(text)
            low.startsWith("trojan://") ||
                low.startsWith("hysteria2://") ||
                low.startsWith("hy2://") ||
                low.startsWith("tuic://") ||
                low.startsWith("wireguard://") -> parseGenericUri(text)
            else -> Result.Error(E_NOT_VLESS, "Неподдерживаемый формат ключа")
        }
    }


    private fun parseK128(text: String): Result {
        val body = text.substringAfter("://").trim()
        val dot = body.lastIndexOf('.')
        if (dot <= 0 || dot >= body.length - 1) {
            return Result.Error(E_BAD_K128, "Неверный формат ключа k128")
        }
        val payloadB64 = body.substring(0, dot)
        val sigB64 = body.substring(dot + 1)

        val expectedSig = hmacSha256(payloadB64.toByteArray(Charsets.UTF_8), K128_SECRET.toByteArray(Charsets.UTF_8))
        val actualSig = runCatching {
            Base64.decode(sigB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }.getOrNull() ?: return Result.Error(E_BAD_SIGNATURE, "Подпись ключа повреждена")

        if (!MessageDigest.isEqual(expectedSig, actualSig)) {
            return Result.Error(E_BAD_SIGNATURE, "Неверная подпись ключа")
        }

        val payloadJson = runCatching {
            String(Base64.decode(payloadB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING), Charsets.UTF_8)
        }.getOrNull() ?: return Result.Error(E_BAD_K128, "Payload ключа не читается")

        val obj = runCatching { JSONObject(payloadJson) }.getOrNull()
            ?: return Result.Error(E_BAD_K128, "Невалидный JSON в ключе")

        val product = obj.optString("product", "")
        if (product != K128_PRODUCT) {
            return Result.Error(E_WRONG_PRODUCT, "Ключ от другого продукта")
        }

        val exp = if (obj.has("exp") && !obj.isNull("exp")) obj.optLong("exp", 0L).takeIf { it > 0L } else null
        val innerLink = obj.optString("link", "").trim()
        if (innerLink.isEmpty() || innerLink.lowercase().startsWith("k128://")) {
            return Result.Error(E_BAD_K128, "В ключе k128 нет внутренней ссылки")
        }
        val titleOverride = obj.optString("title", "").trim().takeIf { it.isNotEmpty() }

        return when (val inner = parse(innerLink)) {
            is Result.Ok -> Result.Ok(
                inner.profile.copy(
                    validUntil = exp,
                    title = titleOverride ?: inner.profile.title
                )
            )
            is Result.Error -> inner
        }
    }

    private fun hmacSha256(data: ByteArray, key: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun parseVless(text: String): Result {
        val uri = runCatching { Uri.parse(text) }.getOrNull()
            ?: return Result.Error(E_NOT_VLESS, "Ключ не читается")

        val uuid = uri.userInfo ?: return Result.Error(E_NO_UUID, "В ключе нет UUID")
        val host = uri.host ?: return Result.Error(E_NO_HOST, "В ключе нет адреса")
        val port = if (uri.port > 0) uri.port else 443

        val country = uri.getQueryParameter("country")
            ?: uri.getQueryParameter("cc")?.let { byCode(it) }
        val exp = uri.getQueryParameter("exp")?.toLongOrNull()
        val fragment = decode(uri.fragment.orEmpty())
        val (number, title) = buildMeta(fragment, country, null)

        val alt = uri.getQueryParameter("alt")?.toIntOrNull()
        val ports = listOfNotNull(port, alt).distinct()

        return Result.Ok(
            Profile(
                number = number,
                title = title,
                address = host,
                ports = ports,
                uuid = uuid,
                publicKey = uri.getQueryParameter("pbk"),
                shortId = uri.getQueryParameter("sid") ?: uri.getQueryParameter("shortId"),
                sni = uri.getQueryParameter("sni"),
                fingerprint = uri.getQueryParameter("fp") ?: "chrome",
                flow = uri.getQueryParameter("flow"),
                validUntil = exp,
                country = country,
            )
        )
    }

    private fun parseVmess(text: String): Result {
        val b64 = text.substring(8).trim()
        val jsonStr = decodeBase64Text(b64)
            ?: return Result.Error(E_NOT_VLESS, "Ключ vmess:// не читается")
        val o = runCatching { JSONObject(jsonStr) }.getOrNull()
            ?: return Result.Error(E_NOT_VLESS, "Неверный JSON в vmess://")

        val host = o.optString("add").trim()
        if (host.isEmpty()) return Result.Error(E_NO_HOST, "В ключе нет адреса")
        val uuid = o.optString("id").trim()
        if (uuid.isEmpty()) return Result.Error(E_NO_UUID, "В ключе нет UUID")
        val port = o.opt("port")?.toString()?.toIntOrNull() ?: 443

        val ps = o.optString("ps").trim()
        val (number, title) = buildMeta(ps, null, host)
        val sni = o.optString("sni").ifBlank { o.optString("host") }.ifBlank { null }
        val fp = o.optString("fp").ifBlank { "chrome" }

        return Result.Ok(
            Profile(
                number = number,
                title = title,
                address = host,
                ports = listOf(port),
                uuid = uuid,
                publicKey = null,
                shortId = null,
                sni = sni,
                fingerprint = fp,
                flow = null,
                validUntil = null,
                country = null,
            )
        )
    }

    private fun parseShadowsocks(text: String): Result {
        var body = text.substring(5)
        var fragment = ""
        val hash = body.indexOf('#')
        if (hash >= 0) {
            fragment = decode(body.substring(hash + 1))
            body = body.substring(0, hash)
        }
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""
        val p = parseQuery(query)

        val userInfo: String
        val hostPort: String
        val at = head.lastIndexOf('@')
        if (at >= 0) {
            val left = head.substring(0, at)
            hostPort = head.substring(at + 1)
            userInfo = if (left.contains(':')) decode(left) else decodeBase64Text(left) ?: decode(left)
        } else {
            val decoded = decodeBase64Text(head)
                ?: return Result.Error(E_NOT_VLESS, "Ключ ss:// не читается")
            val dat = decoded.lastIndexOf('@')
            if (dat <= 0) return Result.Error(E_NO_HOST, "В ключе ss:// нет адреса")
            userInfo = decoded.substring(0, dat)
            hostPort = decoded.substring(dat + 1)
        }

        val colon = userInfo.indexOf(':')
        if (colon <= 0) return Result.Error(E_NO_UUID, "В ключе ss:// нет метода и пароля")
        val method = userInfo.substring(0, colon)
        val (host, port) = splitHostPort(hostPort, 8388)
        if (host.isEmpty()) return Result.Error(E_NO_HOST, "В ключе нет адреса")

        val country = p["country"] ?: p["cc"]?.let { byCode(it) }
        val exp = p["exp"]?.toLongOrNull()
        val (number, title) = buildMeta(fragment, country, host)

        return Result.Ok(
            Profile(
                number = number,
                title = title,
                address = host,
                ports = listOf(port),
                uuid = method,
                publicKey = null,
                shortId = null,
                sni = null,
                fingerprint = "chrome",
                flow = null,
                validUntil = exp,
                country = country,
            )
        )
    }

    private fun parseGenericUri(text: String): Result {
        val schemeEnd = text.indexOf("://")
        if (schemeEnd <= 0) return Result.Error(E_NOT_VLESS, "Ключ не читается")
        val scheme = text.substring(0, schemeEnd).lowercase()
        var body = text.substring(schemeEnd + 3)

        var fragment = ""
        val hash = body.indexOf('#')
        if (hash >= 0) {
            fragment = decode(body.substring(hash + 1))
            body = body.substring(0, hash)
        }
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""
        val p = parseQuery(query)

        val at = head.lastIndexOf('@')
        if (at <= 0) return Result.Error(E_NO_UUID, "В ключе нет учётных данных")
        val cred = decode(head.substring(0, at))
        val hostPort = head.substring(at + 1).trimEnd('/')
        val defaultPort = if (scheme == "wireguard") 51820 else 443
        val (host, port) = splitHostPort(hostPort, defaultPort)
        if (host.isEmpty()) return Result.Error(E_NO_HOST, "В ключе нет адреса")

        val country = p["country"] ?: p["cc"]?.let { byCode(it) }
        val exp = p["exp"]?.toLongOrNull()
        val (number, title) = buildMeta(fragment, country, host)

        return Result.Ok(
            Profile(
                number = number,
                title = title,
                address = host,
                ports = listOf(port),
                uuid = cred,
                publicKey = p["publickey"] ?: p["pbk"],
                shortId = p["sid"] ?: p["shortid"],
                sni = p["sni"] ?: p["servername"] ?: p["peer"],
                fingerprint = p["fp"] ?: p["fingerprint"] ?: "chrome",
                flow = p["flow"],
                validUntil = exp,
                country = country,
            )
        )
    }

    private fun buildMeta(fragment: String, country: String?, fallbackHost: String?): Pair<Int, String> {
        val number = NUM.find(fragment)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val name = NUM.replace(fragment, "")
            .trimStart('-', '_', ' ')
            .removePrefix("№").trim()
        val title = when {
            name.isNotBlank() -> decode(name)
            country != null -> country
            number > 0 -> "Сервер №$number"
            !fallbackHost.isNullOrBlank() -> fallbackHost
            else -> "Кухня"
        }
        return number to title
    }

    private fun parseQuery(query: String): Map<String, String> {
        val p = HashMap<String, String>()
        if (query.isEmpty()) return p
        for (pair in query.split('&')) {
            val i = pair.indexOf('=')
            if (i > 0) {
                val k = pair.substring(0, i).lowercase()
                p[k] = decode(pair.substring(i + 1))
            }
        }
        return p
    }

    private fun splitHostPort(hostPort: String, defaultPort: Int): Pair<String, Int> {
        val clean = hostPort.trim()
        if (clean.startsWith("[")) {
            val rb = clean.indexOf(']')
            if (rb > 1) {
                val host = clean.substring(1, rb)
                val rest = clean.substring(rb + 1)
                val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() ?: defaultPort else defaultPort
                return host to port
            }
        }
        val colon = clean.lastIndexOf(':')
        return if (colon > 0) {
            val host = clean.substring(0, colon)
            val port = clean.substring(colon + 1).toIntOrNull() ?: defaultPort
            host to port
        } else {
            clean to defaultPort
        }
    }

    private fun decodeBase64Text(raw: String): String? {
        val cleaned = raw.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        val padLen = (4 - cleaned.length % 4) % 4
        val padded = cleaned + "=".repeat(padLen)
        val flags = if (padded.contains('-') || padded.contains('_')) Base64.URL_SAFE else Base64.DEFAULT
        return runCatching { String(Base64.decode(padded, flags), Charsets.UTF_8) }.getOrNull()
    }

    fun mask(s: String): String =
        UUID_RE.replace(s) { u -> u.value.take(4) + "…" }

    private fun decode(s: String): String = try {
        java.net.URLDecoder.decode(s, "UTF-8")
    } catch (e: Exception) { s }

    private fun byCode(code: String): String? = when (code.uppercase()) {
        "HU" -> "Венгрия"
        "RU" -> "Россия"
        "NL" -> "Нидерланды"
        "DE" -> "Германия"
        "FI" -> "Финляндия"
        "SE" -> "Швеция"
        "TR" -> "Турция"
        "KZ" -> "Казахстан"
        "US" -> "США"
        else -> null
    }
}
