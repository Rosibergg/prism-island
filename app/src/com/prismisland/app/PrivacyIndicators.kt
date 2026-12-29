package com.prismisland.app

import android.app.AppOpsManager
import android.content.Context
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.AudioRecordingConfiguration
import android.os.Handler
import android.os.Looper

/**
 * Espelho dos indicadores de privacidade (mic/câmera) na ilha
 * (v0.6.0, pedido dele: os ícones do canto "na ilha em vez de lá").
 *
 * O indicador do canto é do SystemUI (Android 12+, privacy
 * indicators) e app comum NÃO remove nem esconde. MAS o HyperOS
 * tem a chave: Configurações > Notificações e barra de status >
 * Personalizar exibição de ícones > "Aviso de privacidade" —
 * confirmado por ele no POCO (2026-12-20): desligou e o ícone do
 * canto SUMIU. Com isso a nossa ilha vira o ÚNICO indicador de
 * mic/câmera (pontinho laranja/verde na borda da pílula idle,
 * estilo iPhone), então a detecção precisa ser confiável.
 *
 * Teste da v0.6.0 no POCO (prints 2026-12-20 19:14): câmera aberta
 * (app de câmera em Foto 1x, pontinho verde do sistema no canto) e
 * NOSSO pontinho NÃO apareceu na pílula. O desenho estava certo no
 * código (dentro da pílula, estado idle), então a suspeita é a
 * detecção: o AvailabilityCallback lógico sozinho não acendeu —
 * ou não disparou no HyperOS, ou disparou só o físico da
 * multi-câmera (não ouvíamos), ou o registro com Executor falhou
 * em silêncio. Sem log do aparelho não dá pra cravar; a v0.6.1
 * ataca as três hipóteses e loga tudo:
 *
 * Detecção sem permissão nova, TRÊS sinais somados (OR):
 * 1. CameraManager.AvailabilityCallback persistente, registrado
 *    pela sobrecarga clássica (callback, Handler), ouvindo
 *    lógico E físico (onPhysicalCameraUnavailable/Available) —
 *    POCO é multi-câmera e o uso pode vir só pelo id físico.
 *    TODO callback cru é logado ("privacidade/callback: ..."),
 *    inclusive a entrega inicial ao registrar: se nem ela
 *    aparecer no log, o HyperOS não está entregando.
 * 2. SNAPSHOT a cada 2s: um AvailabilityCallback NOVO é
 *    registrado, o sistema entrega na hora o estado de todas as
 *    câmeras conhecidas (documentado: "the first time a callback
 *    is registered, it is immediately called with the
 *    availability status of all currently known camera
 *    devices" — re-registrar o MESMO callback não reentrega,
 *    por isso instância nova), a gente reconstrói o conjunto de
 *    indisponíveis e desregistra. Pega câmera já em uso antes do
 *    serviço subir e callback perdido. Log de snapshot quando o
 *    estado muda + batimento a cada ~30s provando que está vivo.
 * 3. AppOps: startWatchingActive(OPSTR_CAMERA/RECORD_AUDIO) +
 *    polling isOpActive do app em primeiro plano (UsageStats do
 *    passo 6, que ele já ativou). Em MIUI/HyperOS o listener do
 *    AppOps pode registrar e nunca disparar (relatos públicos);
 *    o polling isOpActive é o reforço — se der SecurityException,
 *    loga uma vez e desliga só esse sinal.
 * - Mic: AudioManager.registerAudioRecordingCallback +
 *   getActiveRecordingConfigurations() no mesmo polling de 2s
 *   (cliente silenciado pela concorrência não conta), somado ao
 *   AppOps de RECORD_AUDIO do primeiro plano.
 *
 * Saída da câmera tem folga de 1s (desbloqueio facial abre/fecha
 * rapidinho e o pontinho não precisa piscar); entrada é imediata.
 *
 * Prioridade: indicador é estado contínuo e discreto, então ele NÃO
 * toma a ilha: é só pontinho na pílula idle do overlay. Música/
 * download/gravador na ilha nativa escondem a pílula (e o pontinho
 * junto); no bloqueio quem mostra é a cápsula nativa, sem pontinho.
 */
