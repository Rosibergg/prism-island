package com.prismisland.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Hub do yielding: regras A/B (v0.4.1, mídia classificada na
 * v0.4.2; regra C REMOVIDA na v0.4.3), NÃO é mais OR puro.
 *
 * História: a v0.3 detectava a HyperIsland só via listener e a música
 * dele passou batido com tudo ativado. A v0.4 somou o sinal de áudio em
 * OR — e o teste no POCO (vídeo 18:11) mostrou o falso positivo: com um
 * vídeo em PiP tocando (stream de jogo), o áudio de mídia ficou ativo,
 * o listener conectado reportou "nenhuma ilha/mídia ativa" e mesmo
 * assim a pílula sumiu e não voltou. Qualquer áudio escondia, mesmo
 * sem HyperIsland nenhuma.
 *
 * Regra da v0.4.1 — esconde só se:
 * - (A) listener detecta ilha focus de outro app ou MÚSICA
 *   TOCANDO (v1.4.8: pausada nunca esconde, sem janela de
 *   10s — log dele 09:54, Spotify pausado oscilava); ou
 * - (B) áudio tocando E existe notificação de MÚSICA presente que o
 *   listener não classificou como tocando (estado desconhecido ou
 *   pausada fora da janela) — cobre a música que o listener enxerga
 *   mas não classifica.
 * Áudio sozinho NUNCA esconde — nem com listener conectado, nem
 * desconectado, nem sem acesso. A antiga regra C (áudio + listener
 * desconectado = esconde) foi REMOVIDA na v0.4.3: o log dele (print
 * 18:24, PiP do YouTube tocando) provou o estrago — acesso ativado mas
 * listener não conectado (efeito das atualizações seguidas no
 * HyperOS), classificação música/vídeo nem entrava, e a regra C
 * escondia a pílula pra qualquer som. Sem listener a pílula
 * simplesmente FICA (música pode sobrepor até o listener voltar —
 * melhor que sumir no vídeo). Volta ~700ms depois que a regra desligar
 * (anti-piscar). AUTH/OPEN de desbloqueio têm prioridade (IslandView
 * só esconde em IDLE/download). Log/status nomeiam a regra aplicada.
 *
 * v0.4.2: a mídia que alimenta A/B já vem classificada do listener
 * (MediaClassifier) — só MÚSICA conta. TLN+/YouTube (vídeo em PiP ou
 * tela cheia) e mídia ambígua nunca escondem; o detalhe ignorado vai
 * pro status pra explicar a pílula visível com áudio tocando.
 *
 * v0.4.4: a regra A também é alimentada pela SESSÃO DE MÍDIA
 * (MediaSessionYieldDetector, via MediaSessionManager), que só exige
 * o acesso às notificações ativado na lista do sistema — não o
 * listener bound. No HyperOS dele o listener não conectava mesmo com
 * acesso ativado e rebind periódico (log 18:31, v0.4.3), e a música
 * ficava sobreposta; agora música TOCANDO esconde
 * pela sessão, com o listener conectado ou não. Listener segue pra
 * ilha focus de outro app e download; sinais se somam sem duplicar.
 *
 * v0.5.0 — TIMING: esconder só quando a ilha da música aparece, não
 * no play. Pedido dele (print do Deezer, 18:43): "quando eu aperto
 * no play da música, a pílula já some; ela é pra sumir só quando a
 * pílula da música aparecer". Dentro do app de música a HyperIsland
 * ainda não surgiu (o HyperOS suprime a ilha de mídia com o próprio
 * app em primeiro plano; ela aparece ao sair do app), e a detecção
 * por sessão escondia no instante do play. Não há API pública do
 * SystemUI avisando que a ilha renderizou — a Permanent Island do
 * HyperBridge cede sincronizada porque ela mesma é notificação
 * focus nativa e quem morpha é o SystemUI. Aproximação aqui, um
 * "portão" (gate) sobre o desejo de esconder por música:
 * - ilha focus detectada pelo listener (miui.focus.param) = a ilha
 *   apareceu de verdade -> esconde na hora, sem portão;
 * - com o acesso opcional ao uso (UsageStats, passo 6): enquanto o
 *   app de música está em primeiro plano, a pílula FICA; saiu dele
 *   (primeiro plano mudou), esconde — é quando a ilha surge. Voltar
 *   pro app de música fecha o portão e a pílula reaparece;
 * - sem o acesso ao uso: atraso calibrado de 3s após o play antes
 *   de esconder (fallback honesto: não some no play, mas se ele
 *   ficar dentro do Deezer a pílula some após o atraso mesmo sem
 *   ilha; o passo 6 é o caminho exato).
 * Pausar dentro do app nunca esconde (o desejo morre antes do
 * portão abrir). Vídeo/ambígua seguem nunca escondendo.
 *
 * v0.5.1 — SEM passo 6, música NÃO esconde mais. Prints dele
 * (18:48 pausado/pílula cinza, 18:49 tocando/pílula sumiu dentro do
 * Deezer, ~10s entre eles): o atraso de 3s da v0.5.0 fazia a pílula
 * sumir dentro do Deezer mesmo sem ilha da música — exatamente o
 * que ele pediu pra NÃO acontecer ("só some quando a pílula da
 * música aparecer"). Sem acesso ao uso não há como saber se ele
 * saiu do app, então qualquer atraso é chute que viola o pedido
 * dentro do app. Decisão: sem passo 6, o portão só abre com ilha
 * focus detectada pelo listener (sinal direto da ilha na tela);
 * música tocando sozinha segura a pílula visível. Trade-off
 * honesto: fora do Deezer, sem passo 6 e sem listener conectado, a
 * pílula pode sobrepor a ilha da música — por isso status/tela
 * inicial gritam que o passo 6 é necessário pra sincronia, e o log
 * avisa uma vez por sessão de música. Com o passo 6, regra da
 * v0.5.0 intacta (fica no app, cede ao sair, reaparece ao voltar).
 */
object NativeYield {
    @Volatile
    var audioActive: Boolean = false
        private set

    @Volatile
    var listenerConnected: Boolean = false
        private set

    @Volatile
    var listenerAccessEnabled: Boolean = false
        private set

    @Volatile
    var listenerFocusActive: Boolean = false
        private set

    @Volatile
    var listenerMediaActive: Boolean = false
        private set

    /**
     * MÚSICA presente com estado DESCONHECIDO pelo listener
     * (v1.3.10: só ela conta na regra B com áudio). Pausada
     * sabida vai pra [listenerMusicPausedKnown].
     */
    @Volatile
    var listenerMediaPresent: Boolean = false
        private set

    /** Música sabidamente pausada (listener): nunca esconde (v1.4.8). */
    @Volatile
    var listenerMusicPausedKnown: Boolean = false
        private set

    /** getActiveSessions funcionou (acesso ativado na lista do sistema). */
    @Volatile
    var sessionAvailable: Boolean = false
        private set

    /** Música TOCANDO, pela sessão de mídia (v1.4.8: pausada nunca). */
    @Volatile
    var sessionMusicActive: Boolean = false
        private set

    /** Música presente com estado desconhecido, pela sessão (regra B). */
    @Volatile
    var sessionMusicPresent: Boolean = false
        private set

    /** Música sabidamente pausada (sessão): nunca esconde (v1.4.8). */
    @Volatile
    var sessionMusicPausedKnown: Boolean = false
        private set

    /** Gravador de tela ativo (v1.3.8): cápsula do sistema presente. */
    @Volatile
    var recorderActive: Boolean = false
        private set

    /** Yielding efetivo (já com o delay de retorno de 700ms aplicado). */
    @Volatile
    var isActive: Boolean = false
        private set

    /** Regra/motivo legível do estado atual (escondida ou visível). */
    @Volatile
    var activeSource: String = "nenhuma ilha/mídia ativa"
        private set

    @Volatile
    var onChanged: ((Boolean, String) -> Unit)? = null

    private var appCtx: Context? = null
    private val handler = Handler(Looper.getMainLooper())
    private var returnScheduled = false
    private var listenerDetail: String = "listener: nenhuma ilha/mídia ativa"
    private var mediaPresentDetail: String = ""
    private var ignoredMediaDetail: String = ""
    private var sessionDetail: String = "sessão de mídia: nenhuma música ativa"
    private var sessionPresentDetail: String = ""
    private var sessionIgnoredDetail: String = ""
    private var listenerMusicPkg: String = ""
    private var sessionMusicPkg: String = ""

    // Portão de timing da música (v0.5.0): o desejo de esconder por
    // música só vira esconder de verdade quando a ilha da música
    // aparece — ilha focus detectada, saída do app de música
    // (UsageStats) ou atraso calibrado sem o acesso ao uso.
    private var musicSinceMs: Long = 0L
    private var musicGateReleased: Boolean = false
    private var musicGateReason: String = ""
    private var lastForegroundPkg: String? = null
    private var gatePollScheduled: Boolean = false
    // v0.5.1: sem passo 6 o portão fica fechado; aviso no log uma
    // vez por sessão de música + motivo legível pro status.
    private var musicHeldNoAccess: Boolean = false
    private var musicNoAccessWarned: Boolean = false

    private val gatePollRunnable = Runnable {
        synchronized(this) {
            gatePollScheduled = false
            recomputeLocked()
        }
    }

    private val returnRunnable = Runnable {
        synchronized(this) {
            returnScheduled = false
            val (desired, reason) = desiredLocked()
            if (!desired && isActive) {
                isActive = false
                activeSource = reason
                log("yielding: pílula voltou ($reason)")
                onChanged?.invoke(false, reason)
            }
        }
    }

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
    }

    private fun log(msg: String) {
        appCtx?.let { Diag.log(it, msg) }
    }

    /** Sinais crus, pra status/log sem contradição com a regra. */
    fun signalsLabel(): String =
        "áudio=${if (audioActive) "tocando" else "silêncio"}, " +
            "listener=" + when {
                listenerConnected -> "conectado"
                listenerAccessEnabled -> "desconectado (acesso ativado)"
                else -> "sem acesso"
            } + ", " +
            "ilha/música do listener=" +
            when {
                listenerFocusActive || listenerMediaActive -> "ativa"
                listenerMediaPresent -> "música presente (estado desconhecido)"
                listenerMusicPausedKnown -> "música pausada sabida (nunca esconde)"
                ignoredMediaDetail.isNotEmpty() -> "só vídeo/ambígua (ignorada)"
                else -> "nenhuma"
            } + ", " +
            "sessão de mídia=" +
            when {
                sessionMusicActive -> "música ativa"
                sessionMusicPresent -> "música presente (estado desconhecido)"
                sessionMusicPausedKnown -> "música pausada sabida (nunca esconde)"
                sessionIgnoredDetail.isNotEmpty() -> "só vídeo/ambígua (ignorada)"
                sessionAvailable -> "nenhuma música"
                else -> "indisponível (sem acesso no passo 5)"
            } + ", " +
            "gravador=" + (if (recorderActive) "ativo" else "não") + ", " +
            "primeiro plano=" + (lastForegroundPkg ?: "desconhecido " +
                "(SEM acesso ao uso — passo 6 necessário pra " +
                "sincronia da música)")

    fun statusLabel(): String =
        if (isActive) "pílula escondida ($activeSource)"
        else "pílula visível ($activeSource)"

    fun setRecorderActive(value: Boolean) {
        synchronized(this) {
            if (recorderActive == value) return
            recorderActive = value
            log("yielding: gravador ${if (value) "ativo" else "saiu"} " +
                "[${signalsLabel()}]")
            recomputeLocked()
        }
    }

    fun setAudio(value: Boolean, detail: String) {
        synchronized(this) {
            if (audioActive == value) return
            audioActive = value
            log("yielding/sinal: $detail [${signalsLabel()}]")
            recomputeLocked()
        }
    }

    fun setListenerConnected(value: Boolean) {
        synchronized(this) {
            if (listenerConnected == value) return
            listenerConnected = value
            if (value) listenerAccessEnabled = true
            recomputeLocked()
        }
    }

    fun setListenerAccessEnabled(value: Boolean) {
        synchronized(this) {
            if (listenerAccessEnabled == value) return
            listenerAccessEnabled = value
            recomputeLocked()
        }
    }

    fun setListenerState(
        focusActive: Boolean,
        mediaActive: Boolean,
        mediaPresent: Boolean,
        mediaPausedKnown: Boolean = false,
        detail: String,
        presentDetail: String,
        ignoredDetail: String,
        musicPkg: String = ""
    ) {
        synchronized(this) {
            listenerFocusActive = focusActive
            listenerMediaActive = mediaActive
            listenerMediaPresent = mediaPresent
            listenerMusicPausedKnown = mediaPausedKnown
            listenerDetail = detail
            mediaPresentDetail = presentDetail
            ignoredMediaDetail = ignoredDetail
            listenerMusicPkg = musicPkg
            recomputeLocked()
        }
    }

    /** Estado da detecção por sessão de mídia (v0.4.4). */
    fun setSessionState(
        available: Boolean,
        musicActive: Boolean,
        musicPresent: Boolean,
        musicPausedKnown: Boolean = false,
        detail: String,
        presentDetail: String,
        ignoredDetail: String,
        musicPkg: String = ""
    ) {
        synchronized(this) {
            sessionAvailable = available
            sessionMusicActive = musicActive
            sessionMusicPresent = musicPresent
            sessionMusicPausedKnown = musicPausedKnown
            sessionDetail = detail
            sessionPresentDetail = presentDetail
            sessionIgnoredDetail = ignoredDetail
            sessionMusicPkg = musicPkg
            recomputeLocked()
        }
    }

    /** Desejo de esconder por música (antes do portão de timing). */
    private fun musicDesiredLocked(): Boolean =
        listenerMediaActive || sessionMusicActive ||
            // Regra B: áudio + presença de estado DESCONHECIDO.
            // v1.3.10 (caminho B): pausada SABIDA fora da janela
            // não entra aqui — Deezer pausado sem fechar + play
            // no YouTube escondia a pílula enquanto o vídeo
            // tocasse (áudio era do vídeo, expireGhostYielding
            // exige silêncio e nunca expirava).
            (audioActive && (listenerMediaPresent || sessionMusicPresent)) ||
            // v1.4.8 (log dele 09:54): música PAUSADA sabida
            // NUNCA deseja esconder — nem com gravador (a regra
            // v1.3.8 pausada+gravador saiu). Com gravador só
            // conta presença de estado DESCONHECIDO; tocando
            // segue pela regra A + portão da ilha do sistema.
            (recorderActive &&
                (listenerMediaPresent || sessionMusicPresent))

    private fun musicPkgLocked(): String =
        sessionMusicPkg.ifEmpty { listenerMusicPkg }

    /**
     * Atualiza o portão de timing (v0.5.0). Chamado a cada recompute
     * e pelo polling do portão enquanto há música desejando esconder.
     * Retorna true se o portão está aberto (pode esconder).
     */
    private fun updateMusicGateLocked(): Boolean {
        if (!musicDesiredLocked()) {
            if (musicSinceMs != 0L) {
                log("yielding/timing: música parou de desejar esconder " +
                    "(pausou/fechou) — portão resetado, pílula fica/volta")
            }
            musicSinceMs = 0L
            musicGateReleased = false
            musicGateReason = ""
            musicHeldNoAccess = false
            musicNoAccessWarned = false
            return false
        }
        val now = System.currentTimeMillis()
        val pkg = musicPkgLocked()
        if (musicSinceMs == 0L) {
            musicSinceMs = now
            log("yielding/timing: play de música detectado " +
                "(${pkg.ifEmpty { "pacote desconhecido" }}) — pílula " +
                "SEGURADA até a ilha da música aparecer")
        }
        // Ilha focus de verdade = a ilha apareceu: abre na hora.
        if (listenerFocusActive) {
            musicHeldNoAccess = false
            if (!musicGateReleased) {
                musicGateReleased = true
                musicGateReason = "ilha focus detectada pelo listener"
                log("yielding/timing: ilha da música detectada " +
                    "(focus) — pílula cede agora")
            }
            return true
        }
        // v1.3.8 (vídeo dele 22:51: Deezer tocando + gravador,
        // pílula duplicada com a cápsula do sistema): com o
        // gravador ativo a cápsula do HyperOS JÁ está na tela,
        // então o portão de timing não segura nada — música
        // tocando + gravador = yielding total imediato, mesmo
        // dentro do app de música. Uma ilha só: a do sistema.
        // Volta quando a música pausar/sair ou o gravador parar
        // (aí o portão normal reassume).
        if (recorderActive) {
            musicHeldNoAccess = false
            if (!musicGateReleased) {
                musicGateReleased = true
                musicGateReason = "música + gravador do sistema " +
                    "presente — yielding total, uma ilha só"
                log("yielding: música tocando com gravador ativo " +
                    "— cede já, sem duplicar com a cápsula do sistema")
            }
            return true
        }
        val ctx = appCtx
        if (ctx != null && ForegroundApp.hasAccess(ctx)) {
            musicHeldNoAccess = false
            val fg = ForegroundApp.currentPackage(ctx)
            if (fg != lastForegroundPkg) {
                log("yielding/timing: primeiro plano mudou " +
                    "${lastForegroundPkg ?: "?"} -> ${fg ?: "transição"}")
                lastForegroundPkg = fg
            }
            val inMusicApp = fg != null && pkg.isNotEmpty() && fg == pkg
            if (inMusicApp) {
                if (musicGateReleased) {
                    musicGateReleased = false
                    musicGateReason = ""
                    log("yielding/timing: voltou pro app de música " +
                        "($pkg) — ilha some, pílula reaparece")
                }
                return false
            }
            if (fg != null && !musicGateReleased) {
                musicGateReleased = true
                musicGateReason = "saiu do app de música " +
                    "(primeiro plano: $fg) — ilha da música aparece"
                log("yielding/timing: saiu do app de música " +
                    "($pkg -> $fg) — pílula cede pra ilha da música")
            }
            // fg == null é transição entre apps: mantém o estado
            // anterior até o próximo RESUMED decidir.
            return musicGateReleased
        }
        // v0.5.1: SEM acesso ao uso, música tocando NÃO esconde —
        // nem após atraso. O atraso de 3s da v0.5.0 sumia com a
        // pílula dentro do Deezer mesmo sem ilha (prints 18:48/
        // 18:49), violando o "só some quando a pílula da música
        // aparecer". Sem saber o app em primeiro plano, só a ilha
        // focus do listener (acima) abre o portão. Se o portão já
        // estava aberto (acesso revogado no meio, ilha focus que
        // saiu), fecha: sem sinal da ilha, a pílula volta.
        if (musicGateReleased) {
            musicGateReleased = false
            musicGateReason = ""
            log("yielding/timing: sem acesso ao uso e sem ilha " +
                "focus — portão fechado, pílula volta/fica")
        }
        musicHeldNoAccess = true
        if (!musicNoAccessWarned) {
            musicNoAccessWarned = true
            log("yielding/timing: música tocando mas SEM acesso ao " +
                "uso (passo 6) — pílula SEGURADA visível; ela só " +
                "cede com ilha focus do listener ou ativando o " +
                "passo 6 (sincronia com a saída do app de música). " +
                "Fora do app ela pode sobrepor a ilha da música " +
                "até o passo 6 ser ativado")
        }
        return false
    }

    private fun scheduleGatePollLocked() {
        if (gatePollScheduled) return
        if (!musicDesiredLocked() && !listenerFocusActive) return
        gatePollScheduled = true
        handler.postDelayed(gatePollRunnable, GATE_POLL_MS)
    }

    /** (esconder?, regra/motivo) a partir dos sinais atuais. */
    private fun desiredLocked(): Pair<Boolean, String> {
        // Vídeo/ambígua ignorada, de qualquer fonte (listener ou sessão).
        val ignoredDetail = ignoredMediaDetail.ifEmpty { sessionIgnoredDetail }
        val musicDetail = when {
            listenerMediaActive -> "regra A: $listenerDetail"
            sessionMusicActive -> "regra A: $sessionDetail"
            recorderActive &&
                (listenerMediaPresent || sessionMusicPresent) ->
                "música presente (estado desconhecido) + gravador (" +
                    mediaPresentDetail.ifEmpty { sessionPresentDetail } +
                    ") — uma ilha só, a do sistema"
            else -> "regra B: áudio tocando + música presente (" +
                mediaPresentDetail.ifEmpty { sessionPresentDetail } +
                ") sem classificar tocando"
        }
        return when {
            // Ilha focus = ilha de verdade na tela: cede na hora,
            // sem portão de timing.
            listenerFocusActive ->
                true to "regra A: $listenerDetail"
            // v0.5.0: música só esconde com o portão aberto (ilha
            // apareceu / saiu do app / atraso vencido). No play
            // dentro do Deezer a pílula fica.
            musicDesiredLocked() && musicGateReleased &&
                appCtx?.let { Prefs.musicYieldEnabled(it) } != false ->
                true to "$musicDetail — $musicGateReason"
            musicDesiredLocked() &&
                appCtx?.let { Prefs.musicYieldEnabled(it) } == false ->
                false to "música tocando, mas yielding de música " +
                    "desligado em Recursos — pílula fica"
            musicDesiredLocked() && musicHeldNoAccess ->
                false to "música tocando, mas SEM acesso ao uso " +
                    "(passo 6) — pílula segurada visível (v0.5.1: " +
                    "sem passo 6 ela só cede se o listener detectar " +
                    "a ilha focus; ativa o passo 6 pra ela sumir ao " +
                    "sair do app de música, quando a ilha aparece)"
            musicDesiredLocked() ->
                false to "música tocando, mas a ilha da música ainda " +
                    "não apareceu — pílula segurada (timing v0.5.0; " +
                    "some ao sair do app de música" +
                    (if (lastForegroundPkg != null)
                        ", primeiro plano: $lastForegroundPkg" else "") +
                    ")"
            // v1.3.10: pausada sabida + áudio de outra fonte
            // (YouTube) — pílula fica, nomeado no log/status.
            audioActive &&
                (listenerMusicPausedKnown || sessionMusicPausedKnown) ->
                false to "música pausada sabida presente, mas o " +
                    "áudio é de outra fonte — pílula fica (v1.3.10)"
            audioActive && ignoredDetail.isNotEmpty() ->
                false to "áudio tocando, mas $ignoredDetail — pílula fica"
            // v0.4.3: SEM regra C. Áudio sozinho nunca esconde, mesmo com
            // o listener desconectado/sem acesso — era ela que sumia com
            // a pílula no PiP quando o listener não conectava após update.
            audioActive && !listenerConnected ->
                false to "áudio tocando, mas listener " +
                    (if (listenerAccessEnabled) "desconectado (acesso ativado)"
                    else "sem acesso") +
                    " e nenhuma música na sessão de mídia — áudio sozinho " +
                    "nunca esconde (regra C removida na 0.4.3), pílula " +
                    "fica; download/ilha focus voltam quando o listener " +
                    "conectar"
            audioActive ->
                false to "áudio tocando sem música/ilha detectada " +
                    "(PiP/vídeo/jogo) — pílula fica"
            listenerMediaPresent || sessionMusicPresent ||
                listenerMusicPausedKnown || sessionMusicPausedKnown ->
                false to "música pausada presente — nunca esconde " +
                    "(v1.4.8), pílula fica"
            ignoredDetail.isNotEmpty() ->
                false to "$ignoredDetail — pílula fica"
            else -> false to "nenhuma ilha/mídia ativa"
        }
    }

    private fun recomputeLocked() {
        updateMusicGateLocked()
        scheduleGatePollLocked()
        val (desired, reason) = desiredLocked()
        if (desired) {
            handler.removeCallbacks(returnRunnable)
            returnScheduled = false
            if (!isActive) {
                isActive = true
                activeSource = reason
                log("yielding: pílula escondida ($reason) [${signalsLabel()}]")
                onChanged?.invoke(true, reason)
            } else if (activeSource != reason) {
                activeSource = reason
                log("yielding: segue escondida, agora $reason [${signalsLabel()}]")
            }
        } else if (isActive && !returnScheduled) {
            returnScheduled = true
            log("yielding: regra desligou ($reason), pílula volta em 700ms")
            handler.postDelayed(returnRunnable, RETURN_DELAY_MS)
        } else if (!isActive) {
            activeSource = reason
        }
    }

    // v1.3.9 (print dele 23:05: pílula sumiu do nada no
    // YouTube, desbloqueado, sem música/gravador): yielding
    // preso por sessão/listener fantasma — sinal de música
    // velho segurando o desejo de esconder sem ilha focus
    // real, sem áudio e sem gravador. Sustentado por >2,5s
    // nessas condições, expira: pílula volta em <5s pela
    // vigia. Música de verdade tocando tem áudio; ilha de
    // verdade tem focus; pausada+gravador tem gravador —
    // nenhum desses é tocado.
    private var ghostSinceMs: Long = 0L

    // v1.4.6: force=true pula a folga de 2,5s — usado só na
    // verificação pós-desbloqueio (<=1s), onde yielding ativo
    // sem focus/áudio/gravador é fantasma por definição (ilha
    // de música de verdade tem focus ou áudio tocando).
    fun expireGhostYielding(force: Boolean = false): Boolean {
        synchronized(this) {
            val ghost = isActive && !listenerFocusActive &&
                !audioActive && !recorderActive
            if (!ghost) {
                ghostSinceMs = 0L
                return false
            }
            val now = System.currentTimeMillis()
            if (!force && ghostSinceMs == 0L) {
                ghostSinceMs = now
                return false
            }
            if (!force && now - ghostSinceMs < 2_500L) return false
            ghostSinceMs = 0L
            isActive = false
            returnScheduled = false
            handler.removeCallbacks(returnRunnable)
            musicSinceMs = 0L
            musicGateReleased = false
            musicGateReason = ""
            activeSource = "yielding fantasma expirado (sem focus real)"
            log(
                "vida: yielding preso expirado — sem focus real, " +
                    "sem audio, sem gravador (sessao/listener " +
                    "fantasma provavel) [${signalsLabel()}]"
            )
            onChanged?.invoke(false, activeSource)
            return true
        }
    }

    const val RETURN_DELAY_MS = 250L

    /** Polling do portão (primeiro plano) com música ativa. */
    const val GATE_POLL_MS = 150L
}

