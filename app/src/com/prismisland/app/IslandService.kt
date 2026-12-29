package com.prismisland.app

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.hardware.input.InputManager
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast

/**
 * Serviço da ilha: foreground service + overlay permanente no topo central.
 *
 * Rodada 1 (v0.1) era só overlay próprio — e o teste no POCO (2026-12-20)
 * provou que o HyperOS esconde o overlay sobre o keyguard: funcionou
 * desbloqueado, não apareceu no bloqueio. Rodada 2 (v0.2) é híbrida:
 * - Bloqueado: quem mostra a cápsula é a ilha NATIVA do HyperOS
 *   (NativeIsland, focus notification com islandProperty=0, cadeado +
 *   rostinho como pics nas zonas esquerda/direita da smallIslandArea).
 * - Desbloqueado: overlay próprio com pílula permanente + animação fiel
 *   (cadeado abre, rostinho vira check, encolhe) — animação que o
 *   SystemUI não faz nos templates dele.
 * Nunca os dois visíveis ao mesmo tempo no desbloqueado: a nativa é
 * cancelada no USER_PRESENT antes da animação de abertura; no SCREEN_OFF
 * ela fica pré-postada invisível (isShowNotification=false) pra cápsula
 * já estar lá ao acordar. Música continua com o HyperOS (fora do escopo,
 * pedido dele); o yielding contra a HyperIsland dele usa regras A/B
 * (MusicYield.kt): listener detectando ilha/música, ou áudio +
 * notificação de música presente. Áudio sozinho nunca esconde — a
 * regra C (áudio sem listener) foi removida na v0.4.3 depois que o
 * log dele provou que ela sumia com a pílula no PiP quando o listener
 * não conectava após update. O mesmo listener alimenta o
 * progresso de download na ilha (DownloadHub). Prioridades: AUTH/OPEN >
 * yielding (música esconde tudo nosso) > download (progresso E check de
 * conclusão, + folga de 700ms pro SystemUI fechar a cápsula) > pílula
 * idle. Uma ilha por vez: a pílula só volta depois que a notificação de
 * download é cancelada e a folga passa (v0.4.5 — antes ela voltava no
 * fim do progresso e o check verde aparecia desenhado por cima dela).
 *
 * Flags do overlay e por quê:
 * - TYPE_APPLICATION_OVERLAY: janela flutuante de app (SYSTEM_ALERT_WINDOW).
 * - TOCÁVEL (sem FLAG_NOT_TOUCHABLE) + FLAG_NOT_FOCUSABLE +
 *   FLAG_NOT_TOUCH_MODAL (v0.5.2): o Android 12+ limita a opacidade de
 *   janela overlay que deixa o toque passar a
 *   InputManager.getMaximumObscuringOpacityForTouch() (0.8 padrão) —
 *   era a pílula cinza exata dos prints dele no Deezer (preto a 80%
 *   sobre o fundo creme, RGB medido), e nenhuma correção de alpha no
 *   desenho resolve um teto imposto pelo sistema na janela. Tocável,
 *   a janela pode ser 100% opaca; o custo é consumir toque só na área
 *   da pílula (janela encolhe pro estado atual, como a Dynamic Island
 *   de verdade — puxar a shade começando exatamente sobre a pílula não
 *   abre; começando fora dela, normal). Escondida (yielding), volta a
 *   FLAG_NOT_TOUCHABLE pra não bloquear a HyperIsland no lugar dela.
 * - FLAG_LAYOUT_IN_SCREEN + FLAG_LAYOUT_NO_LIMITS: posiciona a partir do topo
 *   real da tela (área da câmera), sem o inset da status bar empurrar a pílula.
 * - FLAG_SHOW_WHEN_LOCKED: pede para a janela existir sobre o keyguard.
 *   (Deprecado para activities, mas continua sendo o sinal de janela; se o
 *   HyperOS mesmo assim esconder o overlay no bloqueio, o log mostra os
 *   eventos e a próxima rodada muda a estratégia com essa evidência.)
 * - layoutInDisplayCutoutMode=ALWAYS: desenha dentro da área do furo da câmera.
 */
class IslandService : Service() {

    companion object {
        const val ACTION_TEST = "com.prismisland.app.TEST"
        const val ACTION_TEST_DOWNLOAD = "com.prismisland.app.TEST_DOWNLOAD"
        const val ACTION_TEST_SYSTEM_UPDATE =
            "com.prismisland.app.TEST_SYSTEM_UPDATE"
        const val ACTION_TEST_FILES = "com.prismisland.app.TEST_FILES"
        const val ACTION_TEST_RECORD = "com.prismisland.app.TEST_RECORD"
        const val ACTION_TEST_PRIVACY = "com.prismisland.app.TEST_PRIVACY"
        const val ACTION_TEST_OTP = "com.prismisland.app.TEST_OTP"
        const val ACTION_TEST_NOTIF = "com.prismisland.app.TEST_NOTIF"
        // Botões da ilha do código: copiar (clipboard + toast) e
        // dispensar, disparados pelo SystemUI no nosso serviço.
        const val ACTION_OTP_COPY = "com.prismisland.app.OTP_COPY"
        const val ACTION_OTP_DISMISS = "com.prismisland.app.OTP_DISMISS"
        // Botões da ilha do gravador: o SystemUI dispara estes no
        // nosso serviço, que dispara o PendingIntent original.
        const val ACTION_REC_PAUSE = "com.prismisland.app.REC_PAUSE"
        const val ACTION_REC_RESUME = "com.prismisland.app.REC_RESUME"
        const val ACTION_REC_STOP = "com.prismisland.app.REC_STOP"
        const val ACTION_REC_OTHER = "com.prismisland.app.REC_OTHER"
        const val EXTRA_REC_ACTION_INDEX = "rec_action_index"
        const val ACTION_REFRESH = "com.prismisland.app.REFRESH"
        const val ACTION_WATCHDOG = "com.prismisland.app.WATCHDOG_CHECK"
        const val ACTION_STOP = "com.prismisland.app.STOP"
        // v0.7.1: canal NOVO de novo (v3). Na v0.7.0 o canal v2 já
        // era IMPORTANCE_MIN + VISIBILITY_SECRET e mesmo assim a
        // notificação apareceu no keyguard (print 19:49): canal que
        // já existe no aparelho não aceita mudança de importância/
        // visibilidade via createNotificationChannel (só nome e
        // descrição), e a chave "Mostrar na tela de bloqueio" da
        // categoria no HyperOS tem a palavra final do usuário.
        // Canal novo nasce limpo, com nome reconhecível pra ele
        // desligar SÓ essa categoria do bloqueio nas configurações.
        const val CHANNEL_ID = "prism_island_service_v3"
        private val OLD_CHANNEL_IDS = listOf("prism_island", "prism_island_service_v2")
        private const val NOTIF_ID = 1
        /** Tempo do check verde de conclusão na ilha nativa. */
        private const val DOWNLOAD_CHECK_MS = 2_000L
        /**
         * Folga depois de cancelar a notificação de download antes de a
         * pílula voltar: cobre a animação de fechamento da cápsula no
         * SystemUI (needCloseAnimation) e a janela entre update(null) e
         * complete() no fim do download. Mesmo valor do retorno do
         * yielding de música (700ms, anti-piscar do HyperBridge).
         */
        private const val DOWNLOAD_PILL_GRACE_MS = 700L

        /**
         * Coreografia de desbloqueio (v1.0.1). Antes: OPEN segurado
         * 950ms e, no mesmo instante do goTo(IDLE),
         * refreshEffectiveYielded(animate=false) escondia o overlay
         * NA HORA (no modo nativo yielded permanente em IDLE) e só
         * então o sucessor (idle/gravador/download) era postado —
         * o SystemUI leva um tempo pra desenhar a cápsula nova, e
         * no vídeo dele (v0.9.0, 20:28) sobrou um frame SEM ilha
         * nenhuma entre o check e o gravador reassumir, além do
         * check parado tempo demais. v1.0.1 encolhia o overlay
         * visível pra IDLE antes de postar o sucessor — resolveu
         * o buraco, mas no vídeo da v1.0.3 (20:51) essa fase IDLE
         * era uma pílula preta VAZIA por ~0,6s antes de o
         * gravador voltar ("surgi uma pílula sem ser ativa do
         * nada"). v1.0.4: OPEN segura [UNLOCK_OPEN_HOLD_MS]
         * (animação de abertura é 420+60ms) e o sucessor é
         * postado DIRETO do OPEN, com o check ainda visível;
         * depois de [UNLOCK_HANDOFF_SETTLE_MS] o overlay some
         * por baixo da cápsula nova — sem buraco, sem pílula
         * vazia e sem pílula dupla (mesmo centro, preto sobre
         * preto). v1.4.4: AUTH mínimo 120ms, check 380ms —
         * total USER_PRESENT->idle ~600ms (ele 08:57: animação
         * demorando muito; antes até 450+140+720=1,3s).
         */
        private const val UNLOCK_OPEN_HOLD_MS = 380L
        // v1.0.4: sem fase IDLE vazia entre o check e o sucessor.
        // O sucessor é postado com o OPEN (cadeado aberto + check)
        // ainda visível e o overlay só some depois deste settle,
        // quando a cápsula nativa já desenhou por cima.
        private const val UNLOCK_HANDOFF_SETTLE_MS = 180L
        private const val UNLOCK_HANDOFF_RECHECK_MS = 250L
        // v1.2.7: frames da animação NATIVA de desbloqueio —
        // arco entreaberto por este tempo, depois aberto+check
        // segurado pelo mesmo UNLOCK_OPEN_HOLD_MS do overlay.
        private const val NATIVE_UNLOCK_FRAME_MS = 110L

        @Volatile
        var isRunning: Boolean = false
            private set

        /** Motivo de a ilha do gravador estar/não estar na tela
         *  (v0.7.0, status da tela inicial). */
        @Volatile
        var recorderStatusLabel: String = "nenhuma gravação detectada"

        /** Estado da idle nativa (v0.9.0, subtítulo/status). */
        @Volatile
        var nativeIdleStatusLabel: String = "ilha nativa: —"

        /**
         * v0.9.0: cancelar a idle nativa enquanto a ilha de música
         * do HyperOS está na tela. LIGADO por evidência da pesquisa:
         * no HyperOS 3 o SystemUI desenha DUAS ilhas e a permanente
         * viraria uma bolha ao lado da de música — é por isso que a
         * Permanent Island do HyperBridge cede (cancela) e volta
         * ~700ms depois, em vez de confiar no SystemUI. O gatilho é
         * o NativeYield.isActive, que já tem o portão de timing da
         * v0.5.0: dentro do Deezer a idle FICA, saiu do app (ilha da
         * música surgiu) ela sai, e o retorno já vem com os 700ms
         * anti-piscar do hub. Desligar aqui = idle sempre postada,
         * sistema gerencia (risco de bolha duplicada).
         */
        const val CANCEL_IDLE_WHEN_MUSIC_ISLAND = true
    }

    private val handler = Handler(Looper.getMainLooper())
    // Handler separado pro yielding/download: o receiver usa
    // removeCallbacksAndMessages(null) no handler principal (coreografia
    // de desbloqueio) e isso não pode cancelar o check do download etc.
    private val uiHandler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var islandView: IslandView? = null
    private var params: WindowManager.LayoutParams? = null
    private var authStartedAt: Long = 0L
    // v1.0.1: transição de desbloqueio em andamento (AUTH/OPEN/
    // encolher). Enquanto ativa, a idle nativa NÃO posta e o
    // overlay NÃO some por refresh de evento (gravador/download/
    // música atualizando no meio não podem picotar a animação).
    private var unlockTransitionActive: Boolean = false
    // v1.4.9: fallback overlay do desbloqueio nativo falho —
    // só ele pode mostrar o overlay durante a transição nativa.
    private var overlayUnlockFallback: Boolean = false
    // v1.3.7: UM dono decide a cápsula visível. Prioridade única:
    // BLOQUEIO/DESBLOQUEIO > MÚSICA > OTP > DOWNLOAD > GRAVADOR >
    // NOTIFICAÇÃO > MUSE > IDLE. Vigias/ticks só pedem reavaliação;
    // durante bloqueio/transição nenhum deles posta/cancela por
    // conta própria (o cancel do Muse usa o MESMO ID 2 do cadeado
    // e derrubava a cápsula no meio — vídeo dele 22:46).
    private enum class CapsuleOwner { LOCK, UNLOCK, MUSIC, OTP, DOWNLOAD, RECORDER, NOTIF, MUSE, IDLE }
    private var capsuleOwner: CapsuleOwner? = null
    private var unlockGeneration: Int = 0
    // v1.4.2 (log dele 2026-12-22 08:38, decisivo): no POCO dele
    // isDeviceLocked vira FALSE no face confirm, segundos ANTES
    // do USER_PRESENT (ele ainda está na tela de bloqueio, sem
    // deslizar pra entrar). A v1.4.1 lia isso como desbloqueio:
    // dono LOCK -> UNLOCK -> IDLE, idle property=1 postada (não
    // desenha no keyguard) e o cadeado sumia ao confirmar o
    // rosto. Estado novo: "rosto confirmado, aguardando
    // entrada" — armado ao observar bloqueio real (SCREEN_ON
    // bloqueado, supervisor, subida do serviço) e no SCREEN_OFF
    // (próximo acender é ciclo de bloqueio até prova contrária);
    // só USER_PRESENT real (ou resgate abaixo) libera a
    // transição UNLOCK -> IDLE. Enquanto aguarda, dono = LOCK
    // property=0, nunca IDLE property=1.
    private var awaitingUserPresent: Boolean = false
    // v1.4.5 (prints dele 09:09/09:10: cadeado na home e
    // bloqueio sem cápsula, oscilando): espera armada no
    // SCREEN_OFF é ESPECULATIVA — tela apagou desbloqueada e
    // acendeu na home (bloqueio por timeout ainda não pegou,
    // USER_PRESENT nem dispara) e o dono virava LOCK na home.
    // Só bloqueio OBSERVADO neste ciclo (keyguard real visto
    // bloqueado) segura o dono LOCK sem USER_PRESENT; espera
    // especulativa não posta cadeado nem barra a idle.
    private var awaitingObservedLocked: Boolean = false
    private fun awaitingLock(): Boolean =
        awaitingUserPresent && awaitingObservedLocked
    private var faceConfirmSinceMs: Long = 0L
    private var faceConfirmLogged: Boolean = false
    private fun armAwaitingUserPresent(
        reason: String, observedLocked: Boolean = false
    ) {
        if (!awaitingUserPresent) {
            awaitingUserPresent = true
            awaitingObservedLocked = observedLocked
            faceConfirmSinceMs = 0L
            faceConfirmLogged = false
            Diag.log(this, "desbloqueio: aguardando USER_PRESENT armado ($reason, observado=$observedLocked)")
        } else if (observedLocked && !awaitingObservedLocked) {
            awaitingObservedLocked = true
            Diag.log(this, "desbloqueio: aguardando USER_PRESENT confirmado por bloqueio observado ($reason)")
        }
    }
    private fun clearAwaitingUserPresent(reason: String) {
        if (awaitingUserPresent) {
            Diag.log(this, "desbloqueio: aguardando USER_PRESENT liberado ($reason)")
        }
        awaitingUserPresent = false
        awaitingObservedLocked = false
        faceConfirmSinceMs = 0L
        faceConfirmLogged = false
    }
    private fun decideCapsuleOwner(reason: String): CapsuleOwner {
        // v1.3.9: dono pelo keyguard REAL, nunca pelo campo
        // cacheado — deviceLocked stale=true (vigia parava sem
        // limpar quando o desbloqueio vinha sem USER_PRESENT
        // novo) fazia o dono ser LOCK desbloqueado e barrava a
        // vigia idle, então o cadeado órfão nunca saía.
        val realLocked = isDeviceLocked()
        // v1.4.2: bloqueio real observado arma a espera; keyguard
        // false SEM USER_PRESENT desde então = face confirm na
        // tela de bloqueio, dono continua LOCK. Timeout generoso
        // de 120s após o face confirm cobre USER_PRESENT perdido
        // (a tela apaga antes disso no uso normal e o SCREEN_OFF
        // rearma o ciclo); o resgate por app em primeiro plano
        // fica no supervisor.
        if (realLocked) {
            armAwaitingUserPresent("bloqueio real observado ($reason)", observedLocked = true)
            faceConfirmSinceMs = 0L
            faceConfirmLogged = false
        } else if (awaitingLock()) {
            val now = SystemClock.elapsedRealtime()
            if (faceConfirmSinceMs == 0L) faceConfirmSinceMs = now
            if (!faceConfirmLogged) {
                faceConfirmLogged = true
                Diag.log(
                    this,
                    "desbloqueio: face-confirm aguardando USER_PRESENT " +
                        "— dono LOCK mantido (keyguard=false sem entrada, $reason)"
                )
            } else if (now - faceConfirmSinceMs > 120_000L) {
                clearAwaitingUserPresent("timeout 120s sem USER_PRESENT")
            }
        }
        val effectiveLocked = realLocked || awaitingLock()
        if (effectiveLocked != deviceLocked) {
            Diag.log(
                this,
                "capsula: deviceLocked stale $deviceLocked -> $effectiveLocked " +
                    "sincronizado ($reason, keyguardReal=$realLocked, " +
                    "aguardando=$awaitingUserPresent, kind=${NativeIsland.postedKind})"
            )
            deviceLocked = effectiveLocked
        }
        val owner = when {
            deviceLocked -> CapsuleOwner.LOCK
            unlockTransitionActive || unlockOverlayHold -> CapsuleOwner.UNLOCK
            NativeYield.isActive -> CapsuleOwner.MUSIC
            otpPosted || OtpHub.current != null -> CapsuleOwner.OTP
            nativeDownloadPosted || downloadCheckActive || DownloadHub.current != null -> CapsuleOwner.DOWNLOAD
            recorderPosted || ScreenRecordHub.current != null -> CapsuleOwner.RECORDER
            notifPosted || NotifHub.current != null -> CapsuleOwner.NOTIF
            musePosted || MuseHub.current != null -> CapsuleOwner.MUSE
            else -> CapsuleOwner.IDLE
        }
        if (owner != capsuleOwner) {
            Diag.log(this, "capsula: dono ${capsuleOwner} -> $owner ($reason, gen=$unlockGeneration, kind=${NativeIsland.postedKind})")
            capsuleOwner = owner
        }
        return owner
    }
    private fun capsuleLockedOrTransition(): Boolean =
        deviceLocked || unlockTransitionActive || unlockOverlayHold
    // v1.3.10 (caminho A): unlockTransitionActive também é ligado
    // ao ENTRAR no bloqueio (SCREEN_ON bloqueado / serviço subindo
    // bloqueado) — lá ele significa "no keyguard", não "animação
    // de desbloqueio rodando". Se o desbloqueio vier sem
    // USER_PRESENT novo, beginUnlockTransition nunca roda, o
    // timeout duro de 3s nunca arma e as vigias tratavam a flag
    // velha como transição legítima: cadeado+check órfão preso na
    // home (junto da música) até o próximo SCREEN_OFF. Transição
    // legítima é só a que beginUnlockTransition começou há <3s
    // (unlockStartedAtMs é zerado ao entrar no bloqueio, então
    // relock rápido não herda o relógio do desbloqueio anterior).
    // Flag velha + desbloqueado real = órfã, vigia força handoff.
    // No bloqueio nada muda: as vigias só agem com keyguard
    // aberto, cadeado segue firme e face confirm não derruba.
    private fun unlockTransitionFresh(): Boolean =
        unlockTransitionActive && unlockStartedAtMs > 0L &&
            SystemClock.elapsedRealtime() - unlockStartedAtMs < 3_000L
    // v1.0.1: handoff — sucessor (idle/gravador/download) já
    // postado, overlay idle ainda desenhado por baixo até o
    // SystemUI desenhar a cápsula nova; só então o overlay some.
    private var unlockOverlayHold: Boolean = false
    private var unlockHandoffRechecks: Int = 0
    private var unlockStartedAtMs: Long = 0L
    private var receiverRegistered = false
    private var musicYield: MusicYieldDetector? = null
    private var privacyDetector: PrivacyIndicatorDetector? = null
    // v0.6.1: teste do pontinho — override simulado somado (OR) à
    // detecção real, pra separar desenho de detecção no teste dele.
    private var privacyRealMic = false
    private var privacyRealCamera = false
    private var privacyTestMic = false
    private var privacyTestCamera = false
    private var sessionYield: MediaSessionYieldDetector? = null
    private var deviceLocked: Boolean = false
    // v0.9.0: refreshNativeIdle só age depois da subida completa
    // (antes disso deviceLocked/flags ainda não são confiáveis).
    private var serviceReady: Boolean = false
    private var nativeDownloadPosted: Boolean = false
    // v0.5.2: tamanho atual da janela (dp) e encolhimento pendente —
    // crescer é imediato (antes do morph), encolher espera o morph
    // acabar pra não cortar a animação no meio.
    private var windowWidthDp: Int = 0
    private var windowHeightDp: Int = 0
    private var pendingShrink: Runnable? = null
    private var pendingNotTouchable: Runnable? = null
    private var lastDownloadPosted: DownloadInfo? = null

