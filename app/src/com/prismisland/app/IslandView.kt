package com.prismisland.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import kotlin.math.max
import kotlin.math.min

/**
 * A ilha em si, desenhada em canvas próprio.
 *
 * Desbloqueio fiel ao iPhone (pesquisado): pílula preta permanente ao redor da
 * câmera; ao acender bloqueado ela ESTICA um pouco (spring com leve overshoot),
 * cadeado fechado de um lado da câmera e rostinho verde pequeno do outro; ao
 * desbloquear o arco do cadeado abre, o rostinho vira check e a ilha encolhe
 * de volta pra pílula. Nada de rostinho grande (isso é autenticação em apps).
 *
 * Download (v0.4): compacto com seta + anel de progresso de um lado da
 * câmera e a porcentagem do outro; ao começar, expande um pouco por ~2,6s
 * mostrando o nome do arquivo/título embaixo; indeterminado é anel
 * girando sem %; terminou, check verde + "Pronto" por ~2s (quem controla
 * o tempo é o IslandService) e volta pra pílula.
 *
 * Prioridades de exibição: AUTH/OPEN (desbloqueio) > yielding (HyperIsland
 * de música do HyperOS esconde tudo nosso, inclusive download) > download
 * > pílula idle. Na tela de bloqueio o overlay é escondido pelo HyperOS,
 * então download não aparece lá — a cápsula nativa segue cadeado+rostinho.
 *
 * Coreografia estilo Apple: a forma morpha primeiro (largura/altura/raio com
 * overshoot) e o conteúdo entra logo depois com fade + escala.
 *
 * A janela do overlay acompanha o estado (v0.5.2): idle/auth/download
 * têm tamanhos próprios com margem pro overshoot, avisados ao serviço
 * via [onWindowSizeNeeded] — sem updateViewLayout por frame, só na
 * troca de estado (encolher espera o morph acabar pra não cortar).
 */
class IslandView(context: Context) : View(context) {

    enum class State { IDLE, AUTH, OPEN }

    var pillWidthDp: Int = Prefs.DEFAULT_WIDTH_DP
        set(value) {
            field = value
            if (state == State.IDLE && download == null && !downloadComplete) {
                curWidthDp = idleWidthDp()
                curHeightDp = idleHeightDp()
                invalidate()
                notifyWindowSize(curWidthDp, curHeightDp)
            }
        }

