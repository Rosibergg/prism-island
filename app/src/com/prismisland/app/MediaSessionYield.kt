package com.prismisland.app

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper

/**
 * Detecção de música por SESSÃO DE MÍDIA (v0.4.4), sem depender do
 * listener conectado.
 *
 * Evidência (print do log dele, 2026-12-20 18:31, v0.4.3): a regra C
 * removida funcionou (vídeo não esconde mais), mas com música tocando
 * a pílula ficou sobreposta à HyperIsland. O log repetia "listener:
 * acesso ativado mas não conectado, pedi rebind (tentativa 3/4/6...)"
 * — no HyperOS dele o listener não conecta mesmo com o acesso
 * ativado e rebind periódico, e o yielding da música dependia dele.
 *
 * `MediaSessionManager.getActiveSessions(component)` exige o acesso
 * às notificações ATIVADO na lista do sistema (passo 5) para o
 * componente do nosso listener — não exige o listener bound/conectado.
 * Então, a partir do IslandService, enxergamos as sessões ativas dos
 * outros apps (pacote, playbackState, metadata) mesmo com o listener
 * desconectado. Polling leve (1,5s) + callback de sessões ativas.
 *
 * Cada sessão é classificada com o MediaClassifier existente:
 * - MÚSICA TOCANDO -> yielding pode esconder (regra A, fonte
 *   "sessão de mídia", ainda pelo portão da ilha do sistema).
 *   v1.4.8 (log dele 09:54, Spotify pausado): PAUSADA NUNCA
 *   esconde, sem janela de 10s — a janela escondia ao trocar
 *   de app, o yielding fantasma expirava, a pílula voltava e o
 *   ciclo repetia (WhatsApp/home oscilando).
 * - VÍDEO (TLN+, YouTube...) ou AMBÍGUA -> ignorada, nunca esconde;
 * - MÚSICA com estado desconhecido (sem playbackState) -> presença
 *   pra regra B (áudio + música presente). Música sabidamente pausada
 *   fora da janela NÃO vira presença: se há áudio tocando, ele é de
 *   outra coisa (ex.: vídeo), e esconder repetiria o bug do PiP.
 * Áudio sozinho continua nunca escondendo (regra C removida na
 * v0.4.3). O listener segue cuidando de ilha focus de outro app e do
 * download; se ele conectar, os sinais se somam no hub sem duplicar
 * (booleanos, detalhe do listener tem precedência no log).
 */
class MediaSessionYieldDetector(private val ctx: Context) {

    // Handler próprio, igual ao detector de áudio: o IslandService usa
    // removeCallbacksAndMessages(null) no handler dele.
    private val handler = Handler(Looper.getMainLooper())
    private val sessionManager =
        ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val listenerComponent =
        ComponentName(ctx, IslandListenerService::class.java)

    private var started = false
    private var sessionsListenerAdded = false

    /** null = ainda não sabe; true/false = última leitura das sessões. */
    private var available: Boolean? = null

    private class Entry(
        var playing: Boolean,
        var signature: String
    )

    private val entries = mutableMapOf<String, Entry>()

    private val sessionsChangedListener =
        MediaSessionManager.OnActiveSessionsChangedListener {
            evaluate("sessões ativas mudaram")
        }

    private val poll = object : Runnable {
        override fun run() {
            if (!started) return
            evaluate("polling")
            handler.postDelayed(this, POLL_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        Diag.log(
            ctx,
            "sessões de mídia: detector iniciado (MediaSessionManager, " +
                "não depende do listener conectado)"
        )
        evaluate("início do serviço")
        handler.postDelayed(poll, POLL_MS)
    }

    fun stop() {
        if (!started) return
        started = false
        handler.removeCallbacks(poll)
        if (sessionsListenerAdded) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(
                    sessionsChangedListener
                )
            } catch (_: Exception) {
            }
            sessionsListenerAdded = false
        }
        entries.clear()
        available = null
        NativeYield.setSessionState(
            available = false, musicActive = false, musicPresent = false,
            detail = "sessão de mídia: detector parado",
            presentDetail = "", ignoredDetail = ""
        )
    }

    private fun tryAddSessionsListener() {
        if (sessionsListenerAdded) return
        try {
            sessionManager.addOnActiveSessionsChangedListener(
                sessionsChangedListener, listenerComponent, handler
            )
            sessionsListenerAdded = true
        } catch (e: SecurityException) {
            // Sem acesso na lista do sistema: o polling tenta de novo e
            // o evaluate loga a indisponibilidade uma vez só.
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO addOnActiveSessionsChangedListener: ${e.message}")
        }
    }