    // Máquina de estados do download (v0.4.5): o estado DONE/check faz
    // parte do download no hub de prioridade. A pílula fica escondida
    // durante TODO o check e só volta depois que a notificação de
    // download é cancelada + folga de 700ms (animação de fechamento do
    // SystemUI). Sem isso (v0.4.4): update(null) liberava a pílula no
    // fim do progresso, ela voltava vazia com fade e o check verde da
    // ilha nativa aparecia desenhado por cima dela (vídeo dele 18:37).
    private var downloadCheckActive: Boolean = false
    private var downloadPillHold: Boolean = false

    // Gravador de tela na ilha (v0.6.0): estado contínuo de fundo.
    // Prioridade: AUTH/OPEN > música/focus > download (progresso e
    // check) > gravador > pílula idle. Evento temporário preempta e
    // o gravador volta depois; parou de gravar, folga de 700ms antes
    // da pílula voltar (fechamento da cápsula no SystemUI).
    private var recorderPosted: Boolean = false
    private var recorderPillHold: Boolean = false
    private var recorderPulseBright: Boolean = true
    private var simulatedRecord: ScreenRecordInfo? = null

    // Código de verificação na ilha (v1.1.0): evento urgente e
    // temporário (~30s). Prioridade: AUTH/OPEN > música/focus >
    // OTP > download (progresso/check) > gravador > idle.
    private var otpPosted: Boolean = false
    private var otpPillHold: Boolean = false
    private val otpExpireRunnable = Runnable { expireOtp() }
    private val otpPillReleaseRunnable = Runnable {
        otpPillHold = false
        Diag.log(this, "otp: folga acabou, pílula liberada")
        maybePostNotif("otp acabou")
        maybePostNativeDownload("otp acabou")
        maybePostRecorder("otp acabou")
        refreshEffectiveYielded()
    }

    // Notificação na ilha (v1.2.9): evento curto (~4s).
    // Prioridade v1.3.2: AUTH/OPEN > música > OTP >
    // download/arquivo/atualização > gravador > notificação >
    // idle. Vídeo dele 09:30: notificação trocando a cápsula
    // do gravador + banner heads-up por cima = bugado. Agora
    // ela NÃO preempta gravador/download: com um deles na
    // ilha, a notificação é descartada sem piscar (o banner
    // normal do HyperOS já avisa) e a cápsula não troca.
    // Muse trabalhando (v1.3.4): estado contínuo, pulso 1x/s
    // ciclando pontinhos; prioridade abaixo de desbloqueio/
    // música/OTP/download/gravador/notificação, acima da idle.
    // Tick reavalia prioridade sozinho (maior entrou, cápsula
    // sai; maior saiu, ela volta) sem depender de cada hub.
    private var musePosted: Boolean = false
    private var museFrame: Int = 0
    private val museTickRunnable = object : Runnable {
        override fun run() {
            val info = MuseHub.current
            if (info == null) {
                if (musePosted) {
                    MuseIsland.cancel(this@IslandService, "Muse terminou")
                    musePosted = false
                    refreshEffectiveYielded(animate = false)
                    refreshNativeIdle("Muse terminou", force = true)
                }
                return
            }
            // v1.4.1: keyguard REAL — deviceLocked cacheado
            // stale=false deixava o Muse postar no ID 2 por
            // cima do cadeado (property=1, some no bloqueio).
            if (isDeviceLocked() || awaitingLock()) deviceLocked = true
            val blocked = !Prefs.museEnabled(this@IslandService) ||
                unlockTransitionActive ||
                (islandView?.state != IslandView.State.IDLE &&
                    !unlockOverlayHold) ||
                NativeYield.isActive ||
                otpPosted || OtpHub.current != null ||
                nativeDownloadPosted || downloadCheckActive ||
                recorderPosted || notifPosted || isLandscape() ||
                // Bloqueio: cápsula do cadeado manda no
                // keyguard inteiro (bug dele 22:12, cápsula
                // sumindo) — Muse espera desbloquear.
                deviceLocked
            if (blocked) {
                if (musePosted && capsuleLockedOrTransition()) {
                    // ID 2 é do cadeado agora: cancelar aqui matava
                    // a cápsula do bloqueio/desbloqueio (v1.3.7).
                    musePosted = false
                    Diag.log(this@IslandService, "muse-ilha: cedeu sem cancelar ID do cadeado (dono=${decideCapsuleOwner("muse tick")})")
                } else if (musePosted) {
                    MuseIsland.cancel(
                        this@IslandService, "prioridade maior na ilha"
                    )
                    musePosted = false
                    Diag.log(
                        this@IslandService,
                        "muse-ilha: segurada (prioridade maior)"
                    )
                }
            } else {
                museFrame = (museFrame + 1) % 4
                if (!musePosted) {
                    NativeIsland.cancelIdle(
                        this@IslandService, "Muse assumiu a ilha"
                    )
                }
                MuseIsland.post(
                    this@IslandService, info, museFrame, deviceLocked
                )
                musePosted = MuseIsland.isPosted
                refreshEffectiveYielded(animate = false)
            }
            uiHandler.postDelayed(this, 1_000L)
        }
    }
    private var notifPosted: Boolean = false
    private var notifPillHold: Boolean = false
    private val notifExpireRunnable = Runnable { expireNotif() }
    // v1.3.1: timeout DURO — evidência dele: notificação some
    // com a pílula e ela só volta ao tocar/dispensar a
    // original; os 4s não liberavam sozinhos. Este vigia não
    // depende do hub: limpa estado, cancela cápsula e força
    // idle de volta, logando o estado que segurava.
    private val notifHardTimeoutRunnable = Runnable {
        val info = NotifHub.current
        Diag.log(
            this,
            "notif-ilha: TIMEOUT DURO (info=${info?.pkg}, " +
                "posted=$notifPosted, hold=$notifPillHold, " +
                "yielding=${NativeYield.isActive}, " +
                "locked=$deviceLocked, " +
                "transition=$unlockTransitionActive, " +
                "idle=${NativeIsland.postedKind}) — forçando saída"
        )
        uiHandler.removeCallbacks(notifExpireRunnable)
        uiHandler.removeCallbacks(notifPillReleaseRunnable)
        NotifIsland.cancel(this, "timeout duro")
        notifPosted = false
        notifPillHold = false
        if (info != null) NotifHub.update(null)
        maybePostNativeDownload("notificação acabou (timeout duro)")
        maybePostRecorder("notificação acabou (timeout duro)")
        refreshEffectiveYielded(animate = false)
        refreshNativeIdle("notificação acabou (timeout duro)", force = true)
    }
    private val notifPillReleaseRunnable = Runnable {
        notifPillHold = false
        Diag.log(this, "notif-ilha: folga acabou, pílula liberada")
        maybePostNativeDownload("notificação acabou")
        maybePostRecorder("notificação acabou")
        refreshEffectiveYielded()
        refreshNativeIdle("notificação acabou", force = true)
    }

    private val recorderTickRunnable = object : Runnable {
        override fun run() {
            val info = ScreenRecordHub.current ?: return
            if (!recorderPosted || info.paused) return
            if (capsuleLockedOrTransition() || decideCapsuleOwner("gravador tick") != CapsuleOwner.RECORDER) return
            recorderPulseBright = !recorderPulseBright
            ScreenRecordIsland.post(this@IslandService, info, recorderPulseBright)
            recorderPosted = ScreenRecordIsland.isPosted
            uiHandler.postDelayed(this, 1_000L)
        }
    }
    private val recorderPillReleaseRunnable = Runnable {
        recorderPillHold = false
        Diag.log(this, "gravador: folga acabou, pílula liberada")
        refreshEffectiveYielded()
    }

    private val downloadCheckEndRunnable = Runnable { endDownloadCheck() }
    private val downloadPillReleaseRunnable = Runnable {
        downloadPillHold = false
        Diag.log(this, "download: folga acabou, pílula liberada")
        // OTP urgente primeiro; gravador é fundo contínuo.
        maybePostOtp("download acabou")
        maybePostNotif("download acabou")
        maybePostRecorder("download acabou")
        refreshEffectiveYielded()
    }

