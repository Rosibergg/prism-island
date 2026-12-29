package com.prismisland.app

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.media.AudioManager
import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** Última decisão de notificação (v1.3.0): Opções mostra pra print. */
object NotifDecision {
    @Volatile var last: String? = null
        private set
    fun record(ctx: Context, text: String) {
        // v1.3.1: persiste com hora — sobrevive a atualização e
        // processo morto (print dele 09:18: "nenhuma ainda").
        val hhmm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.US)
            .format(java.util.Date())
        val stamped = "$text ($hhmm)"
        last = stamped
        Prefs.setLastNotifDecision(ctx, stamped)
    }
    fun lastPersisted(ctx: Context): String? =
        last ?: Prefs.lastNotifDecision(ctx)
}

/** Um download detectado (ou simulado pelo botão de teste). */
data class DownloadInfo(
    val key: String,
    val pkg: String,
    val title: String,
    /** 0..100, ou -1 para indeterminado (anel girando, sem %). */
    val percent: Int,
    /** Quantos outros downloads estão ativos além deste. */
    val extraCount: Int = 0,
    /**
     * v1.1.5: download da ATUALIZAÇÃO DO SISTEMA (versão nova do
     * celular), não download comum. Visual próprio na ilha: símbolo
     * de atualização de um lado da câmera, anel de progresso do
     * outro (pedido dele). Prioridade é a mesma do download.
     */
    val systemUpdate: Boolean = false,
    /** v1.1.5: fase "Instalando…" (Play Store sem % nessa fase). */
    val installing: Boolean = false,
    /**
     * v1.2.8: operação do gerenciador de arquivos (delete/move/
     * copy/zip/files), não download. Visual próprio na ilha:
     * símbolo da operação de um lado, anel do outro.
     */
    val fileOp: String? = null
)

/**
 * Estado compartilhado do download mostrado na ilha. O listener publica;
 * o IslandService assina e desenha. Download é a mesma base do yielding:
 * sem acesso às notificações, nenhum dos dois enxerga os outros apps.
 */
object DownloadHub {
    @Volatile
    var current: DownloadInfo? = null
        private set

    @Volatile
    var onChanged: ((DownloadInfo?) -> Unit)? = null

    @Volatile
    var onComplete: ((DownloadInfo) -> Unit)? = null

    fun update(info: DownloadInfo?) {
        if (current == info) return
        current = info
        onChanged?.invoke(info)
    }

    fun complete(info: DownloadInfo) {
        onComplete?.invoke(info)
    }
}

/**
 * Listener do yielding (regras A/B) + fonte do download (v0.4.2).
 *
 * A v0.3 tinha este listener sozinho e a música dele passou batido com
 * tudo ativado; a v0.4 somou o sinal de áudio em OR e criou o falso
 * positivo do PiP (pílula sumiu com vídeo tocando, sem ilha nenhuma).
 * Na v0.4.1 este listener publica três coisas separadas pro hub
 * (MusicYield.kt): ilha focus ativa, mídia ativa (tocando/pausada na
 * janela) e mídia PRESENTE sem classificar tocando — esta última só
 * esconde junto do áudio tocando (regra B).
 *
 * Na v0.4.2 toda fonte de mídia é classificada ANTES do yielding
 * (MediaClassifier): MÚSICA, VÍDEO ou AMBÍGUA. O TLN+ (app.tln.plus,
 * o vídeo em PiP dele) e o YouTube postam mídia transport + sessão
 * igual a app de música, e a pílula sumia com vídeo em PiP e com
 * vídeo normal em tela cheia. Mídia de VÍDEO (e ambígua) NUNCA
 * esconde: nem tocando, nem pausada na janela, nem via regra B. Só
 * esconde ilha focus de outro app ou mídia classificada como MÚSICA.
 *
 * Yielding (listener): ilha nativa ativa =
 * - notificação de outro app com extras miui.focus.param /
 *   miui.system.focus.param (yield até sair, teto pelo islandTimeout
 *   declarado no JSON, em segundos, default 3600); ou
 * - mídia classificada como MÚSICA (categoria transport, template
 *   MediaStyle ou EXTRA_MEDIA_SESSION): TOCANDO = yield pelo
 *   portão da ilha do sistema; PAUSADA nunca esconde (v1.4.8,
 *   log dele 09:54: a janela de 10s do pause oscilava a pílula
 *   ao trocar de app com o Spotify pausado).
 *   Mídia de vídeo/ambígua é registrada no log e ignorada.
 * Nosso pacote é ignorado: a cápsula do cadeado não dispara yielding
 * contra nós, e nossas notificações não viram "download".
 *
 * Download: notificação de outro app, que NÃO seja mídia, com progresso
 * padrão (EXTRA_PROGRESS/EXTRA_PROGRESS_MAX/EXTRA_PROGRESS_INDETERMINATE,
 * categoria progress ou showProgress). Cobre o genérico — navegador/
 * DownloadManager, Play Store, Telegram e quem postar progresso padrão;
 * app que desenha a própria barra sem extras fica invisível aqui.
 * Múltiplos downloads: mostra o determinado mais avançado (empate: o
 * mais recente) e indica +N; indeterminado só aparece se não houver
 * determinado. Terminou = notificação removida depois de >=95% (ou
 * progresso que some da notificação) -> check verde por ~2s no overlay.
 * Download sem atualização por 5min é descartado (anti-órfão).
 *
 * Gravador de tela (v0.6.0, pedido dele: mostrar na ilha em vez das
 * notificações): notificação ongoing do gravador do HyperOS
 * (com.miui.screenrecorder, pacote confirmado por pesquisa; também
 * com.android.systemui, o gravador do Android) ou gravador genérico
 * com texto de gravação DE TELA + ação parar/pausar ou chronometer.
 * Mídia/chamada/progresso nunca viram gravador. Pausado = texto de
 * pausa ou ação de continuar/retomar presente. Tempo: chronometer
 * (when) quando houver, senão primeiro avistamento; pausa congela,
 * retomada continua de onde parou. Toda detecção (e notificação
 * ongoing do pacote conhecido que NÃO casar) é logada com pacote/
 * título/texto/ações/chronometer pra calibrar no aparelho dele.
 * Limite honesto: sem listener conectado não há sinal alternativo —
 * MediaProjection de outro app não é observável por API pública.
 */