/**
 * Sinal A do yielding: áudio de mídia tocando, via AudioManager, sem
 * permissão nenhuma.
 *
 * - registerAudioPlaybackCallback (API 26+): avisa quando uma reprodução
 *   começa/para. Música = AudioAttributes com USAGE_MEDIA ou
 *   CONTENT_TYPE_MUSIC (Spotify/YouTube/player entram; jogo USAGE_GAME,
 *   toque, alarme e chamada ficam fora).
 * - Polling leve de fallback (2s) com getActivePlaybackConfigurations()
 *   + isMusicActive() caso o callback perca algo na ROM dele.
 *
 * Limites: pausa vira silêncio — o sinal desliga depois de ~4s de
 * silêncio (o hub soma os 700ms de retorno). Este sinal sozinho NÃO
 * esconde a pílula em hipótese nenhuma (regra C removida na v0.4.3):
 * vídeo em PiP/jogo com áudio mantém a pílula visível, com o listener
 * conectado, desconectado ou sem acesso. O áudio só esconde junto de
 * notificação de MÚSICA presente (regra B, mídia já classificada —
 * vídeo/ambígua não conta, v0.4.2).
 */
class MusicYieldDetector(private val ctx: Context) {

    // Handler próprio: o IslandService usa removeCallbacksAndMessages(null)
    // no handler dele, e isso não pode matar o polling/retorno daqui.
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager =
        ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var started = false
    private var playing = false
    private var silenceScheduled = false