    // v1.4.0 (ele 2026-12-22 08:15, v1.3.9: "do ND a pílula
    // somi" na home, uso normal): SIMPLIFICAÇÃO. As vigias
    // empilhadas v1.3.5-v1.3.9 (bloqueio 1s + órfã 700ms +
    // idle 5s, cada uma postando/cancelando por conta) saem.
    // Fica UM supervisor de 1s: decide o dono (matriz v1.3.7)
    // e confere a REALIDADE — a notificação da ilha existe no
    // NotificationManager? postedKind é só nossa crença; se o
    // HyperOS derrubou a cápsula em silêncio, a crença dizia
    // IDLE e ninguém repostava (idleWatch só agia se kind !=
    // IDLE). Agora: dono IDLE/LOCK e notificação ausente =
    // log vida: com todos os sinais + repostagem em <=1s.
    // Reassert preventivo da idle a cada 20s cobre o caso
    // notificação presente mas SystemUI sem desenhar.
    private var supervisorTicks: Int = 0
    private var lastIdleReassertTick: Int = 0
    private var lastLockReassertTick: Int = 0
    private fun vidaSnapshot(): String =
        "dono=${capsuleOwner} kind=${NativeIsland.postedKind} " +
            "notifAtiva=${NativeIsland.isNotificationActive(this)} " +
            "yielding=${NativeYield.isActive}(${NativeYield.activeSource}) " +
            "audio=${NativeYield.audioActive} focus=${NativeYield.listenerFocusActive} " +
            "midia=${NativeYield.listenerMediaActive} sessao=${NativeYield.sessionMusicActive} " +
            "keyguard=${isDeviceLocked()} tela=${(getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive} " +
            "transicao=$unlockTransitionActive hold=$unlockOverlayHold aguardando=$awaitingUserPresent " +
            "otp=$otpPosted download=$nativeDownloadPosted gravador=$recorderPosted " +
            "notif=$notifPosted muse=$musePosted paisagem=${isLandscape()}"
    private val supervisorRunnable = object : Runnable {
        override fun run() {
            try {
                if (serviceReady) supervisorTick()
            } catch (e: Exception) {
                Diag.log(this@IslandService, "vida: supervisor erro ${e.javaClass.simpleName}: ${e.message}")
            }
            uiHandler.postDelayed(this, 1_000L)
        }
    }
    private fun supervisorTick() {
        supervisorTicks++
        val locked = isDeviceLocked()
        val interactive = (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        enforceOverlayNotGrey("supervisor")
        if (!locked && !awaitingLock() && NativeYield.expireGhostYielding()) {
            Diag.log(this, "vida: yielding fantasma expirado (supervisor) ${vidaSnapshot()}")
            refreshEffectiveYielded(animate = false)
        }
        // Holds órfãos sem dono (timeout duro de todos).
        if (otpPillHold && OtpHub.current == null && !otpPosted) otpPillHold = false
        if (notifPillHold && NotifHub.current == null && !notifPosted) notifPillHold = false
        if (downloadPillHold && DownloadHub.current == null && !nativeDownloadPosted && !downloadCheckActive) downloadPillHold = false
        if (recorderPillHold && ScreenRecordHub.current == null && !recorderPosted) recorderPillHold = false
        // v1.4.2 resgate: face confirm há >4s E app normal em
        // primeiro plano (não SystemUI/AOD) = ele JÁ entrou e o
        // USER_PRESENT se perdeu — libera sem esperar o timeout
        // de 120s (cadeado preso na home era o bug da v1.3.9).
        // Na tela de bloqueio aguardando deslizar, nenhum app
        // retoma (foreground null/SystemUI), então não dispara.
        // A folga de 4s preserva a animação no caminho normal,
        // onde o USER_PRESENT chega logo após deslizar.
        if (awaitingLock() && !locked && faceConfirmSinceMs > 0L &&
            SystemClock.elapsedRealtime() - faceConfirmSinceMs > 4_000L
        ) {
            val fg = ForegroundApp.currentPackage(this)
            if (fg != null && fg != "android" &&
                !fg.contains("systemui") && !fg.contains("aod") &&
                !fg.contains("launcher")
            ) {
                Diag.log(
                    this,
                    "desbloqueio: face-confirm com app em primeiro plano " +
                        "($fg) sem USER_PRESENT — entrada comprovada, liberando"
                )
                clearAwaitingUserPresent("app em primeiro plano $fg")
                forceUnlockHandoff("entrada sem USER_PRESENT ($fg)")
            }
        }
        val owner = decideCapsuleOwner("supervisor")
        val kind = NativeIsland.postedKind
        val active = NativeIsland.isNotificationActive(this)
        // v1.4.5: órfã de bloqueio desbloqueado sai em <=1s
        // independente do dono/paisagem/modo — pré-postagem do
        // instantâneo nunca fica na home (print dele 09:09).
        // Transição de desbloqueio fresca (<3s) é legítima.
        if (!locked && !awaitingLock() &&
            (kind == NativeIsland.Kind.LOCKED ||
                kind == NativeIsland.Kind.UNLOCK) &&
            !unlockTransitionFresh() && !unlockOverlayHold
        ) {
            Diag.log(this, "capsula: orfa $kind desbloqueado cancelada pelo supervisor dono=$owner ${vidaSnapshot()}")
            forceUnlockHandoff("supervisor orfa desbloqueado $kind")
            return
        }
        when (owner) {
            CapsuleOwner.LOCK -> {
                // v1.4.1 (print dele 08:26: bloqueio sem cápsula):
                // dono LOCK + tela acesa reposta em <=1s SEMPRE
                // que kind/active divergirem, com force (debounce
                // não barra) e variante alternada no ticker
                // (update idêntico o SystemUI pode ignorar).
                // Presente e ativa: reassert fresco a cada 5s
                // cobre notificação ativa mas sem desenho.
                // Yielding/Muse não barram: LOCK é o dono maior
                // da matriz, decideCapsuleOwner já resolveu.
                if (interactive) {
                    if (kind != NativeIsland.Kind.LOCKED || !active) {
                        Diag.log(this, "vida: cadeado sumiu no bloqueio — repostando dono=LOCK ${vidaSnapshot()}")
                        NativeIsland.postLocked(this, Prefs.widthDp(this), force = true, allowFaceConfirmed = awaitingLock(), fresh = true)
                        lastLockReassertTick = supervisorTicks
                    } else if (supervisorTicks - lastLockReassertTick >= 10) {
                        // v1.4.5: presente/ativa mas sem desenho no
                        // bloqueio (print dele 09:10) — reassert
                        // fresco a cada 2s, não 5s.
                        Diag.log(this, "desbloqueio: reassert cadeado 10s FRESH dono=LOCK ${vidaSnapshot()}")
                        NativeIsland.postLocked(this, Prefs.widthDp(this), force = true, allowFaceConfirmed = awaitingLock(), fresh = true)
                        lastLockReassertTick = supervisorTicks
                    }
                }
            }
            CapsuleOwner.UNLOCK -> {
                if (!unlockTransitionFresh() && !unlockOverlayHold) {
                    Diag.log(this, "vida: transicao velha desbloqueado — handoff ${vidaSnapshot()}")
                    forceUnlockHandoff("supervisor transicao velha")
                }
            }
            CapsuleOwner.MUSIC -> {
                if (kind != NativeIsland.Kind.NONE) {
                    Diag.log(this, "vida: musica manda, nossa capsula sai ${vidaSnapshot()}")
                    NativeIsland.cancel(this, "musica manda (supervisor)")
                    refreshEffectiveYielded(animate = false)
                }
            }
            CapsuleOwner.IDLE -> {
                if (nativeMode() && !isLandscape() && interactive) {
                    if (kind != NativeIsland.Kind.IDLE || !active) {
                        Diag.log(this, "vida: PILULA SUMIU na home sem dono maior — repostando ${vidaSnapshot()}")
                        refreshNativeIdle("supervisor repostou pilula sumida", force = true)
                        lastIdleReassertTick = supervisorTicks
                    } else if (supervisorTicks - lastIdleReassertTick >= 20) {
                        // v1.4.8: reassert preventivo a cada 20s,
                        // update no mesmo ID SEM cancel — o
                        // cancel+post fresco ~6s da v1.4.7 e o
                        // reassert a cada 2s piscavam a pilula
                        // (log dele 09:54, WhatsApp/home). Sumiu
                        // de verdade (kind/active divergem) o
                        // ramo acima reposta em <=1s.
                        Diag.log(this, "vida: reassert geometria idle 20s largura=${Prefs.widthDp(this)}dp espacos=${NativeIsland.idleSpacesPerSide(Prefs.widthDp(this))}/lado centro sem-cancel ${vidaSnapshot()}")
                        refreshNativeIdle("supervisor reassert geometria 20s")
                        lastIdleReassertTick = supervisorTicks
                    }
                }
            }
            else -> {
                // OTP/DOWNLOAD/RECORDER/NOTIF/MUSE: hubs próprios
                // postam; supervisor só tira órfã de bloqueio/idle.
                if (kind == NativeIsland.Kind.LOCKED || kind == NativeIsland.Kind.UNLOCK) {
                    Diag.log(this, "vida: orfa $kind com dono $owner — handoff ${vidaSnapshot()}")
                    forceUnlockHandoff("supervisor orfa $kind")
                } else if (kind == NativeIsland.Kind.IDLE) {
                    NativeIsland.cancelIdle(this, "dono $owner (supervisor)")
                }
            }
        }
    }
    // Compat: chamadores antigos só pedem reavaliação imediata;
    // quem vigia é o supervisor único.
    private fun startLockWatch(reason: String) {
        Diag.log(this, "desbloqueio: supervisor reavalia ($reason)")
        uiHandler.removeCallbacks(supervisorRunnable)
        uiHandler.post(supervisorRunnable)
    }
    private fun stopLockWatch(reason: String) {
        Diag.log(this, "desbloqueio: supervisor segue ($reason)")
    }

    /** Burst de repostagens no instante do face confirm. */
    private fun lockBurst(reason: String) {
        // v1.3.9: geração capturada — burst de ciclo velho
        // (desbloqueou/bloqueou de novo no meio) aborta; e o
        // postLocked ainda confere o keyguard real na postagem.
        val gen = unlockGeneration
        listOf(0L, 150L, 400L, 800L).forEach { delay ->
            uiHandler.postDelayed({
                if (gen != unlockGeneration) {
                    Diag.log(
                        this,
                        "desbloqueio: burst cadeado abortado " +
                            "(geracao velha $gen != $unlockGeneration, $reason)"
                    )
                } else if (isDeviceLocked() || awaitingLock()) {
                    Diag.log(
                        this,
                        "desbloqueio: burst cadeado ($reason, +${delay}ms)"
                    )
                    NativeIsland.postLocked(this, Prefs.widthDp(this), force = true, allowFaceConfirmed = awaitingLock())
                }
            }, delay)
        }
    }

    // v1.4.3 (ele 2026-12-22 08:47: "quando eu ligo a tela, na
    // tela de bloqueio, a ilha demora pra aparecer"): a postagem
    // já era imediata no receiver (log 08:38: SCREEN_ON ->
    // postLocked em ~15ms); a demora percebida é a CRIAÇÃO da
    // cápsula pelo SystemUI, porque o SCREEN_OFF cancela a
    // notificação (AOD limpo, v1.3.8) e cada acender é uma
    // cápsula nova nascendo. Ponte: overlay AUTH de reserva
    // VISÍVEL e opaco no instante do SCREEN_ON (mesma
    // geometria/ícones da cápsula, preto sobre preto), que
    // some quando a nativa está ativa há tempo suficiente pra
    // ter desenhado. Se o HyperOS esconder o overlay no
    // keyguard (v0.1), nada piora: a nativa segue o caminho de
    // sempre. Tocável = sem teto de opacidade 0.8 (sem cinza).
    private var lockReserveGen: Int = -1
    private var lockReserveSinceMs: Long = 0L
    private val lockReserveCheckRunnable = object : Runnable {
        override fun run() {
            if (lockReserveGen != unlockGeneration) return
            if (!isDeviceLocked() && !awaitingLock()) return
            val elapsed = SystemClock.elapsedRealtime() - lockReserveSinceMs
            val active = NativeIsland.isNotificationActive(this@IslandService) &&
                NativeIsland.postedKind == NativeIsland.Kind.LOCKED
            if (active && elapsed >= 450L) {
                if (nativeUnlockMode()) {
                    islandView?.visibility = View.INVISIBLE
                }
                Diag.log(
                    this@IslandService,
                    "desbloqueio: reserva overlay recolhida aos " +
                        "${elapsed}ms do SCREEN_ON (nativa ativa, " +
                        "sem duplicar)"
                )
                lockReserveGen = -1
                return
            }
            if (elapsed < 3_000L) {
                uiHandler.postDelayed(this, 150L)
            } else {
                // Nativa nunca confirmou: reserva fica (é a única
                // cápsula) e o supervisor segue repostando a nativa.
                Diag.log(
                    this@IslandService,
                    "desbloqueio: reserva overlay mantida apos " +
                        "${elapsed}ms (nativa nao confirmou ativa; " +
                        "supervisor reposta)"
                )
                lockReserveGen = -1
            }
        }
    }
    private fun showLockReserve(screenOnAtMs: Long) {
        lockReserveGen = unlockGeneration
        lockReserveSinceMs = screenOnAtMs
        islandView?.goTo(IslandView.State.AUTH, animate = false)
        // Opaco e tocável na hora: alpha 1, sem teto de 0.8.
        islandView?.setYielded(false, animate = false)
        setNotTouchable(false)
        // v1.4.10: modo nativo reserva INVISIBLE (print 11:06:
        // cinza/sumico no bloqueio ao ligar) — quem desenha e a
        // capsula nativa pre-postada; overlay visivel no keyguard
        // vira cinza/duplicado. Reserva visivel so modo overlay.
        islandView?.visibility =
            if (nativeMode() || isLandscape()) View.INVISIBLE else View.VISIBLE
        uiHandler.removeCallbacks(lockReserveCheckRunnable)
        uiHandler.postDelayed(lockReserveCheckRunnable, 150L)
    }

    // v1.3.6 (vídeo dele 22:34: desbloqueou e a cápsula
    // cadeado+check ficou TRAVADA na home, sem voltar pra
    // idle/gravador): timeout DURO do handoff no uiHandler
    // (o handler principal é limpo por SCREEN_ON/USER_PRESENT
    // e pode engolir o runnable do fim da animação, deixando
    // unlockTransitionActive preso e a vigia idle barrada).
    // 3s após começar a transição, desbloqueado, força o fim:
    // limpa flags, overlay IDLE, sucessor/idle assume sempre.
    private val unlockHardTimeoutRunnable = Runnable {
        // v1.4.2: aguardando entrada não é handoff travado.
        if (isDeviceLocked() || awaitingLock()) return@Runnable
        val kind = NativeIsland.postedKind
        if (!unlockTransitionActive && !unlockOverlayHold &&
            kind != NativeIsland.Kind.LOCKED &&
            kind != NativeIsland.Kind.UNLOCK
        ) return@Runnable
        Diag.log(
            this,
            "desbloqueio: TIMEOUT DURO handoff (kind=$kind, " +
                "transicao=$unlockTransitionActive, " +
                "hold=$unlockOverlayHold) — forcando sucessor/idle"
        )
        forceUnlockHandoff("timeout duro 3s")
    }

    private fun forceUnlockHandoff(reason: String) {
        clearAwaitingUserPresent("handoff forcado ($reason)")
        unlockTransitionActive = false
        unlockOverlayHold = false
        overlayUnlockFallback = false
        deviceLocked = false
        islandView?.goTo(IslandView.State.IDLE, animate = false)
        islandView?.visibility = View.INVISIBLE
        // v1.4.10: kind UNLOCK/LOCKED limpa no handoff — sucessor
        // (Muse etc) posta no mesmo ID sem loop de orfa.
        NativeIsland.clearKindForSuccessor()
        if (NativeYield.isActive) {
            NativeIsland.cancel(this, "musica apos $reason")
            refreshEffectiveYielded(animate = false)
            return
        }
        if (OtpHub.current != null || NotifHub.current != null ||
            DownloadHub.current != null ||
            ScreenRecordHub.current != null
        ) {
            NativeIsland.cancel(this, "sucessor apos $reason")
        }
        when (decideCapsuleOwner(reason)) {
            CapsuleOwner.OTP -> maybePostOtp(reason)
            CapsuleOwner.DOWNLOAD -> maybePostNativeDownload(reason)
            CapsuleOwner.RECORDER -> maybePostRecorder(reason)
            CapsuleOwner.NOTIF -> maybePostNotif(reason)
            CapsuleOwner.MUSE -> {
                musePosted = false
                uiHandler.removeCallbacks(museTickRunnable)
                uiHandler.post(museTickRunnable)
            }
            else -> refreshNativeIdle(reason, force = true)
        }
        refreshEffectiveYielded(animate = false)
        Diag.log(
            this,
            "desbloqueio: handoff forcado ($reason, " +
                "idle=${NativeIsland.postedKind}, " +
                "gravador=$recorderPosted, download=$nativeDownloadPosted)"
        )
        schedulePostUnlockIdleVerify(reason)
    }

    // v1.4.6: garantia verificada do fim do desbloqueio — em
    // +300ms e +800ms do handoff, desbloqueado e dono IDLE, a
    // idle TEM que estar postada e ativa; se não estiver
    // (barrada, derrubada pelo SystemUI ou yielding fantasma),
    // expira o fantasma e reposta com force na hora. Sucessor
    // real (música com focus/áudio, OTP, download, gravador,
    // notificação, Muse) não é tocado. Log tempo:/vida: nomeia
    // USER_PRESENT -> idle visível na próxima evidência.
    private fun schedulePostUnlockIdleVerify(reason: String) {
        val gen = unlockGeneration
        listOf(300L, 800L).forEach { delay ->
            uiHandler.postDelayed({
                if (gen != unlockGeneration) return@postDelayed
                if (isDeviceLocked() || awaitingLock()) return@postDelayed
                if (unlockTransitionActive || unlockOverlayHold) return@postDelayed
                if (NativeYield.expireGhostYielding(force = true)) {
                    Diag.log(
                        this,
                        "vida: yielding fantasma expirado pos-desbloqueio " +
                            "(+$delay" + "ms, $reason) ${vidaSnapshot()}"
                    )
                }
                val owner = decideCapsuleOwner("verificacao pos-desbloqueio")
                if (owner != CapsuleOwner.IDLE) {
                    unlockLog(
                        "tempo: verificacao +${delay}ms dono=$owner " +
                            "(sucessor real, idle espera)"
                    )
                    return@postDelayed
                }
                val kind = NativeIsland.postedKind
                val active = NativeIsland.isNotificationActive(this)
                if (nativeMode() && (kind != NativeIsland.Kind.IDLE || !active)) {
                    Diag.log(
                        this,
                        "vida: handoff sem idle visivel (+${delay}ms, $reason) " +
                            "— repostando ${vidaSnapshot()}"
                    )
                    islandView?.goTo(IslandView.State.IDLE, animate = false)
                    refreshNativeIdle(
                        "verificacao pos-desbloqueio +${delay}ms",
                        force = true
                    )
                } else if (nativeMode() && delay == 800L) {
                    // v1.4.8: ativa mas desenho suspeito se
                    // renova com update no mesmo ID, SEM
                    // cancel+post (piscava, log dele 09:54).
                    refreshNativeIdle(
                        "verificacao pos-desbloqueio reassert sem cancel"
                    )
                } else if (!nativeMode()) {
                    // Modo overlay: a pílula é o overlay — visível
                    // e sem yielding fantasma segurando.
                    if (!isLandscape()) islandView?.visibility = View.VISIBLE
                    islandView?.goTo(IslandView.State.IDLE, animate = false)
                    refreshEffectiveYielded(animate = false)
                    enforceOverlayNotGrey("SCREEN_OFF")
                }
                enforceOverlayNotGrey("verificacao pos-desbloqueio +${delay}ms")
                unlockLog(
                    "tempo: verificacao +${delay}ms idle=" +
                        "${NativeIsland.postedKind} ativa=" +
                        "${NativeIsland.isNotificationActive(this)} " +
                        "yielding=${NativeYield.isActive} " +
                        "overlayVis=${islandView?.visibility} " +
                        "overlay=${islandView?.debugYieldLabel()}"
                )
            }, delay)
        }
        // Supervisor de 1s segue rodando por conta própria e
        // cobre qualquer divergência entre as verificações.
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> {
                    // v1.4.3: relógio da demora — receiver ->
                    // reserva visível -> postLocked -> nativa ativa.
                    val screenOnAtMs = SystemClock.elapsedRealtime()
                    val kindAntes = NativeIsland.postedKind
                    val ativaAntes = NativeIsland.isNotificationActive(this@IslandService)
                    val locked = isDeviceLocked()
                    // v1.4.2: acendeu com keyguard=false mas sem
                    // USER_PRESENT desde o bloqueio (rosto já
                    // confirmou antes do receiver ler) = ainda é
                    // tela de bloqueio aguardando entrada, não
                    // desbloqueio. Ramo do cadeado, nunca IDLE.
                    // v1.4.5: só espera com bloqueio OBSERVADO
                    // segura o ramo do cadeado. Espera especulativa
                    // do SCREEN_OFF + acendeu desbloqueado = home:
                    // libera a espera e tira a pré-postagem do
                    // cadeado na hora (print dele 09:09: cadeado
                    // na home), dono volta a ser IDLE/sucessor.
                    val awaiting = awaitingLock() && !locked
                    if (!locked && awaitingUserPresent && !awaitingObservedLocked) {
                        clearAwaitingUserPresent("SCREEN_ON desbloqueado, espera era especulativa")
                        if (kindAntes == NativeIsland.Kind.LOCKED ||
                            kindAntes == NativeIsland.Kind.UNLOCK
                        ) {
                            Diag.log(
                                this@IslandService,
                                "capsula: orfa $kindAntes cancelada no " +
                                    "SCREEN_ON desbloqueado (pre-postagem " +
                                    "instantaneo nao vaza pra home)"
                            )
                            NativeIsland.cancel(
                                this@IslandService,
                                "orfa bloqueio no SCREEN_ON desbloqueado"
                            )
                        }
                    }
                    deviceLocked = locked || awaitingLock()
                    handler.removeCallbacksAndMessages(null)
                    if (locked || awaiting) {
                        if (locked) armAwaitingUserPresent("SCREEN_ON bloqueado", observedLocked = true)
                        // v1.4.3: PRIMEIRO desenha/posta, depois
                        // loga e segura os outros hubs. Diag.log é
                        // síncrono (relê/reescreve o arquivo) e o
                        // caminho antigo logava/decidia antes de
                        // postar; holds/supervisor/burst vêm depois
                        // da cápsula já a caminho do SystemUI.
                        unlockGeneration++
                        unlockTransitionActive = true
                        unlockOverlayHold = false
                        // v1.3.10: no keyguard não é transição de
                        // desbloqueio — zera o relógio pra vigia
                        // órfã não isentar flag velha (caminho A).
                        unlockStartedAtMs = 0L
                        showLockReserve(screenOnAtMs)
                        val reserveAtMs = SystemClock.elapsedRealtime()
                        // v1.5.4: FRESH no acender — cancela a
                        // pré-postagem do SCREEN_OFF e cria a
                        // cápsula com a tela acesa no keyguard.
                        NativeIsland.postLocked(
                            this@IslandService, Prefs.widthDp(this@IslandService),
                            force = true, allowFaceConfirmed = awaiting,
                            fresh = true
                        )
                        val postedAtMs = SystemClock.elapsedRealtime()
                        Diag.log(
                            this@IslandService,
                            "SCREEN_ON locked=$locked aguardando=$awaitingUserPresent " +
                                "tempo: reserva=${reserveAtMs - screenOnAtMs}ms " +
                                "postLocked=${postedAtMs - screenOnAtMs}ms " +
                                "prePostada=${kindAntes}/ativa=$ativaAntes " +
                                "instantaneo=${Prefs.instantLockEnabled(this@IslandService)} " +
                                "nativaAtiva=${NativeIsland.isNotificationActive(this@IslandService)}"
                        )
                        if (awaiting) {
                            Diag.log(
                                this@IslandService,
                                "desbloqueio: face-confirm aguardando USER_PRESENT " +
                                    "no SCREEN_ON — cadeado mantido"
                            )
                        }
                        decideCapsuleOwner("SCREEN_ON bloqueado")
                        // Bloqueio manda: ilha de download (property=1)
                        // sai de cena e só volta depois do desbloqueio.
                        holdNativeDownload("tela de bloqueio")
                        holdRecorder("tela de bloqueio")
                        // Código NÃO aparece no bloqueio (privacidade):
                        // espera o desbloqueio dentro dos 30s.
                        holdOtp("tela de bloqueio")
                        holdNotif("tela de bloqueio")
                        authStartedAt = System.currentTimeMillis()
                        startLockWatch("SCREEN_ON bloqueado")
                        lockBurst("SCREEN_ON bloqueado")
                        unlockLog(
                            "AUTH no bloqueio (reserva overlay visível " +
                                "até a nativa desenhar; depois invisível)"
                        )
                    } else if (islandView?.state != IslandView.State.IDLE ||
                        unlockTransitionActive
                    ) {
                        // v1.4.9: modo nativo desbloqueado = overlay
                        // INVISIBLE (log 10:53: overlay escondido
                        // NOT_TOUCHABLE = teto 0.8 cinza no handoff).
                        islandView?.visibility =
                            if (nativeUnlockMode() || isLandscape()) View.INVISIBLE
                            else View.VISIBLE
                        Diag.log(this@IslandService, "SCREEN_ON locked=$locked aguardando=$awaitingUserPresent")
                        // Acendeu já desbloqueada no meio do AUTH (ex.:
                        // desbloqueio sem USER_PRESENT): mesma
                        // coreografia suave, sem corte seco pra IDLE.
                        beginUnlockTransition("SCREEN_ON desbloqueada")
                        if (nativeUnlockMode()) {
                            scheduleNativeUnlock(delayMs = 0L)
                        } else {
                            NativeIsland.cancel(
                                this@IslandService, "tela acendeu desbloqueada"
                            )
                            scheduleUnlockOpen(delayMs = 0L)
                        }
                    } else {
                        islandView?.visibility =
                            if (nativeMode() || isLandscape()) View.INVISIBLE
                            else View.VISIBLE
                        Diag.log(this@IslandService, "SCREEN_ON locked=$locked aguardando=$awaitingUserPresent")
                        if (!nativeMode()) {
                            NativeIsland.cancel(
                                this@IslandService, "tela acendeu desbloqueada (modo overlay)"
                            )
                        }
                        maybePostOtp("tela acendeu desbloqueada")
                        maybePostNotif("tela acendeu desbloqueada")
                        maybePostNativeDownload("tela acendeu desbloqueada")
                        maybePostRecorder("tela acendeu desbloqueada")
                        // v0.9.0: idle nativa volta (se nada maior
                        // estiver na tela); no modo overlay, cancela.
                        refreshEffectiveYielded(animate = false)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    // v1.3.4: rosto confirmou mas keyguard ainda
                    // fechado (USER_PRESENT parcial) NÃO derruba
                    // a cápsula — ela fica firme até desbloquear
                    // de verdade e entrar o cadeado abrindo.
                    if (isDeviceLocked()) {
                        armAwaitingUserPresent("USER_PRESENT parcial", observedLocked = true)
                        deviceLocked = true
                        Diag.log(
                            this@IslandService,
                            "desbloqueio: USER_PRESENT com keyguard " +
                                "ainda fechado — cápsula do bloqueio " +
                                "mantida/re-assertada"
                        )
                        NativeIsland.postLocked(
                            this@IslandService,
                            Prefs.widthDp(this@IslandService),
                            force = true
                        )
                        startLockWatch("USER_PRESENT parcial")
                        lockBurst("face confirm parcial")
                        islandView?.goTo(
                            IslandView.State.AUTH, animate = false
                        )
                        return
                    }
                    uiHandler.removeCallbacks(lockReserveCheckRunnable)
                    lockReserveGen = -1
                    clearAwaitingUserPresent("USER_PRESENT real")
                    deviceLocked = false
                    // v1.4.9: desbloqueio nativo não tem overlay no
                    // meio — reserva recolhe já (cinza/duplicado);
                    // fallback overlay mostra em scheduleUnlockOpen.
                    if (nativeUnlockMode()) {
                        islandView?.visibility = View.INVISIBLE
                    } else if (!isLandscape()) {
                        islandView?.visibility = View.VISIBLE
                    }
                    unlockGeneration++
                    stopLockWatch("desbloqueou de verdade")
                    Diag.log(this@IslandService, "USER_PRESENT (desbloqueou)")
                    beginUnlockTransition("USER_PRESENT")
                    // Se o reconhecimento facial foi rápido demais, segura o
                    // estado auth um mínimo para a animação ser vista.
                    val elapsed = System.currentTimeMillis() - authStartedAt
                    val delay = (IslandView.minAuthDisplayMs() - elapsed).coerceAtLeast(0L)
                    unlockLog("tempo: USER_PRESENT delayAuth=${delay}ms (elapsedAuth=${elapsed}ms)")
                    handler.removeCallbacksAndMessages(null)
                    if (nativeUnlockMode()) {
                        // v1.2.7: NÃO cancela a cápsula — reposta a
                        // MESMA notificação como cadeado aberto +
                        // check e o SystemUI faz o morph pra idle.
                        // Sem overlay no meio, sem troca de
                        // desenhista (era o picote).
                        scheduleNativeUnlock(delayMs = delay)
                    } else {
                        // Cancela a nativa ANTES da animação: nunca ilha nativa
                        // + overlay visíveis juntos no desbloqueado. O overlay
                        // já está em AUTH no tamanho da cápsula (v1.0.1), então
                        // a troca é sem salto de largura.
                        NativeIsland.cancel(this@IslandService, "desbloqueou")
                        scheduleUnlockOpen(delayMs = delay)
                    }
                }
                Intent.ACTION_SCREEN_OFF -> {
                    uiHandler.removeCallbacks(lockReserveCheckRunnable)
                    lockReserveGen = -1
                    unlockGeneration++
                    // v1.4.2: próximo acender é ciclo de bloqueio
                    // até USER_PRESENT provar a entrada (cobre
                    // rosto confirmando antes do receiver ler).
                    armAwaitingUserPresent("SCREEN_OFF")
                    deviceLocked = true
                    Diag.log(this@IslandService, "SCREEN_OFF (reset pra pílula, dono=${capsuleOwner}; supervisor reposta LOCK no SCREEN_ON)")
                    holdNativeDownload("tela apagou")
                    holdRecorder("tela apagou")
                    holdOtp("tela apagou")
                    holdNotif("tela apagou")
                    // v0.3: NÃO cancela a ilha nativa ao apagar. Na v0.2 ela
                    // demorava ~1s pra surgir ao acender, porque era postada
                    // do zero no SCREEN_ON. Mantida postada (invisível na
                    // shade com isShowNotification=false, timeout de 24h
                    // anti-órfã), a cápsula já está lá quando a tela acende
                    // bloqueada; o SCREEN_ON só re-asserta no mesmo ID
                    // (update no lugar, sem cancel->post que o HyperOS pode
                    // engolir). Quem cancela é o desbloqueio/serviço parar.
                    // E já deixa postada ao apagar (pré-postagem): se o
                    // HyperOS aceitar a cápsula pré-postada, o próximo
                    // acender bloqueado é instantâneo; se não aceitar, o
                    // re-assert do SCREEN_ON cobre do mesmo jeito da v0.2.
                    // v1.3.8: nada visível com tela desligada/AOD
                    // (print dele 22:55: pílula aparecia no AOD).
                    // Sem pré-postagem: cancela a cápsula e some
                    // com o overlay; SCREEN_ON reposta o cadeado
                    // com burst. Trade-off: pode demorar um
                    // instante a mais ao acender.
                    // v1.4.5: pré-postar só se o aparelho já está
                    // bloqueado ao apagar (botão power). Apagou
                    // desbloqueado (timeout), pré-postar vazava o
                    // cadeado pra home/AOD; nesse caso cancela e o
                    // SCREEN_ON bloqueado posta do zero.
                    // v1.5.4 (ele 12:23: "só acontece quando eu
                    // desligo a tela, aí o bloqueio não aparece e
                    // quando desbloqueia fica cinza"): pré-postar
                    // cadeado apagando DESBLOQUEADO (v1.4.10)
                    // criava a notificação fora do keyguard e o
                    // update ao acender nunca virava cápsula do
                    // bloqueio; a idle herdava a mesma
                    // notificação e saía cinza. Agora: só mantém
                    // pré-postagem se JÁ estava bloqueado ao
                    // apagar; apagou desbloqueado, cancela e o
                    // SCREEN_ON posta FRESH no keyguard.
                    if (Prefs.instantLockEnabled(this@IslandService) &&
                        nativeMode() && isDeviceLocked()
                    ) {
                        // v1.4.4: reserva overlay da v1.4.3 não
                        // resolveu (HyperOS esconde overlay no
                        // keyguard, v0.1). Alternativa real:
                        // pré-postar/manter a cápsula LOCKED
                        // property=0 no SCREEN_OFF — ao acender é
                        // update na mesma notificação, sem criação
                        // nova pelo SystemUI. Trade-off honesto:
                        // pode aparecer no AOD; chave em Opções
                        // desliga e volta o AOD limpo da v1.3.8.
                        // v1.4.10: pre-posta mesmo apagando
                        // desbloqueado assistindo (TikTok 11:06):
                        // isDeviceLocked ainda false no power-off
                        // cancelava a capsula e o acender criava
                        // do zero (sumia/cinza). Orfa desbloqueada
                        // o SCREEN_ON/supervisor cancela.
                        NativeIsland.postLocked(
                            this@IslandService,
                            Prefs.widthDp(this@IslandService),
                            force = true
                        )
                        Diag.log(
                            this@IslandService,
                            "desbloqueio: SCREEN_OFF pre-postou cadeado fundo=#000000 prioridade=2 " +
                                "(instantaneo ligado; pode aparecer no AOD, " +
                                "desligar em Opcoes volta AOD limpo)"
                        )
                    } else {
                        Diag.log(
                            this@IslandService,
                            "desbloqueio: SCREEN_OFF cancela cápsula e " +
                                "esconde overlay (nada no AOD)"
                        )
                        NativeIsland.cancel(
                            this@IslandService, "tela apagou (AOD limpo)"
                        )
                    }
                    islandView?.setYielded(true, animate = false)
                    islandView?.visibility = View.GONE
                    stopLockWatch("tela apagou")
                    handler.removeCallbacksAndMessages(null)
                    authStartedAt = 0L
                    unlockTransitionActive = false
                    unlockOverlayHold = false
                    islandView?.goTo(IslandView.State.IDLE, animate = false)
                    refreshEffectiveYielded(animate = false)
                    enforceOverlayNotGrey("SCREEN_OFF")
                }
            }
        }
    }

