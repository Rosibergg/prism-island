package com.prismisland.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import com.flyfishxu.kadb.Kadb
import com.flyfishxu.kadb.cert.KadbCert
import com.flyfishxu.kadb.cert.OkioFilePrivateKeyStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import java.io.File
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * v1.2.0 — ativação ADB OBRIGATÓRIA estilo Panda (decisão do
 * usuário em 2026-12-21: "Eu quero q ele seja por padrão
 * obrigatório essa função").
 *
 * Rota: cliente ADB EMBUTIDO (Kadb 2.1.5, Apache-2.0, Maven
 * Central) falando com o adbd do PRÓPRIO aparelho em 127.0.0.1
 * via depuração sem fio (Android 11+, pareamento SPAKE2/TLS).
 * Sem Shizuku (app externo a mais) e sem binário adb nativo
 * (build manual não empacota jniLibs; Kadb é Java puro).
 * Portas de pareamento/conexão são descobertas por mDNS
 * (_adb-tls-pairing._tcp / _adb-tls-connect._tcp, NsdManager),
 * igual ao adb de PC — campo manual fica como fallback.
 *
 * Obrigatório de verdade: a ilha só liga com o ADB ativado
 * NESTE boot (BOOT_COUNT gravado na ativação). Reiniciou o
 * celular, o shell cai e tem que ativar de novo (igual Panda);
 * o pareamento persiste, então na maioria das vezes é só
 * religar a depuração sem fio e tocar em Ativar (reconecta
 * pela porta nova descoberta). Código novo só se o sistema
 * esquecer o pareamento.
 *
 * Ao conectar, o shell configura o app sozinho (comandos
 * padrão AOSP + appops MIUI conhecidos), cada um com leitura
 * de verificação depois; o que falhar vira item ✗ no checklist
 * e a instrução manual continua valendo. No Xiaomi, conceder
 * permissão/mexer em secure settings pode exigir "Depuração
 * USB (Configurações de segurança)" ligada; allow_listener e
 * appops funcionam sem ela.
 *
 * Segurança: só 127.0.0.1, chave RSA gerada e guardada no
 * armazenamento privado do app, nenhum dado sai do aparelho.
 * Log prefixo "adb:", sem código de pareamento nem chave.
 */
object AdbActivation {

    data class Step(val key: String, val ok: Boolean, val detail: String = "")

    @Volatile var connected: Boolean = false
        private set
    @Volatile var busy: Boolean = false
        private set
    @Volatile private var busySinceMs: Long = 0L

    /** v1.5.5: depuracao sem fio desligada = nao varrer portas. */
    fun adbWifiEnabled(ctx: Context): Int = try {
        Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", -1)
    } catch (_: Throwable) { -1 }
    @Volatile var lastSteps: List<Step> = emptyList()
        private set
    @Volatile var lastError: String? = null
        private set
    // v1.2.1: nada de silêncio — fase atual e erro explicado
    // ficam visíveis no cartão (refreshStatus lê daqui). Antes a
    // falha só ia pro log e pro usuário "não acontecia nada".
    @Volatile var phaseKey: String? = null
        private set
    @Volatile var phaseArg: String = ""
        private set
    @Volatile var errorKey: String? = null
        private set
    @Volatile var errorDetail: String = ""
        private set

    private fun phase(key: String, arg: String = "") {
        phaseKey = key; phaseArg = arg
    }

    private var kadb: Kadb? = null
    private var certConfigured = false

    fun bootCount(ctx: Context): Int = try {
        Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT, -1)
    } catch (_: Throwable) { -1 }

    /** Ativado neste boot? É o portão da ilha (v1.2.0). */
    fun isActivated(ctx: Context): Boolean {
        val saved = Prefs.adbActivatedBoot(ctx)
        val now = bootCount(ctx)
        return saved >= 0 && now >= 0 && saved == now
    }

    /**
     * v1.2.6: pareamento provou no POCO dele (ativou na
     * v1.2.5), então o escape hatch temporário saiu e o gate
     * obrigatório volta a valer integral: portão = ADB ativado
     * neste boot, sem exceção.
     */
    fun gateOpen(ctx: Context): Boolean = isActivated(ctx)

    /** Último endpoint descoberto/conectado (UI preenche sozinha). */
    @Volatile var lastEndpoint: Endpoint? = null
        private set

    /**
     * v1.2.4: descreve a exceção INTEIRA, nunca vazia. O print
     * dele mostrou "❌ Não ativou:" sem nada — exceção com
     * message null (ex.: timeout do withTimeout, cuja classe
     * interna tem simpleName vazio) mapeada direto. Agora:
     * cadeia de causas com classe qualificada + mensagem, e
     * fallback explícito quando não há mensagem.
     */
    private fun rootCause(e: Throwable?): String {
        if (e == null) return "nenhum candidato respondeu"
        val parts = mutableListOf<String>()
        var c: Throwable? = e
        var depth = 0
        while (c != null && depth < 6) {
            val cls = c.javaClass.name.substringAfterLast('.')
                .ifBlank { c.javaClass.name }
            val msg = c.message?.trim().orEmpty()
            parts.add(if (msg.isEmpty()) "$cls (sem mensagem)" else "$cls: $msg")
            val next = c.cause
            if (next === c) break
            c = next; depth++
        }
        return parts.joinToString(" <- ").take(280)
            .ifBlank { "erro sem descrição (${e.javaClass.name})" }
    }

    private fun ensureCert(ctx: Context) {
        if (certConfigured) return
        val keyFile = File(ctx.filesDir, "adb_key.pem")
        fun configureAndReady() {
            KadbCert.configure(OkioFilePrivateKeyStore(keyFile.absolutePath.toPath()))
            // v1.2.2: força gerar/carregar a identidade AGORA (antes
            // só configurava o store; se a chave estivesse quebrada,
            // o erro só aparecia disfarçado de "código recusado").
            KadbCert.ensureReady()
        }
        try {
            configureAndReady()
        } catch (e: Throwable) {
            // v1.2.3: a causa real era dependência faltando
            // (bcutil, ver README) e o Kadb embrulha tudo em
            // PolicyViolation "Unexpected KadbCert error" — loga a
            // causa raiz e tenta UMA vez com identidade limpa, caso
            // a chave guardada das tentativas anteriores esteja
            // quebrada/corrompida. Pareamento antigo se perde, mas
            // ele nunca funcionou com a identidade quebrada mesmo.
            Diag.log(ctx, "adb: identidade falhou (${rootCause(e)}), regenerando limpa")
            try { KadbCert.clear() } catch (_: Throwable) {}
            try { keyFile.delete() } catch (_: Throwable) {}
            configureAndReady()
            Diag.log(ctx, "adb: identidade regenerada OK")
        }
        certConfigured = true
        Diag.log(ctx, "adb: chave local pronta (arquivo privado do app)")
    }

    data class Endpoint(val host: String, val port: Int)

    /** IPs das interfaces do próprio aparelho (validação mDNS). */
    private fun ownAddresses(): Set<String> {
        val out = mutableSetOf("127.0.0.1", "::1")
        try {
            val ifs = NetworkInterface.getNetworkInterfaces()
            while (ifs.hasMoreElements()) {
                val addrs = ifs.nextElement().inetAddresses
                while (addrs.hasMoreElements()) {
                    addrs.nextElement().hostAddress?.substringBefore('%')?.let { out.add(it) }
                }
            }
        } catch (_: Throwable) {}
        return out
    }

    /** IP Wi-Fi atual do aparelho; null sem Wi-Fi conectado. */
    private fun wifiIp(ctx: Context): String? {
        return try {
            val wifi = ctx.applicationContext
                .getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val ip = wifi?.connectionInfo?.ipAddress ?: 0
            if (ip == 0) null else "%d.%d.%d.%d".format(
                ip and 0xff, ip shr 8 and 0xff, ip shr 16 and 0xff, ip shr 24 and 0xff
            )
        } catch (_: Throwable) { null }
    }

    /**
     * Descobre host+porta anunciados por mDNS; null se não achar.
     * v1.2.2: antes só a PORTA era aproveitada e o pareamento ia
     * pra 127.0.0.1 fixo — mas o adbd de depuração sem fio escuta
     * no IP da rede Wi-Fi (é esse host que o mDNS anuncia, igual
     * Shizuku/LADB usam). Parear no loopback com código certo
     * voltava "recusado". Agora o host resolvido manda, validado
     * contra as interfaces do próprio aparelho (não pareia com
     * outro aparelho da rede).
     */
    /** Porta ocupada no loopback = adbd local escutando nela. */
    private fun loopbackPortBusy(port: Int): Boolean = try {
        java.net.ServerSocket().use { s ->
            s.reuseAddress = false
            s.bind(java.net.InetSocketAddress("127.0.0.1", port))
            false
        }
    } catch (_: Throwable) { true }

    /**
     * Descobre host+porta anunciados por mDNS; null se não achar.
     * v1.2.6 (IP/porta automáticos pro lançamento): a descoberta
     * antiga resolvia UM serviço por vez e rejeitava host fora
     * das interfaces — no POCO dele o _adb-tls-connect não foi
     * aceito e ele precisou digitar IP/porta na mão. Agora,
     * igual ao Shizuku: fila de resolves (nenhum serviço achado
     * é descartado por outro estar resolvendo), aceita se o host
     * é do próprio aparelho OU se a porta está ocupada no
     * loopback (adbd local escutando), duas rodadas alternando
     * o formato do tipo (sem/com ponto final) e log de CADA
     * serviço achado/resolvido/rejeitado.
     */
    private fun discoverEndpoint(ctx: Context, serviceType: String, timeoutMs: Long): Endpoint? {
        val wifi = ctx.applicationContext
            .getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = try {
            wifi?.createMulticastLock("prism-island-mdns")?.apply {
                setReferenceCounted(false); acquire()
            }
        } catch (e: Throwable) {
            Diag.log(ctx, "adb: multicast lock falhou: ${e.javaClass.simpleName}")
            null
        }
        // v1.3.4: mDNS CRU em paralelo (MulticastSocket próprio,
        // query PTR com bit QU pedindo resposta unicast). No
        // HyperOS dele o NSD não entrega o _adb-tls-connect
        // (print 22:04: adb_wifi_enabled=1, IP certo, porta não
        // veio) — o pacote cru não depende do serviço NSD.
        val rawRef = java.util.concurrent.atomic.AtomicReference<Endpoint?>(null)
        val rawThread = Thread {
            try {
                rawRef.set(rawMdnsQuery(ctx, serviceType, timeoutMs))
            } catch (e: Throwable) {
                Diag.log(ctx, "adb: mDNS cru exceção: ${rootCause(e)}")
            }
        }.apply { isDaemon = true; start() }
        try {
            val types = listOf(
                serviceType.removeSuffix("."),
                serviceType.removeSuffix(".") + "."
            ).distinct()
            val perRound = (timeoutMs / types.size).coerceAtLeast(4000)
            for ((round, type) in types.withIndex()) {
                val found = discoverRound(ctx, type, perRound, round + 1)
                if (found != null) {
                    lastEndpoint = found
                    return found
                }
                rawRef.get()?.let {
                    Diag.log(ctx, "adb: mDNS cru achou ${it.host}:${it.port}")
                    lastEndpoint = it
                    return it
                }
            }
            try { rawThread.join(3000) } catch (_: Throwable) {}
            rawRef.get()?.let {
                Diag.log(ctx, "adb: mDNS cru achou ${it.host}:${it.port}")
                lastEndpoint = it
                return it
            }
            Diag.log(ctx, "adb: mDNS (NSD+cru) não achou $serviceType")
            return null
        } finally {
            try { if (lock?.isHeld == true) lock.release() } catch (_: Throwable) {}
        }
    }

    private fun discoverRound(
        ctx: Context, type: String, timeoutMs: Long, round: Int
    ): Endpoint? {
        val nsd = ctx.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return null
        val latch = CountDownLatch(1)
        val foundRef = java.util.concurrent.atomic.AtomicReference<Endpoint?>(null)
        val queue = java.util.concurrent.ConcurrentLinkedQueue<NsdServiceInfo>()
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val resolving = java.util.concurrent.atomic.AtomicBoolean(false)
        val own = ownAddresses()
        val wifi = wifiIp(ctx)

        fun accept(info: NsdServiceInfo, hosts: List<String>, port: Int) {
            Diag.log(
                ctx,
                "adb: mDNS resolvido ${info.serviceName} hosts=$hosts porta=$port ($type)"
            )
            val ownHost = hosts.firstOrNull { it in own }
            val busy = loopbackPortBusy(port)
            if (ownHost == null && !busy) {
                Diag.log(
                    ctx,
                    "adb: mDNS rejeitado ${info.serviceName}: host não é deste " +
                        "aparelho e porta livre no loopback (outro aparelho da rede)"
                )
                return
            }
            val host = when {
                wifi != null && (ownHost != null || busy) -> wifi
                ownHost != null -> ownHost
                else -> hosts.firstOrNull() ?: "127.0.0.1"
            }
            Diag.log(ctx, "adb: mDNS ACEITO ${info.serviceName} -> $host:$port (loopbackOcupada=$busy)")
            if (foundRef.compareAndSet(null, Endpoint(host, port))) latch.countDown()
        }

        fun processQueue() {
            if (foundRef.get() != null) return
            val info = queue.poll() ?: return
            if (!resolving.compareAndSet(false, true)) {
                queue.offer(info); return
            }
            val done = {
                resolving.set(false)
                processQueue()
            }
            try {
                if (Build.VERSION.SDK_INT >= 34) {
                    // API 34+: resolveService foi depreciado e em
                    // vários aparelhos só falha; o callback novo
                    // entrega hostAddresses completo.
                    var callbackRef: NsdManager.ServiceInfoCallback? = null
                    val callback = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                            Diag.log(ctx, "adb: mDNS callback registro falhou erro=$errorCode")
                            done()
                        }
                        override fun onServiceUpdated(si: NsdServiceInfo) {
                            val hosts = si.hostAddresses.mapNotNull {
                                it.hostAddress?.substringBefore('%')
                            }
                            accept(si, hosts, si.port)
                            try {
                                callbackRef?.let { nsd.unregisterServiceInfoCallback(it) }
                            } catch (_: Throwable) {}
                            done()
                        }
                        override fun onServiceLost() { done() }
                        override fun onServiceInfoCallbackUnregistered() {}
                    }
                    callbackRef = callback
                    nsd.registerServiceInfoCallback(
                        info, { r -> r.run() }, callback
                    )
                } else {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            val host = resolved.host?.hostAddress?.substringBefore('%')
                            accept(resolved, listOfNotNull(host), resolved.port)
                            done()
                        }
                        override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                            Diag.log(
                                ctx,
                                "adb: mDNS resolve falhou ${failed.serviceName} erro=$errorCode"
                            )
                            done()
                        }
                    })
                }
            } catch (e: Throwable) {
                Diag.log(ctx, "adb: mDNS resolve exceção: ${rootCause(e)}")
                done()
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                Diag.log(ctx, "adb: mDNS serviço à vista: ${info.serviceName} ($type)")
                if (seen.add(info.serviceName + "|" + info.serviceType)) {
                    queue.offer(info)
                    processQueue()
                }
            }
            override fun onServiceLost(info: NsdServiceInfo) {
                Diag.log(ctx, "adb: mDNS serviço sumiu: ${info.serviceName} ($type)")
            }
            override fun onDiscoveryStarted(t: String) {
                Diag.log(ctx, "adb: mDNS procurando $t (rodada $round)")
            }
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, errorCode: Int) {
                Diag.log(ctx, "adb: mDNS discovery não começou ($t, erro $errorCode)")
                latch.countDown()
            }
            override fun onStopDiscoveryFailed(t: String, errorCode: Int) {}
        }
        return try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            foundRef.get()
        } catch (e: Throwable) {
            Diag.log(ctx, "adb: mDNS exceção ($type): ${rootCause(e)}")
            null
        } finally {
            try { nsd.stopServiceDiscovery(discoveryListener) } catch (_: Throwable) {}
        }
    }


    /**
     * v1.3.4: query mDNS crua (sem NSD/JmDNS): PTR do serviço
     * pra 224.0.0.251:5353 com bit QU (resposta unicast pra
     * porta efêmera nossa, sem brigar pela 5353 do sistema),
     * parse de SRV/A das respostas. Só aceita host do próprio
     * aparelho ou porta ocupada no loopback, igual ao NSD.
     */
    private fun rawMdnsQuery(
        ctx: Context, serviceType: String, timeoutMs: Long
    ): Endpoint? {
        val name = serviceType.removeSuffix(".") + ".local"
        val query = buildDnsQuery(name, 12) // PTR
        val group = java.net.InetAddress.getByName("224.0.0.251")
        val own = ownAddresses()
        val wifi = wifiIp(ctx)
        val deadline = System.currentTimeMillis() + timeoutMs
        var packets = 0
        java.net.MulticastSocket().use { sock ->
            sock.soTimeout = 700
            try { sock.timeToLive = 1 } catch (_: Throwable) {}
            var lastSend = 0L
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now - lastSend >= 1500) {
                    lastSend = now
                    try {
                        sock.send(
                            java.net.DatagramPacket(query, query.size, group, 5353)
                        )
                        Diag.log(ctx, "adb: mDNS cru query PTR $name enviada")
                    } catch (e: Throwable) {
                        Diag.log(ctx, "adb: mDNS cru envio falhou: ${rootCause(e)}")
                    }
                }
                val pkt = java.net.DatagramPacket(buf, buf.size)
                try {
                    sock.receive(pkt)
                } catch (_: java.net.SocketTimeoutException) {
                    continue
                } catch (e: Throwable) {
                    Diag.log(ctx, "adb: mDNS cru receive falhou: ${rootCause(e)}")
                    break
                }
                packets++
                val found = parseDnsResponse(
                    ctx, pkt.data, pkt.length, name, own, wifi
                )
                if (found != null) {
                    Diag.log(
                        ctx,
                        "adb: mDNS cru ACEITO ${found.host}:${found.port} " +
                            "($packets pacotes ouvidos)"
                    )
                    return found
                }
            }
        }
        Diag.log(ctx, "adb: mDNS cru sem SRV de $name ($packets pacotes ouvidos)")
        return null
    }

    private fun buildDnsQuery(name: String, qtype: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8 and 0xff); out.write(v and 0xff) }
        u16(0)          // id
        u16(0)          // flags: query padrão
        u16(1); u16(0); u16(0); u16(0) // qd=1
        for (label in name.split(".")) {
            val b = label.toByteArray(Charsets.UTF_8)
            out.write(b.size); out.write(b)
        }
        out.write(0)
        u16(qtype)
        u16(0x8001)     // class IN + bit QU (unicast)
        return out.toByteArray()
    }

    /** Lê nome DNS com compressão; devolve nome e próximo offset. */
    private fun readDnsName(data: ByteArray, start: Int): Pair<String, Int> {
        val sb = StringBuilder()
        var pos = start
        var next = -1
        var hops = 0
        while (pos < data.size && hops < 20) {
            val len = data[pos].toInt() and 0xff
            if (len == 0) {
                if (next < 0) next = pos + 1
                break
            }
            if (len and 0xc0 == 0xc0) {
                if (pos + 1 >= data.size) break
                val ptr = ((len and 0x3f) shl 8) or (data[pos + 1].toInt() and 0xff)
                if (next < 0) next = pos + 2
                pos = ptr; hops++
                continue
            }
            if (pos + 1 + len > data.size) break
            if (sb.isNotEmpty()) sb.append('.')
            sb.append(String(data, pos + 1, len, Charsets.UTF_8))
            pos += 1 + len
        }
        return sb.toString() to (if (next < 0) pos else next)
    }

    private fun parseDnsResponse(
        ctx: Context, data: ByteArray, length: Int,
        wanted: String, own: Set<String>, wifi: String?
    ): Endpoint? {
        if (length < 12) return null
        fun u16(off: Int) =
            ((data[off].toInt() and 0xff) shl 8) or (data[off + 1].toInt() and 0xff)
        val qd = u16(4); val an = u16(6); val ns = u16(8); val ar = u16(10)
        var pos = 12
        repeat(qd) {
            val (_, n) = readDnsName(data, pos)
            pos = n + 4
            if (pos > length) return null
        }
        var srvPort = -1
        var srvTarget = ""
        val aRecords = mutableMapOf<String, String>()
        var sawWanted = false
        repeat(an + ns + ar) {
            if (pos + 10 > length) return@repeat
            val (rname, n) = readDnsName(data, pos)
            pos = n
            if (pos + 10 > length) return@repeat
            val rtype = u16(pos)
            val rdlen = u16(pos + 8)
            val rdata = pos + 10
            if (rdata + rdlen > length) return@repeat
            val isWantedService = rname.endsWith(wanted) ||
                wanted.endsWith(rname.substringAfter('.', rname))
            when (rtype) {
                33 -> { // SRV: prio(2) peso(2) porta(2) alvo
                    if (rdlen >= 7 && (isWantedService || rname.contains("_adb-tls"))) {
                        srvPort = u16(rdata + 4)
                        srvTarget = readDnsName(data, rdata + 6).first
                        sawWanted = true
                        Diag.log(
                            ctx,
                            "adb: mDNS cru SRV $rname -> $srvTarget:$srvPort"
                        )
                    }
                }
                1 -> { // A
                    if (rdlen == 4) {
                        val ip = (0..3).joinToString(".") {
                            (data[rdata + it].toInt() and 0xff).toString()
                        }
                        aRecords[rname] = ip
                    }
                }
                12 -> { // PTR
                    val target = readDnsName(data, rdata).first
                    if (rname == wanted || target.contains("_adb-tls")) {
                        sawWanted = true
                        Diag.log(ctx, "adb: mDNS cru PTR $rname -> $target")
                    }
                }
            }
            pos = rdata + rdlen
        }
        if (!sawWanted || srvPort <= 0) return null
        val hostFromA = aRecords[srvTarget]
        val busy = loopbackPortBusy(srvPort)
        if (hostFromA != null && hostFromA !in own && !busy) {
            Diag.log(
                ctx,
                "adb: mDNS cru rejeitado $hostFromA:$srvPort " +
                    "(outro aparelho da rede)"
            )
            return null
        }
        val host = wifi ?: hostFromA?.takeIf { it in own } ?: "127.0.0.1"
        return Endpoint(host, srvPort)
    }

    /**
     * v1.3.4: varredura de portas SÓ no próprio aparelho
     * (loopback + IP Wi-Fi atual), faixa efêmera onde o adbd
     * de depuração sem fio escuta. Porta aberta não basta:
     * quem confirma é o handshake Kadb + shell echo depois.
     * Recusa em loopback é imediata, então 35k portas com
     * pool de threads leva segundos, com teto de tempo.
     */
    private fun scanOpenPorts(
        ctx: Context, hosts: List<String>, deadlineMs: Long
    ): List<Endpoint> {
        val range = 30000..65535
        val total = hosts.size * (range.last - range.first + 1)
        val done = java.util.concurrent.atomic.AtomicInteger(0)
        val open = java.util.concurrent.ConcurrentLinkedQueue<Endpoint>()
        val pool = java.util.concurrent.Executors.newFixedThreadPool(96)
        val deadline = System.currentTimeMillis() + deadlineMs
        Diag.log(
            ctx,
            "adb: varredura de portas em $hosts faixa " +
                "${range.first}-${range.last} (só este aparelho)"
        )
        for (host in hosts) {
            for (port in range) {
                pool.execute {
                    try {
                        java.net.Socket().use { s ->
                            s.connect(
                                java.net.InetSocketAddress(host, port), 250
                            )
                            open.add(Endpoint(host, port))
                        }
                    } catch (_: Throwable) {
                        // recusada/fechada: esperado na imensa maioria
                    } finally {
                        val d = done.incrementAndGet()
                        if (d % 8000 == 0) {
                            val pct = d * 100 / total
                            phase("adb_phase_scan_ports", "$pct%")
                            Diag.log(
                                ctx,
                                "adb: varredura $pct% " +
                                    "(${open.size} portas abertas até aqui)"
                            )
                        }
                    }
                }
            }
        }
        pool.shutdown()
        val waitMs = (deadline - System.currentTimeMillis()).coerceAtLeast(1000)
        val finished = try {
            pool.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) { false }
        if (!finished) {
            pool.shutdownNow()
            Diag.log(ctx, "adb: varredura estourou o teto de tempo, usando o que achou")
        }
        // Porta efêmera alta primeiro (adbd sorteia nessa faixa),
        // sem duplicar porta entre loopback/IP.
        val result = open.distinctBy { it.port }
            .sortedByDescending { it.port }
        Diag.log(
            ctx,
            "adb: varredura fim: ${result.size} portas abertas " +
                result.take(30).joinToString(",") { "${it.host}:${it.port}" }
        )
        return result
    }

    private fun shell(cmd: String): Pair<Int, String> {
        val k = kadb ?: return -1 to "sem conexão"
        val r = k.shell(cmd)
        return r.exitCode to (r.output + r.errorOutput).trim()
    }

    class AdbFail(val key: String, detail: String = "") : Exception(detail)

    /**
     * Ativa (thread de fundo): pareia se vier código, conecta,
     * roda a bateria de configuração com verificação e grava o
     * boot atual. [pairOnly] só pareia (botão Parear separado).
     * v1.2.1: cada etapa publica fase/erro visíveis — silêncio
     * nunca mais. [onDone] na thread de fundo; UI posta pra main.
     */
    fun activateAsync(
        ctx: Context,
        host: String,
        pairingCode: String?,
        pairPortManual: Int?,
        connectPortManual: Int?,
        pairOnly: Boolean = false,
        onDone: (Boolean) -> Unit
    ) {
        if (busy) {
            errorKey = "adb_err_busy"; errorDetail = ""
            onDone(false); return
        }
        busy = true
        busySinceMs = System.currentTimeMillis()
        lastError = null
        errorKey = null; errorDetail = ""
        // v1.2.2: host vazio/127.0.0.1 = automático (mDNS manda).
        // Host digitado diferente de loopback é manual de verdade.
        val manualHost = host.trim().takeIf { it.isNotEmpty() && it != "127.0.0.1" }
        Thread {
            var ok = false
            // v1.2.4: etapa + endpoint atuais, pra toda falha
            // nomear onde parou (descoberta/pareamento/conexão/
            // shell) e em qual host:porta.
            var stage = "certificado"
            var endpoint = "-"
            try {
                ensureCert(ctx)
                stage = "descoberta"
                val wifi = wifiIp(ctx)
                Diag.log(
                    ctx,
                    "adb: início (wifiIp=${wifi ?: "nenhum"}, manual=${manualHost ?: "-"})"
                )
                if (!pairingCode.isNullOrBlank()) {
                    // Só dígitos: espaço/letra colada pelo teclado
                    // não pode virar "código errado" no SPAKE2.
                    val code = pairingCode.filter { it.isDigit() }
                    if (code.length != 6) throw AdbFail("adb_err_no_code")
                    stage = "descoberta-pareamento"
                    val discovered = if (pairPortManual == null) {
                        phase("adb_phase_search_pair")
                        discoverEndpoint(ctx, "_adb-tls-pairing._tcp.", 15000)
                            ?: throw AdbFail("adb_err_pair_not_found")
                    } else null
                    val pairPort = pairPortManual ?: discovered!!.port
                    // Ordem: host que o mDNS anunciou (IP Wi-Fi do
                    // adbd) -> IP Wi-Fi -> manual -> loopback.
                    val candidates = listOfNotNull(
                        discovered?.host, wifi, manualHost, "127.0.0.1"
                    ).distinct()
                    var lastErr: Throwable? = null
                    var paired = false
                    for (h in candidates) {
                        stage = "pareamento"; endpoint = "$h:$pairPort"
                        phase("adb_phase_pairing", "$h:$pairPort")
                        Diag.log(ctx, "adb: etapa=pareamento início em $h:$pairPort (código não logado)")
                        try {
                            runBlocking {
                                withTimeout(25000) {
                                    Kadb.pair(h, pairPort, code, "Prism Island")
                                }
                            }
                            paired = true
                            Diag.log(ctx, "adb: pareamento OK via $h")
                            break
                        } catch (e: Throwable) {
                            lastErr = e
                            Diag.log(
                                ctx,
                                "adb: parear em $h falhou: ${e.javaClass.simpleName}: ${e.message}"
                            )
                            // Recusa de autenticação SPAKE2 queima o
                            // código: não repetir nos outros hosts.
                            // Só tenta o próximo se nem conectou
                            // (recusado/timeout/rota), que não gasta
                            // o código.
                            val authRefused = e.javaClass.simpleName
                                .contains("PairAuth", ignoreCase = true)
                            if (authRefused) break
                        }
                    }
                    if (!paired) {
                        val e = lastErr
                        throw AdbFail(
                            "adb_err_pair_failed",
                            "etapa=pareamento em $endpoint; ${rootCause(e)}"
                        )
                    }
                    Prefs.setAdbPaired(ctx, true)
                    if (pairOnly) {
                        phase("adb_phase_paired")
                        ok = true
                        return@Thread
                    }
                } else if (pairOnly) {
                    throw AdbFail("adb_err_no_code")
                }
                stage = "descoberta-conexão"
                // v1.3.3 (reboot dele 21:56): IP mudou no reboot
                // (.11 -> .10), endpoint salvo velho estourou
                // EHOSTUNREACH e a descoberta única não achou o
                // novo. Agora: IP ATUAL primeiro, endpoint velho
                // invalidado na falha e descoberta mDNS em até
                // 3 rodadas espaçadas, tudo logado por candidato.
                val wifiNow = wifiIp(ctx) ?: wifi
                val adbWifiSetting = adbWifiEnabled(ctx)
                // v1.5.5 (log 14:39): adb_wifi_enabled=0 e a
                // ativacao ficava em loop de varredura de portas
                // segurando busy, bloqueando a forca do listener.
                // Desligada = falha rapida nomeando o conserto,
                // sem mDNS/varredura. Manual explicito segue.
                if (adbWifiSetting == 0 && connectPortManual == null) {
                    throw AdbFail(
                        "adb_err_wireless_off",
                        "adb_wifi_enabled=0; liga a Depuracao sem fio " +
                            "nas Opcoes do desenvolvedor e toca Ativar de novo"
                    )
                }
                Diag.log(
                    ctx,
                    "adb: candidatos wifiAtual=${wifiNow ?: "-"} " +
                        "adb_wifi_enabled=$adbWifiSetting"
                )
                var lastErr: Throwable? = null
                var shellOk = false
                // v1.3.4: resumo de TODAS as tentativas, pra o
                // erro final nomear último candidato e motivo —
                // nunca mais "sem exceção registrada" (print 22:04).
                val attempts = mutableListOf<String>()
                fun tryCandidates(
                    cands: List<Endpoint>, origem: String,
                    connectTimeoutMs: Int = 4000,
                    socketTimeoutMs: Int = 15000
                ): Boolean {
                    for (cand in cands.distinct()) {
                        val h = cand.host; val connectPort = cand.port
                        stage = "conexão"; endpoint = "$h:$connectPort"
                        phase("adb_phase_connecting", "$h:$connectPort")
                        Diag.log(
                            ctx,
                            "adb: candidato ($origem) $h:$connectPort tentando"
                        )
                        try {
                            kadb?.close()
                            kadb = Kadb.create(h, connectPort, connectTimeoutMs, socketTimeoutMs)
                            val (code, out) = shell("echo prism-ok")
                            check(code == 0 && out.contains("prism-ok")) {
                                "shell: $out"
                            }
                            lastEndpoint = cand
                            Prefs.setAdbLastEndpoint(ctx, h, connectPort)
                            Diag.log(
                                ctx,
                                "adb: shell OK via $origem $h:$connectPort " +
                                    "(endpoint salvo)"
                            )
                            return true
                        } catch (e: Throwable) {
                            lastErr = e
                            attempts.add(
                                "$origem $h:$connectPort -> ${rootCause(e)}"
                            )
                            Diag.log(
                                ctx,
                                "adb: candidato ($origem) $h:$connectPort " +
                                    "falhou: ${rootCause(e)}"
                            )
                        }
                    }
                    return false
                }
                if (connectPortManual != null) {
                    shellOk = tryCandidates(
                        listOfNotNull(
                            Endpoint(
                                manualHost ?: wifiNow ?: "127.0.0.1",
                                connectPortManual
                            ),
                            wifiNow?.let { Endpoint(it, connectPortManual) },
                            Endpoint("127.0.0.1", connectPortManual)
                        ), "manual"
                    )
                } else {
                    val saved = Prefs.adbLastEndpoint(ctx)
                    if (saved != null) {
                        Diag.log(
                            ctx,
                            "adb: endpoint salvo ${saved.first}:${saved.second} " +
                                "(IP atual ${wifiNow ?: "-"})"
                        )
                        shellOk = tryCandidates(
                            listOfNotNull(
                                // IP atual + porta salva primeiro:
                                // reboot troca IP, porta pode ficar.
                                wifiNow?.let { Endpoint(it, saved.second) },
                                Endpoint(saved.first, saved.second),
                                Endpoint("127.0.0.1", saved.second)
                            ), "salvo"
                        )
                        if (!shellOk) {
                            // Velho não responde: invalida na hora,
                            // nunca fica preso nele.
                            Prefs.clearAdbLastEndpoint(ctx)
                            lastEndpoint = null
                            Diag.log(
                                ctx,
                                "adb: endpoint salvo INVALIDADO " +
                                    "(${saved.first}:${saved.second}), " +
                                    "indo pra descoberta mDNS"
                            )
                        }
                    }
                    var round = 0
                    while (!shellOk && round < 2) {
                        round++
                        stage = "descoberta-conexão"
                        phase(
                            "adb_phase_search_round", "$round/2"
                        )
                        Diag.log(
                            ctx,
                            "adb: descoberta mDNS rodada $round/2"
                        )
                        val d = discoverEndpoint(
                            ctx, "_adb-tls-connect._tcp", 12000
                        )
                        if (d != null) {
                            shellOk = tryCandidates(
                                listOfNotNull(
                                    wifiNow?.let { Endpoint(it, d.port) },
                                    d,
                                    manualHost?.let { Endpoint(it, d.port) },
                                    Endpoint("127.0.0.1", d.port)
                                ), "mDNS rodada $round"
                            )
                        } else {
                            attempts.add(
                                "mDNS rodada $round -> nenhum serviço " +
                                    "_adb-tls-connect anunciado"
                            )
                            Diag.log(
                                ctx,
                                "adb: mDNS rodada $round/2 sem serviço " +
                                    "(depuração sem fio desligada?)"
                            )
                        }
                        // v1.3.4: mDNS não entregou a porta (caso
                        // dele pós-reboot) -> varredura de portas
                        // do próprio aparelho + handshake Kadb em
                        // cada porta aberta. Só este aparelho,
                        // nunca a rede.
                        if (!shellOk && round == 1) {
                            stage = "varredura-portas"
                            phase("adb_phase_scan_ports", "0%")
                            val scanHosts = listOfNotNull(
                                "127.0.0.1", wifiNow
                            ).distinct()
                            val openPorts = scanOpenPorts(
                                ctx, scanHosts, 45000
                            )
                            attempts.add(
                                "varredura -> ${openPorts.size} portas " +
                                    "abertas neste aparelho"
                            )
                            for (open in openPorts) {
                                if (shellOk) break
                                shellOk = tryCandidates(
                                    listOfNotNull(
                                        wifiNow?.let {
                                            Endpoint(it, open.port)
                                        },
                                        Endpoint("127.0.0.1", open.port)
                                    ), "varredura",
                                    connectTimeoutMs = 1500,
                                    socketTimeoutMs = 3000
                                )
                            }
                            if (!shellOk) {
                                Diag.log(
                                    ctx,
                                    "adb: varredura nenhuma porta era " +
                                        "o adbd (depuração desligada?)"
                                )
                            }
                        }
                        if (!shellOk && round < 2) Thread.sleep(2000)
                    }
                }
                if (!shellOk) {
                    // Nada respondeu em 3 rodadas: o provável é a
                    // depuração sem fio ter desligado no reboot
                    // (Android desliga). Erro instrui religar; o
                    // botão direto pras opções já está no cartão.
                    val e = lastErr
                    val lastAttempt = attempts.lastOrNull()
                        ?: "nenhum candidato foi tentado"
                    throw AdbFail(
                        "adb_err_wireless_off",
                        "etapa=conexão; último candidato: $lastAttempt; " +
                            "adb_wifi_enabled=$adbWifiSetting; " +
                            "tentativas=${attempts.size}; " +
                            "motivo final: ${rootCause(e)}"
                    )
                }
                connected = true
                stage = "shell-configuração"
                phase("adb_phase_configuring")
                Diag.log(ctx, "adb: shell conectado, rodando configuração")
                lastSteps = runSetup(ctx)
                Prefs.setAdbActivatedBoot(ctx, bootCount(ctx))
                phase("adb_phase_done")
                ok = true
                Diag.log(
                    ctx,
                    "adb: ATIVADO neste boot (${lastSteps.count { it.ok }}/${lastSteps.size} itens OK)"
                )
            } catch (e: AdbFail) {
                connected = false
                errorKey = e.key
                // Nunca vazio: sem detalhe, nomeia etapa+endpoint.
                errorDetail = e.message?.takeIf { it.isNotBlank() }
                    ?: "etapa=$stage em $endpoint; sem detalhe da exceção"
                lastError = e.key
                Diag.log(ctx, "adb: FALHOU etapa=$stage endpoint=$endpoint [${e.key}] $errorDetail")
            } catch (e: Throwable) {
                connected = false
                errorKey = "adb_err_generic"
                errorDetail = "etapa=$stage em $endpoint; ${rootCause(e)}"
                lastError = errorDetail
                Diag.log(ctx, "adb: FALHOU etapa=$stage endpoint=$endpoint $errorDetail | stack: " +
                    e.stackTrace.take(6).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
            } finally {
                busy = false
                busySinceMs = 0L
                // v1.2.5: callback da UI também não pode fechar
                // o app se algo estourar lá dentro.
                try { onDone(ok) } catch (e: Throwable) {
                    Diag.log(ctx, "adb: onDone estourou: ${rootCause(e)}")
                }
            }
        }.start()
    }

    /** Bateria de configuração; cada item verificado por leitura. */
    private fun runSetup(ctx: Context): List<Step> {
        val pkg = ctx.packageName
        val listener = "$pkg/$pkg.IslandListenerService"
        val steps = mutableListOf<Step>()
        fun step(key: String, cmd: String, verifyCmd: String, verify: (String) -> Boolean) {
            val ok = try {
                val (c1, o1) = shell(cmd)
                val (_, o2) = shell(verifyCmd)
                val good = verify(o2)
                Diag.log(ctx, "adb: $key -> ${if (good) "OK" else "FALHOU"} (cmd exit=$c1 ${o1.take(80)} | verify=${o2.take(120)})")
                good
            } catch (e: Throwable) {
                Diag.log(ctx, "adb: $key exceção ${e.javaClass.simpleName}: ${e.message}")
                false
            }
            steps.add(Step(key, ok))
        }
        // Acesso às notificações (listener) — funciona no Xiaomi
        // mesmo sem "Configurações de segurança".
        step(
            "adb_step_listener",
            "cmd notification allow_listener $listener",
            "settings get secure enabled_notification_listeners"
        ) { it.contains(pkg) }
        // Sobrepor a outros apps.
        step(
            "adb_step_overlay",
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "appops get $pkg SYSTEM_ALERT_WINDOW"
        ) { it.contains("allow") }
        // Acesso ao uso (timing da música).
        step(
            "adb_step_usage",
            "appops set $pkg GET_USAGE_STATS allow",
            "appops get $pkg GET_USAGE_STATS"
        ) { it.contains("allow") }
        // Notificações (pode exigir segurança Xiaomi; falha gracioso).
        step(
            "adb_step_notifications",
            "pm grant $pkg android.permission.POST_NOTIFICATIONS",
            "dumpsys package $pkg | grep -A2 POST_NOTIFICATIONS"
        ) { it.contains("granted=true") }
        // Bateria: whitelist do Doze (sobrevive a reboot).
        step(
            "adb_step_battery",
            "dumpsys deviceidle whitelist +$pkg",
            "cmd deviceidle whitelist"
        ) { it.contains(pkg) }
        // Autostart MIUI/HyperOS = appop 10008.
        step(
            "adb_step_autostart",
            "appops set $pkg 10008 allow",
            "appops get $pkg 10008"
        ) { it.contains("allow") }
        // Rodar/iniciar em segundo plano (ops MIUI 10021/10022 +
        // RUN_ANY_IN_BACKGROUND): HyperOS parar de matar a ilha.
        step(
            "adb_step_background",
            "appops set $pkg RUN_ANY_IN_BACKGROUND allow; " +
                "appops set $pkg 10021 allow; appops set $pkg 10022 allow",
            "appops get $pkg RUN_ANY_IN_BACKGROUND"
        ) { it.contains("allow") }
        // Indicador mic/câmera do canto: tenta desligar o do
        // sistema (a ilha vira o único). HyperOS pode ignorar —
        // a chave "Aviso de privacidade" manual continua valendo.
        step(
            "adb_step_privacy",
            "device_config put privacy camera_mic_icons_enabled false",
            "device_config get privacy camera_mic_icons_enabled"
        ) { it.contains("false") }
        // v1.3.4: banner duplicado escondido POR PADRÃO
        // enquanto notificações na ilha estão ligadas (ele
        // 22:06: ilha+banner duplicado não ficou legal).
        // Reversível em Opções; verify por leitura no step.
        if (Prefs.hideHeadsUp(ctx) && Prefs.notifEnabled(ctx)) {
            step(
                "adb_step_heads_up",
                "settings put global heads_up_notifications_enabled 0",
                "settings get global heads_up_notifications_enabled"
            ) { it.trim() == "0" }
        }
        // Focus/HyperIsland por app: sem comando público conhecido
        // no HyperOS; registra o que o sistema expõe e marca como
        // manual (passo 3 continua).
        try {
            val (_, out) = shell("settings list secure | grep -i focus")
            Diag.log(ctx, "adb: focus secure settings: ${out.take(200).ifBlank { "(nada)" }}")
        } catch (_: Throwable) {}
        steps.add(Step("adb_step_focus_manual", false, "manual"))
        return steps
    }

    // v1.3.1: listener cego após atualizações seguidas (print
    // dele 09:18: "nenhuma ainda nesta sessão" com Telegram
    // chegando). Atualizar mata o processo E a conexão shell;
    // requestRebind sozinho não reconecta no HyperOS dele.
    // Força de verdade: reconecta o ADB em silêncio (já pareado,
    // endpoint salvo/mDNS) e alterna o listener pelo shell
    // (disallow -> allow), igual ao toggle manual do passo 5.
    @Volatile private var lastListenerForceMs = 0L

    fun forceListenerReconnect(
        ctx: Context,
        reason: String,
        forceNow: Boolean = false,
        onDone: (Boolean) -> Unit = {}
    ) {
        val app = ctx.applicationContext
        // Anti-spam: abrir o app/vigia não pode disparar
        // descoberta mDNS a cada poucos segundos se falhar.
        if (!forceNow &&
            System.currentTimeMillis() - lastListenerForceMs < 20_000L
        ) {
            Diag.log(app, "listener: força ($reason) segurada pelo anti-spam 20s")
            onDone(false); return
        }
        if (adbWifiEnabled(app) == 0 && !(kadb != null && connected)) {
            Diag.log(app, "listener: depuracao sem fio DESLIGADA (adb_wifi_enabled=0) — liga nas Opcoes do desenvolvedor; rebind/toggle componente seguem sem ADB")
            onDone(false); return
        }
        if (busy) {
            val busyFor = System.currentTimeMillis() - busySinceMs
            Diag.log(app, "listener: forca ($reason) ADB ocupado ha ${busyFor/1000}s, reagendando 15s (rebind sem ADB ja foi)")
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (!NativeYield.listenerConnected) {
                    lastListenerForceMs = 0L
                    forceListenerReconnect(app, "$reason (retry pos-ocupado)", forceNow = true, onDone = onDone)
                } else onDone(true)
            }, 15_000L)
            return
        }
        lastListenerForceMs = System.currentTimeMillis()
        Diag.log(app, "listener: forçando reconexão via ADB ($reason)")
        if (kadb != null && connected) {
            Thread {
                val ok = toggleListenerShell(app, reason)
                try { onDone(ok) } catch (_: Throwable) {}
            }.start()
            return
        }
        if (!isActivated(app) || !Prefs.adbPaired(app)) {
            Diag.log(
                app,
                "listener: sem ADB ativado/pareado neste boot, " +
                    "força indisponível (toggle manual no passo 5)"
            )
            onDone(false); return
        }
        // Shell caiu com o processo (atualização): reconecta sem
        // código (pareamento persiste) e alterna o listener.
        activateAsync(app, "", null, null, null) { ok ->
            if (!ok) {
                Diag.log(app, "listener: reconexão ADB falhou ($reason): $errorDetail")
                try { onDone(false) } catch (_: Throwable) {}
                return@activateAsync
            }
            Thread {
                val toggled = toggleListenerShell(app, reason)
                try { onDone(toggled) } catch (_: Throwable) {}
            }.start()
        }
    }

    private fun toggleListenerShell(ctx: Context, reason: String): Boolean {
        val pkg = ctx.packageName
        val listener = "$pkg/$pkg.IslandListenerService"
        return try {
            val (c1, o1) = shell("cmd notification disallow_listener $listener")
            Diag.log(ctx, "listener: disallow_listener ($reason) exit=$c1 ${o1.take(80)}")
            Thread.sleep(600)
            var allowed = false
            for (attempt in 1..3) {
                val (c2, o2) = shell("cmd notification allow_listener $listener")
                val (_, verify) = shell(
                    "settings get secure enabled_notification_listeners"
                )
                allowed = verify.contains(pkg)
                Diag.log(
                    ctx,
                    "listener: allow_listener tentativa $attempt exit=$c2 " +
                        "${o2.take(80)} acessoNaLista=$allowed"
                )
                if (allowed) break
                Thread.sleep(600)
            }
            // Empurrão final pelo caminho oficial também.
            try {
                android.service.notification.NotificationListenerService
                    .requestRebind(
                        android.content.ComponentName(
                            ctx, IslandListenerService::class.java
                        )
                    )
            } catch (e: Throwable) {
                Diag.log(ctx, "listener: requestRebind pós-shell falhou: ${e.message}")
            }
            Diag.log(
                ctx,
                "listener: força via ADB ($reason) " +
                    if (allowed) "OK, acesso na lista, aguardando conexão"
                    else "FALHOU, acesso fora da lista"
            )
            allowed
        } catch (e: Throwable) {
            Diag.log(ctx, "listener: força via ADB exceção: ${rootCause(e)}")
            false
        }
    }

    /**
     * v1.3.2: esconde/mostra o banner heads-up duplicado via
     * shell (settings global heads_up_notifications_enabled).
     * Pesquisa: HyperBridge não suprime o banner original —
     * manda desligar "flutuantes" por app nas Configurações.
     * Com ADB obrigatório, o ajuste global é o caminho direto;
     * reversível aqui mesmo. HyperOS pode ignorar o ajuste —
     * verificação por leitura loga o valor real.
     */
    fun setHeadsUpHidden(
        ctx: Context,
        hidden: Boolean,
        onDone: (Boolean) -> Unit
    ) {
        val app = ctx.applicationContext
        fun apply(): Boolean = try {
            val value = if (hidden) "0" else "1"
            val (c1, o1) = shell(
                "settings put global heads_up_notifications_enabled $value"
            )
            val (_, verify) = shell(
                "settings get global heads_up_notifications_enabled"
            )
            var ok = verify.trim() == value
            Diag.log(
                app,
                "adb: heads_up_notifications_enabled=$value " +
                    "exit=$c1 ${o1.take(60)} verify=${verify.trim()} " +
                    if (ok) "OK" else "FALHOU (HyperOS ignorou?)"
            )
            if (!ok) {
                // Alternativa: procura ajuste de flutuantes/
                // heads-up que o HyperOS exponha em settings
                // e loga o que existir pra calibrar; a rota
                // por app manual fica no botão em Opções
                // (Configurações > Notificações > Flutuantes).
                try {
                    val (_, dump) = shell(
                        "settings list global | grep -iE 'heads|float'; " +
                            "settings list secure | grep -iE 'heads|float'; " +
                            "settings list system | grep -iE 'heads|float'"
                    )
                    Diag.log(
                        app,
                        "adb: heads-up ajustes expostos pelo HyperOS: " +
                            dump.take(300).ifBlank { "(nenhum)" }
                    )
                    // Segunda tentativa direta após o dump.
                    shell(
                        "settings put global " +
                            "heads_up_notifications_enabled $value"
                    )
                    val (_, verify2) = shell(
                        "settings get global heads_up_notifications_enabled"
                    )
                    ok = verify2.trim() == value
                    Diag.log(
                        app,
                        "adb: heads-up 2a tentativa verify=" +
                            "${verify2.trim()} " +
                            if (ok) "OK" else "FALHOU, usar flutuantes por app"
                    )
                } catch (e: Throwable) {
                    Diag.log(app, "adb: heads-up fallback exceção: ${rootCause(e)}")
                }
            }
            ok
        } catch (e: Throwable) {
            Diag.log(app, "adb: heads-up exceção: ${rootCause(e)}")
            false
        }
        if (kadb != null && connected) {
            Thread {
                val ok = apply()
                try { onDone(ok) } catch (_: Throwable) {}
            }.start()
            return
        }
        if (!isActivated(app) || !Prefs.adbPaired(app)) {
            Diag.log(app, "adb: heads-up sem ADB ativado/pareado")
            onDone(false)
            return
        }
        activateAsync(app, "", null, null, null) { ok ->
            if (!ok) {
                try { onDone(false) } catch (_: Throwable) {}
                return@activateAsync
            }
            Thread {
                val applied = apply()
                try { onDone(applied) } catch (_: Throwable) {}
            }.start()
        }
    }

    /** Desativa: fecha o shell e limpa o portão deste boot. */
    fun deactivate(ctx: Context) {
        try { kadb?.close() } catch (_: Throwable) {}
        kadb = null
        connected = false
        Prefs.setAdbActivatedBoot(ctx, -1)
        Diag.log(ctx, "adb: desativado pelo usuário (ilha não liga até reativar)")
    }

    // ---- pareamento pela notificação (igual Panda/LADB) ----
    // A janela do código nas Configurações fecha ao trocar de
    // app; responder pela notificação mantém ela aberta.
    const val ACTION_PAIR_CODE = "com.prismisland.app.ADB_PAIR_CODE"
    const val KEY_PAIR_CODE = "pair_code"
    private const val PAIR_NOTIF_ID = 4711
    private const val PAIR_CHANNEL = "prism_island_adb_pair"

    fun postPairNotification(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    PAIR_CHANNEL,
                    L10n.t(ctx, "adb_pair_notif_channel"),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val remoteInput = RemoteInput.Builder(KEY_PAIR_CODE)
            .setLabel(L10n.t(ctx, "adb_pair_notif_label"))
            .build()
        val intent = Intent(ctx, AdbPairReceiver::class.java).setAction(ACTION_PAIR_CODE)
        val pending = PendingIntent.getBroadcast(
            ctx, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val action = Notification.Action.Builder(
            null, L10n.t(ctx, "adb_pair_notif_action"), pending
        ).addRemoteInput(remoteInput).build()
        val notif = Notification.Builder(ctx, PAIR_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(L10n.t(ctx, "adb_pair_notif_title"))
            .setContentText(L10n.t(ctx, "adb_pair_notif_text"))
            .setStyle(Notification.BigTextStyle().bigText(L10n.t(ctx, "adb_pair_notif_text")))
            .addAction(action)
            .setAutoCancel(true)
            .build()
        nm.notify(PAIR_NOTIF_ID, notif)
        Diag.log(ctx, "adb: notificação de pareamento postada")
    }

    /**
     * v1.2.1: resultado visível pra quem pareou pela notificação
     * (antes a falha só ia pro log = "não acontece nada").
     */
    fun postStatusNotification(ctx: Context, titleKey: String, text: String) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(
                    PAIR_CHANNEL,
                    L10n.t(ctx, "adb_pair_notif_channel"),
                    NotificationManager.IMPORTANCE_HIGH
                )
            )
        }
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(ctx, PAIR_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(L10n.t(ctx, titleKey))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(PAIR_NOTIF_ID + 1, notif)
    }

    fun cancelPairNotification(ctx: Context) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(PAIR_NOTIF_ID)
    }
}

