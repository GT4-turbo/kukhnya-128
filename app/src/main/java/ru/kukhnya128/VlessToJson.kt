package ru.kukhnya128

import android.util.Base64
import org.json.JSONObject
import java.net.URLDecoder

/**
 * Генератор JSON-конфига для sing-box 1.12+:
 * vless:// (включая urltest :443 Vision + :8443 XHTTP), vmess://, trojan://,
 * ss://, hysteria2:// / hy2://, tuic://, wireguard://
 */
object VlessToJson {

    private fun esc(s: String): String {
        val out = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c.code < 0x20) out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        return out.toString()
    }

    private fun decodeUrl(s: String): String = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: Exception) { s }

    private fun decodeBase64Bytes(raw: String): ByteArray? {
        val cleaned = raw.trim().replace("\n", "").replace("\r", "").replace(" ", "")
        if (cleaned.isEmpty()) return null
        val padLen = (4 - cleaned.length % 4) % 4
        val padded = cleaned + "=".repeat(padLen)
        val flags = if (padded.contains('-') || padded.contains('_')) Base64.URL_SAFE else Base64.DEFAULT
        return runCatching { Base64.decode(padded, flags) }.getOrNull()
    }

    private fun decodeBase64Text(raw: String): String? =
        decodeBase64Bytes(raw)?.let { String(it, Charsets.UTF_8) }

    private fun parseQuery(query: String): HashMap<String, String> {
        val p = HashMap<String, String>()
        if (query.isEmpty()) return p
        for (pair in query.split('&')) {
            val i = pair.indexOf('=')
            if (i > 0) {
                val k = pair.substring(0, i).lowercase()
                p[k] = decodeUrl(pair.substring(i + 1))
            }
        }
        return p
    }

    private fun splitHostPort(hostPort: String, defaultPort: Int): Pair<String, Int> {
        val clean = hostPort.trim().trimEnd('/')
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

    private fun isTrueFlag(v: String?): Boolean {
        val t = v?.trim()?.lowercase() ?: return false
        return t == "1" || t == "true" || t == "yes"
    }

    val AUTO_RU_DOMAINS = listOf(
        "ru", "su", "рф", "xn--p1ai",
        "max.ru", "max.im", "vk.com", "vk.me", "userapi.com", "mycdn.me",
        "gosuslugi.ru", "sberbank.ru", "tbank.ru",
        "yandex.ru", "yandex.net", "yandex.com"
    )

    val AUTO_RU_PACKAGES = listOf(
        "ru.oneme.app",
        "com.vkontakte.android"
    )

    fun parseCustomEntries(raw: String): Pair<List<String>, List<String>> {
        val domains = mutableListOf<String>()
        val packages = mutableListOf<String>()
        raw.split(',', ';', '\n', '\r').forEach { token ->
            val v = token.trim().lowercase().removePrefix("https://").removePrefix("http://").substringBefore("/")
            if (v.isEmpty() || !v.contains('.')) return@forEach
            if (v.startsWith("ru.") || v.startsWith("com.") || v.startsWith("org.") || v.startsWith("net.") || v.startsWith("io.")) {
                if (v.count { it == '.' } >= 2 && v.matches(Regex("^[a-z0-9._]+$"))) {
                    packages.add(v)
                } else {
                    domains.add(v.removePrefix("."))
                }
            } else {
                domains.add(v.removePrefix("."))
            }
        }
        return domains.distinct() to packages.distinct()
    }

    private fun jsonStrList(items: List<String>): String =
        items.joinToString(",") { "\"" + esc(it) + "\"" }

    private fun appendCommonPrefix(
        sb: StringBuilder,
        adguard: Boolean = false,
        splitRu: Boolean = false,
        splitDomains: List<String> = emptyList()
    ) {
        val activeDomains = if (splitRu) splitDomains.filter { it.isNotBlank() }.distinct() else emptyList()
        val dnsRules = if (activeDomains.isNotEmpty()) {
            ",\"rules\":[{\"domain_suffix\":[" + jsonStrList(activeDomains) + "],\"server\":\"dns-direct\"}]"
        } else ""
        sb.append("{\"log\":{\"level\":\"debug\",\"timestamp\":true},")
        if (adguard) {
            sb.append("\"dns\":{\"servers\":[{\"type\":\"udp\",\"tag\":\"dns-direct\",\"server\":\"1.1.1.1\"},{\"type\":\"https\",\"tag\":\"dns-proxy\",\"server\":\"dns.k128-net.site\",\"server_port\":8444,\"path\":\"/dns-query\",\"detour\":\"proxy\",\"domain_resolver\":\"dns-direct\"}]" + dnsRules + ",\"final\":\"dns-proxy\",\"strategy\":\"prefer_ipv4\"},")
        } else {
            sb.append("\"dns\":{\"servers\":[{\"type\":\"udp\",\"tag\":\"dns-direct\",\"server\":\"1.1.1.1\"},{\"type\":\"udp\",\"tag\":\"dns-proxy\",\"server\":\"1.1.1.1\",\"detour\":\"proxy\"}]" + dnsRules + ",\"final\":\"dns-proxy\",\"strategy\":\"prefer_ipv4\"},")
        }
        if (activeDomains.isNotEmpty()) {
            sb.append("\"route\":{\"rules\":[{\"ip_is_private\":true,\"outbound\":\"direct\"},{\"domain_suffix\":[" + jsonStrList(activeDomains) + "],\"outbound\":\"direct\"}],\"final\":\"proxy\",\"default_domain_resolver\":\"dns-direct\"},")
        } else {
            sb.append("\"route\":{\"rules\":[{\"ip_is_private\":true,\"outbound\":\"direct\"}],\"final\":\"proxy\",\"default_domain_resolver\":\"dns-direct\"},")
        }
        sb.append("\"inbounds\":[{\"type\":\"tun\",\"tag\":\"tun-in\",")
        sb.append("\"address\":[\"172.19.0.1/30\"],")
        sb.append("\"mtu\":1400,\"auto_route\":true,\"strict_route\":false,\"stack\":\"system\"}],")
    }

    private fun appendTlsField(
        sb: StringBuilder,
        sni: String,
        fp: String = "",
        pbk: String = "",
        sid: String = "",
        insecure: Boolean = false,
        alpn: List<String> = emptyList(),
        useUtls: Boolean = true,
    ) {
        sb.append(",\"tls\":{\"enabled\":true")
        if (sni.isNotEmpty()) sb.append(",\"server_name\":\"").append(esc(sni)).append('"')
        if (insecure) sb.append(",\"insecure\":true")
        if (alpn.isNotEmpty()) {
            sb.append(",\"alpn\":[")
            alpn.forEachIndexed { idx, a ->
                if (idx > 0) sb.append(',')
                sb.append('"').append(esc(a)).append('"')
            }
            sb.append(']')
        }
        if (useUtls && fp.isNotEmpty()) {
            sb.append(",\"utls\":{\"enabled\":true,\"fingerprint\":\"").append(esc(fp)).append("\"}")
        }
        if (pbk.isNotEmpty()) {
            sb.append(",\"reality\":{\"enabled\":true,\"public_key\":\"").append(esc(pbk)).append('"')
            if (sid.isNotEmpty()) sb.append(",\"short_id\":\"").append(esc(sid)).append('"')
            sb.append('}')
        }
        sb.append('}')
    }

    private fun appendTransportField(
        sb: StringBuilder,
        type: String,
        path: String = "",
        hostHeader: String = "",
        serviceName: String = "",
        xhttpMode: String = "auto",
    ) {
        when (type.lowercase()) {
            "ws" -> {
                sb.append(",\"transport\":{\"type\":\"ws\"")
                if (path.isNotEmpty()) sb.append(",\"path\":\"").append(esc(path)).append('"')
                if (hostHeader.isNotEmpty()) {
                    sb.append(",\"headers\":{\"Host\":\"").append(esc(hostHeader)).append("\"}")
                }
                sb.append('}')
            }
            "grpc" -> {
                sb.append(",\"transport\":{\"type\":\"grpc\"")
                val sn = serviceName.ifEmpty { path.trimStart('/') }
                if (sn.isNotEmpty()) sb.append(",\"service_name\":\"").append(esc(sn)).append('"')
                sb.append('}')
            }
            "httpupgrade" -> {
                sb.append(",\"transport\":{\"type\":\"httpupgrade\"")
                if (path.isNotEmpty()) sb.append(",\"path\":\"").append(esc(path)).append('"')
                if (hostHeader.isNotEmpty()) sb.append(",\"host\":\"").append(esc(hostHeader)).append('"')
                sb.append('}')
            }
            "xhttp", "splithttp" -> {
                sb.append(",\"transport\":{\"type\":\"xhttp\"")
                sb.append(",\"path\":\"").append(esc(path.ifEmpty { "/" })).append('"')
                sb.append(",\"mode\":\"").append(esc(xhttpMode.ifEmpty { "auto" })).append("\"}")
            }
            "h2", "http" -> {
                sb.append(",\"transport\":{\"type\":\"http\"")
                if (path.isNotEmpty()) sb.append(",\"path\":\"").append(esc(path)).append('"')
                if (hostHeader.isNotEmpty()) {
                    sb.append(",\"host\":[\"").append(esc(hostHeader)).append("\"]")
                }
                sb.append('}')
            }
        }
    }

    fun build(link: String, withXhttpFallback: Boolean = true, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        val raw = link.trim()
        val low = raw.lowercase()
        return when {
            low.startsWith("vless://") -> buildVless(raw, withXhttpFallback, adguard, splitRu, splitDomains)
            low.startsWith("vmess://") -> buildVmess(raw, adguard, splitRu, splitDomains)
            low.startsWith("trojan://") -> buildTrojan(raw, adguard, splitRu, splitDomains)
            low.startsWith("ss://") -> buildShadowsocks(raw, adguard, splitRu, splitDomains)
            low.startsWith("hysteria2://") || low.startsWith("hy2://") -> buildHysteria2(raw, adguard, splitRu, splitDomains)
            low.startsWith("tuic://") -> buildTuic(raw, adguard, splitRu, splitDomains)
            low.startsWith("wireguard://") -> buildWireguard(raw, adguard, splitRu, splitDomains)
            else -> throw IllegalArgumentException("неподдерживаемый ключ")
        }
    }

    private fun buildVless(raw: String, withXhttpFallback: Boolean, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        var body = raw.substring(8)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""

        val at = head.lastIndexOf('@')
        require(at > 0) { "в ключе нет uuid@host" }
        val uuid = decodeUrl(head.substring(0, at))
        val (host, port) = splitHostPort(head.substring(at + 1), 443)
        require(host.isNotEmpty()) { "в ключе нет адреса" }

        val p = parseQuery(query)
        val sni = p["sni"] ?: p["servername"] ?: p["peer"] ?: host
        val pbk = p["pbk"] ?: p["publickey"] ?: ""
        val sid = p["sid"] ?: p["shortid"] ?: ""
        // ALT_STRICT_GUARD
        val flow = p["flow"] ?: ""
        val fp = p["fp"] ?: p["fingerprint"] ?: "chrome"
        val altPort = p["alt"]?.toIntOrNull()
        val xhttpPath = p["path"] ?: "/mta-static"
        val security = (p["security"] ?: "").lowercase()
        val netType = (p["type"] ?: "").lowercase()
        val path = p["path"] ?: ""
        val hostHeader = p["host"] ?: ""
        val serviceName = p["servicename"] ?: ""
        val mode = p["mode"] ?: "auto"
        val insecure = isTrueFlag(p["allowinsecure"]) || isTrueFlag(p["insecure"])
        val alpn = (p["alpn"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")

        if (withXhttpFallback && pbk.isNotEmpty() && altPort != null && port != altPort) {
            // 1. Автовыбор лучшего канала (urltest: :443 Vision vs :8443 XHTTP)
            sb.append("{\"type\":\"urltest\",\"tag\":\"proxy\",\"outbounds\":[\"proxy-main\",\"proxy-xhttp\"],\"url\":\"https://gstatic.com\",\"interval\":\"3m\",\"tolerance\":150},")

            // 2. Основной канал (:443 Vision)
            sb.append("{\"type\":\"vless\",\"tag\":\"proxy-main\",")
            sb.append("\"server\":\"").append(esc(host)).append("\",")
            sb.append("\"server_port\":").append(port).append(',')
            sb.append("\"uuid\":\"").append(esc(uuid)).append("\",")
            if (flow.isNotEmpty()) sb.append("\"flow\":\"").append(esc(flow)).append("\",")
            sb.append("\"packet_encoding\":\"xudp\"")
            appendTlsField(sb, sni = sni, fp = fp, pbk = pbk, sid = sid, insecure = insecure, alpn = alpn)
            sb.append("},")

            // 3. Запасной канал (:2053 gRPC Reality без flow)
            val fbPort = if (altPort == 8443) 2053 else altPort
            val fbSni = if (sni.isNotEmpty()) sni else "mta.hu"
            val fbService = if (serviceName.isNotEmpty()) serviceName else "mta-grpc"
            sb.append("{\"type\":\"vless\",\"tag\":\"proxy-xhttp\",")
            sb.append("\"server\":\"").append(esc(host)).append("\",")
            sb.append("\"server_port\":").append(fbPort).append(',')
            sb.append("\"uuid\":\"").append(esc(uuid)).append("\",")
            sb.append("\"packet_encoding\":\"xudp\"")
            appendTransportField(sb, type = "grpc", serviceName = fbService)
            appendTlsField(sb, sni = fbSni, fp = fp, pbk = pbk, sid = sid, insecure = insecure, alpn = alpn)
            sb.append("},")
        } else {
            // Одиночный канал
            sb.append("{\"type\":\"vless\",\"tag\":\"proxy\",")
            sb.append("\"server\":\"").append(esc(host)).append("\",")
            sb.append("\"server_port\":").append(port).append(',')
            sb.append("\"uuid\":\"").append(esc(uuid)).append("\",")
            if (flow.isNotEmpty()) sb.append("\"flow\":\"").append(esc(flow)).append("\",")
            sb.append("\"packet_encoding\":\"xudp\"")
            appendTransportField(sb, type = netType, path = path, hostHeader = hostHeader, serviceName = serviceName, xhttpMode = mode)
            if (security != "none") {
                appendTlsField(sb, sni = sni, fp = fp, pbk = pbk, sid = sid, insecure = insecure, alpn = alpn)
            }
            sb.append("},")
        }

        sb.append("{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildVmess(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        val jsonStr = decodeBase64Text(raw.substring(8))
            ?: throw IllegalArgumentException("vmess base64 не читается")
        val o = JSONObject(jsonStr)
        val host = o.optString("add").trim()
        val port = o.opt("port")?.toString()?.toIntOrNull() ?: 443
        val uuid = o.optString("id").trim()
        require(host.isNotEmpty() && uuid.isNotEmpty()) { "в vmess нет адреса или uuid" }

        val alterId = o.opt("aid")?.toString()?.toIntOrNull() ?: 0
        val security = o.optString("scy").ifBlank { "auto" }
        val net = o.optString("net").trim().lowercase()
        val path = o.optString("path").trim()
        val hostHeader = o.optString("host").trim()
        val tlsEnabled = o.optString("tls").trim().equals("tls", ignoreCase = true)
        val sni = o.optString("sni").ifBlank { hostHeader }.ifBlank { host }
        val fp = o.optString("fp").ifBlank { "chrome" }
        val alpn = o.optString("alpn").split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")
        sb.append("{\"type\":\"vmess\",\"tag\":\"proxy\",")
        sb.append("\"server\":\"").append(esc(host)).append("\",")
        sb.append("\"server_port\":").append(port).append(',')
        sb.append("\"uuid\":\"").append(esc(uuid)).append("\",")
        sb.append("\"security\":\"").append(esc(security)).append("\",")
        sb.append("\"alter_id\":").append(alterId)
        appendTransportField(sb, type = net, path = path, hostHeader = hostHeader, serviceName = path.trimStart('/'))
        if (tlsEnabled) {
            appendTlsField(sb, sni = sni, fp = fp, alpn = alpn)
        }
        sb.append("},{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildTrojan(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        var body = raw.substring(9)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""

        val at = head.lastIndexOf('@')
        require(at > 0) { "в trojan нет password@host" }
        val password = decodeUrl(head.substring(0, at))
        val (host, port) = splitHostPort(head.substring(at + 1), 443)
        require(host.isNotEmpty()) { "в trojan нет адреса" }

        val p = parseQuery(query)
        val sni = p["sni"] ?: p["peer"] ?: p["servername"] ?: host
        val fp = p["fp"] ?: p["fingerprint"] ?: "chrome"
        val security = (p["security"] ?: "tls").lowercase()
        val netType = (p["type"] ?: "").lowercase()
        val path = p["path"] ?: ""
        val hostHeader = p["host"] ?: ""
        val serviceName = p["servicename"] ?: ""
        val insecure = isTrueFlag(p["allowinsecure"]) || isTrueFlag(p["insecure"])
        val alpn = (p["alpn"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")
        sb.append("{\"type\":\"trojan\",\"tag\":\"proxy\",")
        sb.append("\"server\":\"").append(esc(host)).append("\",")
        sb.append("\"server_port\":").append(port).append(',')
        sb.append("\"password\":\"").append(esc(password)).append('"')
        appendTransportField(sb, type = netType, path = path, hostHeader = hostHeader, serviceName = serviceName)
        if (security != "none") {
            appendTlsField(sb, sni = sni, fp = fp, insecure = insecure, alpn = alpn)
        }
        sb.append("},{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildShadowsocks(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        var body = raw.substring(5)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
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
            userInfo = if (left.contains(':')) decodeUrl(left) else decodeBase64Text(left) ?: decodeUrl(left)
        } else {
            val decoded = decodeBase64Text(head)
                ?: throw IllegalArgumentException("ss base64 не читается")
            val dat = decoded.lastIndexOf('@')
            require(dat > 0) { "в ss нет адреса" }
            userInfo = decoded.substring(0, dat)
            hostPort = decoded.substring(dat + 1)
        }

        val colon = userInfo.indexOf(':')
        require(colon > 0) { "в ss нет method:password" }
        val method = userInfo.substring(0, colon)
        val password = userInfo.substring(colon + 1)
        val (host, port) = splitHostPort(hostPort, 8388)
        require(host.isNotEmpty()) { "в ss нет адреса" }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")
        sb.append("{\"type\":\"shadowsocks\",\"tag\":\"proxy\",")
        sb.append("\"server\":\"").append(esc(host)).append("\",")
        sb.append("\"server_port\":").append(port).append(',')
        sb.append("\"method\":\"").append(esc(method)).append("\",")
        sb.append("\"password\":\"").append(esc(password)).append('"')

        val pluginRaw = p["plugin"]
        if (!pluginRaw.isNullOrBlank()) {
            val semi = pluginRaw.indexOf(';')
            val pluginName = if (semi >= 0) pluginRaw.substring(0, semi) else pluginRaw
            val pluginOpts = if (semi >= 0) pluginRaw.substring(semi + 1) else ""
            if (pluginName.isNotEmpty()) {
                sb.append(",\"plugin\":\"").append(esc(pluginName)).append('"')
                if (pluginOpts.isNotEmpty()) {
                    sb.append(",\"plugin_opts\":\"").append(esc(pluginOpts)).append('"')
                }
            }
        }

        sb.append("},{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildHysteria2(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        val schemeEnd = raw.indexOf("://")
        var body = raw.substring(schemeEnd + 3)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""

        val at = head.lastIndexOf('@')
        require(at > 0) { "в hysteria2 нет password@host" }
        val password = decodeUrl(head.substring(0, at))
        val (host, port) = splitHostPort(head.substring(at + 1), 443)
        require(host.isNotEmpty()) { "в hysteria2 нет адреса" }

        val p = parseQuery(query)
        val sni = p["sni"] ?: p["peer"] ?: host
        val insecure = isTrueFlag(p["insecure"]) || isTrueFlag(p["allowinsecure"])
        val obfs = p["obfs"] ?: ""
        val obfsPwd = p["obfs-password"] ?: p["obfs_password"] ?: ""
        val alpn = (p["alpn"] ?: "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")
        sb.append("{\"type\":\"hysteria2\",\"tag\":\"proxy\",")
        sb.append("\"server\":\"").append(esc(host)).append("\",")
        sb.append("\"server_port\":").append(port).append(',')
        sb.append("\"password\":\"").append(esc(password)).append('"')
        if (obfs.equals("salamander", ignoreCase = true) && obfsPwd.isNotEmpty()) {
            sb.append(",\"obfs\":{\"type\":\"salamander\",\"password\":\"").append(esc(obfsPwd)).append("\"}")
        }
        appendTlsField(sb, sni = sni, insecure = insecure, alpn = alpn, useUtls = false)
        sb.append("},{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildTuic(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        var body = raw.substring(7)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""

        val at = head.lastIndexOf('@')
        require(at > 0) { "в tuic нет uuid:password@host" }
        val cred = decodeUrl(head.substring(0, at))
        val colon = cred.indexOf(':')
        val uuid = if (colon >= 0) cred.substring(0, colon) else cred
        val password = if (colon >= 0) cred.substring(colon + 1) else ""
        val (host, port) = splitHostPort(head.substring(at + 1), 443)
        require(host.isNotEmpty() && uuid.isNotEmpty()) { "в tuic нет адреса или uuid" }

        val p = parseQuery(query)
        val sni = p["sni"] ?: p["peer"] ?: host
        val cc = p["congestion_control"] ?: p["cc"] ?: "bbr"
        val udpMode = p["udp_relay_mode"] ?: "native"
        val insecure = isTrueFlag(p["allow_insecure"]) || isTrueFlag(p["allowinsecure"]) || isTrueFlag(p["insecure"])
        val alpn = (p["alpn"] ?: "h3").split(',').map { it.trim() }.filter { it.isNotEmpty() }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"outbounds\":[")
        sb.append("{\"type\":\"tuic\",\"tag\":\"proxy\",")
        sb.append("\"server\":\"").append(esc(host)).append("\",")
        sb.append("\"server_port\":").append(port).append(',')
        sb.append("\"uuid\":\"").append(esc(uuid)).append("\",")
        sb.append("\"password\":\"").append(esc(password)).append("\",")
        sb.append("\"congestion_control\":\"").append(esc(cc)).append("\",")
        sb.append("\"udp_relay_mode\":\"").append(esc(udpMode)).append('"')
        appendTlsField(sb, sni = sni, insecure = insecure, alpn = alpn, useUtls = false)
        sb.append("},{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }

    private fun buildWireguard(raw: String, adguard: Boolean = false, splitRu: Boolean = false, splitDomains: List<String> = emptyList()): String {
        var body = raw.substring(12)
        val hash = body.indexOf('#')
        if (hash >= 0) body = body.substring(0, hash)
        val q = body.indexOf('?')
        val head = if (q >= 0) body.substring(0, q) else body
        val query = if (q >= 0) body.substring(q + 1) else ""

        val at = head.lastIndexOf('@')
        require(at > 0) { "в wireguard нет privatekey@host" }
        val privateKey = decodeUrl(head.substring(0, at))
        val (host, port) = splitHostPort(head.substring(at + 1), 51820)
        require(host.isNotEmpty() && privateKey.isNotEmpty()) { "в wireguard нет адреса или ключа" }

        val p = parseQuery(query)
        val publicKey = p["publickey"] ?: p["pbk"] ?: ""
        require(publicKey.isNotEmpty()) { "в wireguard нет publickey" }
        val psk = p["presharedkey"] ?: p["psk"] ?: ""
        val mtu = p["mtu"]?.toIntOrNull() ?: 1408
        val rawAddrs = (p["address"] ?: "10.0.0.2/32")
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            .map { a ->
                if (a.contains('/')) a
                else if (a.contains(':')) "$a/128" else "$a/32"
            }

        val reserved: List<Int> = run {
            val r = p["reserved"]?.trim().orEmpty()
            if (r.isEmpty()) emptyList()
            else if (r.contains(',')) r.split(',').mapNotNull { it.trim().toIntOrNull() }
            else decodeBase64Bytes(r)?.map { it.toInt() and 0xFF } ?: emptyList()
        }

        val sb = StringBuilder()
        appendCommonPrefix(sb, adguard, splitRu, splitDomains)
        sb.append("\"endpoints\":[{")
        sb.append("\"type\":\"wireguard\",\"tag\":\"proxy\",")
        sb.append("\"address\":[")
        rawAddrs.forEachIndexed { idx, a ->
            if (idx > 0) sb.append(',')
            sb.append('"').append(esc(a)).append('"')
        }
        sb.append("],\"private_key\":\"").append(esc(privateKey)).append("\",")
        sb.append("\"peers\":[{")
        sb.append("\"address\":\"").append(esc(host)).append("\",")
        sb.append("\"port\":").append(port).append(',')
        sb.append("\"public_key\":\"").append(esc(publicKey)).append("\",")
        if (psk.isNotEmpty()) sb.append("\"pre_shared_key\":\"").append(esc(psk)).append("\",")
        sb.append("\"allowed_ips\":[\"0.0.0.0/0\",\"::/0\"]")
        if (reserved.size == 3) {
            sb.append(",\"reserved\":[").append(reserved.joinToString(",")).append(']')
        }
        sb.append("}],\"mtu\":").append(mtu).append("}],")
        sb.append("\"outbounds\":[{\"type\":\"direct\",\"tag\":\"direct\"}]}")
        return sb.toString()
    }
}