    /** Log da transição com timestamp relativo (v1.0.1, calibrar). */
    private fun unlockLog(stage: String) {
        val at = if (unlockStartedAtMs > 0L) {
            SystemClock.elapsedRealtime() - unlockStartedAtMs
        } else {
            0L
        }
        Diag.log(this, "desbloqueio: +${at}ms $stage")
    }

    private fun beginUnlockTransition(source: String) {
        clearAwaitingUserPresent("transicao de desbloqueio ($source)")
        unlockTransitionActive = true
        uiHandler.removeCallbacks(unlockHardTimeoutRunnable)
        uiHandler.postDelayed(unlockHardTimeoutRunnable, 3_000L)
        unlockOverlayHold = false
        unlockStartedAtMs = SystemClock.elapsedRealtime()
        unlockLog(
            "transição começou ($source, modo=" +
                (if (nativeUnlockMode()) "nativo-desbloqueio" else if (nativeMode()) "nativo" else "overlay") +
                ", AUTH=${Prefs.widthDp(this) + 22}dp, " +
                "gravador=${ScreenRecordHub.current != null}, " +
                "download=${DownloadHub.current != null}, " +
                "otp=${OtpHub.current != null}, " +
                "notif=${NotifHub.current != null}, " +
                "música=${NativeYield.isActive})"
        )
    }

    private fun nativeUnlockMode(): Boolean =
        nativeMode() && Prefs.nativeUnlockEnabled(this)

    /**
     * Animação de desbloqueio NATIVA (v1.2.7): reposta a mesma
     * notificação em frames — arco entreaberto (140ms) ->
     * cadeado aberto + check (segura UNLOCK_OPEN_HOLD_MS) ->
     * sucessor (OTP/download/gravador/idle) repostado, tudo
     * morph do SystemUI, overlay nunca entra. Se qualquer
     * postagem falhar, cai pro overlay AUTH/OPEN (fallback).
     */
    private fun scheduleNativeUnlock(delayMs: Long) {
        val gen = unlockGeneration
        handler.postDelayed({
            if (deviceLocked || gen != unlockGeneration) return@postDelayed
            val width = Prefs.widthDp(this)
            if (!NativeIsland.postUnlockFrame(this, width, stage = 1)) {
                unlockLog("nativo falhou no frame 1, fallback overlay")
                NativeIsland.cancel(this, "fallback overlay do desbloqueio")
                islandView?.goTo(IslandView.State.AUTH)
                scheduleUnlockOpen(delayMs = 0L)
                return@postDelayed
            }
            unlockLog("frame nativo 1 (arco entreaberto + rostinho)")
            handler.postDelayed({
                if (deviceLocked || gen != unlockGeneration) return@postDelayed
                if (!NativeIsland.postUnlockFrame(this, width, stage = 2)) {
                    unlockLog("nativo falhou no frame 2, fallback overlay")
                    NativeIsland.cancel(this, "fallback overlay do desbloqueio")
                    islandView?.goTo(IslandView.State.AUTH)
                    scheduleUnlockOpen(delayMs = 0L)
                    return@postDelayed
                }
                unlockLog("frame nativo 2 (cadeado aberto + check)")
                handler.postDelayed({
                    if (deviceLocked || gen != unlockGeneration) return@postDelayed
                    handoffAfterNativeUnlock()
                }, UNLOCK_OPEN_HOLD_MS)
            }, NATIVE_UNLOCK_FRAME_MS)
        }, delayMs)
    }

    /**
     * Fim do desbloqueio nativo: sucessor reposta por cima do
     * check na mesma coreografia de prioridade (música manda e
     * cancela a cápsula; OTP/download/gravador reassumem; senão
     * idle nativa na mesma notificação). Sem settle de overlay
     * — não há overlay pra esconder nem pílula fantasma.
     */
    private fun handoffAfterNativeUnlock() {
        unlockTransitionActive = false
        unlockOverlayHold = false
        overlayUnlockFallback = false
        // v1.4.6 (ele 2026-12-22 09:16: animação de desbloqueio
        // faz e a pílula desaparece na home): a reserva overlay
        // do SCREEN_ON deixava o IslandView em AUTH, e
        // refreshNativeIdle barra a idle com "animação de
        // desbloqueio" quando o overlay não está em IDLE — a
        // idle nunca postava no handoff, o frame UNLOCK saía de
        // cena e só o supervisor (<=1s depois, órfã) trazia a
        // pílula de volta. Overlay volta pra IDLE ANTES de
        // postar o sucessor; no modo nativo ele segue yielded/
        // invisível, quem desenha é a cápsula nativa.
        islandView?.goTo(IslandView.State.IDLE, animate = false)
        if (NativeYield.isActive) {
            NativeIsland.cancel(this, "música mandando após desbloqueio nativo")
            unlockLog("handoff nativo: música mandando, cápsula sai")
            refreshEffectiveYielded(animate = false)
            return
        }
        // Sucessor com cápsula própria (OTP/download/gravador):
        // a nossa sai ANTES de ele postar — nunca duas cápsulas
        // juntas. Sem sucessor, a idle reposta na mesma
        // notificação e o SystemUI morpha check -> pílula.
        if (OtpHub.current != null || NotifHub.current != null ||
            DownloadHub.current != null ||
            ScreenRecordHub.current != null
        ) {
            NativeIsland.cancel(this, "sucessor assumiu após desbloqueio nativo")
        }
        // Sucessor direto pela prioridade única, sem frame idle:
        // só o dono posta; os outros esperam a vez deles.
        when (decideCapsuleOwner("handoff nativo")) {
            CapsuleOwner.OTP -> maybePostOtp("desbloqueou (handoff nativo)")
            CapsuleOwner.DOWNLOAD -> maybePostNativeDownload("desbloqueou (handoff nativo)")
            CapsuleOwner.RECORDER -> maybePostRecorder("desbloqueou (handoff nativo)")
            CapsuleOwner.NOTIF -> maybePostNotif("desbloqueou (handoff nativo)")
            CapsuleOwner.MUSE -> {
                musePosted = false
                uiHandler.removeCallbacks(museTickRunnable)
                uiHandler.post(museTickRunnable)
            }
            else -> refreshNativeIdle("desbloqueou (handoff nativo)", force = true)
        }
        refreshEffectiveYielded(animate = false)
        unlockLog(
            "handoff nativo concluído " +
                "(otp=$otpPosted, notif=$notifPosted, download=$nativeDownloadPosted, " +
                "gravador=$recorderPosted, idle=${NativeIsland.postedKind})"
        )
        schedulePostUnlockIdleVerify("handoff nativo")
    }

    /**
     * OPEN (cadeado abre + check) depois do AUTH mínimo, segura
     * [UNLOCK_OPEN_HOLD_MS], encolhe VISÍVEL pra largura idle e
     * entrega pro sucessor sem buraco (v1.0.1).
     */
    private fun scheduleUnlockOpen(delayMs: Long) {
        overlayUnlockFallback = true
        // Fallback overlay: opaco e tocável ANTES de visível.
        islandView?.setYielded(false, animate = false)
        setNotTouchable(false)
        if (!isLandscape()) islandView?.visibility = View.VISIBLE
        handler.postDelayed({
            if (deviceLocked) return@postDelayed
            islandView?.goTo(IslandView.State.OPEN)
            unlockLog("OPEN (cadeado abrindo, rostinho virando check)")
            handler.postDelayed({
                if (deviceLocked) return@postDelayed
                // v1.0.4: NÃO passa por IDLE antes do handoff. No
                // vídeo dele (v1.0.3, 20:51) a fase IDLE do overlay
                // era uma pílula preta VAZIA por ~0,6s (encolher
                // 540ms + settle 220ms) antes de o gravador voltar
                // — a "pílula sem ser ativa do nada". Agora o
                // sucessor posta com o check ainda visível e o
                // overlay some por baixo da cápsula nova.
                unlockLog("handoff direto do OPEN (check visível, sem pílula vazia)")
                handoffAfterUnlock()
            }, UNLOCK_OPEN_HOLD_MS)
        }, delayMs)
    }