    private fun evaluate(reason: String) {
        if (!started) return
        val controllers = try {
            sessionManager.getActiveSessions(listenerComponent)
        } catch (e: SecurityException) {
            if (available != false) {
                available = false
                entries.clear()
                Diag.log(
                    ctx,
                    "sessões de mídia: INDISPONÍVEIS (${e.message}) — o " +
                        "acesso às notificações precisa estar ativado na " +
                        "lista do sistema (passo 5); sem ele, música não " +
                        "cede e a pílula fica (áudio sozinho nunca esconde)"
                )
                NativeYield.setSessionState(
                    available = false, musicActive = false,
                    musicPresent = false,
                    detail = "sessão de mídia: indisponível (sem acesso " +
                        "às notificações na lista do sistema, passo 5)",
                    presentDetail = "", ignoredDetail = ""
                )
            }
            return
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO getActiveSessions: ${e.message}")
            return
        }

        if (available != true) {
            available = true
            Diag.log(
                ctx,
                "sessões de mídia: acesso OK (${controllers.size} " +
                    "sessão(ões) ativa(s), $reason) — música é detectada " +
                    "pela sessão, sem depender do listener conectado"
            )
            tryAddSessionsListener()
        }

        // Uma entrada por pacote: se houver mais de uma sessão do mesmo
        // app, a que está tocando manda.
        val byPkg = mutableMapOf<String, MediaController>()
        for (controller in controllers) {
            val pkg = controller.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val current = byPkg[pkg]
            if (current == null ||
                (isPlaying(controller) && !isPlaying(current))
            ) {
                byPkg[pkg] = controller
            }
        }

        var musicActive = false
        var musicDetail = ""
        var musicPresentDetail = ""
        var musicPausedDetail = ""
        var ignoredDetail = ""
        var musicPkg = ""

        val seen = mutableSetOf<String>()
        for ((pkg, controller) in byPkg) {
            seen.add(pkg)
            val state = controller.playbackState
            val metadata = controller.metadata
            val classification =
                MediaClassifier.classify(ctx, pkg, metadata, null)
            val playing = isPlayingState(state)
            val paused = state?.state == PlaybackState.STATE_PAUSED
            val stateLabel = when {
                playing -> "TOCANDO"
                paused -> "PAUSADA"
                state == null -> "sem estado"
                else -> "estado ${state.state}"
            }
            val title = metadata
                ?.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }
            val artist = metadata
                ?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }

            val entry = entries.getOrPut(pkg) {
                Entry(playing = playing, signature = "")
            }
            entry.playing = playing

            val signature = "$stateLabel|${classification.kind}|" +
                "${title.orEmpty()}|${artist.orEmpty()}"
            if (entry.signature != signature) {
                entry.signature = signature
                Diag.log(
                    ctx,
                    "sessão de mídia: $pkg $stateLabel, " +
                        classification.describe(pkg) +
                        (title?.let { ", título=\"${it.take(40)}\"" } ?: "") +
                        (artist?.let { ", artista=\"${it.take(30)}\"" } ?: "") +
                        when (classification.kind) {
                            MediaKind.MUSIC ->
                                " — música detectada; pílula segurada " +
                                    "até a ilha da música aparecer " +
                                    "(timing v0.5.0)"
                            MediaKind.VIDEO ->
                                " — VÍDEO nunca esconde a pílula"
                            MediaKind.UNKNOWN ->
                                " — ambígua não esconde; se for o app de " +
                                    "música, manda este log pra entrar na lista"
                        }
                )
            }

            when (classification.kind) {
                MediaKind.MUSIC -> {
                    when {
                        // v1.4.8: só TOCANDO alimenta a regra A.
                        // Pausada cai direto em pausada sabida
                        // abaixo, que nunca esconde.
                        playing -> if (!musicActive) {
                            musicActive = true
                            musicPkg = pkg
                            musicDetail =
                                "sessão de mídia: música tocando de $pkg"
                        }
                        // Estado DESCONHECIDO (sem playbackState)
                        // é presença pra regra B com áudio. Pausada
                        // SABIDA (v1.4.8) nunca esconde — nem com
                        // gravador, nem com áudio de outra fonte,
                        // nem ao trocar de app.
                        state == null && musicPresentDetail.isEmpty() -> {
                            if (musicPkg.isEmpty()) musicPkg = pkg
                            musicPresentDetail =
                                "música de $pkg presente (sessão de mídia, " +
                                    "estado desconhecido)"
                        }
                        state != null && musicPausedDetail.isEmpty() -> {
                            if (musicPkg.isEmpty()) musicPkg = pkg
                            musicPausedDetail =
                                "música de $pkg pausada sabida " +
                                    "(sessão de mídia, nunca esconde)"
                        }
                        else -> Unit
                    }
                }
                else -> if (ignoredDetail.isEmpty()) {
                    ignoredDetail = "mídia de $pkg é " +
                        "${classification.kind.label} (sessão de mídia, " +
                        "ignorada, não esconde)"
                }
            }
        }

        val gone = entries.keys.filter { it !in seen }
        gone.forEach { pkg ->
            entries.remove(pkg)
            Diag.log(ctx, "sessão de mídia: sessão de $pkg saiu")
        }

        NativeYield.setSessionState(
            available = true,
            musicActive = musicActive,
            musicPresent = musicPresentDetail.isNotEmpty(),
            musicPausedKnown = musicPausedDetail.isNotEmpty(),
            detail = if (musicActive) musicDetail
                else "sessão de mídia: nenhuma música ativa",
            presentDetail = musicPresentDetail.ifEmpty { musicPausedDetail },
            ignoredDetail = ignoredDetail,
            musicPkg = musicPkg
        )
    }

    private fun isPlaying(controller: MediaController): Boolean =
        isPlayingState(controller.playbackState)

    private fun isPlayingState(state: PlaybackState?): Boolean =
        state?.state == PlaybackState.STATE_PLAYING ||
            state?.state == PlaybackState.STATE_BUFFERING ||
            state?.state == PlaybackState.STATE_CONNECTING

    companion object {
        const val POLL_MS = 1_500L
    }
}