class IslandListenerService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())

    private val focusExpiry = mutableMapOf<String, Long>()
    private val focusPkg = mutableMapOf<String, String>()
    // Mídia forte (transport/MediaStyle/sessão) e presença fraca (só
    // ações de transporte), cada uma já classificada música/vídeo/
    // ambígua. Só MÚSICA alimenta o yielding (v0.4.2).
    private val mediaEntries = mutableMapOf<String, MediaEntry>()
    private val mediaPresentOnly = mutableMapOf<String, MediaEntry>()
    private val mediaControllers = mutableMapOf<String, MediaController>()

    private class MediaEntry(
        val pkg: String,
        var playing: Boolean,
        var pausedSince: Long?,
        var classification: MediaClassification,
        var extras: android.os.Bundle?,
        var loggedDescribe: String? = null,
        // v1.3.10 (caminho B): false = estado desconhecido
        // (sem sessão/playbackState, ou presença fraca só por
        // ações de transporte) — só essa presença conta na
        // regra B com áudio. true + não tocando = pausada
        // sabida, que nunca esconde (v1.4.8).
        var stateKnown: Boolean = true
    )
    private val mediaCallbacks = mutableMapOf<String, MediaController.Callback>()
    private val downloads = mutableMapOf<String, DownloadEntry>()
    // OTP já publicado por chave de notificação (dedupe de update
    // da mesma notificação; código novo na mesma chave republica).
    private val otpSeen = mutableMapOf<String, String>()
    // v1.2.9: notificação já publicada/decidida por chave+
    // assinatura (update igual não republica nem reloga).
    private val notifSeen = mutableMapOf<String, String>()
    private val loggedNotifDecisions = mutableMapOf<String, String>()
    private val recorders = mutableMapOf<String, RecorderEntry>()
    private val loggedRecorderMisses = mutableSetOf<String>()
    // v1.1.5: notificação do atualizador sem progresso logada 1x
    // por chave, pra calibrar se ele não postar extras de progresso.
    private val loggedUpdaterMisses = mutableSetOf<String>()
    // v1.1.5: decisão de download logada 1x por chave+assinatura
    // (Play Store vista/ignorada e motivo, sem spam a cada update).
    private val loggedDownloadDecisions = mutableMapOf<String, String>()

    private class RecorderEntry(
        val key: String,
        val pkg: String,
        var title: String,
        var paused: Boolean,
        var baseElapsedMs: Long,
        var runningSinceMs: Long,
        var actions: List<RecordAction>,
        var contentIntent: android.app.PendingIntent?
    ) {
        fun toInfo() = ScreenRecordInfo(
            key, pkg, title, paused, baseElapsedMs, runningSinceMs,
            actions, contentIntent
        )
    }

    private data class DownloadEntry(
        val key: String,
        val pkg: String,
        var title: String,
        var percent: Int,
        var maxPercent: Int,
        var lastUpdate: Long,
        var lastLoggedPercent: Int,
        var systemUpdate: Boolean = false,
        var installing: Boolean = false,
        var fileOp: String? = null
    )

    private val reevaluateRunnable = Runnable { evaluateListener("prazo venceu") }
    // v1.1.3: download parado expira mesmo sem notificação nova.
    // Antes o descarte de 5min só era conferido em publishDownloads
    // chamado por evento; sem evento, download fantasma segurava
    // a idle pra sempre.
    private val downloadStaleRunnable = Runnable {
        Diag.log(this, "vida: conferindo download parado (teto de 5min sem atualizar)")
        publishDownloads()
    }

    companion object {
        @Volatile
        var instance: IslandListenerService? = null
            private set

        // Gravador de tela (v0.6.0): pacote do HyperOS confirmado por
        // pesquisa + gravador do Android (SystemUI).
        private val RECORDER_PACKAGES = setOf(
            "com.miui.screenrecorder",
            "com.android.systemui"
        )
        private val RECORDING_WORDS = listOf(
            "gravando", "gravação", "gravacao", "gravador", "recording",
            "record", "capturando", "toque para parar", "tap to stop"
        )
        // Notificação de gravação SALVA/concluída do mesmo app não é
        // gravação ativa (v0.7.0, ao relaxar o pacote conhecido).
        private val RECORDING_DONE_WORDS = listOf(
            "salv", "saved", "conclu", "finalizad", "finished",
            "pronto para compartilhar", "ready to share", "toque para abrir",
            "tap to open", "toque para ver", "tap to view"
        )
        private val SCREEN_RECORDING_WORDS = listOf(
            "gravação de tela", "gravacao de tela", "gravando a tela",
            "gravando tela", "screen record", "screen recording",
            "recording screen", "captura de tela", "capturando a tela"
        )
        // v1.1.5: atualizador do sistema Xiaomi/HyperOS. Pacote
        // confirmado por pesquisa (2026-12-21): com.android.updater
        // é o "System update" que baixa HyperOS/patches. Reforço por
        // texto cobre variantes de ROM/região com outro pacote.
        private val SYSTEM_UPDATER_PACKAGES = setOf(
            "com.android.updater"
        )
        private val SYSTEM_UPDATE_WORDS = listOf(
            "atualização do sistema", "atualizacao do sistema",
            "atualização de sistema", "baixando atualização",
            "baixando atualizacao", "nova versão do sistema",
            "system update", "software update", "downloading update",
            "actualización del sistema", "actualizacion del sistema",
            "descargando actualización", "descargando actualizacion",
            "系统更新", "系统升级", "下载更新", "hyperos", "miui"
        )
        // v1.1.5: Play Store (print dele 00:01, Fortnite
        // "Instalando..." e pílula idle vazia). A fase instalando
        // costuma vir sem extras de progresso e sem %; o download
        // pode trazer % só no texto. Cobrir os três formatos.
        private val STORE_PACKAGES = setOf("com.android.vending")
        private val DOWNLOADING_WORDS = listOf(
            "baixando", "downloading", "descargando", "下载中", "正在下载"
        )
        private val INSTALLING_WORDS = listOf(
            "instalando", "installing", "安装中", "正在安装"
        )
        // v1.4.5: progresso INTERNO do app (backup do WhatsApp,
        // sincronização, upload, restauração, exportar/importar)
        // postava extras de progresso e caía na ilha como
        // download (print dele 2026-12-22 09:07: "Backup em
        // andamento — Preparando o backup..." com barra). Ilha
        // de download é só arquivo baixando de verdade; isso
        // aqui fica fora, com o motivo logado. Loja/atualizador
        // e operação de arquivo têm caminho próprio e não são
        // barrados por esta lista.
        private val INTERNAL_PROGRESS_KINDS = listOf(
            "backup" to listOf(
                "backup", "cópia de segurança", "copia de seguranca",
                "copia de seguridad", "sauvegarde", "备份"
            ),
            "sincronização" to listOf(
                "sincroniz", "syncing", "sync in progress",
                "sincronizando", "同步"
            ),
            "upload" to listOf(
                "upload", "enviando", "subindo arquivo",
                "fazendo upload", "上传"
            ),
            "restauração" to listOf(
                "restaurando", "restoring", "restauración",
                "restauracion", "恢复中", "正在恢复"
            ),
            "exportação/importação" to listOf(
                "exportando", "exporting", "importando",
                "importing", "导出中", "导入中"
            )
        )
        // v1.2.8: gerenciador de arquivos. Apagar arquivo postava
        // progresso genérico e caía na ilha como download (print/
        // relato dele 2026-12-21). Pacotes Xiaomi + DocumentsUI;
        // genérico entra pela palavra da operação + progresso.
        private val FILE_MANAGER_PACKAGES = setOf(
            "com.mi.android.globalFileexplorer",
            "com.android.fileexplorer",
            "com.miui.fileexplorer",
            "com.google.android.documentsui",
            "com.android.documentsui",
            "ru.zdevs.zarchiver"
        )
        private val FILE_DELETE_WORDS = listOf(
            // v1.5.4 (print dele 12:26, ZArchiver "Removendo
            // arquivos" virou "Movendo" na ilha): "removendo"
            // CONTÉM "movendo" — delete é checado primeiro e
            // precisa das formas de remover em pt/en/es.
            "apagando", "excluindo", "deletando", "deleting",
            "removendo", "removing", "eliminando", "borrando",
            "正在删除", "删除中"
        )
        private val FILE_MOVE_WORDS = listOf(
            "movendo", "moving files", "moviendo", "正在移动", "移动中"
        )
        private val FILE_COPY_WORDS = listOf(
            "copiando", "copying", "正在复制", "复制中"
        )
        private val FILE_ZIP_WORDS = listOf(
            "compactando", "descompactando", "extraindo",
            "compressing", "extracting", "unzipping", "zipping",
            "comprimiendo", "extrayendo", "正在压缩", "正在解压",
            "压缩中", "解压中"
        )
        // v1.2.9: notificação saindo da ilha. Sistema nunca
        // entra; modo "só mensagens" usa categoria/template ou
        // pacote de mensagem conhecido.
        private val NOTIF_SYSTEM_PREFIXES = listOf(
            "android", "com.android.systemui", "com.miui.",
            "com.xiaomi.", "com.google.android.gms"
        )
        private val MESSAGING_PACKAGES = setOf(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger",
            "org.telegram.messenger.web", "com.facebook.orca",
            "com.instagram.android", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.android.mms",
            "com.miui.mms", "com.discord", "com.snapchat.android",
            "com.twitter.android", "com.google.android.gm",
            "com.microsoft.office.outlook", "com.yahoo.mobile.client.android.mail",
            "org.thoughtcrime.securesms", "com.viber.voip",
            "jp.naver.line.android", "com.skype.raider"
        )
        private val PAUSED_WORDS = listOf("pausad", "paused", "em pausa")
        private val PAUSE_WORDS = listOf("pausar", "pause")
        private val RESUME_WORDS = listOf(
            "continuar", "retomar", "resume", "continuar gravação"
        )
        private val STOP_WORDS = listOf(
            "parar", "stop", "encerrar", "finalizar", "concluir"
        )

        const val DOWNLOAD_STALE_MS = 5 * 60 * 1000L
        // v1.1.3: teto absoluto do yielding por ilha focus. Antes
        // só havia coerceAtLeast(1): um islandTimeout gigante de
        // outro app segurava nossa pílula escondida por horas/dias.
        const val FOCUS_TIMEOUT_MAX_SEC = 3600L
        const val COMPLETE_MIN_PERCENT = 95

        // Rebind periódico com backoff (v0.4.3): 5s, 10s, 20s, 40s,
        // teto 60s, enquanto o acesso estiver ativado e o listener
        // desconectado. Conectado/sem acesso: só vigia de leve, pra
        // perceber queda ou ativação nova sem reiniciar a ilha.
        private const val REBIND_FIRST_DELAY_MS = 5_000L
        private const val REBIND_MAX_DELAY_MS = 60_000L
        private const val WATCH_CONNECTED_MS = 60_000L
        private const val WATCH_NO_ACCESS_MS = 30_000L

        private val watchHandler = Handler(Looper.getMainLooper())
        private var watchCtx: Context? = null
        private var watchRunning = false
        private var rebindAttempts = 0
        // v1.3.1: desde quando está desconectado (vigia força
        // via ADB se passar de 60s assim).
        private var disconnectedSinceMs = 0L
        private var lastAdbForceMs = 0L
        private var lastComponentToggleMs = 0L
        private var nextRebindDelayMs = REBIND_FIRST_DELAY_MS
        private val watchRunnable = Runnable { watchTick() }

        private fun isAccessEnabled(ctx: Context): Boolean =
            android.provider.Settings.Secure.getString(
                ctx.contentResolver, "enabled_notification_listeners"
            )?.contains(ctx.packageName) == true

        /**
         * Vigia a conexão do listener enquanto a ilha roda. O log dele
         * na v0.4.2 (print 18:24) provou o caso: acesso ativado, listener
         * NÃO conectado (provável efeito das atualizações seguidas no
         * HyperOS), um único rebind na subida não resolveu e a antiga
         * regra C escondia a pílula pra qualquer áudio. Agora: rebind
         * periódico com backoff até conectar, e sem listener a pílula
         * simplesmente fica (regra C removida).
         */
        fun startRebindWatch(ctx: Context) {
            watchCtx = ctx.applicationContext
            if (watchRunning) return
            watchRunning = true
            watchHandler.post(watchRunnable)
        }

        fun stopRebindWatch() {
            watchRunning = false
            watchHandler.removeCallbacks(watchRunnable)
            rebindAttempts = 0
            nextRebindDelayMs = REBIND_FIRST_DELAY_MS
        }

        /**
         * Tentativa imediata (subida do serviço, volta pra tela inicial
         * depois de mexer no acesso): garante a vigia rodando e força
         * uma checagem agora, sem esperar o backoff.
         */
        fun requestRebindIfNeeded(ctx: Context) {
            startRebindWatch(ctx)
            // v1.3.1: abrir o app com listener cego força via
            // ADB na hora (anti-spam de 20s dentro da força).
            if (isAccessEnabled(ctx) && !NativeYield.listenerConnected) {
                AdbActivation.forceListenerReconnect(ctx, "abriu o app")
            }
            watchHandler.removeCallbacks(watchRunnable)
            watchHandler.post(watchRunnable)
            // v0.7.0: gravação já ativa quando o serviço/tela sobe não
            // pode depender de uma notificação nova — varre as ativas.
            instance?.rescanActiveNotifications("tela inicial/serviço")
        }

        /**
         * v1.5.5: reconexao em camadas. requestRebind sozinho
         * nao reconectava no HyperOS (print 14:38, ultima
         * notificacao 12:41). Toggle do componente via
         * PackageManager forca unbind/bind sem ADB; ADB
         * disallow/allow entra como camada seguinte.
         */
        fun reconnectNow(ctx: Context, reason: String) {
            val app = ctx.applicationContext
            val comp = ComponentName(app, IslandListenerService::class.java)
            Diag.log(app, "listener: reconectar agora ($reason) camadas=requestRebind+toggleComponente+ADB")
            try { requestRebind(comp) } catch (e: Throwable) {
                Diag.log(app, "listener: requestRebind falhou: ${e.message}")
            }
            Thread {
                try {
                    val pm = app.packageManager
                    pm.setComponentEnabledSetting(
                        comp,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    Diag.log(app, "listener: componente DESLIGADO ($reason)")
                    Thread.sleep(700)
                    pm.setComponentEnabledSetting(
                        comp,
                        android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        android.content.pm.PackageManager.DONT_KILL_APP
                    )
                    Diag.log(app, "listener: componente RELIGADO ($reason), pedindo rebind")
                } catch (e: Throwable) {
                    Diag.log(app, "listener: toggle componente falhou: ${e.message}")
                    try {
                        app.packageManager.setComponentEnabledSetting(
                            comp,
                            android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            android.content.pm.PackageManager.DONT_KILL_APP
                        )
                    } catch (_: Throwable) {}
                }
                listOf(800L, 2000L, 5000L).forEach { delay ->
                    watchHandler.postDelayed({
                        if (!NativeYield.listenerConnected) {
                            try { requestRebind(comp) } catch (_: Throwable) {}
                            Diag.log(app, "listener: rebind pos-toggle +${delay}ms conectado=${NativeYield.listenerConnected}")
                        }
                    }, delay)
                }
            }.start()
            AdbActivation.forceListenerReconnect(app, reason, forceNow = true)
        }

        private fun watchTick() {
            if (!watchRunning) return
            val ctx = watchCtx ?: return
            val enabled = isAccessEnabled(ctx)
            NativeYield.setListenerAccessEnabled(enabled)
            val nextDelay = when {
                NativeYield.listenerConnected -> {
                    disconnectedSinceMs = 0L
                    // Varredura periódica (60s): pega gravação que
                    // começou com o listener fora e já estava ativa.
                    instance?.rescanActiveNotifications("vigia periódica")
                    if (rebindAttempts > 0) {
                        Diag.log(
                            ctx,
                            "listener: reconectou após $rebindAttempts " +
                                "tentativa(s) de rebind"
                        )
                    }
                    rebindAttempts = 0
                    nextRebindDelayMs = REBIND_FIRST_DELAY_MS
                    WATCH_CONNECTED_MS
                }
                enabled -> {
                    // v1.3.1: desconectado há >60s = requestRebind
                    // não bastou; força pelo shell ADB (1x/min).
                    val nowMs = System.currentTimeMillis()
                    if (disconnectedSinceMs == 0L) disconnectedSinceMs = nowMs
                    if (nowMs - disconnectedSinceMs > 15_000L &&
                        nowMs - lastComponentToggleMs > 60_000L
                    ) {
                        lastComponentToggleMs = nowMs
                        Diag.log(ctx, "listener: desconectado ha ${(nowMs-disconnectedSinceMs)/1000}s, toggle componente+ADB (v1.5.5)")
                        reconnectNow(ctx, "vigia >15s desconectado")
                    }
                    if (nowMs - disconnectedSinceMs > 60_000L &&
                        nowMs - lastAdbForceMs > 60_000L
                    ) {
                        lastAdbForceMs = nowMs
                        Diag.log(
                            ctx,
                            "listener: desconectado há " +
                                "${(nowMs - disconnectedSinceMs) / 1000}s, " +
                                "forçando via ADB"
                        )
                        AdbActivation.forceListenerReconnect(
                            ctx, "vigia >60s desconectado"
                        )
                    }
                    rebindAttempts++
                    try {
                        requestRebind(
                            ComponentName(ctx, IslandListenerService::class.java)
                        )
                        Diag.log(
                            ctx,
                            "listener: acesso ativado mas não conectado, " +
                                "pedi rebind (tentativa $rebindAttempts, " +
                                "próxima em ${nextRebindDelayMs / 1000}s se " +
                                "não conectar; se persistir, desativa e ativa " +
                                "de novo o Prism Island no acesso às " +
                                "notificações)"
                        )
                    } catch (e: Exception) {
                        Diag.log(ctx, "ERRO requestRebind do listener: ${e.message}")
                    }
                    val delay = nextRebindDelayMs
                    nextRebindDelayMs =
                        minOf(nextRebindDelayMs * 2, REBIND_MAX_DELAY_MS)
                    delay
                }
                else -> {
                    disconnectedSinceMs = 0L
                    rebindAttempts = 0
                    nextRebindDelayMs = REBIND_FIRST_DELAY_MS
                    WATCH_NO_ACCESS_MS
                }
            }
            if (watchRunning) watchHandler.postDelayed(watchRunnable, nextDelay)
        }
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
        NativeYield.init(this)
        Diag.log(this, "listener: serviço criado (aguardando conexão)")
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        NativeYield.setListenerConnected(true)
        val active = try {
            activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            Diag.log(this, "ERRO lendo notificações ativas: ${e.message}")
            emptyList()
        }
        Diag.log(
            this,
            "listener: CONECTADO, ${active.size} notificações ativas pra varrer"
        )
        active.forEach { handlePosted(it, initial = true) }
        evaluateListener("listener conectou")
        publishDownloads()
        publishRecorder()
    }

    /**
     * Revarre as notificações ativas (v0.7.0): gravação já ativa
     * quando o listener (re)conectou, o serviço subiu ou a tela
     * inicial abriu entra sem precisar de notificação nova. Só loga
     * quando acha gravador ou muda algo — vigia de 60s não polui.
     */
    fun rescanActiveNotifications(reason: String) {
        if (!NativeYield.listenerConnected) return
        val active = try {
            activeNotifications?.toList() ?: emptyList()
        } catch (e: Exception) {
            Diag.log(this, "gravador: ERRO varrendo ativas ($reason): ${e.message}")
            return
        }
        val before = ScreenRecordHub.current?.signature()
        // v1.1.3 revalidação autoritativa: o que não está mais nas
        // notificações ativas não pode segurar yielding/idle como
        // fantasma (remoção perdida, app morto, ROM que não avisou).
        // Gravador/download/mídia/focus ausentes são podados aqui;
        // a vigia roda a cada 60s com o listener conectado.
        val activeKeys = active.map { it.key }.toSet()
        val ghostFocus = focusExpiry.keys.filter { it !in activeKeys }
        ghostFocus.forEach { key ->
            focusExpiry.remove(key)
            Diag.log(this, "vida: ilha focus fantasma de ${focusPkg.remove(key)} podada na varredura")
        }
        val ghostMedia = mediaEntries.keys.filter { it !in activeKeys }
        ghostMedia.forEach { key ->
            val entry = mediaEntries.remove(key)
            mediaControllers.remove(key)?.let { controller ->
                mediaCallbacks.remove(key)?.let { controller.unregisterCallback(it) }
            }
            Diag.log(this, "vida: mídia fantasma de ${entry?.pkg} podada na varredura")
        }
        mediaPresentOnly.keys.filter { it !in activeKeys }.forEach {
            mediaPresentOnly.remove(it)
        }
        val ghostDownloads = downloads.keys.filter { it !in activeKeys }
        ghostDownloads.forEach { key ->
            val entry = downloads.remove(key)
            Diag.log(this, "vida: download fantasma de ${entry?.pkg} podado na varredura")
        }
        val ghostRecorders = recorders.keys.filter { it !in activeKeys }
        ghostRecorders.forEach { key ->
            val entry = recorders.remove(key)
            Diag.log(this, "vida: gravador fantasma de ${entry?.pkg} podado na varredura")
        }
        if (MuseHub.current != null &&
            MuseHub.current?.key !in activeKeys
        ) {
            Diag.log(this, "muse-ilha: fantasma podado na varredura")
            MuseHub.update(null)
        }
        // Varredura também valida o TEXTO: ongoing que trocou
        // pra notificação normal não segura a cápsula.
        MuseHub.current?.let { cur ->
            val still = active.firstOrNull { it.key == cur.key }
            val txt = still?.notification?.extras?.let { ex ->
                listOf(
                    Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
                    Notification.EXTRA_BIG_TEXT
                ).joinToString(" ") {
                    ex.getCharSequence(it)?.toString().orEmpty()
                }.lowercase()
            }.orEmpty()
            val phrase = listOf(
                "está trabalhando", "esta trabalhando",
                "is working on", "está trabajando",
                "esta trabajando", "正在处理", "工作中"
            ).any { txt.contains(it) }
            if (still == null || !still.isOngoing || !phrase) {
                Diag.log(
                    this,
                    "muse-ilha: varredura podou (ongoing=" +
                        "${still?.isOngoing}, frase=$phrase)"
                )
                MuseHub.update(null)
            }
        }
        active.forEach { handlePosted(it, initial = true) }
        evaluateListener("varredura $reason")
        publishDownloads()
        publishRecorder()
        val after = ScreenRecordHub.current
        if (after != null && after.signature() != before) {
            Diag.log(
                this,
                "gravador: varredura ($reason) achou gravação ativa em " +
                    "${after.pkg} aos " +
                    ScreenRecordIsland.formatElapsed(after.elapsedMs())
            )
        }
    }

    override fun onListenerDisconnected() {
        NativeYield.setListenerConnected(false)
        Diag.log(
            this,
            "listener: DESCONECTADO (pílula fica visível; yielding/download " +
                "pausados até reconectar — rebind periódico ativo)"
        )
        clearAll("listener desconectou")
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        NativeYield.setListenerConnected(false)
        clearAll("listener destruído")
        super.onDestroy()
    }

    private fun clearAll(reason: String) {
        handler.removeCallbacks(reevaluateRunnable)
        handler.removeCallbacks(downloadStaleRunnable)
        focusExpiry.clear(); focusPkg.clear()
        mediaEntries.clear()
        mediaControllers.forEach { (key, controller) ->
            mediaCallbacks[key]?.let { controller.unregisterCallback(it) }
        }
        mediaControllers.clear(); mediaCallbacks.clear()
        mediaPresentOnly.clear()
        downloads.clear()
        otpSeen.clear()
        notifSeen.clear()
        loggedNotifDecisions.clear()
        NotifHub.update(null)
        MuseHub.update(null)
        OtpHub.update(null)
        recorders.clear()
        loggedRecorderMisses.clear()
        loggedUpdaterMisses.clear()
        loggedDownloadDecisions.clear()
        ScreenRecordHub.update(null)
        NativeYield.setListenerState(
            focusActive = false, mediaActive = false, mediaPresent = false,
            mediaPausedKnown = false,
            detail = "listener: $reason", presentDetail = "",
            ignoredDetail = ""
        )
        DownloadHub.update(null)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // v1.5.4: post NOSSO não republica nada. Antes, cada
        // cápsula nossa (idle/download) disparava
        // publishDownloads com o mapa vazio -> update(null) ->
        // cancelava o download de teste a cada progresso e a
        // idle repostava em ciclo de ~300ms (log dele 12:21,
        // variante subindo sem parar).
        if (sbn.packageName == packageName) return
        handlePosted(sbn, initial = false)
        evaluateListener("notificação postada")
        publishDownloads()
        publishRecorder()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val key = sbn.key
        var completed: DownloadInfo? = null
        if (focusExpiry.remove(key) != null) {
            Diag.log(this, "listener: ilha focus de ${focusPkg.remove(key)} saiu")
        }
        mediaEntries.remove(key)?.let { entry ->
            Diag.log(
                this,
                "listener: mídia de ${entry.pkg} " +
                    "(${entry.classification.kind.label}) saiu"
            )
            mediaControllers.remove(key)?.let { controller ->
                mediaCallbacks.remove(key)?.let { controller.unregisterCallback(it) }
            }
        }
        mediaPresentOnly.remove(key)
        downloads.remove(key)?.let { entry ->
            Diag.log(
                this,
                "download: notificação de ${entry.pkg} removida " +
                    "(\"${entry.title.take(40)}\", máx ${entry.maxPercent}%)"
            )
            if (entry.maxPercent >= COMPLETE_MIN_PERCENT) {
                completed = entry.toInfo(extraCount = 0)
            }
        }
        recorders.remove(key)?.let { entry ->
            Diag.log(
                this,
                "gravador: notificação de ${entry.pkg} removida " +
                    "(gravação parou; tempo final " +
                    "${ScreenRecordIsland.formatElapsed(entry.toInfo().elapsedMs())})"
            )
        }
        loggedRecorderMisses.remove(key)
        loggedUpdaterMisses.remove(key)
        loggedDownloadDecisions.remove(key)
        otpSeen.remove(key)
        notifSeen.remove(key)
        loggedNotifDecisions.remove(key)
        if (MuseHub.current?.key == key) {
            Diag.log(this, "muse-ilha: notificação do Muse saiu, cápsula sai")
            MuseHub.update(null)
        }
        // Usuário dispensou a original: ilha da notificação sai.
        if (NotifHub.current?.key == key &&
            NotifHub.current?.simulated == false
        ) {
            Diag.log(this, "notif-ilha: notificação original removida, ilha sai")
            NotifHub.update(null)
        }
        // Usuário dispensou a notificação original: ilha do código
        // sai junto (simulação não tem notificação original).
        if (OtpHub.current?.key == key && OtpHub.current?.simulated == false) {
            Diag.log(this, "otp: notificação original removida, ilha do código sai")
            OtpHub.update(null)
        }
        evaluateListener("notificação removida")
        publishDownloads()
        publishRecorder()
        // Check de conclusão só se não restou outro download pra mostrar.
        completed?.let { info ->
            if (DownloadHub.current == null) DownloadHub.complete(info)
        }
    }

    private fun handlePosted(sbn: StatusBarNotification, initial: Boolean) {
        val pkg = sbn.packageName
        if (pkg == packageName) return
        val notif = sbn.notification ?: return
        val extras = notif.extras
        val category = notif.category
        val key = sbn.key

        val focusParam = extras?.getString("miui.focus.param")
            ?: extras?.getString("miui.system.focus.param")
        val isFocus = focusParam != null ||
            extras?.containsKey("miui.focus.param") == true ||
            extras?.containsKey("miui.system.focus.param") == true

        @Suppress("DEPRECATION")
        val mediaToken = extras?.getParcelable<MediaSession.Token>(
            Notification.EXTRA_MEDIA_SESSION
        )
        val template = extras?.getString(Notification.EXTRA_TEMPLATE)
        val isMedia = category == Notification.CATEGORY_TRANSPORT ||
            mediaToken != null ||
            template == "android.app.Notification\$MediaStyle"

        // Gravador de tela (v0.6.0) antes de mídia/download: a ação
        // "pausar" dele pareceria presença de mídia pra regra B, e ele
        // nunca é download. Ilha focus dele mesmo segue registrada
        // abaixo (yielding segura nossa ilha se o HyperOS já mostrar).
        // v1.3.4: Muse trabalhando (pedido dele 22:09, print
        // da ongoing "Muse está trabalhando no seu pedido",
        // pacote com.facebook.aura). Estado contínuo igual
        // gravador: entra cedo, não vira yielding/download/
        // notificação comum; some quando a ongoing sair.
        if (handleMuse(sbn, pkg)) {
            mediaPresentOnly.remove(key)
            downloads.remove(key)
            if (focusExpiry.remove(key) != null) focusPkg.remove(key)
            return
        }

        val isRecorder = handleRecorder(sbn, pkg, category, isMedia)
        if (isRecorder) {
            mediaPresentOnly.remove(key)
            downloads.remove(key)
            // v0.7.0: focus da PRÓPRIA notificação do gravador não
            // entra no yielding — senão ele mesmo segurava a ilha do
            // gravador ("música mandando") e a pílula ficava idle.
            if (focusExpiry.remove(key) != null) focusPkg.remove(key)
            return
        }

        // Código de verificação (v1.1.0): só notificação NOVA (não
        // varredura inicial/periódica — código velho não volta pra
        // ilha), sem ilha focus própria (se o HyperOS já mostra,
        // não duplica) e fora de mídia/gravador (já tratados).
        var otpDetected = false
        if (!initial && !isFocus && !isMedia) {
            otpDetected = handleOtp(sbn, pkg, category)
        }

        if (isFocus) {
            val timeoutSec = focusParam?.let { param ->
                Regex(""""islandTimeout"\s*:\s*(\d+)""")
                    .find(param)?.groupValues?.get(1)?.toLongOrNull()
            } ?: 3600L
            val cappedTimeoutSec = timeoutSec.coerceIn(1, FOCUS_TIMEOUT_MAX_SEC)
            if (cappedTimeoutSec != timeoutSec) {
                Diag.log(
                    this,
                    "vida: islandTimeout de $pkg era ${timeoutSec}s; " +
                        "teto absoluto de ${FOCUS_TIMEOUT_MAX_SEC}s aplicado " +
                        "pra não segurar a pílula escondida pra sempre"
                )
            }
            val isNew = !focusExpiry.containsKey(key)
            focusExpiry[key] =
                System.currentTimeMillis() + cappedTimeoutSec * 1000L
            focusPkg[key] = pkg
            if (isNew) {
                Diag.log(
                    this,
                    "listener: ilha nativa focus de $pkg " +
                        "(categoria=$category, timeout=${cappedTimeoutSec}s" +
                        "${if (initial) ", já estava ativa" else ""})"
                )
            }
        }
        // Gravador com focus próprio: já registrou os dois; não cai
        // em mídia/download.
        if (isRecorder) return

        if (isMedia) {
            mediaPresentOnly.remove(key)
            val (playing, stateKnown, metadata) =
                registerMediaController(key, mediaToken)
            val classification =
                MediaClassifier.classify(this, pkg, metadata, extras)
            val entry = mediaEntries.getOrPut(key) {
                MediaEntry(pkg, playing, null, classification, extras)
            }
            val was = if (entry.loggedDescribe == null) null else entry.playing
            entry.playing = playing
            entry.stateKnown = stateKnown
            entry.classification = classification
            entry.extras = extras
            if (playing) entry.pausedSince = null
            else if (was == true || entry.pausedSince == null) {
                entry.pausedSince = System.currentTimeMillis()
            }
            logClassification(entry)
            if (was != playing) {
                Diag.log(
                    this,
                    "listener: mídia de $pkg " +
                        "(${classification.kind.label}, categoria=$category, " +
                        "sessão=${if (mediaToken != null) "sim" else "não"}) " +
                        (if (playing) "TOCANDO" else "pausada") +
                        if (classification.kind == MediaKind.MUSIC) ""
                        else " — não esconde a pílula"
                )
            }
            // Mídia nunca é download, mesmo se trouxer extras de progresso.
            downloads.remove(key)
            return
        }

        // Presença de mídia sem classificação forte: ações de transporte
        // (play/pause/next/previous) denunciam player mesmo quando a
        // notificação não traz sessão/template/categoria de mídia. É o
        // que alimenta a regra B (áudio + mídia de MÚSICA presente
        // esconde; áudio sozinho, ex. PiP, não — e presença de vídeo/
        // ambígua também não, v0.4.2).
        val actionTitles = notif.actions?.mapNotNull { it.title?.toString() }
            ?: emptyList()
        val looksLikeMedia = actionTitles.any { title ->
            val t = title.lowercase()
            t.contains("play") || t.contains("pause") ||
                t.contains("reproduzir") || t.contains("pausar") ||
                t.contains("next") || t.contains("previous") ||
                t.contains("próxima") || t.contains("anterior")
        }
        if (looksLikeMedia) {
            val classification =
                MediaClassifier.classify(this, pkg, null, extras)
            val entry = mediaPresentOnly.getOrPut(key) {
                // Presença fraca: estado desconhecido por definição.
                MediaEntry(
                    pkg, false, null, classification, extras,
                    stateKnown = false
                )
            }
            entry.classification = classification
            entry.extras = extras
            if (logClassification(entry)) {
                Diag.log(
                    this,
                    "listener: mídia presente sem classificar de $pkg " +
                        "(${classification.kind.label}, ações de transporte, " +
                        "categoria=$category)"
                )
            }
        } else {
            mediaPresentOnly.remove(key)
        }

        handleProgress(sbn, pkg, category)
        // v1.2.9: notificação comum nova vira ilha expandida.
        // Fora: varredura, focus próprio (HyperIsland já mostra),
        // mídia, código (ilha própria), download/arquivo/
        // atualização/gravador (chaves já tratadas acima).
        if (!initial && !isFocus && !isMedia && !otpDetected &&
            !downloads.containsKey(key) && !recorders.containsKey(key)
        ) {
            handleNotif(sbn, pkg, category)
        } else if (!initial && pkg in MESSAGING_PACKAGES) {
            // v1.3.0: mensagem barrada ANTES do handleNotif também
            // nomeia o motivo (Telegram fora do app não entrou e
            // ninguém sabia qual trava foi).
            val why = when {
                isFocus -> "HyperOS já pôs focus próprio"
                isMedia -> "classificada como mídia"
                otpDetected -> "código de verificação (ilha própria)"
                downloads.containsKey(key) -> "classificada como download"
                recorders.containsKey(key) -> "classificada como gravador"
                else -> "outro caminho"
            }
            val line = "notif-ilha: $pkg categoria=$category -> IGNORADO ($why)"
            if (loggedNotifDecisions[key] != line) {
                loggedNotifDecisions[key] = line
                Diag.log(this, line)
                NotifDecision.record(this, "$pkg -> IGNORADO ($why)")
            }
        }
    }

    /** Loga a classificação quando ela aparece/muda. Devolve se logou. */
    private fun logClassification(entry: MediaEntry): Boolean {
        val describe = entry.classification.describe(entry.pkg)
        if (entry.loggedDescribe == describe) return false
        entry.loggedDescribe = describe
        Diag.log(
            this,
            "listener: mídia de $describe" +
                when (entry.classification.kind) {
                    MediaKind.MUSIC -> " — pode esconder a pílula"
                    MediaKind.VIDEO -> " — VÍDEO nunca esconde a pílula"
                    MediaKind.UNKNOWN ->
                        " — ambígua não esconde; se for o app de música, " +
                            "manda este log pra entrar na lista"
                }
        )
        return true
    }

    /**
     * Registra o controller da sessão (uma vez por notificação) e
     * devolve (está tocando?, metadados atuais pra classificação).
     */
    /** (tocando, estado conhecido, metadata) — v1.3.10 caminho B. */
    private fun registerMediaController(
        key: String,
        token: MediaSession.Token?
    ): Triple<Boolean, Boolean, MediaMetadata?> {
        if (token == null) {
            // Sem sessão não dá pra saber play/pause: notificação de mídia
            // presente conta como tocando (o áudio confirma por outro sinal).
            return Triple(true, false, null)
        }
        val existing = mediaControllers[key]
        if (existing != null) {
            return Triple(
                isPlayingState(existing.playbackState),
                existing.playbackState != null,
                existing.metadata
            )
        }
        return try {
            val controller = MediaController(this, token)
            val callback = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) {
                    val entry = mediaEntries[key] ?: return
                    val playing = isPlayingState(state)
                    val stateKnown = state != null
                    // v1.3.10: PAUSADA -> sem estado (ou volta)
                    // muda a presença mesmo sem mudar playing.
                    if (entry.playing == playing &&
                        entry.stateKnown == stateKnown
                    ) return
                    val wasPlaying = entry.playing
                    entry.playing = playing
                    entry.stateKnown = stateKnown
                    if (playing) entry.pausedSince = null
                    else if (wasPlaying || entry.pausedSince == null) {
                        entry.pausedSince = System.currentTimeMillis()
                    }
                    if (wasPlaying != playing) {
                        Diag.log(
                            this@IslandListenerService,
                            "listener: mídia de ${entry.pkg} " +
                                "(${entry.classification.kind.label}) " +
                                (if (playing) "voltou a TOCAR" else "PAUSOU") +
                                if (entry.classification.kind == MediaKind.MUSIC) ""
                                else " — não esconde a pílula"
                        )
                    }
                    evaluateListener("estado da mídia mudou")
                }

                override fun onMetadataChanged(metadata: MediaMetadata?) {
                    // Metadado pode chegar depois da notificação (artist/
                    // album aparecendo): reclassifica na hora.
                    val entry = mediaEntries[key] ?: return
                    entry.classification = MediaClassifier.classify(
                        this@IslandListenerService, entry.pkg, metadata,
                        entry.extras
                    )
                    if (logClassification(entry)) {
                        evaluateListener("metadados da mídia mudaram")
                    }
                }
            }
            controller.registerCallback(callback, handler)
            mediaControllers[key] = controller
            mediaCallbacks[key] = callback
            Triple(
                isPlayingState(controller.playbackState),
                controller.playbackState != null,
                controller.metadata
            )
        } catch (e: Exception) {
            Diag.log(this, "ERRO MediaController de $key: ${e.message}")
            Triple(true, false, null)
        }
    }

    private fun isPlayingState(state: PlaybackState?): Boolean =
        state?.state == PlaybackState.STATE_PLAYING ||
            state?.state == PlaybackState.STATE_BUFFERING ||
            state?.state == PlaybackState.STATE_CONNECTING

    /**
     * Detecção de código de verificação (v1.1.0). Só notificação
     * fresca (postada agora), não ongoing, não resumo de grupo e
     * fora de chamada/progresso/transporte/serviço do sistema.
     * Texto juntado de título/texto/big/linhas/mensagens
     * (MessagingStyle) vai pro OtpDetector, que exige palavra de
     * verificação perto do número. Log sempre mascarado.
     */
    private fun handleOtp(
        sbn: StatusBarNotification,
        pkg: String,
        category: String?
    ): Boolean {
        if (!Prefs.otpEnabled(this)) return false
        val notif = sbn.notification ?: return false
        if (category == Notification.CATEGORY_CALL ||
            category == Notification.CATEGORY_PROGRESS ||
            category == Notification.CATEGORY_TRANSPORT ||
            category == Notification.CATEGORY_SERVICE ||
            category == Notification.CATEGORY_SYSTEM ||
            category == Notification.CATEGORY_ALARM ||
            category == Notification.CATEGORY_EVENT ||
            category == Notification.CATEGORY_REMINDER
        ) return false
        @Suppress("DEPRECATION")
        val ongoing = sbn.isOngoing ||
            notif.flags and Notification.FLAG_ONGOING_EVENT != 0 ||
            notif.flags and Notification.FLAG_FOREGROUND_SERVICE != 0 ||
            notif.flags and Notification.FLAG_GROUP_SUMMARY != 0
        if (ongoing) return false
        // Fresca: postada nos últimos 2min (repost/update velho de
        // app de mensagem não ressuscita código vencido).
        val ageMs = System.currentTimeMillis() - sbn.postTime
        if (ageMs < 0 || ageMs > 2 * 60 * 1000L) return false

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString().orEmpty()
        val parts = mutableListOf<String>()
        listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
            Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_INFO_TEXT, Notification.EXTRA_SUMMARY_TEXT
        ).forEach { extraKey ->
            extras?.getCharSequence(extraKey)?.toString()
                ?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        }
        extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.forEach { line -> line?.toString()?.let { parts.add(it) } }
        // MessagingStyle (WhatsApp/Telegram/SMS modernos): mensagens
        // vêm em EXTRA_MESSAGES como Bundles com "text"/"sender".
        @Suppress("DEPRECATION")
        val messages = extras?.getParcelableArray(Notification.EXTRA_MESSAGES)
        var messageSender = ""
        messages?.forEach { item ->
            val bundle = item as? android.os.Bundle ?: return@forEach
            bundle.getCharSequence("text")?.toString()
                ?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            bundle.getCharSequence("sender")?.toString()
                ?.takeIf { it.isNotBlank() }?.let { messageSender = it }
        }
        val fullText = parts.distinct().joinToString("\n")
        val match = OtpDetector.detect(fullText) ?: return false

        val dedupeKey = sbn.key
        if (otpSeen[dedupeKey] == match.code) return true
        otpSeen[dedupeKey] = match.code

        val appLabel = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        } catch (e: Exception) {
            pkg
        }
        val sender = messageSender.ifBlank { title }.ifBlank { appLabel }
        Diag.log(
            this,
            "otp: código ••${match.code.takeLast(2)} detectado em $pkg " +
                "(categoria=$category, palavra=\"${match.keyword}\")"
        )
        OtpHub.update(
            OtpInfo(
                key = dedupeKey,
                pkg = pkg,
                appLabel = appLabel,
                sender = sender,
                code = match.code,
                receivedAtMs = System.currentTimeMillis(),
                contentIntent = notif.contentIntent
            )
        )
            return true
    }

    /**
     * Notificação saindo da ilha (v1.2.9). Só notificação NOVA
     * importante: fresca, dispensável, sem ongoing/progresso/
     * mídia/chamada/focus/sistema, desbloqueado, fora de Não
     * perturbe/silêncio e fora do próprio app em primeiro
     * plano. Agrupada mostra a mais recente +N. Toda decisão
     * (ENTRA/IGNORADO + motivo) vai pro log notif-ilha:, 1x
     * por assinatura, pra calibrar sem spam.
     */
    /**
     * Muse trabalhando: pacote com.facebook.aura + texto
     * trabalhando/working (pt/en/es/zh) em título/texto/big.
     * Devolve true se é a ongoing do Muse (tratada aqui).
     * Notificação do Muse sem esse texto limpa o estado se
     * era a mesma chave (terminou e trocou o texto).
     */
    private fun handleMuse(
        sbn: StatusBarNotification, pkg: String
    ): Boolean {
        if (pkg != "com.facebook.aura") return false
        val notif = sbn.notification ?: return false
        val extras = notif.extras
        val haystack = listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
            Notification.EXTRA_BIG_TEXT, Notification.EXTRA_SUB_TEXT
        ).joinToString(" ") {
            extras?.getCharSequence(it)?.toString().orEmpty()
        }.lowercase()
        // v1.3.5 (bug dele 22:20: cápsula ficava até com
        // notificação normal): só a ongoing de verdade conta —
        // frase completa de trabalhando + sbn ongoing. Mensagem
        // normal do Muse citando "trabalhando" no texto NÃO
        // segura a cápsula; e qualquer notificação do Muse sem
        // a frase limpa o estado (terminou/trocou), mesmo com
        // chave diferente da ongoing antiga.
        val workingPhrase = listOf(
            "está trabalhando", "esta trabalhando",
            "is working on", "está trabajando", "esta trabajando",
            "正在处理", "工作中"
        ).any { haystack.contains(it) }
        val working = workingPhrase && sbn.isOngoing
        if (!working) {
            if (MuseHub.current != null) {
                Diag.log(
                    this,
                    "muse-ilha: notificação do Muse sem ongoing " +
                        "de trabalhando (ongoing=${sbn.isOngoing}), " +
                        "cápsula sai"
                )
                MuseHub.update(null)
            }
            return false
        }
        if (!Prefs.museEnabled(this)) {
            Diag.log(this, "muse-ilha: trabalhando detectado, chave desligada")
            return true
        }
        val isNew = MuseHub.current?.key != sbn.key
        MuseHub.update(
            MuseInfo(
                key = sbn.key,
                pkg = pkg,
                contentIntent = notif.contentIntent,
                sinceMs = MuseHub.current?.sinceMs
                    ?: System.currentTimeMillis()
            )
        )
        if (isNew) {
            Diag.log(
                this,
                "muse-ilha: Muse trabalhando detectado " +
                    "(ongoing=${sbn.isOngoing}), cápsula entra"
            )
        }
        return true
    }

    private fun handleNotif(
        sbn: StatusBarNotification,
        pkg: String,
        category: String?
    ) {
        val notif = sbn.notification ?: return
        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()?.trim().orEmpty()
        var preview = extras?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString()?.trim().orEmpty()
        var sender = title
        var messageCount = 0
        @Suppress("DEPRECATION")
        val messages = extras?.getParcelableArray(Notification.EXTRA_MESSAGES)
        messages?.forEach { item ->
            val bundle = item as? android.os.Bundle ?: return@forEach
            messageCount++
            bundle.getCharSequence("text")?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }?.let { preview = it }
            bundle.getCharSequence("sender")?.toString()?.trim()
                ?.takeIf { it.isNotBlank() }?.let { sender = it }
        }
        if (preview.isBlank()) {
            preview = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()?.trim().orEmpty()
        }
        if (preview.isBlank()) {
            preview = extras?.getCharSequenceArray(
                Notification.EXTRA_TEXT_LINES
            )?.lastOrNull()?.toString()?.trim().orEmpty()
        }
        if (preview.isBlank()) {
            preview = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)
                ?.toString()?.trim().orEmpty()
        }
        if (preview.isBlank()) {
            @Suppress("DEPRECATION")
            preview = notif.tickerText?.toString()?.trim().orEmpty()
        }
        val signature = "$sender|$preview|${sbn.postTime}"
        fun decide(enter: Boolean, reason: String) {
            val logged = "$signature|$enter|$reason"
            NotifDecision.record(
                this,
                "$pkg remetente=\"${sender.take(30)}\" -> " +
                    if (enter) "ENTRA na ilha" else "IGNORADO ($reason)"
            )
            if (loggedNotifDecisions[sbn.key] != logged) {
                loggedNotifDecisions[sbn.key] = logged
                Diag.log(
                    this,
                    "notif-ilha: $pkg categoria=$category " +
                        "remetente=\"${sender.take(30)}\" -> " +
                        if (enter) "ENTRA na ilha" else "IGNORADO ($reason)"
                )
            }
        }
        // v1.3.0: mensagem conhecida (Telegram/WhatsApp) tem
        // formato próprio — summary de grupo, canal de importância
        // baixa por conversa, update na mesma chave com postTime
        // velho. Os filtros abaixo afrouxam só pra ela, sem abrir
        // bagunça pros outros apps.
        val templateEarly = extras?.getString(Notification.EXTRA_TEMPLATE)
        val isKnownMessage = pkg in MESSAGING_PACKAGES ||
            category == Notification.CATEGORY_MESSAGE ||
            templateEarly == "android.app.Notification\$MessagingStyle" ||
            messageCount > 0
        if (!Prefs.notifEnabled(this)) {
            decide(false, "chave desligada em Opções"); return
        }
        if (notifSeen[sbn.key] == signature) return
        val ageMs = System.currentTimeMillis() - sbn.postTime
        val freshLimitMs = if (isKnownMessage) 60_000L else 15_000L
        if (ageMs < -5_000L || ageMs > freshLimitMs) {
            decide(false, "não é fresca, idade=${ageMs}ms"); return
        }
        if (NOTIF_SYSTEM_PREFIXES.any { pkg == it || pkg.startsWith(it) }) {
            decide(false, "app do sistema"); return
        }
        if (category == Notification.CATEGORY_CALL ||
            category == Notification.CATEGORY_PROGRESS ||
            category == Notification.CATEGORY_TRANSPORT ||
            category == Notification.CATEGORY_SERVICE ||
            category == Notification.CATEGORY_SYSTEM ||
            category == Notification.CATEGORY_ALARM ||
            category == Notification.CATEGORY_EVENT ||
            category == Notification.CATEGORY_REMINDER ||
            category == Notification.CATEGORY_STATUS ||
            category == Notification.CATEGORY_NAVIGATION
        ) {
            decide(false, "categoria $category tem caminho próprio"); return
        }
        @Suppress("DEPRECATION")
        val ongoing = sbn.isOngoing ||
            notif.flags and Notification.FLAG_ONGOING_EVENT != 0 ||
            notif.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
        if (ongoing) {
            decide(false, "ongoing"); return
        }
        // v1.3.0: Telegram posta summary de grupo (FLAG_GROUP_
        // SUMMARY) — barrar summary matava a mensagem. Summary de
        // mensagem conhecida ENTRA se não houver filha individual
        // ativa do mesmo grupo (filha manda, summary não duplica).
        val isGroupSummary =
            notif.flags and Notification.FLAG_GROUP_SUMMARY != 0
        if (isGroupSummary) {
            val hasChild = try {
                activeNotifications?.any { other ->
                    other.key != sbn.key && other.packageName == pkg &&
                        other.groupKey == sbn.groupKey &&
                        other.notification.flags and
                            Notification.FLAG_GROUP_SUMMARY == 0
                } == true
            } catch (e: Exception) { false }
            if (!isKnownMessage || hasChild) {
                decide(
                    false,
                    if (hasChild) "resumo de grupo, filha individual manda"
                    else "resumo de grupo"
                )
                return
            }
        }
        val progressMax =
            extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0
        val indeterminate = extras?.getBoolean(
            Notification.EXTRA_PROGRESS_INDETERMINATE, false
        ) ?: false
        if (progressMax > 0 || indeterminate ||
            extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true
        ) {
            decide(false, "progresso/cronômetro"); return
        }
        if (notif.visibility == Notification.VISIBILITY_SECRET) {
            decide(false, "notificação secreta"); return
        }
        // Importância baixa/mínima é ruído (promoção silenciosa).
        try {
            val ranking = Ranking()
            val minImportance = if (isKnownMessage) {
                NotificationManager.IMPORTANCE_LOW
            } else {
                NotificationManager.IMPORTANCE_DEFAULT
            }
            if (currentRanking?.getRanking(sbn.key, ranking) == true &&
                ranking.importance < minImportance
            ) {
                decide(false, "importância baixa (${ranking.importance})")
                return
            }
        } catch (e: Exception) {
            Diag.log(this, "notif-ilha: ranking indisponível (${e.message})")
        }
        // Bloqueio: conteúdo NÃO aparece (privacidade).
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (km.isDeviceLocked) {
            decide(false, "tela bloqueada, conteúdo não mostra"); return
        }
        // Não perturbe / silêncio respeitados quando detectáveis.
        val nm = getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        if (nm.currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_ALL
        ) {
            decide(false, "Não perturbe ativo"); return
        }
        // v1.3.0: silencioso NÃO barra — a ilha é visual, sem som;
        // no iPhone ela expande no silencioso também. Não perturbe
        // continua barrando acima.
        if (ForegroundApp.currentPackage(this) == pkg) {
            decide(false, "usuário já está dentro do app"); return
        }
        val isMessage = isKnownMessage ||
            category == Notification.CATEGORY_EMAIL ||
            category == Notification.CATEGORY_SOCIAL
        if (Prefs.notifMode(this) == "messages" && !isMessage) {
            decide(false, "modo só mensagens"); return
        }
        val appLabel = try {
            packageManager.getApplicationLabel(
                packageManager.getApplicationInfo(pkg, 0)
            ).toString()
        } catch (e: Exception) {
            pkg
        }
        if (sender.isBlank()) sender = appLabel
        if (preview.isBlank() || (preview == sender && !isKnownMessage)) {
            decide(false, "sem prévia de texto"); return
        }
        if (preview == sender) preview = appLabel
        // Agrupada: outras ativas do mesmo grupo/pacote viram +N.
        var extraCount = (messageCount - 1).coerceAtLeast(0)
        try {
            val grouped = activeNotifications?.count { other ->
                other.key != sbn.key && other.packageName == pkg &&
                    other.groupKey == sbn.groupKey &&
                    other.notification.flags and
                        Notification.FLAG_GROUP_SUMMARY == 0
            } ?: 0
            extraCount = maxOf(extraCount, grouped)
        } catch (e: Exception) {
            Diag.log(this, "notif-ilha: grupo indisponível (${e.message})")
        }
        notifSeen[sbn.key] = signature
        decide(true, "notificação nova importante")
        NotifHub.update(
            NotifInfo(
                key = sbn.key,
                pkg = pkg,
                appLabel = appLabel,
                sender = sender,
                preview = preview,
                extraCount = extraCount,
                receivedAtMs = System.currentTimeMillis(),
                contentIntent = notif.contentIntent
            )
        )
    }

    /**
     * Detecção do gravador de tela (v0.6.0). Devolve true se a
     * notificação é uma gravação ativa/pausada.
     *
     * Pacote conhecido (com.miui.screenrecorder — confirmado por
     * pesquisa; com.android.systemui é o gravador do Android):
     * ongoing + (ação parar/pausar/continuar OU chronometer OU texto
     * de gravação). Genérico: ongoing + texto explícito de gravação
     * DE TELA + (ação parar/pausar OU chronometer) — gravador de voz
     * ("gravando" sem "tela") não entra. Mídia, chamada e progresso
     * nunca entram. Notificação ongoing do pacote conhecido que não
     * casar é logada uma vez (calibração: título/texto/ações reais
     * do HyperOS dele).
     */
    private fun handleRecorder(
        sbn: StatusBarNotification,
        pkg: String,
        category: String?,
        isMedia: Boolean
    ): Boolean {
        val notif = sbn.notification ?: return false
        val key = sbn.key
        val knownPkg = pkg in RECORDER_PACKAGES
        val isMiuiRecorder = pkg == "com.miui.screenrecorder"
        // v0.7.0: pacote conhecido não é excluído por categoria/mídia
        // antes de olhar — a notificação real do HyperOS pode vir com
        // categoria de progresso/serviço e ações sem título.
        if (!knownPkg && (isMedia || category == Notification.CATEGORY_CALL ||
            category == Notification.CATEGORY_PROGRESS ||
            category == Notification.CATEGORY_TRANSPORT)
        ) {
            if (recorders.remove(key) != null) publishRecorder()
            return false
        }
        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString().orEmpty()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)
            ?.toString().orEmpty()
        val subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)
            ?.toString().orEmpty()
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?.toString().orEmpty()
        val infoText = extras?.getCharSequence(Notification.EXTRA_INFO_TEXT)
            ?.toString().orEmpty()
        val haystack = "$title $text $subText $bigText $infoText".lowercase()
        val actions = (notif.actions?.toList() ?: emptyList()).map { action ->
            val actionTitle = action.title?.toString().orEmpty()
            RecordAction(actionTitle, recordActionKind(actionTitle), action.actionIntent)
        }
        val hasStopOrPause = actions.any { it.kind == "stop" || it.kind == "pause" }
        val hasResume = actions.any { it.kind == "resume" }
        val chronometer = (extras?.getBoolean(
            Notification.EXTRA_SHOW_CHRONOMETER, false
        ) ?: false) || extras?.keySet()?.any {
            it.contains("chronometer", ignoreCase = true) &&
                extras.getBoolean(it, false)
        } == true
        @Suppress("DEPRECATION")
        val ongoing = sbn.isOngoing ||
            notif.flags and Notification.FLAG_ONGOING_EVENT != 0 ||
            notif.flags and Notification.FLAG_FOREGROUND_SERVICE != 0
        val recordingText = RECORDING_WORDS.any { haystack.contains(it) }
        val screenText = SCREEN_RECORDING_WORDS.any { haystack.contains(it) }
        val doneText = RECORDING_DONE_WORDS.any { haystack.contains(it) }

        // v0.7.0 (bug dele 19:21: gravação REAL ativa, só pílula idle):
        // os critérios da v0.6 eram apertados demais pro HyperOS —
        // título "Gravador de tela" não contém "gravando/gravação",
        // ação pode vir sem título e chronometer pode não vir no
        // extra padrão. O app do gravador só posta notificação
        // ongoing enquanto grava (salva é dispensável), então:
        // com.miui.screenrecorder ongoing = gravando, salvo texto de
        // concluída. SystemUI é amplo demais, segue estrito.
        val matched = !doneText && when {
            isMiuiRecorder -> ongoing || chronometer ||
                hasStopOrPause || hasResume || actions.isNotEmpty() ||
                recordingText
            knownPkg -> ongoing &&
                (hasStopOrPause || hasResume || chronometer || recordingText)
            else -> ongoing && screenText &&
                (hasStopOrPause || hasResume || chronometer)
        }
        if (!matched) {
            if (recorders.remove(key) != null) {
                Diag.log(
                    this,
                    "gravador: notificação de $pkg deixou de casar " +
                        "(\"$title\" / \"$text\", ongoing=$ongoing) — ilha sai"
                )
                publishRecorder()
            } else if (knownPkg && loggedRecorderMisses.add(
                    key + "|" + title + "|" + text + "|" + ongoing
                )
            ) {
                // Log forte de calibração (v0.7.0): TODA notificação de
                // pacote conhecido que não casar, com todos os campos.
                Diag.log(
                    this,
                    "gravador: notificação de $pkg NÃO casou " +
                        "(título=\"$title\", texto=\"$text\", " +
                        "sub=\"$subText\", big=\"${bigText.take(60)}\", " +
                        "ações=${actions.map { it.title }}, " +
                        "chronometer=$chronometer, categoria=$category, " +
                        "ongoing=$ongoing, flags=${notif.flags}, " +
                        "when=${notif.`when`}, doneText=$doneText, " +
                        "focus=${extras?.containsKey("miui.focus.param") == true}) " +
                        "— manda este log pra calibrar a detecção"
                )
            }
            return false
        }

        val paused = hasResume ||
            PAUSED_WORDS.any { haystack.contains(it) }
        val now = System.currentTimeMillis()
        val whenMs = notif.`when`
        val existing = recorders[key]
        if (existing == null) {
            // Tempo inicial: chronometer (when = início) manda; senão
            // tempo mm:ss no texto; senão começa do zero no avistamento.
            val elapsedFromWhen = if (chronometer && whenMs in 1..now) {
                now - whenMs
            } else null
            val elapsedFromText = parseElapsedText(haystack)
            val base = elapsedFromWhen ?: elapsedFromText ?: 0L
            recorders[key] = RecorderEntry(
                key = key, pkg = pkg,
                title = title.ifBlank { "Gravando a tela" },
                paused = paused,
                baseElapsedMs = base,
                runningSinceMs = if (paused) 0L else now,
                actions = actions,
                contentIntent = notif.contentIntent
            )
            Diag.log(
                this,
                "gravador: DETECTADO em $pkg (título=\"$title\", " +
                    "texto=\"$text\", ações=${actions.map { it.title }}, " +
                    "chronometer=$chronometer, when=$whenMs, " +
                    "categoria=$category, pausado=$paused, " +
                    "tempo inicial ${ScreenRecordIsland.formatElapsed(base)})"
            )
        } else {
            val wasPaused = existing.paused
            if (paused && !wasPaused) {
                existing.baseElapsedMs +=
                    (now - existing.runningSinceMs).coerceAtLeast(0L)
                existing.runningSinceMs = 0L
                Diag.log(
                    this,
                    "gravador: PAUSOU em $pkg aos " +
                        ScreenRecordIsland.formatElapsed(existing.baseElapsedMs)
                )
            } else if (!paused && wasPaused) {
                existing.runningSinceMs = now
                Diag.log(
                    this,
                    "gravador: VOLTOU a gravar em $pkg de " +
                        ScreenRecordIsland.formatElapsed(existing.baseElapsedMs)
                )
            } else if (!paused && chronometer && whenMs in 1..now) {
                // Chronometer é a verdade do tempo: realinha o base se
                // divergir mais de 2s (ex.: listener conectou no meio).
                val realElapsed = now - whenMs
                val ourElapsed = existing.baseElapsedMs +
                    (now - existing.runningSinceMs).coerceAtLeast(0L)
                if (kotlin.math.abs(realElapsed - ourElapsed) > 2_000L) {
                    existing.baseElapsedMs =
                        (realElapsed - (now - existing.runningSinceMs))
                            .coerceAtLeast(0L)
                    Diag.log(
                        this,
                        "gravador: tempo realinhado pelo chronometer " +
                            "(${ScreenRecordIsland.formatElapsed(realElapsed)})"
                    )
                }
            }
            existing.paused = paused
            existing.title = title.ifBlank { existing.title }
            existing.actions = actions
            existing.contentIntent = notif.contentIntent
        }
        return true
    }

    private fun recordActionKind(title: String): String {
        val t = title.lowercase()
        return when {
            RESUME_WORDS.any { t.contains(it) } -> "resume"
            PAUSE_WORDS.any { t.contains(it) } -> "pause"
            STOP_WORDS.any { t.contains(it) } -> "stop"
            else -> "other"
        }
    }

    /** Primeiro mm:ss ou h:mm:ss do texto, em ms (tempo já gravado). */
    private fun parseElapsedText(haystack: String): Long? {
        val match = Regex("""(\d{1,2}):([0-5]\d)(?::([0-5]\d))?""")
            .find(haystack) ?: return null
        val a = match.groupValues[1].toLong()
        val b = match.groupValues[2].toLong()
        val c = match.groupValues[3].toLongOrNull()
        return if (c != null) ((a * 3600) + (b * 60) + c) * 1000L
        else ((a * 60) + b) * 1000L
    }

    private fun publishRecorder() {
        // Uma gravação por vez na ilha: a mais recente manda.
        val chosen = recorders.values.maxByOrNull { it.runningSinceMs }
        if (chosen == null && ScreenRecordHub.current?.simulated == true) return
        ScreenRecordHub.update(chosen?.toInfo())
    }

    private fun handleProgress(
        sbn: StatusBarNotification,
        pkg: String,
        category: String?
    ) {
        val extras = sbn.notification.extras
        val progressMax = extras?.getInt(Notification.EXTRA_PROGRESS_MAX, 0) ?: 0
        val progress = extras?.getInt(Notification.EXTRA_PROGRESS, 0) ?: 0
        val indeterminate =
            extras?.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false) ?: false
        val showProgress = extras?.getBoolean("android.showProgress", false) ?: false
        val key = sbn.key
        val ongoing = sbn.isOngoing
        // Texto completo pra fase/% (título/texto/sub/big/info).
        val fullText = listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
            Notification.EXTRA_SUB_TEXT, Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_INFO_TEXT
        ).mapNotNull {
            extras?.getCharSequence(it)?.toString()
        }.joinToString(" ")
        val lowerText = fullText.lowercase()
        val installing = INSTALLING_WORDS.any { lowerText.contains(it) }
        val downloadingPhase =
            DOWNLOADING_WORDS.any { lowerText.contains(it) }
        val textPercent = Regex("""(\d{1,3})\s*%""").find(fullText)
            ?.groupValues?.get(1)?.toIntOrNull()?.coerceIn(0, 100)
        val storeOrUpdater = pkg in STORE_PACKAGES ||
            pkg in SYSTEM_UPDATER_PACKAGES
        // v1.2.8: operação de arquivo tem precedência sobre o
        // download genérico. Gerenciador conhecido sem palavra de
        // operação (e sem fase de download) vira "files" genérico.
        val fileOp = when {
            FILE_DELETE_WORDS.any { lowerText.contains(it) } -> "delete"
            FILE_MOVE_WORDS.any { lowerText.contains(it) } -> "move"
            FILE_COPY_WORDS.any { lowerText.contains(it) } -> "copy"
            FILE_ZIP_WORDS.any { lowerText.contains(it) } -> "zip"
            pkg in FILE_MANAGER_PACKAGES && !downloadingPhase -> "files"
            else -> null
        }
        // Três formatos: (1) extras padrão; (2) % só no texto com
        // fase de download/instalação ou loja/atualizador; (3) fase
        // baixando/instalando ongoing sem % = indeterminado (anel).
        // Genérico exige ongoing + fase + (categoria progress,
        // showProgress ou ação cancelar/pausar) pra chat não entrar.
        val actionTitles = sbn.notification.actions
            ?.mapNotNull { it.title?.toString()?.lowercase() }
            ?: emptyList()
        val hasCancelOrPause = actionTitles.any {
            it.contains("cancel") || it.contains("paus") ||
                it.contains("parar") || it.contains("stop")
        }
        val extrasProgress = progressMax > 0 ||
            (indeterminate &&
                (category == Notification.CATEGORY_PROGRESS || showProgress))
        val textProgress = textPercent != null &&
            (downloadingPhase || installing || storeOrUpdater ||
                fileOp != null)
        val phaseProgress = (downloadingPhase || installing ||
            fileOp != null) && ongoing &&
            (storeOrUpdater || pkg in FILE_MANAGER_PACKAGES ||
                category == Notification.CATEGORY_PROGRESS ||
                showProgress || hasCancelOrPause)
        val isProgress = extrasProgress || textProgress || phaseProgress
        // v1.4.5: backup/sincronização/upload interno fora da
        // ilha de download, mesmo com barra de progresso nos
        // extras (era assim que o backup do WhatsApp entrava).
        // Loja/atualizador e operação de arquivo mandam no
        // próprio caminho e não são barrados aqui.
        // Só título/texto/big: sub/info pode trazer nome do app
        // (ex.: "Sync" no nome) e barrar download de verdade.
        val internalText = listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT,
            Notification.EXTRA_BIG_TEXT
        ).mapNotNull {
            extras?.getCharSequence(it)?.toString()
        }.joinToString(" ").lowercase()
        val internalKind = INTERNAL_PROGRESS_KINDS.firstOrNull { (_, words) ->
            words.any { internalText.contains(it) }
        }?.first
        if (internalKind != null && !storeOrUpdater && fileOp == null) {
            val signature = "exclusao-interno=$internalKind " +
                "extras=$extrasProgress texto=$textProgress " +
                "fase=$phaseProgress pct=$textPercent"
            if (loggedDownloadDecisions[key] != signature) {
                loggedDownloadDecisions[key] = signature
                Diag.log(
                    this,
                    "download: $pkg EXCLUÍDO da ilha — progresso " +
                        "interno ($internalKind), não é arquivo " +
                        "baixando (categoria=$category, " +
                        "ongoing=$ongoing, progress=$progress/" +
                        "$progressMax, título=\"${fullText.take(60)}\")"
                )
            }
            // Se a mesma notificação já tinha entrado como
            // download (ex.: virou backup no meio), sai sem
            // check de conclusão: não terminou download nenhum.
            downloads.remove(key)?.let { entry ->
                Diag.log(
                    this,
                    "download: ${entry.pkg} saiu da ilha ao virar " +
                        "progresso interno ($internalKind)"
                )
            }
            return
        }
        if (storeOrUpdater) {
            val signature = "extras=$extrasProgress texto=$textProgress " +
                "fase=$phaseProgress pct=$textPercent inst=$installing"
            if (loggedDownloadDecisions[key] != signature) {
                loggedDownloadDecisions[key] = signature
                Diag.log(
                    this,
                    "download: $pkg visto (categoria=$category, " +
                        "ongoing=$ongoing, progress=$progress/" +
                        "$progressMax, indeterminado=$indeterminate, " +
                        "showProgress=$showProgress, %texto=$textPercent, " +
                        "instalando=$installing, baixando=$downloadingPhase, " +
                        "título=\"${fullText.take(60)}\") -> " +
                        if (isProgress) "ENTRA na ilha" else "IGNORADO (sem progresso/fase reconhecida)"
                )
            }
        }

        // v1.1.5: é atualização do sistema? Pacote do atualizador
        // Xiaomi ou texto explícito de atualização de sistema
        // (pt/en/es/zh). Só vale junto de progresso: notificação do
        // atualizador sem barra não entra na ilha, mas é logada 1x
        // pra calibrar (limite honesto: sem progresso, sem sinal).
        val haystack = lowerText
        val systemUpdate = fileOp == null &&
            (pkg in SYSTEM_UPDATER_PACKAGES ||
                SYSTEM_UPDATE_WORDS.any { haystack.contains(it) })
        if (!isProgress && pkg in SYSTEM_UPDATER_PACKAGES &&
            loggedUpdaterMisses.add(key)
        ) {
            Diag.log(
                this,
                "atualizacao: notificação do atualizador $pkg SEM " +
                    "progresso padrão (categoria=$category, " +
                    "ongoing=${sbn.isOngoing}, título=\"${haystack.take(60)}\") " +
                    "— sem extras de progresso não há % pra ilha"
            )
        }

        if (pkg in FILE_MANAGER_PACKAGES || fileOp != null) {
            val signature = "op=$fileOp extras=$extrasProgress " +
                "texto=$textProgress fase=$phaseProgress pct=$textPercent"
            if (loggedDownloadDecisions[key] != signature) {
                loggedDownloadDecisions[key] = signature
                Diag.log(
                    this,
                    "arquivo: $pkg operação=$fileOp (categoria=$category, " +
                        "ongoing=$ongoing, progress=$progress/" +
                        "$progressMax, %texto=$textPercent, " +
                        "título=\"${fullText.take(60)}\") -> " +
                        if (isProgress) "ENTRA na ilha como arquivo"
                        else "IGNORADO (sem progresso reconhecido)"
                )
            }
        }
        if (!isProgress) {
            // Notificação que era download e perdeu o progresso: terminou
            // (ex.: virou "download concluído" sem barra). A presença de
            // mídia (regra B) NÃO é removida aqui — quem cuida dela é o
            // handlePosted (a v0.4.1 removia e a presença fraca nunca
            // sobrevivia).
            downloads.remove(key)?.let { entry ->
                Diag.log(
                    this,
                    "${if (entry.fileOp != null) "arquivo" else if (entry.systemUpdate) "atualizacao" else "download"}: " +
                        "progresso de ${entry.pkg} sumiu da notificação " +
                        "(\"${entry.title.take(40)}\", máx ${entry.maxPercent}%)"
                )
                if (entry.maxPercent >= COMPLETE_MIN_PERCENT &&
                    downloads.isEmpty()
                ) {
                    // publishDownloads roda logo depois no chamador; o check
                    // sai daqui mesmo porque não restou download.
                    handler.post { DownloadHub.complete(entry.toInfo(0)) }
                }
            }
            return
        }

        // Download com barra não é presença de mídia pra regra B.
        mediaPresentOnly.remove(key)
        val percent = when {
            // Indeterminado declarado = sem % (anel), mesmo com
            // extras progress=0/max>0 travados (ZArchiver 0%).
            indeterminate -> -1
            progressMax > 0 -> (progress * 100 / progressMax).coerceIn(0, 100)
            textPercent != null -> textPercent
            else -> -1
        }
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?.takeIf { it.isNotBlank() }
            ?: extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
                ?.takeIf { it.isNotBlank() }
            ?: pkg

        val now = System.currentTimeMillis()
        val entry = downloads[key]
        if (entry == null) {
            downloads[key] = DownloadEntry(
                key = key, pkg = pkg, title = title, percent = percent,
                maxPercent = maxOf(percent, 0), lastUpdate = now,
                lastLoggedPercent = percent, systemUpdate = systemUpdate,
                installing = installing, fileOp = fileOp
            )
            Diag.log(
                this,
                "${if (fileOp != null) "arquivo" else if (systemUpdate) "atualizacao" else "download"}: " +
                    "começou em $pkg operação=$fileOp \"$title\" " +
                    if (percent >= 0) "$percent%" else "(indeterminado)"
            )
        } else {
            entry.title = title
            entry.systemUpdate = systemUpdate
            entry.installing = installing
            entry.fileOp = fileOp
            entry.percent = percent
            entry.maxPercent = maxOf(entry.maxPercent, percent)
            entry.lastUpdate = now
            if (percent >= 0 &&
                kotlin.math.abs(percent - entry.lastLoggedPercent) >= 10
            ) {
                entry.lastLoggedPercent = percent
                Diag.log(
                    this,
                    "${if (fileOp != null) "arquivo" else if (systemUpdate) "atualizacao" else "download"}: " +
                        "$pkg \"$title\" $percent%"
                )
            }
        }
    }

    private fun DownloadEntry.toInfo(extraCount: Int) =
        DownloadInfo(
            key, pkg, title, percent, extraCount, systemUpdate,
            installing, fileOp
        )

    private fun publishDownloads() {
        val now = System.currentTimeMillis()
        val stale = downloads.values.filter { now - it.lastUpdate > DOWNLOAD_STALE_MS }
        stale.forEach { entry ->
            downloads.remove(entry.key)
            Diag.log(
                this,
                "download: descartado por ficar 5min sem atualizar " +
                    "(${entry.pkg} \"${entry.title.take(40)}\")"
            )
        }
        if (downloads.isEmpty()) {
            handler.removeCallbacks(downloadStaleRunnable)
            // Simulação (teste manual) não mora neste mapa;
            // republicar vazio não pode cancelar o teste.
            if (DownloadHub.current?.key?.startsWith("teste-") != true) {
                DownloadHub.update(null)
            }
            return
        }
        // Agenda a expiração do mais antigo mesmo sem evento novo.
        handler.removeCallbacks(downloadStaleRunnable)
        val nextStaleIn = downloads.values.minOf { it.lastUpdate } +
            DOWNLOAD_STALE_MS - now + 50L
        handler.postDelayed(downloadStaleRunnable, nextStaleIn.coerceAtLeast(50L))
        // Escolha documentada: atualização do sistema MANDA sobre
        // download comum (v1.1.5, uma cápsula só, sem misturar);
        // dentro do mesmo tipo, determinado mais avançado (empate:
        // mais recente); indeterminado só se não houver determinado.
        // +N indica os demais sem poluir.
        val pool = downloads.values.filter { it.systemUpdate }
            .ifEmpty { downloads.values.toList() }
        if (pool.any { it.systemUpdate } &&
            downloads.values.any { !it.systemUpdate } &&
            DownloadHub.current?.systemUpdate != true
        ) {
            Diag.log(
                this,
                "atualizacao: atualização do sistema e download comum " +
                    "juntos — sistema manda na ilha, comum espera"
            )
        }
        val determinate = pool.filter { it.percent >= 0 }
        val chosen = if (determinate.isNotEmpty()) {
            determinate.maxWithOrNull(
                compareBy<DownloadEntry> { it.percent }.thenBy { it.lastUpdate }
            )!!
        } else {
            pool.maxByOrNull { it.lastUpdate }!!
        }
        DownloadHub.update(chosen.toInfo(extraCount = downloads.size - 1))
    }

    private fun evaluateListener(reason: String) {
        val now = System.currentTimeMillis()
        // Poda ilhas focus vencidas pelo islandTimeout declarado.
        val expired = focusExpiry.filterValues { it <= now }.keys
        expired.forEach { key ->
            focusExpiry.remove(key)
            Diag.log(this, "listener: ilha focus de ${focusPkg.remove(key)} venceu o timeout")
        }

        // v1.4.8: ilha focus DO app de música sabidamente
        // PAUSADO não esconde — só tocando + ilha real cede.
        // Focus de outro app (gravador, download...) segue
        // cedendo normalmente.
        val pausedMusicPkgs = mediaEntries.values
            .filter {
                it.classification.kind == MediaKind.MUSIC &&
                    !it.playing && it.stateKnown
            }
            .map { it.pkg }.toSet()
        val playingMusicPkgs = mediaEntries.values
            .filter {
                it.classification.kind == MediaKind.MUSIC && it.playing
            }
            .map { it.pkg }.toSet()
        val focusActive = focusExpiry.keys.any { key ->
            val pkg = focusPkg[key]
            pkg == null || pkg !in pausedMusicPkgs ||
                pkg in playingMusicPkgs
        }
        // Só mídia classificada como MÚSICA esconde (v0.4.2): vídeo
        // (TLN+, YouTube...) e ambígua ficam fora, tocando ou pausada.
        var mediaActive = false
        var mediaDetail = ""
        var mediaPkg = ""
        for (entry in mediaEntries.values) {
            if (entry.classification.kind != MediaKind.MUSIC) continue
            // v1.4.8: só TOCANDO. Pausada nunca vira mediaActive,
            // sem janela de 10s (oscilação Spotify pausado).
            if (entry.playing) {
                mediaActive = true
                mediaPkg = entry.pkg
                mediaDetail = "música tocando de ${entry.pkg}"
                break
            }
        }

        val detail = when {
            focusActive && mediaActive ->
                "listener: ilha focus de ${focusPkg.values.firstOrNull()} + $mediaDetail"
            focusActive ->
                "listener: ilha focus de ${focusPkg.values.firstOrNull()}"
            mediaActive -> "listener: $mediaDetail"
            else -> "listener: nenhuma ilha/mídia ativa ($reason)"
        }
        // Presença pra regra B: só MÚSICA com estado DESCONHECIDO
        // (presença fraca ou sessão sem playbackState). Vídeo/
        // ambígua presente vira detalhe ignorado, pro status
        // explicar por que a pílula fica mesmo com áudio tocando.
        // v1.3.10 (caminho B): música sabidamente pausada (sessão
        // conhecida, não tocando) NÃO é presença da regra B —
        // Deezer pausado + YouTube tocando escondia a pílula.
        // v1.4.8: ela nunca esconde, nem com gravador.
        val musicPresent = (mediaEntries.values + mediaPresentOnly.values)
            .firstOrNull {
                it.classification.kind == MediaKind.MUSIC &&
                    !it.playing && !it.stateKnown
            }
        val musicPausedKnown = mediaEntries.values.firstOrNull {
            it.classification.kind == MediaKind.MUSIC &&
                !it.playing && it.stateKnown
        }
        val ignored = (mediaEntries.values + mediaPresentOnly.values)
            .firstOrNull { it.classification.kind != MediaKind.MUSIC }
        val presentDetail = musicPresent?.let {
            "música de ${it.pkg} presente (estado desconhecido)"
        } ?: musicPausedKnown?.let {
            "música de ${it.pkg} pausada sabida"
        } ?: ""
        val ignoredDetail = ignored?.let {
            "mídia de ${it.pkg} é ${it.classification.kind.label} " +
                "(ignorada, não esconde)"
        } ?: ""
        NativeYield.setListenerState(
            focusActive = focusActive,
            mediaActive = mediaActive,
            mediaPresent = musicPresent != null,
            mediaPausedKnown = musicPausedKnown != null,
            detail = detail,
            presentDetail = presentDetail,
            ignoredDetail = ignoredDetail,
            musicPkg = mediaPkg.ifEmpty {
                (musicPresent ?: musicPausedKnown)?.pkg ?: ""
            }
        )

        // Reavalia quando o próximo prazo vencer (timeout do
        // focus), mesmo sem notificação nova. v1.4.8: sem
        // prazo de janela de pause — pausada nunca esconde.
        handler.removeCallbacks(reevaluateRunnable)
        val deadlines = mutableListOf<Long>()
        deadlines.addAll(focusExpiry.values)
        deadlines.filter { it > now }.minOrNull()?.let { next ->
            handler.postDelayed(reevaluateRunnable, next - now + 50)
        }
    }
}