    /**
     * Fim da animação: posta o sucessor (download/gravador/idle
     * nativa, nessa prioridade) com o overlay idle ainda desenhado
     * por baixo e só esconde o overlay depois do settle — o
     * SystemUI desenha a cápsula nova por cima do preto do overlay,
     * sem frame vazio e sem pílula dupla. Música mandando: overlay
     * sai com fade (a ilha da música já está na tela). Folga de
     * download/gravador em andamento: overlay fica como pílula até
     * o sucessor de verdade postar (recheck), sem idle piscar no
     * meio. Modo overlay: o overlay É a idle, nada a esconder.
     */
    private fun handoffAfterUnlock() {
        overlayUnlockFallback = false
        unlockTransitionActive = false
        schedulePostUnlockIdleVerify("handoff overlay")
        if (NativeYield.isActive) {
            unlockOverlayHold = false
            unlockLog("handoff: música mandando, overlay sai com fade")
            // Yielding só esconde em IDLE: sai do OPEN e o fade
            // acontece com a ilha da música já na tela.
            islandView?.goTo(IslandView.State.IDLE)
            refreshEffectiveYielded(animate = true)
            return
        }
        if (!nativeMode() && OtpHub.current == null &&
            NotifHub.current == null &&
            DownloadHub.current == null &&
            ScreenRecordHub.current == null
        ) {
            // Modo overlay sem sucessor nativo: o overlay É a
            // idle permanente — morph direto pra pílula, como
            // antes (a pílula vazia aqui é a idle de verdade).
            unlockOverlayHold = false
            unlockLog("handoff: modo overlay sem sucessor, overlay vira a idle")
            islandView?.goTo(IslandView.State.IDLE)
            refreshEffectiveYielded(animate = false)
            return
        }
        unlockOverlayHold = true
        unlockHandoffRechecks = 0
        maybePostOtp("desbloqueou (handoff)")
        maybePostNativeDownload("desbloqueou (handoff)")
        maybePostRecorder("desbloqueou (handoff)")
        maybePostNotif("desbloqueou (handoff)")
        refreshEffectiveYielded(animate = false)
        unlockLog(
            "handoff: sucessor postado " +
                "(otp=$otpPosted, notif=$notifPosted, download=$nativeDownloadPosted, gravador=$recorderPosted, " +
                "idle=${NativeIsland.postedKind}, " +
                "folgaDownload=$downloadPillHold, folgaGravador=$recorderPillHold); " +
                "overlay segurado por baixo"
        )
        if (otpPosted || notifPosted || nativeDownloadPosted || recorderPosted ||
            NativeIsland.postedKind == NativeIsland.Kind.IDLE
        ) {
            scheduleUnlockHandoffSettle()
        } else {
            scheduleUnlockHandoffRecheck()
        }
    }

    private fun scheduleUnlockHandoffSettle() {
        handler.postDelayed({
            if (deviceLocked || !unlockOverlayHold) return@postDelayed
            unlockOverlayHold = false
            unlockLog("handoff concluído, overlay some (sucessor na tela)")
            // Sai do OPEN direto pra escondido: nenhum frame de
            // pílula IDLE vazia entre o check e o sucessor.
            islandView?.goTo(IslandView.State.IDLE, animate = false)
            refreshEffectiveYielded(animate = false)
        }, UNLOCK_HANDOFF_SETTLE_MS)
    }

    private fun scheduleUnlockHandoffRecheck() {
        handler.postDelayed({
            if (deviceLocked || !unlockOverlayHold) return@postDelayed
            if (++unlockHandoffRechecks > 40) {
                unlockOverlayHold = false
                unlockLog("handoff: recheck estourou o teto, overlay liberado")
                islandView?.goTo(IslandView.State.IDLE, animate = false)
                refreshEffectiveYielded(animate = false)
                return@postDelayed
            }
            val successorPosted = otpPosted || notifPosted || nativeDownloadPosted || recorderPosted ||
                NativeIsland.postedKind == NativeIsland.Kind.IDLE
            when {
                NativeYield.isActive -> {
                    unlockOverlayHold = false
                    unlockLog("handoff: música entrou, overlay sai com fade")
                    islandView?.goTo(IslandView.State.IDLE)
                    refreshEffectiveYielded(animate = true)
                }
                successorPosted -> scheduleUnlockHandoffSettle()
                otpPillHold || notifPillHold || downloadPillHold || recorderPillHold ||
                    downloadCheckActive -> {
                    // Folga/check em andamento: overlay segue como
                    // pílula; quando o sucessor postar, o recheck
                    // conclui. Sem idle piscando no meio.
                    scheduleUnlockHandoffRecheck()
                }
                else -> {
                    // Nada postou ainda (ex.: idle segurada por
                    // paisagem): tenta de novo pelo hub e recheca,
                    // com teto pra não segurar o overlay pra sempre.
                    if (unlockHandoffRechecks > 20) {
                        unlockOverlayHold = false
                        unlockLog(
                            "handoff: sucessor não postou em ~5s, " +
                                "overlay liberado pro hub normal"
                        )
                        islandView?.goTo(IslandView.State.IDLE, animate = false)
                        refreshEffectiveYielded(animate = false)
                    } else {
                        refreshEffectiveYielded(animate = false)
                        scheduleUnlockHandoffRecheck()
                    }
                }
            }
        }, UNLOCK_HANDOFF_RECHECK_MS)
    }

    private fun isDeviceLocked(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        // v1.4.5: isDeviceLocked cai no face confirm ainda na
        // tela de bloqueio (log 08:38); isKeyguardLocked diz se
        // o keyguard ainda está na tela aguardando deslizar.
        // Bloqueio pra ilha = qualquer um dos dois; na home os
        // dois são false e o cadeado nunca posta/vaza.
        return km.isDeviceLocked || km.isKeyguardLocked
    }

    /**
     * Limpar os recentes NÃO pode matar a ilha (v1.1.3). Até a
     * v1.1.2 não havia onTaskRemoved: no HyperOS, remover o app
     * dos recentes pode matar o processo/serviço, o onDestroy
     * cancelava a idle e nada repostava até abrir o app — o
     * sintoma relatado. Aqui só loga, mantém o serviço e arma uma
     * checagem curta caso a ROM mate o processo mesmo assim.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Diag.log(
            this,
            "vida: onTaskRemoved (app removido dos recentes); " +
                "serviço NÃO para, watchdog curto armado por garantia"
        )
        IslandWatchdog.scheduleSoon(this, "onTaskRemoved")
        super.onTaskRemoved(rootIntent)
    }

    /**
     * Conferência do watchdog (v1.1.3): serviço vivo mas cápsula
     * sumida (SystemUI derrubou, timeout de 24h, overlay
     * desanexado) volta sem o usuário abrir o app. Força a
     * repostagem da idle ignorando o dedupe do NativeIsland e
     * limpa holds órfãos de download/gravador/OTP.
     */
    private fun watchdogCheck() {
        Diag.log(
            this,
            "vida: watchdog conferindo (idle=${NativeIsland.postedKind}, " +
                "overlay anexado=${islandView?.isAttachedToWindow}, " +
                "yielding=${NativeYield.isActive}, " +
                "download=${DownloadHub.current?.pkg}, " +
                "gravador=${ScreenRecordHub.current?.pkg}, " +
                "otp=${OtpHub.current?.pkg}, " +
                "notif=${NotifHub.current?.pkg})"
        )
        IslandWatchdog.schedule(this, "watchdog conferiu")
        ensureOverlayAttached()
        // Holds são folgas de 700ms; se sobrou algum sem a ilha
        // correspondente, é órfão segurando a pílula — limpa.
        if (downloadPillHold && !nativeDownloadPosted &&
            !downloadCheckActive && DownloadHub.current == null
        ) {
            downloadPillHold = false
            Diag.log(this, "vida: watchdog limpou hold órfão de download")
        }
        if (recorderPillHold && !recorderPosted &&
            ScreenRecordHub.current == null
        ) {
            recorderPillHold = false
            Diag.log(this, "vida: watchdog limpou hold órfão do gravador")
        }
        if (otpPillHold && !otpPosted && OtpHub.current == null) {
            otpPillHold = false
            Diag.log(this, "vida: watchdog limpou hold órfão do código")
        }
        if (notifPillHold && !notifPosted && NotifHub.current == null) {
            notifPillHold = false
            Diag.log(this, "vida: watchdog limpou hold órfão da notificação")
        }
        deviceLocked = isDeviceLocked() || awaitingLock()
        refreshEffectiveYielded(animate = false)
        refreshNativeIdle("watchdog conferiu/repostou", force = true)
        // v1.4.1: bloqueado quem reposta é o supervisor (dono
        // LOCK); watchdog só acorda ele já, sem esperar 1s.
        if (serviceReady) startLockWatch("watchdog conferiu")
        Diag.log(this, "vida: watchdog terminou (idle=${NativeIsland.postedKind})")
    }