    private val callback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(
            configs: MutableList<AudioPlaybackConfiguration>?
        ) {
            evaluate("callback de áudio")
        }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!started) return
            evaluate("polling")
            handler.postDelayed(this, POLL_MS)
        }
    }

    private val silenceRunnable = Runnable {
        silenceScheduled = false
        if (!playing) {
            NativeYield.setAudio(false, "áudio: silêncio confirmado")
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            audioManager.registerAudioPlaybackCallback(callback, handler)
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO registerAudioPlaybackCallback: ${e.message} (só polling)")
        }
        Diag.log(ctx, "yielding/áudio: detector iniciado (AudioManager, sem permissão)")
        evaluate("início do serviço")
        handler.postDelayed(poll, POLL_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            audioManager.unregisterAudioPlaybackCallback(callback)
        } catch (_: Exception) {
        }
        handler.removeCallbacks(poll)
        handler.removeCallbacks(silenceRunnable)
        silenceScheduled = false
        playing = false
        NativeYield.setAudio(false, "áudio: detector parado")
    }

    private fun isMediaPlaying(): Boolean {
        val configs = try {
            audioManager.activePlaybackConfigurations ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        val media = configs.any { config ->
            val attrs = config.audioAttributes
            attrs.usage == AudioAttributes.USAGE_MEDIA ||
                attrs.contentType == AudioAttributes.CONTENT_TYPE_MUSIC
        }
        if (media) return true
        // Fallback: ROM que não expõe as configurações, mas o stream de
        // música está ativo. Com configurações presentes e nenhuma de
        // mídia (ex.: jogo), isMusicActive sozinho NÃO conta.
        return configs.isEmpty() && audioManager.isMusicActive
    }

    private fun evaluate(reason: String) {
        val nowPlaying = isMediaPlaying()
        if (nowPlaying == playing) return
        playing = nowPlaying
        if (nowPlaying) {
            handler.removeCallbacks(silenceRunnable)
            silenceScheduled = false
            Diag.log(ctx, "yielding/áudio: mídia tocando ($reason)")
            NativeYield.setAudio(true, "áudio de mídia tocando")
        } else {
            Diag.log(
                ctx,
                "yielding/áudio: mídia parou ($reason), " +
                    "sinal desliga em ~${SILENCE_MS / 1000}s se seguir silêncio"
            )
            if (!silenceScheduled) {
                silenceScheduled = true
                handler.postDelayed(silenceRunnable, SILENCE_MS)
            }
        }
    }

    companion object {
        const val POLL_MS = 2_000L
        const val SILENCE_MS = 4_000L
    }
}