/** Recebe o código digitado na notificação e ativa. */
class AdbPairReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != AdbActivation.ACTION_PAIR_CODE) return
        val code = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(AdbActivation.KEY_PAIR_CODE)?.toString()?.trim()
        AdbActivation.cancelPairNotification(context)
        if (code.isNullOrBlank()) {
            AdbActivation.postStatusNotification(
                context, "adb_pair_notif_title",
                L10n.t(context, "adb_err_no_code")
            )
            return
        }
        Diag.log(context, "adb: código recebido pela notificação (não logado), ativando")
        AdbActivation.postStatusNotification(
            context, "adb_pair_notif_title", L10n.t(context, "adb_phase_pairing", "")
        )
        AdbActivation.activateAsync(context, "", code, null, null) { ok ->
            Diag.log(context, "adb: ativação via notificação ${if (ok) "OK" else "FALHOU"}")
            AdbActivation.postStatusNotification(
                context, "adb_pair_notif_title",
                if (ok) L10n.t(context, "toast_adb_ok")
                else L10n.t(
                    context, AdbActivation.errorKey ?: "adb_err_generic",
                    AdbActivation.errorDetail
                )
            )
            if (ok && Prefs.islandEnabled(context) &&
                Settings.canDrawOverlays(context)
            ) {
                try {
                    context.startForegroundService(
                        Intent(context, IslandService::class.java)
                    )
                } catch (e: Throwable) {
                    Diag.log(context, "adb: ilha não subiu pós-ativação: ${e.message}")
                }
            }
        }
    }
}