    /**
     * v1.0.3: no modo nativo a idle de verdade é a cápsula do
     * SystemUI, do mesmo tamanho da do bloqueio (pill+22, ver
     * NativeIsland.idleSpacesPerSide) — pedido dele: idle do
     * tamanho da cápsula da tela de bloqueio. O overlay só aparece
     * na transição de desbloqueio, então a geometria IDLE dele
     * acompanha esse tamanho (largura e altura do AUTH): o
     * handoff OPEN -> IDLE -> idle nativa não encolhe nem salta.
     * No modo overlay (chave desligada) a idle continua sendo a
     * pílula do slider (pill x 34dp), como antes.
     */
    var nativeIdleMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            if (state == State.IDLE && download == null && !downloadComplete) {
                curWidthDp = idleWidthDp()
                curHeightDp = idleHeightDp()
                invalidate()
                notifyWindowSize(curWidthDp, curHeightDp)
            }
        }

    private fun idleWidthDp(): Float =
        pillWidthDp + if (nativeIdleMode) AUTH_EXTRA_DP else 0f

    private fun idleHeightDp(): Float =
        if (nativeIdleMode) AUTH_HEIGHT_DP else IDLE_HEIGHT_DP

    var state: State = State.IDLE
        private set

    /**
     * v0.5.2: a janela precisa ser TOCÁVEL pra ser 100% opaca (Android
     * 12+ limita a 0.8 a opacidade de janela que deixa o toque passar —
     * era o cinza exato dos prints: preto a 80% sobre o fundo creme).
     * Pra área tocável ser só a pílula, a janela encolhe pro estado
     * atual e o serviço aplica via updateViewLayout.
     */
    var onWindowSizeNeeded: ((widthDp: Int, heightDp: Int) -> Unit)? = null

    /**
     * Alvo de visibilidade do yielding mudou (1 = visível/opaca,
     * 0 = escondida). O serviço usa pra alternar FLAG_NOT_TOUCHABLE:
     * visível = tocável (sem teto de 0.8); escondida = não tocável,
     * pra não bloquear o toque na HyperIsland que entrou no lugar.
     */
    var onYieldTargetChanged: ((target: Float, animate: Boolean) -> Unit)? = null

    /** Toque na pílula é consumido aqui (como a Dynamic Island). */
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    /**
     * Espelho dos indicadores de privacidade (v0.6.0): pontinho
     * laranja = mic em uso, verde = câmera em uso, na borda direita
     * da pílula idle (estilo iPhone). O indicador do canto é do
     * SystemUI e continua lá — app comum não remove. Só na idle:
     * música/download/gravador na ilha nativa escondem a pílula (e o
     * pontinho junto); AUTH/OPEN são do desbloqueio.
     */
    var privacyMic: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var privacyCamera: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val density = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * density
    private val handler = Handler(Looper.getMainLooper())

    // Geometria atual (animada).
    private var curWidthDp: Float = pillWidthDp.toFloat()
    private var curHeightDp: Float = IDLE_HEIGHT_DP
    private var contentAlpha: Float = 0f   // cadeado + rostinho/check
    private var downloadAlpha: Float = 0f  // seta/anel + %/título
    private var titleAlpha: Float = 0f     // título do download expandido
    private var lockOpen: Float = 0f       // 0 fechado, 1 aberto
    private var checkMix: Float = 0f       // 0 rostinho, 1 check

    private var lastDotDrawnLabel: String = "nenhum"
    private var morphAnimator: ValueAnimator? = null
    private var openAnimator: ValueAnimator? = null
    private var yieldAnimator: ValueAnimator? = null
    private var spinAnimator: ValueAnimator? = null
    private var spinAngle: Float = 0f

    // Yielding: com a HyperIsland do HyperOS ativa (música etc.) tudo nosso
    // some com fade. AUTH/OPEN (desbloqueio) têm prioridade: mesmo yielded,
    // a animação aparece e só some ao voltar pra IDLE/download.
    private var yielded: Boolean = false
    private var yieldAlpha: Float = 1f

    /** v1.4.9: estado do overlay pro log vida: — separar cápsula
     * nativa cinza de reserva overlay vazando translúcida. */
    fun debugYieldLabel(): String =
        "yielded=$yielded alpha=$yieldAlpha alvo=$yieldTarget estado=$state"

    // v0.5.1: pílula visível = PRETA OPACA, sempre. Print dele no
    // Deezer pausado (18:48) mostrou a pílula CINZA/marrom translúcida
    // em repouso — alpha parcial preso no meio do fade de yielding.
    // Caminhos que prendiam: (1) setYielded repetido com o mesmo alvo
    // (refreshEffectiveYielded a cada update de download/transição)
    // cancelava e reiniciava o fade de 260ms do valor atual, então o
    // alpha andava assintoticamente e ficava parcial por segundos;
    // (2) early-return quando yieldAlpha == alvo sem cancelar um
    // animator rodando pro lado oposto (primeiro frame ainda não
    // entregue); (3) animator sem listener de fim: cancelado/
    // interrompido (detach, tela apagando no meio do fade), o alpha
    // ficava onde parou. Correção: alvo explícito, fade pro mesmo
    // alvo não reinicia, fim/cancelamento com snap pro alvo (só o
    // animator corrente, via geração), watchdog que força o snap e
    // loga se achar alpha parcial, snap ao anexar/desanexar.
    private var yieldTarget: Float = 1f
    private var yieldGeneration: Int = 0
    private val yieldWatchdog = Runnable {
        if (yieldAlpha != yieldTarget) {
            Diag.log(
                context,
                "yielding/alpha: PARCIAL detectado (alpha=$yieldAlpha, " +
                    "alvo=$yieldTarget) — forçando snap (v0.5.1)"
            )
            yieldAnimator?.cancel()
            yieldAnimator = null
            yieldAlpha = yieldTarget
            invalidate()
        }
    }

    // Download.
    private var download: DownloadInfo? = null
    private var downloadComplete: Boolean = false
    private var downloadIntro: Boolean = false
    private val introEndRunnable = Runnable {
        downloadIntro = false
        refreshGeometry(animate = true)
    }

    /**
     * [animate]=false esconde/mostra na hora, sem fade. Usado quando a
     * ilha nativa de download vai ser postada: a pílula some ANTES de o
     * SystemUI desenhar a cápsula, pra nunca aparecerem juntas nem por
     * um frame (v0.4.5).
     */
    fun setYielded(value: Boolean, animate: Boolean = true) {
        yielded = value
        if (animate) {
            animateYieldAlpha()
        } else {
            yieldGeneration++
            yieldAnimator?.cancel()
            yieldAnimator = null
            handler.removeCallbacks(yieldWatchdog)
            yieldTarget = if (yielded && state == State.IDLE) 0f else 1f
            yieldAlpha = yieldTarget
            onYieldTargetChanged?.invoke(yieldTarget, false)
            invalidate()
        }
        updateSpin()
    }

    private fun animateYieldAlpha() {
        val target = if (yielded && state == State.IDLE) 0f else 1f
        onYieldTargetChanged?.invoke(target, true)
        // Fade já rodando pro mesmo alvo: NÃO reinicia (era o que
        // prendia o alpha parcial/cinza com chamadas repetidas).
        if (yieldAnimator != null && target == yieldTarget) return
        yieldTarget = target
        if (yieldAlpha == target) {
            // Já no alvo: cancela qualquer animator pro lado oposto
            // que ainda não entregou o primeiro frame.
            yieldGeneration++
            yieldAnimator?.cancel()
            yieldAnimator = null
            handler.removeCallbacks(yieldWatchdog)
            return
        }
        val generation = ++yieldGeneration
        yieldAnimator?.cancel()
        val start = yieldAlpha
        yieldAnimator = ValueAnimator.ofFloat(start, target).apply {
            duration = 260
            addUpdateListener { anim ->
                yieldAlpha = anim.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // Só o animator corrente faz snap; um cancelado
                    // pra dar lugar a outro não pode pular pro alvo
                    // antigo. Fim normal: alpha EXATO no alvo (0 ou
                    // 1), nunca 0,97 cinza.
                    if (generation == yieldGeneration) {
                        yieldAnimator = null
                        handler.removeCallbacks(yieldWatchdog)
                        if (yieldAlpha != target) {
                            yieldAlpha = target
                            invalidate()
                        }
                    }
                }
            })
            start()
        }
        // Watchdog: se por qualquer motivo o fade não terminar
        // (tela apagou no meio, detach, ROM congelou o Choreographer),
        // força o snap e loga o alpha parcial encontrado.
        handler.removeCallbacks(yieldWatchdog)
        handler.postDelayed(yieldWatchdog, YIELD_FADE_WATCHDOG_MS)
    }

    /** Novo download/atualização de % (null = nenhum download ativo). */
    fun setDownload(info: DownloadInfo?) {
        val isNew = info != null && info.key != download?.key
        download = info
        if (info != null) downloadComplete = false
        if (isNew) {
            // Expansão inicial com o título, depois volta ao compacto.
            downloadIntro = true
            handler.removeCallbacks(introEndRunnable)
            handler.postDelayed(introEndRunnable, INTRO_MS)
        }
        if (info == null) {
            downloadIntro = false
            handler.removeCallbacks(introEndRunnable)
        }
        refreshGeometry(animate = true)
        updateSpin()
    }

    /** Check verde de conclusão (o serviço agenda o retorno pra pílula). */
    fun showDownloadComplete() {
        download = null
        downloadIntro = false
        handler.removeCallbacks(introEndRunnable)
        downloadComplete = true
        refreshGeometry(animate = true)
        updateSpin()
    }

    fun clearDownloadComplete() {
        if (!downloadComplete) return
        downloadComplete = false
        refreshGeometry(animate = true)
    }

    private fun authWidthDp(): Float = pillWidthDp + AUTH_EXTRA_DP
    private fun downloadWidthDp(): Float = pillWidthDp + DOWNLOAD_EXTRA_DP
    private fun expandedWidthDp(): Float =
        min(pillWidthDp + EXPANDED_EXTRA_DP, MAX_EXPANDED_WIDTH_DP)

    /** Vai para [target] com a coreografia de morph. */
    fun goTo(target: State, animate: Boolean = true) {
        val from = state
        state = target
        // v1.0.4: entre AUTH e OPEN o conteúdo NUNCA apaga. No
        // vídeo dele (v1.0.3, 20:51) houve um frame de pílula
        // vazia bem na troca AUTH -> OPEN; se o morph do AUTH
        // ainda estava rodando (desbloqueio rápido), o
        // contentAlpha atrasado podia estar parcial e o novo
        // morph segurava os ícones apagados. Cadeado/rostinho
        // já estavam na tela: alpha direto em 1.
        if ((target == State.OPEN && from == State.AUTH) ||
            (target == State.AUTH && from == State.OPEN)
        ) {
            contentAlpha = 1f
        }
        if (target == State.OPEN && from != State.OPEN) {
            openAnimator?.cancel()
            val startOpen = lockOpen
            val startCheck = checkMix
            openAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 300
                startDelay = 30
                interpolator = OvershootInterpolator(1.4f)
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    lockOpen = (startOpen + (1f - startOpen) * t).coerceIn(0f, 1.08f)
                    checkMix = (startCheck + (1f - startCheck) * t).coerceIn(0f, 1f)
                    invalidate()
                }
                start()
            }
        } else if (target == State.AUTH) {
            lockOpen = 0f
            checkMix = 0f
        }
        if (!animate) {
            lockOpen = if (target == State.OPEN) 1f else 0f
            checkMix = if (target == State.OPEN) 1f else 0f
        }
        refreshGeometry(animate)
        animateYieldAlpha()
        updateSpin()
    }

    /**
     * Geometria efetiva conforme prioridade: AUTH/OPEN > download
     * (expandido no intro, compacto depois, check na conclusão) > idle.
     */
    private fun refreshGeometry(animate: Boolean) {
        val showingAuth = state != State.IDLE
        val showingDownload = !showingAuth && (download != null || downloadComplete)
        val expanded = showingDownload && downloadIntro && download != null

        val targetW = when {
            showingAuth -> authWidthDp()
            expanded -> expandedWidthDp()
            showingDownload -> downloadWidthDp()
            else -> idleWidthDp()
        }
        val targetH = when {
            showingAuth -> AUTH_HEIGHT_DP
            expanded -> EXPANDED_HEIGHT_DP
            showingDownload -> AUTH_HEIGHT_DP
            else -> idleHeightDp()
        }
        notifyWindowSize(targetW, targetH)
        val targetContent = if (showingAuth) 1f else 0f
        val targetDownload = if (showingDownload) 1f else 0f
        val targetTitle = if (expanded) 1f else 0f

        morphAnimator?.cancel()
        if (!animate) {
            curWidthDp = targetW
            curHeightDp = targetH
            contentAlpha = targetContent
            downloadAlpha = targetDownload
            titleAlpha = targetTitle
            invalidate()
            return
        }
        val startW = curWidthDp
        val startH = curHeightDp
        val startContent = contentAlpha
        val startDownload = downloadAlpha
        val startTitle = titleAlpha
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = OvershootInterpolator(1.15f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                curWidthDp = startW + (targetW - startW) * t
                curHeightDp = startH + (targetH - startH) * t
                // Conteúdo atrasado em relação à forma (forma lidera).
                val ct = ((t - 0.18f) / 0.82f).coerceIn(0f, 1f)
                contentAlpha = (startContent + (targetContent - startContent) * ct)
                    .coerceIn(0f, 1f)
                downloadAlpha = (startDownload + (targetDownload - startDownload) * ct)
                    .coerceIn(0f, 1f)
                titleAlpha = (startTitle + (targetTitle - startTitle) * ct)
                    .coerceIn(0f, 1f)
                invalidate()
            }
            start()
        }
    }

    /** Janela = geometria do estado + margem pro overshoot do morph. */
    private fun notifyWindowSize(targetW: Float, targetH: Float) {
        onWindowSizeNeeded?.invoke(
            (targetW + WINDOW_MARGIN_W_DP).toInt(),
            (targetH + WINDOW_MARGIN_H_DP).toInt()
        )
    }

    /** Anel girando só enquanto há download indeterminado visível. */
    private fun updateSpin() {
        val shouldSpin = download != null && download!!.percent < 0 &&
            state == State.IDLE && !yielded
        if (shouldSpin && spinAnimator == null) {
            spinAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    spinAngle = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else if (!shouldSpin) {
            spinAnimator?.cancel()
            spinAnimator = null
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Voltou pra janela: alpha direto no alvo, sem herdar fade
        // interrompido de antes (pílula cinza, v0.5.1).
        yieldTarget = if (yielded && state == State.IDLE) 0f else 1f
        if (yieldAnimator == null && yieldAlpha != yieldTarget) {
            Diag.log(
                context,
                "yielding/alpha: PARCIAL ao anexar (alpha=$yieldAlpha, " +
                    "alvo=$yieldTarget) — snap (v0.5.1)"
            )
            yieldAlpha = yieldTarget
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        spinAnimator?.cancel()
        spinAnimator = null
        // Desanexou no meio do fade: cancela e faz snap pro alvo, pra
        // não voltar translúcida quando reanexar (v0.5.1).
        yieldGeneration++
        yieldAnimator?.cancel()
        yieldAnimator = null
        handler.removeCallbacks(yieldWatchdog)
        yieldAlpha = yieldTarget
        handler.removeCallbacks(introEndRunnable)
        super.onDetachedFromWindow()
    }

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(70, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(0.7f)
    }
    private val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(2.1f)
    }
    private val greenStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x35, 0xE0, 0x8A)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(2.2f)
    }
    private val blackFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
    private val ringTrack = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(90, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
    }
    private val ringProgress = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0x35, 0xE0, 0x8A)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(2.6f)
    }
    private val percentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = dp(15f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(0xD8, 0xE2, 0xEE)
        textSize = dp(12.5f)
        textAlign = Paint.Align.CENTER
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val w = dp(curWidthDp)
        val h = dp(curHeightDp)
        val rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        val radius = min(h / 2f, dp(24f))
        // Última linha de defesa (v0.5.1): sem fade rodando, alpha
        // parcial é bug — snap pro alvo antes de desenhar, pra
        // pílula visível ser sempre preta opaca, nunca cinza.
        if (yieldAnimator == null && yieldAlpha != yieldTarget) {
            Diag.log(
                context,
                "yielding/alpha: PARCIAL no desenho (alpha=$yieldAlpha, " +
                    "alvo=$yieldTarget) — snap (v0.5.1)"
            )
            yieldAlpha = yieldTarget
        }
        if (yieldAlpha <= 0.01f) return
        canvas.drawRoundRect(rect, radius, radius, withAlpha(pillPaint, yieldAlpha))
        canvas.drawRoundRect(rect, radius, radius, withAlpha(pillStroke, yieldAlpha * 0.27f))

        // Pontinhos de privacidade na borda direita da pílula idle
        // (v0.6.0): verde = câmera, laranja = mic, estilo iPhone.
        // v0.6.1: um pouco maiores (3.4->4.2dp de raio) e log na
        // transição desenhado/apagado — no teste da v0.6.0 o
        // pontinho não apareceu com a câmera aberta e o log precisa
        // separar detecção (PrivacyIndicators) de desenho (aqui):
        // se "DESENHADO" aparecer e ele não ver, é desenho/janela;
        // se não aparecer, a detecção não acendeu.
        val dotDrawnNow = state == State.IDLE && downloadAlpha <= 0.01f &&
            (privacyMic || privacyCamera)
        val dotLabel = when {
            dotDrawnNow && privacyCamera && privacyMic -> "verde+laranja"
            dotDrawnNow && privacyCamera -> "verde (câmera)"
            dotDrawnNow && privacyMic -> "laranja (mic)"
            else -> "nenhum"
        }
        if (dotLabel != lastDotDrawnLabel) {
            lastDotDrawnLabel = dotLabel
            privacyDotDrawnLabel = dotLabel
            Diag.log(
                context,
                "privacidade/desenho: pontinho " +
                    if (dotDrawnNow) {
                        "DESENHADO $dotLabel na pílula " +
                            "(largura=${curWidthDp}dp janela=${width}x${height}px)"
                    } else {
                        "apagado (state=$state mic=$privacyMic " +
                            "câmera=$privacyCamera)"
                    }
            )
        }
        if (dotDrawnNow) {
            var dotX = rect.right - dp(12f)
            if (privacyCamera) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(0x30, 0xD1, 0x58)
                    alpha = (255 * yieldAlpha).toInt()
                }
                canvas.drawCircle(dotX, cy, dp(4.2f), paint)
                dotX -= dp(12f)
            }
            if (privacyMic) {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(0xFF, 0x9F, 0x0A)
                    alpha = (255 * yieldAlpha).toInt()
                }
                canvas.drawCircle(dotX, cy, dp(4.2f), paint)
            }
        }

        if (downloadAlpha > 0.01f) {
            // No expandido, a linha principal sobe e o título vai embaixo.
            val mainCy = cy - dp(9f) * titleAlpha
            drawDownload(canvas, cx, mainCy, w)
        }

        if (contentAlpha <= 0.01f) return
        val iconOffset = dp(ICON_OFFSET_DP)
        val scale = 0.82f + 0.18f * contentAlpha

        drawLock(canvas, cx - iconOffset, cy, scale)
        // Rostinho e check fazem crossfade no mesmo lugar.
        if (checkMix < 0.99f) drawFace(canvas, cx + iconOffset, cy, scale, (1f - checkMix))
        if (checkMix > 0.01f) drawCheck(canvas, cx + iconOffset, cy, scale, checkMix)
    }

    private fun drawDownload(canvas: Canvas, cx: Float, cy: Float, pillW: Float) {
        val a = downloadAlpha * yieldAlpha
        val iconOffset = dp(ICON_OFFSET_DP)
        val leftX = cx - iconOffset
        val rightX = cx + iconOffset
        val info = download

        if (downloadComplete || info == null) {
            // Conclusão: check verde de um lado, "Pronto" do outro.
            val checkPaint = withAlpha(greenStroke, a)
            checkPaint.strokeWidth = dp(3f)
            val check = Path().apply {
                moveTo(leftX - dp(7f), cy + dp(0.5f))
                lineTo(leftX - dp(2.2f), cy + dp(5.4f))
                lineTo(leftX + dp(7.4f), cy - dp(5.6f))
            }
            canvas.drawPath(check, checkPaint)
            val paint = withAlpha(percentPaint, a)
            paint.textSize = dp(13.5f)
            canvas.drawText("Pronto", rightX, cy + dp(4.8f), paint)
            return
        }

        // Anel de progresso com seta de download dentro (esquerda).
        val ringR = dp(11f)
        val ringRect = RectF(leftX - ringR, cy - ringR, leftX + ringR, cy + ringR)
        canvas.drawArc(ringRect, 0f, 360f, false, withAlpha(ringTrack, a))
        if (info.percent >= 0) {
            canvas.drawArc(
                ringRect, -90f, info.percent * 3.6f, false,
                withAlpha(ringProgress, a)
            )
        } else {
            canvas.drawArc(
                ringRect, spinAngle, 110f, false, withAlpha(ringProgress, a)
            )
        }
        val arrowPaint = withAlpha(whiteStroke, a)
        arrowPaint.strokeWidth = dp(2f)
        if (info.systemUpdate) {
            // v1.1.5 fallback overlay: setas circulares de
            // atualização dentro do anel (nativo é o caminho real).
            val r = dp(5.2f)
            val oval = RectF(leftX - r, cy - r, leftX + r, cy + r)
            canvas.drawArc(oval, 180f, 150f, false, arrowPaint)
            canvas.drawArc(oval, 0f, 150f, false, arrowPaint)
            val heads = Path().apply {
                moveTo(leftX + dp(5.4f), cy - dp(2.4f))
                lineTo(leftX + dp(5.1f), cy - dp(5.8f))
                lineTo(leftX + dp(2f), cy - dp(4.8f))
                moveTo(leftX - dp(5.4f), cy + dp(2.4f))
                lineTo(leftX - dp(5.1f), cy + dp(5.8f))
                lineTo(leftX - dp(2f), cy + dp(4.8f))
            }
            canvas.drawPath(heads, arrowPaint)
        } else {
            val arrow = Path().apply {
                moveTo(leftX, cy - dp(5.5f))
                lineTo(leftX, cy + dp(3.5f))
                moveTo(leftX - dp(3.8f), cy - dp(0.5f))
                lineTo(leftX, cy + dp(3.8f))
                lineTo(leftX + dp(3.8f), cy - dp(0.5f))
                moveTo(leftX - dp(5f), cy + dp(6.5f))
                lineTo(leftX + dp(5f), cy + dp(6.5f))
            }
            canvas.drawPath(arrow, arrowPaint)
        }

        // Porcentagem (direita); indeterminado não mostra número.
        if (info.percent >= 0) {
            val label = if (info.extraCount > 0) {
                "${info.percent}% +${info.extraCount}"
            } else {
                "${info.percent}%"
            }
            val paint = withAlpha(percentPaint, a)
            if (info.extraCount > 0) paint.textSize = dp(12.5f)
            canvas.drawText(label, rightX, cy + dp(5.2f), paint)
        }

        // Título na expansão inicial, embaixo, truncado com reticências.
        if (titleAlpha > 0.01f) {
            val paint = withAlpha(titlePaint, a * titleAlpha)
            val maxW = pillW - dp(28f)
            var title = info.title
            if (paint.measureText(title) > maxW) {
                val count = paint.breakText(title, true, maxW - dp(10f), null)
                title = title.take(count.coerceAtLeast(1)).trimEnd() + "…"
            }
            canvas.drawText(title, cx, cy + dp(24f), paint)
        }
    }

    private fun withAlpha(paint: Paint, alpha01: Float): Paint {
        val p = Paint(paint)
        p.alpha = (255 * alpha01.coerceIn(0f, 1f)).toInt()
        return p
    }

    private fun drawLock(canvas: Canvas, cx: Float, cy: Float, scale: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)
        val a = contentAlpha * yieldAlpha
        // Arco (shackle): gira em torno da dobradiça esquerda ao abrir.
        canvas.save()
        val hingeX = dp(-4.6f)
        val hingeY = dp(-1.5f)
        canvas.rotate(-34f * lockOpen, hingeX, hingeY)
        val shackle = Path().apply {
            moveTo(hingeX, hingeY)
            lineTo(hingeX, dp(-4.2f))
            arcTo(RectF(dp(-4.6f), dp(-8.8f), dp(4.6f), dp(0.4f)), 180f, 180f)
            lineTo(dp(4.6f), hingeY)
        }
        canvas.drawPath(shackle, withAlpha(whiteStroke, a))
        canvas.restore()
        // Corpo do cadeado.
        val body = RectF(dp(-7.2f), dp(-1.5f), dp(7.2f), dp(8.6f))
        canvas.drawRoundRect(body, dp(2.6f), dp(2.6f), withAlpha(whiteFill, a))
        canvas.drawCircle(0f, dp(3.4f), dp(1.7f), withAlpha(blackFill, a))
        canvas.restore()
    }

    private fun drawFace(canvas: Canvas, cx: Float, cy: Float, scale: Float, alphaMul: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(scale, scale)
        val paint = withAlpha(greenStroke, contentAlpha * yieldAlpha * alphaMul)
        val r = dp(9.5f)      // meio-lado do quadrado do rostinho
        val c = dp(4.6f)      // comprimento de cada canto
        val corner = dp(3.2f) // raio do canto
        // Quatro cantos arredondados estilo Face ID.
        val corners = Path().apply {
            // superior esquerdo
            moveTo(-r, -r + c); lineTo(-r, -r + corner)
            quadTo(-r, -r, -r + corner, -r); lineTo(-r + c, -r)
            // superior direito
            moveTo(r - c, -r); lineTo(r - corner, -r)
            quadTo(r, -r, r, -r + corner); lineTo(r, -r + c)
            // inferior direito
            moveTo(r, r - c); lineTo(r, r - corner)
            quadTo(r, r, r - corner, r); lineTo(r - c, r)
            // inferior esquerdo
            moveTo(-r + c, r); lineTo(-r + corner, r)
            quadTo(-r, r, -r, r - corner); lineTo(-r, r - c)
        }
        canvas.drawPath(corners, paint)
        // Olhos, nariz e sorriso.
        val face = Path().apply {
            moveTo(dp(-3.6f), dp(-3.4f)); lineTo(dp(-3.6f), dp(-0.8f))
            moveTo(dp(3.6f), dp(-3.4f)); lineTo(dp(3.6f), dp(-0.8f))
            moveTo(0f, dp(-2.6f)); lineTo(0f, dp(1.8f)); lineTo(dp(-1.8f), dp(1.8f))
            moveTo(dp(-3.8f), dp(4.4f))
            quadTo(0f, dp(7.4f), dp(3.8f), dp(4.4f))
        }
        canvas.drawPath(face, paint)
        canvas.restore()
    }

    private fun drawCheck(canvas: Canvas, cx: Float, cy: Float, scale: Float, alphaMul: Float) {
        canvas.save()
        canvas.translate(cx, cy)
        // Check entra com leve "pop".
        val pop = scale * (0.8f + 0.2f * alphaMul)
        canvas.scale(pop, pop)
        val paint = withAlpha(greenStroke, contentAlpha * yieldAlpha * alphaMul)
        paint.strokeWidth = dp(3f)
        val check = Path().apply {
            moveTo(dp(-7f), dp(0.5f))
            lineTo(dp(-2.2f), dp(5.4f))
            lineTo(dp(7.4f), dp(-5.6f))
        }
        canvas.drawPath(check, paint)
        canvas.restore()
    }

    companion object {
        /** Diagnóstico v0.6.1: último pontinho efetivamente desenhado. */
        @Volatile
        var privacyDotDrawnLabel: String = "nenhum"

        const val IDLE_HEIGHT_DP = 34f
        const val AUTH_HEIGHT_DP = 38f
        const val EXPANDED_HEIGHT_DP = 56f
        // v0.3: no vídeo da v0.2 a cápsula nativa do bloqueio era bem mais
        // estreita que o AUTH do overlay (112+64=176dp, ícones a ±52dp nas
        // bordas), gerando salto de largura ao desbloquear. AUTH desceu
        // pra 112+36=148dp, ícones a ±40dp da câmera.
        // v1.0.1: medição frame a frame do vídeo dele (v0.9.0, 20:28)
        // mostrou que ainda sobrava salto: cápsula nativa do bloqueio
        // ~154px no vídeo contra ~181px do AUTH/OPEN (+18%), mesmo
        // centro e mesma altura, ícones nos mesmos centros. AUTH agora
        // é pill+22 (110+22=132dp) e a cápsula do bloqueio subiu de 1
        // pra 2 espaços/lado (NativeIsland.lockedSpacesPerSide, alvo
        // os mesmos ~132dp) — os dois se encontram no meio em vez de
        // um pular pro tamanho do outro. Download compacto mantém
        // pill+36 (não é parte da transição de desbloqueio).
        const val AUTH_EXTRA_DP = 22f
        const val DOWNLOAD_EXTRA_DP = 36f
        const val EXPANDED_EXTRA_DP = 118f
        const val MAX_EXPANDED_WIDTH_DP = 252f
        const val ICON_OFFSET_DP = 40f
        const val INTRO_MS = 2_600L
        /** Fade de yielding é 260ms; watchdog de snap bem depois. */
        const val YIELD_FADE_WATCHDOG_MS = 600L
        /**
         * Altura de referência da janela (expandido + margem). O ajuste
         * vertical dele foi calibrado com a janela antiga de 68dp e a
         * pílula centrada nela; o serviço preserva esse centro ao
         * encolher a janela por estado (v0.5.2).
         */
        const val WINDOW_HEIGHT_DP = 68
        const val WINDOW_MARGIN_W_DP = 16f
        const val WINDOW_MARGIN_H_DP = 12f
        fun windowWidthDp(pillWidthDp: Int): Int =
            max(pillWidthDp, min(pillWidthDp + EXPANDED_EXTRA_DP, MAX_EXPANDED_WIDTH_DP).toInt()) + 16
        fun minAuthDisplayMs(): Long = 120L
        fun clamp01(v: Float): Float = min(1f, max(0f, v))
    }
}