    /** Reanexa o overlay se a janela tiver sido removida por erro/ROM. */
    private fun ensureOverlayAttached() {
        val view = islandView ?: return
        if (view.isAttachedToWindow) return
        try {
            try { windowManager?.removeView(view) } catch (_: Exception) {}
            windowManager?.addView(view, params)
            Diag.log(this, "vida: overlay estava desanexado e foi reanexado pelo watchdog")
        } catch (e: Exception) {
            Diag.log(
                this,
                "vida: ERRO reanexando overlay: ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Diag.log(this, "vida: serviço criado (v1.1.3, idle nativa=" + Prefs.nativeIslandEnabled(this) + ")")
        // v1.2.9 anti-fantasma: instância nova pode ser pós-
        // atualização/morte de processo, com cápsula velha órfã
        // no SystemUI (cinza vazia). Limpa tudo; os hubs
        // repostam download/gravador/OTP/notificação e o hub
        // de prioridade reposta a idle limpa nesta subida.
        NativeIsland.cancelStaleIslandNotifications(
            this, "serviço (re)criado, repostando limpo"
        )
        startForegroundWithNotification()

        if (!Settings.canDrawOverlays(this)) {
            Diag.log(this, "ERRO: sem permissão de sobrepor (SYSTEM_ALERT_WINDOW), parando")
            stopSelf()
            return
        }

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val view = IslandView(this)
        view.onWindowSizeNeeded = { w, h -> applyWindowSize(w, h) }
        view.onYieldTargetChanged = { target, animate ->
            applyTouchableForYield(target, animate)
        }
        view.nativeIdleMode = nativeMode()
        view.pillWidthDp = Prefs.widthDp(this)
        islandView = view
        params = buildParams()

        try {
            windowManager?.addView(view, params)
            Diag.log(
                this,
                "overlay adicionado widthDp=${Prefs.widthDp(this)} yDp=${Prefs.yDp(this)} locked=${isDeviceLocked()}"
            )
            if (Build.VERSION.SDK_INT >= 31) {
                val maxOpacity = (getSystemService(Context.INPUT_SERVICE)
                    as? InputManager)?.maximumObscuringOpacityForTouch
                Diag.log(
                    this,
                    "overlay TOCÁVEL (v0.5.2, sem teto de opacidade); " +
                        "maximumObscuringOpacityForTouch=$maxOpacity"
                )
            }
        } catch (e: Exception) {
            Diag.log(this, "ERRO addView: ${e.javaClass.simpleName}: ${e.message}")
            stopSelf()
            return
        }

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
        receiverRegistered = true
        isRunning = true
        // v1.1.1/v1.1.3: serviço rodando de verdade (overlay entrou)
        // = ilha ligada; persiste pra boot/watchdog. Antes do
        // addView não grava: sem permissão de sobrepor, o watchdog
        // entraria em loop ressuscitando um serviço que para na hora.
        Prefs.setIslandEnabled(this, true)
        IslandWatchdog.schedule(this, "serviço subiu")
        Diag.log(this, "vida: serviço vivo, overlay anexado, watchdog armado")
        applyOrientationVisibility()
        // Yielding regras A/B (regra C removida na v0.4.3): áudio
        // sozinho NUNCA esconde, com listener conectado, desconectado
        // ou sem acesso; o log nomeia a regra aplicada.
        NativeYield.init(this)
        NativeYield.setListenerAccessEnabled(
            Settings.Secure.getString(
                contentResolver, "enabled_notification_listeners"
            )?.contains(packageName) == true
        )
        NativeYield.onChanged = { active, source ->
            uiHandler.post {
                // v1.4.4 (print dele 08:58): ilha da música
                // entrando encolhia nossa pílula pra bolinha no
                // canto antes do cancel. Cancela PRIMEIRO, no
                // centro, sem encolher/mover; logs/holds depois.
                if (active) NativeIsland.cancelIdle(this, "musica mandando (cancel imediato centro)")
                Diag.log(
                    this,
                    if (active) "yielding: pílula escondida — fonte: $source"
                    else "yielding: pílula voltou — $source"
                )
                if (nativeMode()) {
                    Diag.log(
                        this,
                        "nativa-idle: música " +
                            (if (active) "entrou, idle cede" else "saiu, idle pode voltar") +
                            " [${NativeYield.signalsLabel()}]"
                    )
                }
                if (active) {
                    // Música nativa manda: segura download e gravador.
                    holdNativeDownload("música/HyperIsland do HyperOS entrou")
                    holdRecorder("música/HyperIsland do HyperOS entrou")
                    holdOtp("música/HyperIsland do HyperOS entrou")
                    holdNotif("música/HyperIsland do HyperOS entrou")
                    // v1.3.8: yielding total — Muse e idle saem já,
                    // sem esperar o tick de 1s (duplicava com a
                    // cápsula de música/gravador do sistema).
                    if (musePosted && !capsuleLockedOrTransition()) {
                        MuseIsland.cancel(this, "música mandando")
                        musePosted = false
                    }
                    NativeIsland.cancelIdle(this, "música mandando")
                } else {
                    maybePostOtp("música saiu")
                    maybePostNotif("música saiu")
                    maybePostNativeDownload("música saiu")
                    maybePostRecorder("música saiu")
                }
                if (!active) refreshNativeIdle("musica saiu (volta direta centro)", force = true)
                refreshEffectiveYielded()
            }
        }
        musicYield = MusicYieldDetector(this).also { it.start() }
        // v0.4.4: música pela sessão de mídia (MediaSessionManager),
        // sem depender do listener conectado — no HyperOS dele o
        // listener não conectava mesmo com acesso ativado e a música
        // ficava sobreposta (log 18:31, v0.4.3). Listener segue pra
        // ilha focus de outro app e download.
        sessionYield = MediaSessionYieldDetector(this).also { it.start() }
        // v0.6.0: espelho dos indicadores de privacidade na pílula
        // (pontinho laranja mic / verde câmera). O do canto é do
        // SystemUI e continua — app comum não remove.
        privacyDetector = PrivacyIndicatorDetector(this) { mic, camera ->
            uiHandler.post {
                privacyRealMic = mic
                privacyRealCamera = camera
                applyPrivacyToView()
            }
        }.also { it.start() }
        deviceLocked = isDeviceLocked()
        if (deviceLocked) armAwaitingUserPresent("servico subiu bloqueado", observedLocked = true)
        refreshEffectiveYielded()
        // Acesso ativado mas listener não conectado (log dele na v0.4.2:
        // atualizações seguidas no HyperOS): rebind periódico com
        // backoff até conectar, não só uma vez na subida (v0.4.3).
        IslandListenerService.startRebindWatch(this)

        // Progresso de download NATIVO primeiro: quem desenha é o
        // SystemUI (DownloadIsland), igual à ilha original; nossa pílula
        // some enquanto a ilha de download estiver postada. Overlay só
        // como fallback atrás de DownloadIsland.USE_NATIVE. Música manda
        // sobre o download; bloqueio manda sobre tudo (cadeado).
        DownloadHub.onChanged = { info ->
            uiHandler.post {
                if (info == null) {
                    // update(null) chega ANTES do complete() (teste e
                    // listener real): NÃO libera a pílula aqui. Se o
                    // check já está ativo, ele manda até o fim + folga;
                    // se não, segura a pílula pela folga — o complete()
                    // logo em seguida assume sem a pílula piscar no meio,
                    // e se nenhum complete vier (download cancelado), a
                    // folga cobre o fechamento da cápsula no SystemUI.
                    if (DownloadIsland.USE_NATIVE && downloadCheckActive) {
                        Diag.log(
                            this,
                            "download: saiu do hub durante o check; " +
                                "pílula segue escondida até o fim do check + folga"
                        )
                        refreshEffectiveYielded()
                    } else if (DownloadIsland.USE_NATIVE) {
                        finishNativeDownload("download acabou/saiu")
                    } else {
                        islandView?.setDownload(null)
                        refreshEffectiveYielded()
                    }
                } else if (DownloadIsland.USE_NATIVE) {
                    // Download novo/atualizado assume a ilha: cancela
                    // folga e check anterior, sem pílula no meio.
                    cancelDownloadPillHold()
                    interruptDownloadCheck("novo download assumiu a ilha")
                    islandView?.setDownload(null)
                    maybePostNativeDownload("download atualizou")
                } else {
                    Diag.log(
                        this,
                        "download (overlay fallback): ${info.pkg} " +
                            "\"${info.title.take(40)}\" " +
                            if (info.percent >= 0) "${info.percent}%" else "(indeterminado)"
                    )
                    islandView?.setDownload(info)
                }
                refreshEffectiveYielded()
            }
        }
        DownloadHub.onComplete = { info ->
            uiHandler.post {
                when {
                    otpPosted || OtpHub.current != null ->
                        Diag.log(this, "download: terminou durante OTP, check pulado")
                    notifPosted ->
                        Diag.log(this, "download: terminou durante notificação, check pulado")
                    NativeYield.isActive ->
                        Diag.log(this, "download: terminou durante música, check pulado")
                    deviceLocked || unlockTransitionActive ||
                        islandView?.state != IslandView.State.IDLE ->
                        Diag.log(this, "download: terminou bloqueado/desbloqueando, check pulado")
                    DownloadIsland.USE_NATIVE -> {
                        // DONE é estado do download: marca o check ativo
                        // ANTES de postar e cancela qualquer folga/liberação
                        // pendente — a pílula não volta no 100%, só depois
                        // do check (2s) + cancelamento + folga de 700ms.
                        holdRecorder("check do download assumiu a ilha")
                        cancelDownloadPillHold()
                        downloadCheckActive = true
                        uiHandler.removeCallbacks(downloadCheckEndRunnable)
                        Diag.log(
                            this,
                            "download: terminou, check nativo por 2s " +
                                "(pílula escondida durante todo o check)"
                        )
                        refreshEffectiveYielded(animate = false)
                        DownloadIsland.post(this, info, finished = true)
                        nativeDownloadPosted = DownloadIsland.isPosted
                        lastDownloadPosted = info
                        refreshEffectiveYielded(animate = false)
                        uiHandler.postDelayed(
                            downloadCheckEndRunnable, DOWNLOAD_CHECK_MS
                        )
                    }
                    else -> {
                        Diag.log(this, "download: terminou, check verde por 2s (overlay)")
                        islandView?.showDownloadComplete()
                        uiHandler.postDelayed(
                            { islandView?.clearDownloadComplete() }, 2_000
                        )
                    }
                }
            }
        }
        if (!DownloadIsland.USE_NATIVE) view.setDownload(DownloadHub.current)
        else maybePostNativeDownload("serviço iniciou")

        // Gravador de tela na ilha (v0.6.0): fundo contínuo abaixo de
        // música/download. Sem listener conectado não há detecção
        // (MediaProjection alheio não é observável) — status/log dizem.
        NativeYield.setRecorderActive(ScreenRecordHub.current != null)
        ScreenRecordHub.onChanged = { info ->
            // v1.3.8: gravador alimenta o yielding (música +
            // gravador = cede já, uma ilha só).
            NativeYield.setRecorderActive(info != null)
            uiHandler.post {
                if (info == null) {
                    finishRecorder("gravação parou")
                } else {
                    Diag.log(
                        this,
                        "gravador: ${if (info.paused) "pausado" else "gravando"} " +
                            "em ${info.pkg} aos " +
                            ScreenRecordIsland.formatElapsed(info.elapsedMs()) +
                            if (info.simulated) " (simulação)" else ""
                    )
                    maybePostRecorder("gravador atualizou")
                }
                refreshEffectiveYielded()
            }
        }
        maybePostRecorder("serviço iniciou")

        // Código de verificação na ilha (v1.1.0): listener publica,
        // aqui posta com timeout de 30s a partir do recebimento.
        OtpHub.onChanged = { info ->
            uiHandler.post {
                if (info == null) {
                    finishOtp("código saiu")
                } else {
                    Diag.log(
                        this,
                        "otp: código ${info.maskedCode()} de ${info.pkg}" +
                            if (info.simulated) " (simulação)" else ""
                    )
                    scheduleOtpExpiry(info)
                    maybePostOtp("código chegou")
                }
                refreshEffectiveYielded()
            }
        }
        OtpHub.current?.let { scheduleOtpExpiry(it) }
        maybePostOtp("serviço iniciou")

        // Notificação na ilha (v1.2.9): listener publica, aqui
        // posta com timeout de 4s a partir do recebimento.
        NotifHub.onChanged = { info ->
            uiHandler.post {
                if (info == null) {
                    finishNotif("notificação saiu")
                } else {
                    Diag.log(
                        this,
                        "notif-ilha: ${info.pkg} " +
                            "remetente=\"${info.sender.take(30)}\"" +
                            if (info.simulated) " (simulação)" else ""
                    )
                    scheduleNotifExpiry(info)
                    maybePostNotif("notificação chegou")
                }
                refreshEffectiveYielded()
            }
        }
        NotifHub.current?.let { scheduleNotifExpiry(it) }
        maybePostNotif("serviço iniciou")

        // Muse trabalhando (v1.3.4): tick de 1s pulsa os
        // pontinhos e reavalia prioridade; hub liga/desliga.
        MuseHub.onChanged = { info ->
            uiHandler.post {
                uiHandler.removeCallbacks(museTickRunnable)
                if (info != null) {
                    Diag.log(this, "muse-ilha: trabalhando, cápsula entra")
                    museFrame = 0
                    uiHandler.post(museTickRunnable)
                } else {
                    Diag.log(this, "muse-ilha: terminou, cápsula sai")
                    if (musePosted) {
                        MuseIsland.cancel(this, "Muse terminou")
                        musePosted = false
                    }
                    refreshEffectiveYielded(animate = false)
                    refreshNativeIdle("Muse terminou", force = true)
                }
            }
        }
        if (MuseHub.current != null) {
            uiHandler.post(museTickRunnable)
        }

        serviceReady = true
        uiHandler.removeCallbacks(supervisorRunnable)
        uiHandler.postDelayed(supervisorRunnable, 1_000L)
        // Se o serviço subiu com a tela já acesa e bloqueada, posta a
        // nativa e mostra o auth. Bloqueado com tela apagada: espera o
        // SCREEN_ON (islandProperty=0 só vale postada com a tela acesa).
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        if (isDeviceLocked() && pm.isInteractive) {
            armAwaitingUserPresent("servico subiu bloqueado tela acesa", observedLocked = true)
            unlockTransitionActive = true
            // v1.3.10: idem SCREEN_ON bloqueado (caminho A).
            unlockStartedAtMs = 0L
            NativeIsland.postLocked(this, Prefs.widthDp(this), force = true, allowFaceConfirmed = awaitingLock())
            startLockWatch("serviço subiu bloqueado")
            authStartedAt = System.currentTimeMillis()
            if (!nativeUnlockMode()) view.goTo(IslandView.State.AUTH)
        } else if (isDeviceLocked()) {
            Diag.log(this, "subiu bloqueado com tela apagada; ilha nativa no próximo SCREEN_ON")
        } else {
            // v0.9.0: subiu desbloqueado — idle nativa já entra
            // (refresh decide se download/gravador/música mandam).
            refreshEffectiveYielded(animate = false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Diag.log(
            this,
            "vida: onStartCommand action=${intent?.action ?: "(restart do sistema)"} " +
                "flags=$flags startId=$startId"
        )
        // v1.2.0: ADB obrigatório — sem ativação neste boot a
        // ilha não fica de pé, venha o start de onde vier
        // (toggle, boot, watchdog, restart do sistema).
        if (!AdbActivation.gateOpen(this) &&
            intent?.action != ACTION_STOP
        ) {
            Diag.log(this, "adb: serviço barrado, ADB não ativado neste boot")
            stopSelf()
            return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_WATCHDOG -> watchdogCheck()
            ACTION_TEST -> {
                Diag.log(this, "TESTE manual da animação")
                handler.removeCallbacksAndMessages(null)
                // v0.9.0: idle nativa sai pra animação do overlay
                // não duplicar com a cápsula; volta no fim.
                // v1.0.1: mesma coreografia do desbloqueio real
                // (handoff sem buraco); gravador/download segurados
                // durante o teste e reassumem no handoff.
                holdNativeDownload("teste da animação")
                holdRecorder("teste da animação")
                holdOtp("teste da animação")
                holdNotif("teste da animação")
                beginUnlockTransition("teste manual")
                authStartedAt = System.currentTimeMillis()
                if (nativeUnlockMode()) {
                    // Teste nativo desbloqueado: frame 0 (cadeado
                    // fechado + rostinho) e a sequência de frames.
                    NativeIsland.postUnlockFrame(
                        this, Prefs.widthDp(this), stage = 0
                    )
                    scheduleNativeUnlock(delayMs = 450L)
                } else {
                    NativeIsland.cancelIdle(this, "teste da animação")
                    islandView?.goTo(IslandView.State.AUTH)
                    scheduleUnlockOpen(delayMs = 450L)
                }
            }
            ACTION_TEST_DOWNLOAD -> simulateDownload(systemUpdate = false)
            ACTION_TEST_SYSTEM_UPDATE -> simulateDownload(systemUpdate = true)
            ACTION_TEST_FILES -> simulateDownload(fileOp = "delete")
            ACTION_TEST_RECORD -> simulateRecord()
            ACTION_TEST_PRIVACY -> simulatePrivacy()
            ACTION_TEST_OTP -> simulateOtp()
            ACTION_TEST_NOTIF -> simulateNotif()
            ACTION_OTP_COPY -> copyOtp()
            ACTION_OTP_DISMISS -> {
                Diag.log(this, "otp: dispensado pelo botão da ilha")
                OtpHub.update(null)
            }
            ACTION_REC_PAUSE, ACTION_REC_RESUME, ACTION_REC_STOP,
            ACTION_REC_OTHER -> dispatchRecordAction(intent)
            ACTION_REFRESH -> refreshLayout()
            ACTION_STOP -> {
                Diag.log(this, "vida: parando pelo botão Parar (usuário desligou)")
                // Parar pela notificação = desligar: boot e watchdog respeitam.
                Prefs.setIslandEnabled(this, false)
                IslandWatchdog.cancel(this, "usuário apertou Parar")
                stopSelf()
            }
        }
        return START_STICKY
    }

    /**
     * Botão de teste: simula um download 0->100% (~6s) pelo mesmo caminho
     * do download real (DownloadHub), pra ele ver o visual sem baixar
     * nada. Se um download de verdade estiver ativo, o teste assume a
     * tela por esses segundos e o real volta na próxima atualização.
     */
    private fun simulateDownload(
        systemUpdate: Boolean = false,
        fileOp: String? = null
    ) {
        Diag.log(
            this,
            if (fileOp != null) {
                "TESTE manual do gerenciador de arquivos (apagar 0->100%)"
            } else if (systemUpdate) {
                "TESTE manual da atualização do sistema (simulação 0->100%)"
            } else {
                "TESTE manual do download (simulação 0->100%)"
            }
        )
        var percent = 0
        fun step() {
            val info = DownloadInfo(
                key = when {
                    fileOp != null -> "teste-arquivos"
                    systemUpdate -> "teste-atualizacao"
                    else -> "teste-download"
                },
                pkg = when {
                    fileOp != null -> "com.mi.android.globalFileexplorer"
                    systemUpdate -> "com.android.updater"
                    else -> packageName
                },
                title = when {
                    fileOp != null -> DownloadIsland.fileOpTitle(this, fileOp)
                    systemUpdate -> L10n.t(this, "system_update_title")
                    else -> L10n.t(this, "test_download_title")
                },
                percent = percent,
                systemUpdate = systemUpdate,
                fileOp = fileOp
            )
            DownloadHub.update(info)
            if (percent >= 100) {
                uiHandler.postDelayed({
                    DownloadHub.update(null)
                    DownloadHub.complete(info)
                }, 500)
            } else {
                percent = (percent + 5).coerceAtMost(100)
                uiHandler.postDelayed({ step() }, 300)
            }
        }
        step()
    }

    /**
     * Uma ilha por vez (v0.4.5): a pílula só aparece se NADA de maior
     * prioridade estiver na tela — yielding de música, ilha de download
     * postada, check de conclusão ativo ou folga de fechamento do
     * SystemUI. AUTH/OPEN de desbloqueio seguem por cima de tudo
     * (IslandView só esconde em IDLE).
     */
    /**
     * Botão de teste do gravador: alterna uma gravação simulada pelo
     * mesmo caminho da real (ScreenRecordHub), com ações pausar/
     * continuar/parar funcionais na ilha, pra ele ver o visual sem
     * gravar de verdade. Apertar de novo (ou parar na ilha) encerra.
     */
    private fun simulateRecord() {
        val current = simulatedRecord
        if (current != null && ScreenRecordHub.current?.simulated == true) {
            Diag.log(this, "TESTE manual do gravador: encerrando simulação")
            simulatedRecord = null
            ScreenRecordHub.update(null)
            return
        }
        Diag.log(this, "TESTE manual do gravador (simulação, aperta de novo pra parar)")
        val info = ScreenRecordInfo(
            key = "teste-gravador",
            pkg = packageName,
            title = L10n.t(this, "test_record_title"),
            paused = false,
            baseElapsedMs = 0L,
            runningSinceMs = System.currentTimeMillis(),
            actions = listOf(
                RecordAction(L10n.t(this, "action_pause"), "pause", null),
                RecordAction(L10n.t(this, "action_stop"), "stop", null)
            ),
            simulated = true
        )
        simulatedRecord = info
        ScreenRecordHub.update(info)
    }

    /**
     * Botão de teste do código: simula 123456 pelo mesmo caminho
     * do OTP real (OtpHub), com Copiar/Dispensar funcionais.
     * Vale mesmo com a chave desligada (é teste visual).
     */
    private fun simulateOtp() {
        Diag.log(this, "TESTE manual do código na ilha (simulação 123456)")
        OtpHub.update(
            OtpInfo(
                key = "teste-otp",
                pkg = packageName,
                appLabel = "Prism Island",
                sender = L10n.t(this, "test_otp_sender"),
                code = "123456",
                receivedAtMs = System.currentTimeMillis(),
                simulated = true
            )
        )
    }

    /** Agenda o fim do OTP 30s após o recebimento. */
    private fun scheduleOtpExpiry(info: OtpInfo) {
        uiHandler.removeCallbacks(otpExpireRunnable)
        val left = info.receivedAtMs + OtpIsland.TIMEOUT_MS -
            System.currentTimeMillis()
        if (left <= 0) {
            expireOtp()
        } else {
            uiHandler.postDelayed(otpExpireRunnable, left)
        }
    }

    private fun expireOtp() {
        if (OtpHub.current == null) return
        Diag.log(this, "otp: 30s venceram, código sai da ilha")
        OtpHub.update(null)
    }

    /** Botão Copiar da ilha: clipboard + toast, e fecha a ilha. */
    private fun copyOtp() {
        val info = OtpHub.current
        if (info == null) {
            Diag.log(this, "otp: copiar apertado sem código ativo")
            return
        }
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE)
                as ClipboardManager
            clipboard.setPrimaryClip(
                ClipData.newPlainText(L10n.t(this, "otp_title"), info.code)
            )
            Toast.makeText(
                this, L10n.t(this, "toast_otp_copied"), Toast.LENGTH_SHORT
            ).show()
            Diag.log(this, "otp: código ${info.maskedCode()} copiado pelo botão da ilha")
        } catch (e: Exception) {
            Diag.log(this, "ERRO copiando código: ${e.javaClass.simpleName}: ${e.message}")
        }
        OtpHub.update(null)
    }

    /**
     * Posta a ilha do código se as prioridades deixarem: sem
     * música/focus, desbloqueado e fora da animação. Preempta
     * download (progresso/check/folga) e gravador, que voltam
     * depois. Vencido (30s), descarta sem postar.
     */
    private fun maybePostOtp(reason: String) {
        val info = OtpHub.current ?: return
        if (System.currentTimeMillis() - info.receivedAtMs >= OtpIsland.TIMEOUT_MS) {
            Diag.log(this, "otp: código ${info.maskedCode()} venceu segurado, descartado")
            OtpHub.update(null)
            return
        }
        if (!info.simulated && !Prefs.otpEnabled(this)) {
            Diag.log(this, "otp: chave desligada, código não entra na ilha")
            OtpHub.update(null)
            return
        }
        if (NativeYield.isActive) {
            Diag.log(this, "otp nativo: segurado ($reason, música mandando)")
            return
        }
        if (deviceLocked || unlockTransitionActive ||
            (islandView?.state != IslandView.State.IDLE && !unlockOverlayHold)
        ) {
            Diag.log(this, "otp nativo: segurado ($reason, bloqueado/desbloqueando)")
            return
        }
        // OTP manda sobre notificação, download e gravador.
        holdNotif("código assumiu a ilha")
        holdNativeDownload("código assumiu a ilha")
        holdRecorder("código assumiu a ilha")
        uiHandler.removeCallbacks(otpPillReleaseRunnable)
        otpPillHold = false
        NativeIsland.cancelIdle(this, "código assumiu a ilha")
        if (!unlockOverlayHold) islandView?.setYielded(true, animate = false)
        OtpIsland.post(this, info)
        otpPosted = OtpIsland.isPosted
        scheduleOtpExpiry(info)
        refreshEffectiveYielded(animate = false)
    }

    /**
     * Cancela a ilha do código porque algo maior entrou
     * (música/bloqueio/desbloqueio), sem perder o estado — volta
     * se ainda estiver dentro dos 30s. Sem folga: quem entrou já
     * esconde a pílula.
     */
    private fun holdOtp(reason: String) {
        if (!otpPosted) {
            refreshEffectiveYielded()
            return
        }
        OtpIsland.cancel(this, reason)
        otpPosted = false
        refreshEffectiveYielded()
    }

    /**
     * Código saiu (timeout/copiar/dispensar/original removida):
     * cancela a ilha, folga de 700ms pro SystemUI fechar a
     * cápsula e download/gravador reassumem. Se música/bloqueio
     * mandam, sem folga.
     */
    private fun finishOtp(reason: String) {
        uiHandler.removeCallbacks(otpExpireRunnable)
        val wasPosted = otpPosted
        if (wasPosted) {
            OtpIsland.cancel(this, reason)
            otpPosted = false
        }
        if (wasPosted && !NativeYield.isActive && !deviceLocked &&
            islandView?.state == IslandView.State.IDLE
        ) {
            otpPillHold = true
            uiHandler.removeCallbacks(otpPillReleaseRunnable)
            Diag.log(
                this,
                "otp: ilha saiu ($reason), pílula segurada por 700ms de folga"
            )
            refreshEffectiveYielded(animate = false)
            uiHandler.postDelayed(otpPillReleaseRunnable, 700L)
        } else {
            maybePostNotif("otp acabou")
            maybePostNativeDownload("otp acabou")
            maybePostRecorder("otp acabou")
            refreshEffectiveYielded()
        }
    }

    /**
     * Botão de teste da notificação: simula mensagem pelo mesmo
     * caminho da real (NotifHub). Vale mesmo com a chave
     * desligada (é teste visual).
     */
    private fun simulateNotif() {
        Diag.log(this, "TESTE manual da notificação na ilha (simulação)")
        NotifHub.update(
            NotifInfo(
                key = "teste-notif",
                pkg = packageName,
                appLabel = "Prism Island",
                sender = L10n.t(this, "test_notif_sender"),
                preview = L10n.t(this, "test_notif_preview"),
                receivedAtMs = System.currentTimeMillis(),
                simulated = true
            )
        )
    }

    /** Agenda o fim da notificação 4s após o recebimento. */
    private fun scheduleNotifExpiry(info: NotifInfo) {
        uiHandler.removeCallbacks(notifExpireRunnable)
        uiHandler.removeCallbacks(notifHardTimeoutRunnable)
        uiHandler.postDelayed(
            notifHardTimeoutRunnable,
            (info.receivedAtMs + NotifIsland.TIMEOUT_MS + 700L -
                System.currentTimeMillis()).coerceAtLeast(700L)
        )
        val left = info.receivedAtMs + NotifIsland.TIMEOUT_MS -
            System.currentTimeMillis()
        if (left <= 0) {
            expireNotif()
        } else {
            uiHandler.postDelayed(notifExpireRunnable, left)
        }
    }

    private fun expireNotif() {
        if (NotifHub.current == null) return
        Diag.log(this, "notif-ilha: 4s venceram, notificação sai da ilha")
        NotifHub.update(null)
    }

    /**
     * Posta a ilha da notificação se as prioridades deixarem:
     * sem música/focus, sem OTP, sem download/arquivo/
     * atualização, sem gravador, desbloqueado e fora da
     * animação. v1.3.2: NÃO preempta gravador/download —
     * com um deles ativo, descarta sem trocar a cápsula
     * (vídeo dele 09:30, troca + banner = bugado).
     * Vencida (4s), descarta sem postar.
     */
    private fun maybePostNotif(reason: String) {
        val info = NotifHub.current ?: return
        if (System.currentTimeMillis() - info.receivedAtMs >=
            NotifIsland.TIMEOUT_MS
        ) {
            Diag.log(this, "notif-ilha: venceu segurada, descartada (${info.pkg})")
            NotifHub.update(null)
            return
        }
        if (!info.simulated && !Prefs.notifEnabled(this)) {
            Diag.log(this, "notif-ilha: chave desligada, não entra na ilha")
            NotifHub.update(null)
            return
        }
        if (otpPosted || OtpHub.current != null) {
            Diag.log(this, "notif-ilha nativo: segurada ($reason, código mandando)")
            return
        }
        if (NativeYield.isActive) {
            Diag.log(this, "notif-ilha nativo: segurada ($reason, música mandando)")
            return
        }
        if (deviceLocked || unlockTransitionActive ||
            (islandView?.state != IslandView.State.IDLE && !unlockOverlayHold)
        ) {
            Diag.log(
                this,
                "notif-ilha nativo: segurada ($reason, bloqueado/desbloqueando)"
            )
            return
        }
        if (nativeDownloadPosted || downloadCheckActive ||
            downloadPillHold || DownloadHub.current != null
        ) {
            Diag.log(
                this,
                "notif-ilha: descartada sem piscar ($reason, " +
                    "download/arquivo mandando na ilha)"
            )
            NotifHub.update(null)
            return
        }
        if (recorderPosted || recorderPillHold ||
            ScreenRecordHub.current != null
        ) {
            Diag.log(
                this,
                "notif-ilha: descartada sem piscar ($reason, " +
                    "gravador mandando na ilha)"
            )
            NotifHub.update(null)
            return
        }
        uiHandler.removeCallbacks(notifPillReleaseRunnable)
        notifPillHold = false
        NativeIsland.cancelIdle(this, "notificação assumiu a ilha")
        if (!unlockOverlayHold) islandView?.setYielded(true, animate = false)
        NotifIsland.post(this, info)
        notifPosted = NotifIsland.isPosted
        scheduleNotifExpiry(info)
        refreshEffectiveYielded(animate = false)
    }

    /**
     * Cancela a ilha da notificação porque algo maior entrou
     * (música/OTP/bloqueio), sem perder o estado — volta se
     * ainda estiver dentro dos 4s. Sem folga: quem entrou já
     * esconde a pílula.
     */
    private fun holdNotif(reason: String) {
        if (!notifPosted) {
            refreshEffectiveYielded()
            return
        }
        NotifIsland.cancel(this, reason)
        notifPosted = false
        refreshEffectiveYielded()
    }

    /**
     * Notificação saiu (4s/original removida): cancela a ilha,
     * folga de 700ms pro SystemUI fechar a cápsula e download/
     * gravador reassumem. Se música/bloqueio mandam, sem folga.
     */
    private fun finishNotif(reason: String) {
        uiHandler.removeCallbacks(notifExpireRunnable)
        uiHandler.removeCallbacks(notifHardTimeoutRunnable)
        val wasPosted = notifPosted
        if (wasPosted) {
            NotifIsland.cancel(this, reason)
            notifPosted = false
        }
        if (wasPosted && !NativeYield.isActive && !deviceLocked &&
            islandView?.state == IslandView.State.IDLE
        ) {
            notifPillHold = true
            uiHandler.removeCallbacks(notifPillReleaseRunnable)
            Diag.log(
                this,
                "notif-ilha: ilha saiu ($reason), pílula segurada " +
                    "por 700ms de folga"
            )
            refreshEffectiveYielded(animate = false)
            uiHandler.postDelayed(notifPillReleaseRunnable, 700L)
        } else {
            maybePostNativeDownload("notificação acabou")
            maybePostRecorder("notificação acabou")
            refreshEffectiveYielded()
            // v1.3.1: idle SEMPRE de volta ao fim, mesmo se a
            // cápsula nem postou/renderizou.
            refreshNativeIdle("notificação acabou", force = true)
        }
    }

    /**
     * Desenho = detecção real OU simulação do botão de teste.
     * v0.9.0: no modo nativo o pontinho vai na zona direita da
     * idle nativa (reposta com o pic) e o overlay fica sem
     * pontinho, pra não duplicar cápsula; no modo overlay, como
     * antes, na borda da pílula desenhada.
     */
    private fun applyPrivacyToView() {
        val mic = privacyRealMic || privacyTestMic
        val camera = privacyRealCamera || privacyTestCamera
        if (nativeMode()) {
            islandView?.privacyMic = false
            islandView?.privacyCamera = false
            refreshNativeIdle("privacidade mudou mic=$mic câmera=$camera")
        } else {
            islandView?.privacyMic = mic
            islandView?.privacyCamera = camera
        }
    }

    /**
     * Botão de teste do pontinho (v0.6.1): câmera 3s (verde), mic
     * 3s (laranja), os dois 2s, apaga. Se isso aparecer e a câmera
     * de verdade não acender, o problema é detecção, não desenho.
     */
    private fun simulatePrivacy() {
        Diag.log(
            this,
            "TESTE manual do pontinho de privacidade " +
                "(verde 3s, laranja 3s, os dois 2s)"
        )
        fun step(mic: Boolean, camera: Boolean, label: String) {
            privacyTestMic = mic
            privacyTestCamera = camera
            Diag.log(this, "privacidade/teste: $label")
            applyPrivacyToView()
        }
        step(mic = false, camera = true, label = "câmera simulada (verde)")
        uiHandler.postDelayed({
            step(mic = true, camera = false, label = "mic simulado (laranja)")
        }, 3_000)
        uiHandler.postDelayed({
            step(mic = true, camera = true, label = "os dois simulados")
        }, 6_000)
        uiHandler.postDelayed({
            step(mic = false, camera = false, label = "fim da simulação")
        }, 8_000)
    }

    /**
     * Botão da ilha do gravador apertado: dispara o PendingIntent
     * ORIGINAL da notificação do gravador (guardado no hub). Na
     * simulação, pausar/continuar/parar mexem no estado simulado.
     */
    private fun dispatchRecordAction(intent: Intent?) {
        val info = ScreenRecordHub.current
        val index = intent?.getIntExtra(EXTRA_REC_ACTION_INDEX, -1) ?: -1
        val action = info?.actions?.getOrNull(index)
        Diag.log(
            this,
            "gravador: botão da ilha apertado " +
                "(${action?.title ?: intent?.action}, índice $index)"
        )
        if (info == null || action == null) return
        if (info.simulated) {
            val now = System.currentTimeMillis()
            val updated = when (action.kind) {
                "pause" -> info.copy(
                    paused = true,
                    baseElapsedMs = info.elapsedMs(now),
                    runningSinceMs = 0L,
                    actions = listOf(
                        RecordAction(L10n.t(this, "action_resume"), "resume", null),
                        RecordAction(L10n.t(this, "action_stop"), "stop", null)
                    )
                )
                "resume" -> info.copy(
                    paused = false,
                    runningSinceMs = now,
                    actions = listOf(
                        RecordAction(L10n.t(this, "action_pause"), "pause", null),
                        RecordAction(L10n.t(this, "action_stop"), "stop", null)
                    )
                )
                "stop" -> null
                else -> info
            }
            simulatedRecord = updated
            ScreenRecordHub.update(updated)
            return
        }
        try {
            action.pendingIntent?.send()
            Diag.log(this, "gravador: ação original \"${action.title}\" disparada")
        } catch (e: Exception) {
            Diag.log(
                this,
                "ERRO disparando ação do gravador: ${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    /**
     * Posta/atualiza a ilha do gravador se as prioridades deixarem:
     * sem música/focus, sem download (progresso/check/folga),
     * desbloqueado e fora da animação de desbloqueio. Tique de 1s
     * enquanto gravando (tempo da cápsula + pulso do ponto).
     */
    private fun maybePostRecorder(reason: String) {
        val info = ScreenRecordHub.current ?: return
        if (otpPosted || OtpHub.current != null) {
            recorderStatusLabel = "detectado, segurado: código na ilha"
            Diag.log(this, "gravador nativo: segurado ($reason, código mandando)")
            return
        }
        if (notifPosted) {
            recorderStatusLabel = "detectado, segurado: notificação na ilha"
            Diag.log(this, "gravador nativo: segurado ($reason, notificação mandando)")
            return
        }
        if (NativeYield.isActive) {
            recorderStatusLabel = "detectado, segurado: música/HyperIsland mandando"
            Diag.log(this, "gravador nativo: segurado ($reason, música mandando)")
            return
        }
        if (nativeDownloadPosted || downloadCheckActive || downloadPillHold) {
            recorderStatusLabel = "detectado, segurado: download mandando"
            Diag.log(this, "gravador nativo: segurado ($reason, download mandando)")
            return
        }
        if (deviceLocked || unlockTransitionActive ||
            (islandView?.state != IslandView.State.IDLE && !unlockOverlayHold)
        ) {
            recorderStatusLabel = "detectado, segurado: tela bloqueada/desbloqueando"
            Diag.log(this, "gravador nativo: segurado ($reason, bloqueado/desbloqueando)")
            return
        }
        uiHandler.removeCallbacks(recorderPillReleaseRunnable)
        recorderPillHold = false
        // Pílula some na hora, ANTES de postar: nunca as duas juntas.
        // v0.9.0: idle nativa idem (uma ilha por vez). v1.0.1: no
        // handoff do desbloqueio o overlay fica por baixo até o
        // settle (sem buraco), quem esconde é o fim do handoff.
        NativeIsland.cancelIdle(this, "gravador assumiu a ilha")
        if (!unlockOverlayHold) islandView?.setYielded(true, animate = false)
        recorderPulseBright = true
        ScreenRecordIsland.post(this, info, pulseBright = true)
        recorderPosted = ScreenRecordIsland.isPosted
        recorderStatusLabel = if (recorderPosted) "ilha do gravador NA TELA"
            else "detectado, mas a postagem da ilha falhou (ver log)"
        Diag.log(
            this,
            "gravador nativo: ilha postada ${info.pkg} " +
                (if (info.paused) "PAUSADO" else "gravando") + " aos " +
                ScreenRecordIsland.formatElapsed(info.elapsedMs()) +
                " ($reason)"
        )
        uiHandler.removeCallbacks(recorderTickRunnable)
        if (recorderPosted && !info.paused) {
            uiHandler.postDelayed(recorderTickRunnable, 1_000L)
        }
        refreshEffectiveYielded(animate = false)
    }

    /**
     * Cancela a ilha do gravador porque algo de maior prioridade
     * entrou (música/download/bloqueio), sem perder o estado — volta
     * quando o evento passar. Sem folga: quem entrou já esconde a
     * pílula por conta própria.
     */
    private fun holdRecorder(reason: String) {
        uiHandler.removeCallbacks(recorderTickRunnable)
        if (!recorderPosted) {
            refreshEffectiveYielded()
            return
        }
        ScreenRecordIsland.cancel(this, reason)
        recorderPosted = false
        refreshEffectiveYielded()
    }

    /**
     * Gravação parou: cancela a ilha e segura a pílula pela folga de
     * 700ms pro SystemUI fechar a cápsula (sem sobrepor confirmação
     * do sistema). Se música/download/bloqueio mandam, sem folga.
     */
    private fun finishRecorder(reason: String) {
        recorderStatusLabel = "nenhuma gravação detectada"
        uiHandler.removeCallbacks(recorderTickRunnable)
        simulatedRecord = null
        val wasPosted = recorderPosted
        if (wasPosted) {
            ScreenRecordIsland.cancel(this, reason)
            recorderPosted = false
        }
        if (wasPosted && !NativeYield.isActive && !deviceLocked &&
            !nativeDownloadPosted && !downloadCheckActive &&
            islandView?.state == IslandView.State.IDLE
        ) {
            recorderPillHold = true
            uiHandler.removeCallbacks(recorderPillReleaseRunnable)
            Diag.log(
                this,
                "gravador: ilha saiu ($reason), pílula segurada por " +
                    "700ms de folga pro SystemUI fechar a cápsula"
            )
            refreshEffectiveYielded(animate = false)
            uiHandler.postDelayed(recorderPillReleaseRunnable, 700L)
        } else {
            refreshEffectiveYielded()
        }
    }

    private fun nativeMode(): Boolean = Prefs.nativeIslandEnabled(this)

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * v0.9.0 — hub da idle nativa, mesma prioridade de sempre:
     * AUTH/OPEN > música > download (progresso/check/folga) >
     * gravador (postado/folga) > idle. A idle só fica postada se
     * NADA maior estiver na tela, desbloqueado, em retrato e no
     * modo nativo. A variante BLOQUEIO (mesma notificação) nunca é
     * cancelada daqui — quem troca é o receiver (SCREEN_ON/OFF/
     * USER_PRESENT). Central de notificações: idle postada =
     * cápsula aparece lá também, sem cartão (isShowNotification=
     * false). Se o Focus/HyperIsland estiver desligado no
     * aparelho, o SystemUI ignora em silêncio — não é detectável
     * por API; o log prova a postagem, o aparelho prova o desenho.
     */
    private fun refreshNativeIdle(reason: String, force: Boolean = false) {
        if (!serviceReady) return
        if (!nativeMode()) {
            NativeIsland.cancelIdle(this, "modo overlay (chave desligada)")
            nativeIdleStatusLabel = "modo overlay (ilha nativa desligada)"
            return
        }
        val musicBlocks = CANCEL_IDLE_WHEN_MUSIC_ISLAND && NativeYield.isActive
        // v1.4.1: idem Muse — idle property=1 nunca posta
        // bloqueado por cache stale; supervisor posta o LOCK.
        if (isDeviceLocked() || awaitingLock()) deviceLocked = true
        val blockedBy = when {
            deviceLocked -> "tela bloqueada (cápsula do cadeado manda)"
            unlockTransitionActive -> "transição de desbloqueio (handoff no fim)"
            islandView?.state != IslandView.State.IDLE && !unlockOverlayHold ->
                "animação de desbloqueio"
            musicBlocks -> "música/HyperIsland do HyperOS na tela"
            otpPosted || otpPillHold -> "código na ilha"
            notifPosted || notifPillHold -> "notificação na ilha"
            nativeDownloadPosted || downloadCheckActive || downloadPillHold ->
                "download na ilha"
            recorderPosted || recorderPillHold -> "gravador na ilha"
            musePosted || MuseHub.current != null -> "Muse trabalhando na ilha"
            isLandscape() -> "paisagem"
            else -> null
        }
        if (blockedBy == null) {
            NativeIsland.postIdle(
                this,
                widthDp = Prefs.widthDp(this),
                mic = privacyRealMic || privacyTestMic,
                camera = privacyRealCamera || privacyTestCamera,
                force = force
            )
            nativeIdleStatusLabel =
                if (NativeIsland.postedKind == NativeIsland.Kind.IDLE) {
                    "ilha nativa postada (home + central + bloqueio)"
                } else {
                    "ilha nativa NÃO postou (ver log; Focus do passo 3?)"
                }
        } else {
            // v1.4.6: postagem forçada barrada também loga (antes
            // só logava se a idle já estava postada — o handoff
            // barrado pelo overlay em AUTH era silencioso).
            if (NativeIsland.postedKind == NativeIsland.Kind.IDLE || force) {
                Diag.log(this, "nativa-idle: cedendo — $blockedBy ($reason)")
            }
            NativeIsland.cancelIdle(this, blockedBy)
            nativeIdleStatusLabel = "ilha nativa segurada: $blockedBy"
        }
    }

    private fun refreshEffectiveYielded(animate: Boolean = true) {
        decideCapsuleOwner("refresh")
        // v0.9.0: no modo nativo o overlay NÃO desenha idle — só
        // entra na animação AUTH/OPEN (IslandView só esconde em
        // IDLE, então yielded permanente não atrapalha o desbloqueio).
        islandView?.setYielded(
            (nativeMode() || NativeYield.isActive || otpPosted ||
                otpPillHold || notifPosted || notifPillHold ||
                nativeDownloadPosted ||
                downloadCheckActive || downloadPillHold ||
                recorderPosted || recorderPillHold || musePosted) &&
                // v1.0.1: durante a transição/handoff o overlay é a
                // ilha na tela — refresh de evento não pode escondê-lo
                // no meio do morph nem antes do sucessor desenhar.
                !unlockTransitionActive && !unlockOverlayHold,
            animate
        )
        enforceOverlayNotGrey("refresh")
        refreshNativeIdle("hub de prioridade")
    }

    /**
     * v1.4.9 (print dele 10:47, TikTok: pílula cinza do nada):
     * no modo nativo quem desenha a idle é o SystemUI; o overlay
     * de reserva NÃO pode ficar VISIBLE yielded por cima/baixo
     * dela — janela NOT_TOUCHABLE tem teto de opacidade 0.8 e
     * qualquer alpha parcial vira cinza translúcido. Fora de
     * reserva AUTH/desbloqueio, overlay fica INVISIBLE de
     * verdade (não só alpha 0). Tela apagada = GONE (AOD limpo).
     * Modo overlay: visível só quando ele é a pílula (yielded
     * com alpha 0 também recolhe, sem janela cinza fantasma).
     */
    private var lastOverlayEnforceLog: String = ""
    private fun enforceOverlayNotGrey(reason: String) {
        val view = islandView ?: return
        val interactive =
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        val reserveOrUnlock = (lockReserveGen != -1 && !nativeMode()) ||
            overlayUnlockFallback || unlockOverlayHold ||
            (unlockTransitionActive && !nativeUnlockMode()) ||
            (view.state != IslandView.State.IDLE && !nativeUnlockMode())
        val target = when {
            !interactive || isLandscape() -> View.GONE
            nativeMode() && !reserveOrUnlock -> View.INVISIBLE
            !nativeMode() && view.debugYieldLabel().contains("alvo=0.0") &&
                view.debugYieldLabel().contains("alpha=0.0") -> View.INVISIBLE
            else -> View.VISIBLE
        }
        if (target == View.VISIBLE && reserveOrUnlock) {
            // Flag fora ANTES de mostrar: nenhum frame visível
            // com NOT_TOUCHABLE (teto 0.8 = cinza).
            setNotTouchable(false)
        }
        if (view.visibility != target) {
            view.visibility = target
            val msg = "vida: overlay reserva recolhido anti-cinza " +
                "($reason, visibilidade=$target, ${view.debugYieldLabel()}, " +
                "nativa=${nativeMode()}, reserva=$lockReserveGen)"
            if (msg != lastOverlayEnforceLog) {
                lastOverlayEnforceLog = msg
                Diag.log(this, msg)
            }
        }
    }

    /** Cancela a folga pendente (novo download/check assumiu a ilha). */
    private fun cancelDownloadPillHold() {
        uiHandler.removeCallbacks(downloadPillReleaseRunnable)
        downloadPillHold = false
    }

    /**
     * Segura a pílula escondida pela folga depois que a ilha de download
     * sai, pra ela não voltar por cima da cápsula ainda fechando no
     * SystemUI. Se música/bloqueio já escondem a pílula, folga é
     * desnecessária (e só atrasaria o retorno depois).
     */
    private fun holdPillForDownloadGrace(reason: String) {
        if (NativeYield.isActive || deviceLocked ||
            islandView?.state != IslandView.State.IDLE
        ) {
            refreshEffectiveYielded()
            return
        }
        downloadPillHold = true
        uiHandler.removeCallbacks(downloadPillReleaseRunnable)
        Diag.log(
            this,
            "download: ilha saiu ($reason), pílula segurada por " +
                "${DOWNLOAD_PILL_GRACE_MS}ms de folga pro SystemUI fechar a cápsula"
        )
        refreshEffectiveYielded(animate = false)
        uiHandler.postDelayed(downloadPillReleaseRunnable, DOWNLOAD_PILL_GRACE_MS)
    }

    /** Check interrompido por música/bloqueio/novo download: não volta. */
    private fun interruptDownloadCheck(reason: String) {
        if (!downloadCheckActive) return
        downloadCheckActive = false
        uiHandler.removeCallbacks(downloadCheckEndRunnable)
        Diag.log(this, "download: check interrompido ($reason)")
    }

    /** Fim natural do check: cancela a notificação e segura a folga. */
    private fun endDownloadCheck() {
        if (!downloadCheckActive) return
        downloadCheckActive = false
        Diag.log(this, "download: check acabou, cancelando ilha de conclusão")
        finishNativeDownload("conclusão exibida")
    }

    /**
     * Download acabou (com ou sem check): cancela a notificação da ilha
     * e só libera a pílula depois da folga. Se a ilha nem estava postada
     * (segurada por música/bloqueio), não há cápsula pra fechar nem
     * folga a segurar.
     */
    private fun finishNativeDownload(reason: String) {
        val wasPosted = nativeDownloadPosted
        if (wasPosted) {
            DownloadIsland.cancel(this, reason)
            nativeDownloadPosted = false
            lastDownloadPosted = null
        }
        if (wasPosted) holdPillForDownloadGrace(reason)
        else refreshEffectiveYielded()
    }

    /**
     * Posta/atualiza a ilha nativa de download se as prioridades deixarem:
     * sem música (yielding), desbloqueado e fora da animação de desbloqueio.
     * Throttle: só posta quando o DownloadInfo muda (% inteiro/título).
     */
    private fun maybePostNativeDownload(reason: String) {
        if (!DownloadIsland.USE_NATIVE) return
        val info = DownloadHub.current ?: return
        if (otpPosted || OtpHub.current != null) {
            Diag.log(this, "download nativo: segurado ($reason, código mandando)")
            return
        }
        if (notifPosted) {
            Diag.log(this, "download nativo: segurado ($reason, notificação mandando)")
            return
        }
        if (NativeYield.isActive) {
            Diag.log(this, "download nativo: segurado ($reason, música mandando)")
            return
        }
        if (deviceLocked || unlockTransitionActive ||
            (islandView?.state != IslandView.State.IDLE && !unlockOverlayHold)
        ) {
            Diag.log(this, "download nativo: segurado ($reason, bloqueado/desbloqueando)")
            return
        }
        if (nativeDownloadPosted && lastDownloadPosted == info &&
            !downloadCheckActive
        ) return
        // Download manda sobre o gravador (fundo contínuo): segura a
        // ilha dele, que volta quando o download/check acabar.
        holdRecorder("download assumiu a ilha")
        // Progresso (novo) substitui check/folga anteriores e a pílula
        // some na hora, ANTES de postar: nunca pílula + cápsula juntas.
        cancelDownloadPillHold()
        interruptDownloadCheck("progresso de download assumiu a ilha")
        NativeIsland.cancelIdle(this, "download assumiu a ilha")
        // v1.0.1: no handoff o overlay fica por baixo até o settle.
        if (!unlockOverlayHold) islandView?.setYielded(true, animate = false)
        DownloadIsland.post(this, info)
        nativeDownloadPosted = DownloadIsland.isPosted
        lastDownloadPosted = info
        refreshEffectiveYielded(animate = false)
    }

    /**
     * Cancela a ilha nativa de download porque algo de maior prioridade
     * entrou (música/bloqueio/tela apagou), sem perder o estado do
     * progresso (reposta depois). Check em exibição é interrompido e
     * não volta — quem entrou manda na tela. Sem folga aqui: música/
     * bloqueio já escondem a pílula por conta própria.
     */
    private fun holdNativeDownload(reason: String) {
        interruptDownloadCheck(reason)
        cancelDownloadPillHold()
        if (!nativeDownloadPosted) {
            refreshEffectiveYielded()
            return
        }
        DownloadIsland.cancel(this, reason)
        nativeDownloadPosted = false
        lastDownloadPosted = null
        refreshEffectiveYielded()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientationVisibility()
    }

    /** Em paisagem (jogo/vídeo) a pílula some para não cobrir a tela. */
    private fun applyOrientationVisibility() {
        val landscape =
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (landscape) islandView?.visibility = View.GONE
        Diag.log(this, "orientação landscape=$landscape")
        if (!landscape) refreshEffectiveYielded(animate = false)
        // v0.9.0: idle nativa também some em paisagem e volta em retrato.
        refreshNativeIdle("orientação mudou landscape=$landscape")
    }

    private fun buildParams(): WindowManager.LayoutParams {
        val density = resources.displayMetrics.density
        // Nasce no tamanho idle; applyWindowSize acompanha o estado.
        // v1.0.3: janela nasce no tamanho idle do modo atual
        // (nativo = pill+22 x altura AUTH, igual à cápsula).
        windowWidthDp = Prefs.widthDp(this) +
            (if (nativeMode()) IslandView.AUTH_EXTRA_DP.toInt() else 0) +
            IslandView.WINDOW_MARGIN_W_DP.toInt()
        windowHeightDp = (if (nativeMode()) IslandView.AUTH_HEIGHT_DP
            else IslandView.IDLE_HEIGHT_DP).toInt() +
            IslandView.WINDOW_MARGIN_H_DP.toInt()
        val p = WindowManager.LayoutParams(
            (windowWidthDp * density).toInt(),
            (windowHeightDp * density).toInt(),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Sem FLAG_NOT_TOUCHABLE: janela que deixa toque passar tem
            // opacidade limitada a 0.8 no Android 12+ (pílula cinza).
            // NOT_TOUCH_MODAL: toque fora da pílula vai pra baixo.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED,
            PixelFormat.TRANSLUCENT
        )
        p.gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        p.y = windowYDp(windowHeightDp).let { (it * density).toInt() }
        if (Build.VERSION.SDK_INT >= 28) {
            p.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        return p
    }

    /**
     * Y da janela preservando o centro calibrado por ele: o ajuste
     * vertical foi feito com a janela antiga de 68dp e a pílula
     * centrada nela (centro = yDp + 34). Janela menor sobe o Y pra
     * pílula ficar exatamente onde ele alinhou com a câmera.
     */
    private fun windowYDp(heightDp: Int): Int =
        Prefs.yDp(this) + IslandView.WINDOW_HEIGHT_DP / 2 - heightDp / 2

    /**
     * Janela acompanha o estado (v0.5.2): crescer é imediato, antes
     * do morph; encolher espera 560ms (morph de 520ms) pra não cortar
     * a animação. Área tocável = retângulo do estado + margem.
     */
    private fun applyWindowSize(widthDp: Int, heightDp: Int) {
        if (widthDp == windowWidthDp && heightDp == windowHeightDp) return
        pendingShrink?.let { uiHandler.removeCallbacks(it) }
        pendingShrink = null
        if (widthDp >= windowWidthDp && heightDp >= windowHeightDp) {
            setWindowSize(widthDp, heightDp)
        } else {
            // Cresce o que precisa já; encolhe o resto depois do morph.
            setWindowSize(
                maxOf(widthDp, windowWidthDp),
                maxOf(heightDp, windowHeightDp)
            )
            val shrink = Runnable {
                pendingShrink = null
                setWindowSize(widthDp, heightDp)
            }
            pendingShrink = shrink
            uiHandler.postDelayed(shrink, 560)
        }
    }

    private fun setWindowSize(widthDp: Int, heightDp: Int) {
        val view = islandView ?: return
        val p = params ?: return
        if (widthDp == windowWidthDp && heightDp == windowHeightDp) return
        windowWidthDp = widthDp
        windowHeightDp = heightDp
        val density = resources.displayMetrics.density
        p.width = (widthDp * density).toInt()
        p.height = (heightDp * density).toInt()
        p.y = (windowYDp(heightDp) * density).toInt()
        try {
            windowManager?.updateViewLayout(view, p)
            Diag.log(this, "janela do overlay ${widthDp}x${heightDp}dp (área tocável)")
        } catch (e: Exception) {
            Diag.log(this, "ERRO updateViewLayout (tamanho): ${e.message}")
        }
    }

    /**
     * Visível = tocável (100% opaca, sem teto de 0.8). Escondida pelo
     * yielding = FLAG_NOT_TOUCHABLE de volta, senão a janela invisível
     * bloquearia o toque na HyperIsland de música/download no lugar
     * dela. Ao esconder com fade, a flag entra só depois do fade
     * (300ms) pra não aplicar o teto de 0.8 no meio da animação.
     */
    private fun applyTouchableForYield(target: Float, animate: Boolean) {
        pendingNotTouchable?.let { uiHandler.removeCallbacks(it) }
        pendingNotTouchable = null
        if (target >= 1f) {
            setNotTouchable(false)
        } else if (!animate) {
            setNotTouchable(true)
        } else {
            val r = Runnable {
                pendingNotTouchable = null
                setNotTouchable(true)
            }
            pendingNotTouchable = r
            uiHandler.postDelayed(r, 300)
        }
    }

    private fun setNotTouchable(notTouchable: Boolean) {
        val view = islandView ?: return
        // v1.4.10 (log 11:09: overlay cinza grandao AUTH com
        // FLAG_NOT_TOUCHABLE): no modo nativo, flag entra so com
        // overlay INVISIBLE — nunca visivel com teto 0.8.
        if (notTouchable && nativeMode() && !overlayUnlockFallback) {
            view.visibility = View.INVISIBLE
        }
        val p = params ?: return
        val has = p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0
        if (has == notTouchable) return
        p.flags = if (notTouchable) {
            p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        } else {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        }
        try {
            windowManager?.updateViewLayout(view, p)
            Diag.log(
                this,
                if (notTouchable) {
                    "overlay escondido: FLAG_NOT_TOUCHABLE (toque passa pra HyperIsland)"
                } else {
                    "overlay visível: TOCÁVEL (opacidade 100%, sem teto de 0.8)"
                }
            )
        } catch (e: Exception) {
            Diag.log(this, "ERRO updateViewLayout (touchable): ${e.message}")
        }
    }

    private fun refreshLayout() {
        // v1.1.0: chave do código desligada fecha a ilha atual
        // (simulação do botão de teste fica).
        if (!Prefs.otpEnabled(this) &&
            OtpHub.current?.simulated == false
        ) {
            OtpHub.update(null)
        }
        if (!Prefs.notifEnabled(this) &&
            NotifHub.current?.simulated == false
        ) {
            NotifHub.update(null)
        }
        // v1.0.0: idioma pode ter mudado — reposta a notificação
        // do serviço (mesmo ID) já traduzida.
        startForegroundWithNotification()
        val view = islandView ?: return
        // O setter avisa o novo tamanho idle; aqui só reaplica o Y
        // com o ajuste vertical novo (centro preservado). Modo
        // nativo antes da largura: geometria idle já nasce certa.
        view.nativeIdleMode = nativeMode()
        view.pillWidthDp = Prefs.widthDp(this)
        val p = params ?: return
        val density = resources.displayMetrics.density
        p.y = (windowYDp(windowHeightDp) * density).toInt()
        try {
            windowManager?.updateViewLayout(view, p)
        } catch (e: Exception) {
            Diag.log(this, "ERRO updateViewLayout (refresh): ${e.message}")
        }
        view.invalidate()
        Diag.log(
            this,
            "layout atualizado widthDp=${Prefs.widthDp(this)} yDp=${Prefs.yDp(this)} " +
                "nativa=${nativeMode()} espaços/lado=${NativeIsland.idleSpacesPerSide(Prefs.widthDp(this))}"
        )
        // Slider de largura / chave do modo: reposta a idle com os
        // espaços novos (force) ou cancela e volta o overlay.
        applyPrivacyToView()
        refreshEffectiveYielded(animate = false)
        refreshNativeIdle("ajuste/chave mudou", force = true)
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            // Notificação do serviço FORA da tela de bloqueio (pedido
            // dele 19:24; na v0.7.0 ela AINDA apareceu, print 19:49).
            // Canal novo (v3) + lockscreenVisibility secreta +
            // importância mínima; os antigos são apagados pra não
            // sobrar config velha. Só a do FGS — as focus da ilha
            // (cadeado/download/gravador) usam canais próprios.
            // Limite honesto: VISIBILITY_SECRET só suprime em tela
            // de bloqueio SEGURA e o usuário tem a palavra final —
            // no HyperOS, a chave "Mostrar na tela de bloqueio" da
            // categoria pode manter a notificação no keyguard mesmo
            // secreta/MIN. Por isso o nome reconhecível + botão na
            // tela inicial direto nas configurações desta categoria.
            for (oldId in OLD_CHANNEL_IDS) {
                try { nm.deleteNotificationChannel(oldId) } catch (_: Exception) {}
            }
            val channel = NotificationChannel(
                CHANNEL_ID,
                L10n.t(this, "service_channel_name"),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                description = L10n.t(this@IslandService, "service_channel_desc")
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
            nm.createNotificationChannel(channel)
            // Lê de volta o que o sistema guardou de verdade: se o
            // canal já existia com config do usuário/HyperOS, é aqui
            // que aparece (importância/visibilidade reais no log).
            val real = nm.getNotificationChannel(CHANNEL_ID)
            Diag.log(
                this,
                "serviço/notificação: canal=$CHANNEL_ID " +
                    "importância real=${real?.importance} (MIN=" +
                    "${NotificationManager.IMPORTANCE_MIN}) " +
                    "lockscreenVisibility real=${real?.lockscreenVisibility} " +
                    "(SECRET=${Notification.VISIBILITY_SECRET}) " +
                    "badge=${real?.canShowBadge()}"
            )
        }
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, IslandService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification: Notification = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(L10n.t(this, "service_notif_title"))
            .setContentText(L10n.t(this, "service_notif_text"))
            .setContentIntent(openApp)
            .setOngoing(true)
            // Secreta no bloqueio (builder + canal), discreta na
            // shade desbloqueada com o botão Parar funcionando.
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setPriority(Notification.PRIORITY_MIN)
            .addAction(Notification.Action.Builder(null, L10n.t(this, "action_stop"), stop).build())
            .build()
        Diag.log(
            this,
            "serviço/notificação: builder visibility=${notification.visibility} " +
                "(SECRET=${Notification.VISIBILITY_SECRET}) canal=${notification.channelId} " +
                "id=$NOTIF_ID (mesmo ID substitui a antiga)"
        )
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    override fun onDestroy() {
        val stillEnabled = Prefs.islandEnabled(this)
        Diag.log(
            this,
            "vida: onDestroy (ilha nas prefs=" +
                (if (stillEnabled) "LIGADA" else "DESLIGADA") +
                "); idle será cancelada e " +
                if (stillEnabled) "watchdog curto vai ressuscitar"
                else "nada ressuscita (usuário desligou)"
        )
        IslandListenerService.stopRebindWatch()
        musicYield?.stop()
        musicYield = null
        sessionYield?.stop()
        sessionYield = null
        privacyDetector?.stop()
        privacyDetector = null
        NativeYield.onChanged = null
        DownloadHub.onChanged = null
        DownloadHub.onComplete = null
        ScreenRecordHub.onChanged = null
        OtpHub.onChanged = null
        NotifHub.onChanged = null
        MuseHub.onChanged = null
        MuseIsland.cancel(this, "serviço parando")
        musePosted = false
        NotifIsland.cancel(this, "serviço parando")
        notifPosted = false
        notifPillHold = false
        OtpIsland.cancel(this, "serviço parando")
        otpPosted = false
        otpPillHold = false
        ScreenRecordIsland.cancel(this, "serviço parando")
        recorderPosted = false
        recorderPillHold = false
        simulatedRecord = null
        DownloadIsland.cancel(this, "serviço parando")
        nativeDownloadPosted = false
        downloadCheckActive = false
        downloadPillHold = false
        uiHandler.removeCallbacksAndMessages(null)
        NativeIsland.cancel(this, "serviço parando")
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try { unregisterReceiver(receiver) } catch (_: Exception) {}
            receiverRegistered = false
        }
        islandView?.let { view ->
            try { windowManager?.removeView(view) } catch (_: Exception) {}
        }
        islandView = null
        isRunning = false
        Diag.log(this, "vida: serviço destruído")
        // Morte sem o usuário desligar (HyperOS/bateria/recentes):
        // checagem curta ressuscita. Desligamento pelo toggle/Parar
        // grava false antes e cancela o watchdog, então não volta.
        if (stillEnabled && Settings.canDrawOverlays(this)) {
            IslandWatchdog.scheduleSoon(this, "serviço destruído com ilha ligada")
        }
        super.onDestroy()
    }
}