class PrivacyIndicatorDetector(
    private val ctx: Context,
    private val onChanged: (mic: Boolean, camera: Boolean) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager =
        ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val cameraManager =
        ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val appOpsManager =
        ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager

    private var started = false

    // Sinais crus.
    private var micCaptureActive = false
    private var micAppOpsActive = false
    private var cameraAppOpsActive = false
    private val unavailableCameras = mutableSetOf<String>()
    private val unavailablePhysical = mutableSetOf<String>() // "logico/fisico"

    // Estado publicado pro desenho (com folga de saída da câmera).
    private var publishedMic = false
    private var publishedCamera = false
    private var cameraOffPending = false

    private var knownCameraIds: List<String> = emptyList()
    private var pollCount = 0
    private var appOpsPollBroken = false
    private val uidCache = mutableMapOf<String, Int>()

    private val micCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(
            configs: MutableList<AudioRecordingConfiguration>?
        ) {
            evaluateMic(configs ?: emptyList(), "callback")
        }
    }

    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraUnavailable(cameraId: String) {
            unavailableCameras.add(cameraId)
            Diag.log(
                ctx,
                "privacidade/callback: onCameraUnavailable id=$cameraId " +
                    "indisponíveis=$unavailableCameras físicas=$unavailablePhysical"
            )
            lastCallbackLabel = "onCameraUnavailable($cameraId)"
            publish("câmera $cameraId indisponível (em uso)")
        }

        override fun onCameraAvailable(cameraId: String) {
            unavailableCameras.remove(cameraId)
            // Lógico livre implica físicas livres (docs Android 14+).
            unavailablePhysical.removeAll { it.startsWith("$cameraId/") }
            Diag.log(
                ctx,
                "privacidade/callback: onCameraAvailable id=$cameraId " +
                    "indisponíveis=$unavailableCameras físicas=$unavailablePhysical"
            )
            lastCallbackLabel = "onCameraAvailable($cameraId)"
            publish("câmera $cameraId livre")
        }

        override fun onPhysicalCameraUnavailable(
            cameraId: String,
            physicalCameraId: String
        ) {
            unavailablePhysical.add("$cameraId/$physicalCameraId")
            Diag.log(
                ctx,
                "privacidade/callback: onPhysicalCameraUnavailable " +
                    "lógico=$cameraId físico=$physicalCameraId " +
                    "indisponíveis=$unavailableCameras físicas=$unavailablePhysical"
            )
            lastCallbackLabel =
                "onPhysicalCameraUnavailable($cameraId/$physicalCameraId)"
            publish("câmera física $cameraId/$physicalCameraId em uso")
        }

        override fun onPhysicalCameraAvailable(
            cameraId: String,
            physicalCameraId: String
        ) {
            unavailablePhysical.remove("$cameraId/$physicalCameraId")
            Diag.log(
                ctx,
                "privacidade/callback: onPhysicalCameraAvailable " +
                    "lógico=$cameraId físico=$physicalCameraId " +
                    "indisponíveis=$unavailableCameras físicas=$unavailablePhysical"
            )
            lastCallbackLabel =
                "onPhysicalCameraAvailable($cameraId/$physicalCameraId)"
            publish("câmera física $cameraId/$physicalCameraId livre")
        }

        override fun onCameraAccessPrioritiesChanged() {
            Diag.log(ctx, "privacidade/callback: onCameraAccessPrioritiesChanged")
            lastCallbackLabel = "onCameraAccessPrioritiesChanged"
        }
    }

    private val appOpsListener =
        AppOpsManager.OnOpActiveChangedListener { op, uid, packageName, active ->
            Diag.log(
                ctx,
                "privacidade/appops: $op de $packageName (uid=$uid) " +
                    if (active) "ATIVO" else "inativo"
            )
            when (op) {
                AppOpsManager.OPSTR_CAMERA -> {
                    cameraAppOpsActive = active
                    publish("AppOps câmera $packageName")
                }
                AppOpsManager.OPSTR_RECORD_AUDIO -> {
                    micAppOpsActive = active
                    publish("AppOps mic $packageName")
                }
            }
        }

    /**
     * Polling de reforço a cada 2s: mic (capturas ativas), snapshot
     * de câmera (callback novo = estado inicial entregue na hora) e
     * AppOps do app em primeiro plano. Como a ilha vira o único
     * indicador quando ele desliga o "Aviso de privacidade",
     * falso negativo longo não pode — nenhum sinal sozinho manda.
     */
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            pollCount++
            try {
                evaluateMic(
                    audioManager.activeRecordingConfigurations ?: emptyList(),
                    "polling"
                )
            } catch (e: Exception) {
                Diag.log(ctx, "ERRO polling mic: ${e.message}")
            }
            snapshotCameras()
            pollAppOpsForeground()
            handler.postDelayed(this, POLL_MS)
        }
    }

    private val cameraOffRunnable = Runnable {
        cameraOffPending = false
        if (!cameraSignalActive() && publishedCamera) {
            publishedCamera = false
            cameraInUse = false
            Diag.log(ctx, "privacidade: câmera livre (folga de 1s vencida)")
            onChanged(publishedMic, publishedCamera)
        }
    }

    fun start() {
        if (started) return
        started = true
        try {
            audioManager.registerAudioRecordingCallback(micCallback, handler)
            evaluateMic(
                audioManager.activeRecordingConfigurations ?: emptyList(),
                "início do serviço"
            )
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO registerAudioRecordingCallback: ${e.message}")
        }
        try {
            knownCameraIds = cameraManager.cameraIdList.toList()
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cameraIdList: ${e.message}")
        }
        try {
            // Sobrecarga clássica (callback, Handler): a v0.6.0 usava
            // a de Executor com lambda; se ela falhava em silêncio no
            // HyperOS, esta é o caminho mais testado do Android.
            cameraManager.registerAvailabilityCallback(cameraCallback, handler)
            Diag.log(
                ctx,
                "privacidade: AvailabilityCallback registrado (Handler), " +
                    "câmeras conhecidas ids=$knownCameraIds — a entrega " +
                    "inicial deve aparecer como linhas privacidade/callback"
            )
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO registerAvailabilityCallback: ${e.message}")
        }
        try {
            appOpsManager.startWatchingActive(
                arrayOf(
                    AppOpsManager.OPSTR_CAMERA,
                    AppOpsManager.OPSTR_RECORD_AUDIO
                ),
                ctx.mainExecutor,
                appOpsListener
            )
            Diag.log(
                ctx,
                "privacidade: AppOps startWatchingActive registrado " +
                    "(em HyperOS pode nunca disparar; polling isOpActive reforça)"
            )
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO AppOps startWatchingActive: ${e.message}")
        }
        // Snapshot já na subida (câmera pode já estar em uso) e
        // polling contínuo depois.
        snapshotCameras()
        handler.postDelayed(pollRunnable, POLL_MS)
        Diag.log(
            ctx,
            "privacidade: detector iniciado v0.6.1 (callback lógico+físico " +
                "+ snapshot 2s + AppOps; pontinho na pílula, o indicador " +
                "do canto é do SystemUI e continua)"
        )
    }

    fun stop() {
        if (!started) return
        started = false
        try {
            audioManager.unregisterAudioRecordingCallback(micCallback)
        } catch (_: Exception) {
        }
        try {
            cameraManager.unregisterAvailabilityCallback(cameraCallback)
        } catch (_: Exception) {
        }
        try {
            appOpsManager.stopWatchingActive(appOpsListener)
        } catch (_: Exception) {
        }
        handler.removeCallbacks(cameraOffRunnable)
        handler.removeCallbacks(pollRunnable)
        unavailableCameras.clear()
        unavailablePhysical.clear()
        micCaptureActive = false
        micAppOpsActive = false
        cameraAppOpsActive = false
        publishedMic = false
        publishedCamera = false
        micInUse = false
        cameraInUse = false
        onChanged(false, false)
    }

    /**
     * Snapshot: registra um callback NOVO só pra receber a entrega
     * inicial com o estado de todas as câmeras, reconstrói os
     * conjuntos e desregistra. Só reconstrói se a entrega cobrir
     * todos os ids conhecidos (entrega parcial não apaga estado).
     */
    private fun snapshotCameras() {
        if (!started) return
        val seen = mutableSetOf<String>()
        val unavailable = mutableSetOf<String>()
        val physicalUnavailable = mutableSetOf<String>()
        val snapshotCallback = object : CameraManager.AvailabilityCallback() {
            override fun onCameraUnavailable(cameraId: String) {
                seen.add(cameraId)
                unavailable.add(cameraId)
            }

            override fun onCameraAvailable(cameraId: String) {
                seen.add(cameraId)
                unavailable.remove(cameraId)
            }

            override fun onPhysicalCameraUnavailable(
                cameraId: String,
                physicalCameraId: String
            ) {
                physicalUnavailable.add("$cameraId/$physicalCameraId")
            }

            override fun onPhysicalCameraAvailable(
                cameraId: String,
                physicalCameraId: String
            ) {
                physicalUnavailable.remove("$cameraId/$physicalCameraId")
            }
        }
        try {
            cameraManager.registerAvailabilityCallback(snapshotCallback, handler)
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO snapshot registerAvailabilityCallback: ${e.message}")
            return
        }
        handler.postDelayed({
            try {
                cameraManager.unregisterAvailabilityCallback(snapshotCallback)
            } catch (_: Exception) {
            }
            if (!started) return@postDelayed
            val known = knownCameraIds.toSet()
            val complete = known.isNotEmpty() && seen.containsAll(known)
            snapshotLabel =
                "ids=$known indisponíveis=$unavailable físicas=$physicalUnavailable" +
                    if (complete) "" else " (entrega parcial: viu $seen)"
            if (!complete) {
                if (pollCount % HEARTBEAT_POLLS == 1) {
                    Diag.log(
                        ctx,
                        "privacidade/snapshot: entrega parcial viu=$seen " +
                            "conhecidas=$known — mantendo estado do callback"
                    )
                }
                return@postDelayed
            }
            val changed = unavailable != unavailableCameras ||
                physicalUnavailable != unavailablePhysical
            if (changed) {
                Diag.log(
                    ctx,
                    "privacidade/snapshot: estado reconstruído " +
                        "indisponíveis=$unavailable (antes $unavailableCameras) " +
                        "físicas=$physicalUnavailable (antes $unavailablePhysical)"
                )
                unavailableCameras.clear()
                unavailableCameras.addAll(unavailable)
                unavailablePhysical.clear()
                unavailablePhysical.addAll(physicalUnavailable)
                publish("snapshot de câmeras")
            } else if (pollCount % HEARTBEAT_POLLS == 1) {
                Diag.log(
                    ctx,
                    "privacidade/snapshot: indisponíveis=$unavailable " +
                        "físicas=$physicalUnavailable appopsCâmera=$cameraAppOpsActive " +
                        "appopsMic=$micAppOpsActive (polling vivo, poll #$pollCount)"
                )
            }
        }, SNAPSHOT_COLLECT_MS)
    }

    /** AppOps isOpActive do app em primeiro plano (passo 6). */
    private fun pollAppOpsForeground() {
        if (appOpsPollBroken) return
        val pkg = try {
            ForegroundApp.currentPackage(ctx)
        } catch (e: Exception) {
            null
        }
        if (pkg.isNullOrEmpty() || pkg == ctx.packageName) {
            if (cameraAppOpsActive || micAppOpsActive) {
                cameraAppOpsActive = false
                micAppOpsActive = false
                publish("AppOps sem app em primeiro plano")
            }
            appOpsLabel = "sem app em primeiro plano/sem passo 6"
            return
        }
        try {
            val uid = uidCache.getOrPut(pkg) {
                ctx.packageManager.getApplicationInfo(pkg, 0).uid
            }
            val camera = appOpsManager.isOpActive(
                AppOpsManager.OPSTR_CAMERA, uid, pkg
            )
            val mic = appOpsManager.isOpActive(
                AppOpsManager.OPSTR_RECORD_AUDIO, uid, pkg
            )
            appOpsLabel = "$pkg câmera=$camera mic=$mic"
            if (camera != cameraAppOpsActive || mic != micAppOpsActive) {
                Diag.log(
                    ctx,
                    "privacidade/appops-polling: $pkg câmera=$camera mic=$mic"
                )
                cameraAppOpsActive = camera
                micAppOpsActive = mic
                publish("AppOps polling $pkg")
            }
        } catch (e: SecurityException) {
            appOpsPollBroken = true
            appOpsLabel = "isOpActive negado (${e.message})"
            Diag.log(
                ctx,
                "privacidade/appops-polling: isOpActive negado pelo sistema " +
                    "(${e.message}) — sinal desligado, callback+snapshot seguem"
            )
        } catch (e: Exception) {
            // Pacote não visível/sem uid: só ignora este ciclo.
            appOpsLabel = "$pkg ilegível (${e.javaClass.simpleName})"
        }
    }

    private fun evaluateMic(
        configs: List<AudioRecordingConfiguration>,
        reason: String
    ) {
        // Cliente silenciado pela concorrência não está captando de
        // verdade; o resto é uso real de mic por algum app.
        val active = configs.any { config ->
            try {
                !config.isClientSilenced
            } catch (e: Exception) {
                true
            }
        }
        if (active == micCaptureActive) return
        micCaptureActive = active
        Diag.log(
            ctx,
            "privacidade: microfone " +
                (if (active) "EM USO (${configs.size} captura(s) ativa(s))"
                else "livre") + " ($reason)"
        )
        publish("mic $reason")
    }

    private fun cameraSignalActive(): Boolean =
        unavailableCameras.isNotEmpty() || unavailablePhysical.isNotEmpty() ||
            cameraAppOpsActive

    /** Publica o estado efetivo (OR dos sinais) pro desenho. */
    private fun publish(reason: String) {
        val mic = micCaptureActive || micAppOpsActive
        val camera = cameraSignalActive()
        var changed = false
        if (mic != publishedMic) {
            publishedMic = mic
            micInUse = mic
            changed = true
            Diag.log(
                ctx,
                "privacidade: pontinho do mic " +
                    (if (mic) "ACENDE (laranja)" else "apaga") + " ($reason)"
            )
        }
        if (camera) {
            handler.removeCallbacks(cameraOffRunnable)
            cameraOffPending = false
            if (!publishedCamera) {
                publishedCamera = true
                cameraInUse = true
                changed = true
                Diag.log(
                    ctx,
                    "privacidade: pontinho da câmera ACENDE (verde) ($reason) " +
                        "indisponíveis=$unavailableCameras " +
                        "físicas=$unavailablePhysical appops=$cameraAppOpsActive"
                )
            }
        } else if (publishedCamera && !cameraOffPending) {
            // Folga pra saída: desbloqueio facial abre/fecha rápido.
            cameraOffPending = true
            handler.postDelayed(cameraOffRunnable, CAMERA_OFF_DELAY_MS)
        }
        if (changed) onChanged(publishedMic, publishedCamera)
    }

    companion object {
        const val CAMERA_OFF_DELAY_MS = 1_000L
        const val POLL_MS = 2_000L
        const val SNAPSHOT_COLLECT_MS = 500L
        /** Batimento do snapshot no log a cada ~30s (15 polls de 2s). */
        const val HEARTBEAT_POLLS = 15

        @Volatile
        var micInUse: Boolean = false

        @Volatile
        var cameraInUse: Boolean = false

        /** Diagnóstico pra tela inicial (v0.6.1). */
        @Volatile
        var snapshotLabel: String = "snapshot ainda não rodou"

        @Volatile
        var appOpsLabel: String = "AppOps ainda não consultado"

        @Volatile
        var lastCallbackLabel: String = "nenhum callback ainda"
    }
}
