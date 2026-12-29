package com.prismisland.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import kotlin.math.roundToInt

/**
 * Ilha nativa do HyperOS (focus notification): IDLE permanente
 * (v0.9.0) + cápsula da TELA DE BLOQUEIO, na MESMA notificação.
 *
 * Por que existe: no teste da v0.1 (POCO X6 Pro, 2026-12-20) o overlay
 * próprio funcionou desbloqueado, mas o HyperOS escondeu o
 * TYPE_APPLICATION_OVERLAY sobre o keyguard mesmo com FLAG_SHOW_WHEN_LOCKED.
 * Quem consegue desenhar no bloqueio é o SystemUI, via notificação focus
 * nativa com extras "miui.focus.param" e islandProperty=0 — é o mecanismo
 * que o HyperBridge (Apache-2.0) usa no "Show on lock screen" da v0.6.0 e
 * na Permanent Island. Implementação própria a partir da documentação
 * pública deles (hyper-bridge.app / HyperIsland ToolKit); nenhum código ou
 * asset copiado. Os ícones de cadeado/rostinho são desenhados aqui.
 *
 * Estrutura pesquisada (param_v2):
 * - JSON em extras["miui.focus.param"]; imagens (Icon) em
 *   extras["miui.focus.pics"] (Bundle), referenciadas por chave
 *   "miui.focus.pic_<nome>" no JSON. Chaves duplicadas com/sem prefixo,
 *   como o HyperBridge faz, para o template achar de qualquer jeito.
 * - param_island.islandProperty: 1 = só desbloqueado (SystemUI esconde no
 *   keyguard); 0 = pode renderizar no keyguard. Só vale se a notificação
 *   for postada com a tela acesa — por isso postamos no SCREEN_ON
 *   bloqueado e cancelamos no desbloqueio/tela apagada.
 * - smallIslandArea (pílula colapsada) aceita imageTextInfoLeft/Right
 *   (zona A/B): ícone de um lado da câmera, ícone do outro. É onde vão o
 *   cadeado fechado (esquerda) e o rostinho verde (direita). bigIslandArea
 *   (expandido ao tocar/segurar) repete os dois ícones.
 * - islandPriority 0–1 = baixo/background, 2 = popup. Usamos 1.
 * - enableFloat=false: sem banner flutuante, só a cápsula.
 *
 * Rodada 3 (v0.3) — cartão cinza vazio no bloqueio: no vídeo de teste da
 * v0.2 a cápsula apareceu, mas junto veio um cartão vazio abaixo do
 * relógio. Causa, comparando com a Permanent Island do HyperBridge
 * (PermanentIslandManager, commit 731b579) e o modelo ParamV2 do
 * HyperIsland ToolKit: faltava "isShowNotification":false no param_v2
 * (o campo se chama isShowNotification, default true = mostra o cartão
 * da notificação na shade/keyguard; como nosso baseInfo era só espaços,
 * o cartão saía em branco). A Permanent Island também usa
 * islandFirstFloat=false, reopen=true, expandedTime=0, dismissIsland
 * false, prioridade mínima e NÃO manda baseInfo. Aplicamos esse conjunto
 * aqui (implementação própria, sem copiar código/asset).
 *
 * Pré-requisitos no HyperOS (configurações de notificação do app):
 * permitir notificações + Focus notifications (HyperOS 3) / HyperIsland
 * (HyperOS 4) + Mostrar na tela de bloqueio + notificações flutuantes.
 * Sem isso o SystemUI ignora a ilha silenciosamente — o log registra a
 * postagem, mas só o aparelho prova a renderização.
 */
object NativeIsland {

    const val CHANNEL_ID = "prism_island_focus"
    const val NOTIF_ID = 2

    /**
     * O que a notificação única está mostrando agora. Idle e bloqueio
     * são a MESMA notificação (mesmo ID) trocando conteúdo/property:
     * nunca duas cápsulas nossas, sem cancel->post piscando entre
     * idle e cadeado. Quem cancela de verdade é o desbloqueio (o
     * overlay anima) e o serviço parar.
     */
    enum class Kind { NONE, IDLE, LOCKED, UNLOCK, MUSE }

    @Volatile
    var postedKind: Kind = Kind.NONE
        private set

    val isPosted: Boolean get() = postedKind != Kind.NONE

    // v1.4.10 (log 11:09): Muse posta no MESMO ID 2; sem
    // marcar o kind, postedKind ficava UNLOCK e o supervisor
    // tratava como orfa em loop de handoff forcado.
    fun markMusePosted() { postedKind = Kind.MUSE; lastIdleKey = "" }
    fun clearKindForSuccessor() {
        if (postedKind == Kind.LOCKED || postedKind == Kind.UNLOCK) {
            postedKind = Kind.NONE; lastIdleKey = ""
        }
    }

    /** v1.4.0: a notificação existe DE VERDADE no sistema?
     * postedKind é crença nossa; HyperOS pode derrubar a
     * cápsula em silêncio (pílula some na home, v1.3.9). */
    fun isNotificationActive(ctx: Context): Boolean = try {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.activeNotifications.any { it.id == NOTIF_ID && it.packageName == ctx.packageName }
    } catch (_: Exception) { false }

    // Última idle postada, pra não repostar igual à toa (repost no
    // mesmo ID é update no lugar, mas morph repetido pode piscar).
    private var lastIdleKey: String = ""
    private var lastPostKey: String = ""
    private var lastPostAtMs: Long = 0L

    private var lastChannelState: String = ""

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // v1.5.4: REVERTE o canal _v2 HIGH da v1.5.3. No teste
        // dele a cápsula do bloqueio PAROU de aparecer e o cinza
        // continuou — ou seja, importância do canal não era a
        // causa do cinza, e o canal novo nasceu sem as
        // configurações por canal que ele já tinha no antigo
        // (foco/bloqueio no HyperOS são por canal). Recriar o ID
        // antigo restaura o canal deletado com as configurações
        // dele (comportamento do Android pra canal deletado).
        // Instalação nova: LOW, igual ao canal que funcionava
        // no bloqueio até a v1.5.2.
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "native_channel_name"), NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = L10n.t(ctx, "native_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
        val real = nm.getNotificationChannel(CHANNEL_ID)
        val state = "canal=$CHANNEL_ID importancia=${real?.importance} " +
            "lockscreenVis=${real?.lockscreenVisibility} badge=${real?.canShowBadge()}"
        if (state != lastChannelState) {
            lastChannelState = state
            Diag.log(ctx, "nativa: $state")
        }
    }

    /**
     * Largura da idle nativa (v1.0.3): MESMA fórmula da cápsula do
     * bloqueio ([lockedSpacesPerSide]), por pedido dele em
     * 2026-12-20 20:44 — "a pílula tá muito grande, msm com ela no
     * mínimo, deixa do msm tamanho do q fica na tela de bloqueio".
     * Antes a idle usava (dp-54)/8 = 7 espaços/lado nos 110dp dele
     * (e 4/lado até no mínimo do slider, 90dp), enquanto o bloqueio
     * usa 2/lado nos mesmos 110dp — a idle nascia bem maior que a
     * cápsula aprovada. Agora idle e bloqueio têm o mesmo nº de
     * espaços e a mesma estrutura de zonas (pics transparentes do
     * mesmo tamanho dos ícones cadeado/rostinho, ver [idlePics]),
     * então o SystemUI desenha as duas do mesmo tamanho em qualquer
     * posição do slider: mínimo 90dp -> 0 espaços/lado (bem menor
     * que os 4/lado de antes), 110dp dele -> 2/lado, padrão 112dp
     * -> 2/lado. O slider continua ajustando em torno desse tamanho
     * (e a largura do overlay/AUTH), sem resetar a preferência
     * salva: o valor guardado não muda, só o mapeamento pra espaços.
     */
    fun idleSpacesPerSide(widthDp: Int): Int =
        // v1.4.7: piso de 1 espaço/lado. No slider 90 a fórmula
        // dava 0: zonas só com pic transparente + title vazio,
        // e o SystemUI mantinha a notificação ativa sem desenhar
        // cápsula nenhuma (log dele 2026-12-22 09:22: idle
        // postada, ativa=true, reassert geometria espacos=0,
        // pílula invisível na home). 1 espaço/lado é o mínimo
        // desenhável centrado; o slider salvo não muda.
        lockedSpacesPerSide(widthDp).coerceAtLeast(1)

    /**
     * Espaços/lado da cápsula do BLOQUEIO (v1.0.1). Antes era fixo
     * 1 espaço/lado, independente do slider — e a idle usa
     * [idleSpacesPerSide] (antes 7/lado nos 110dp dele): variantes com
     * larguras bem diferentes. Medição do vídeo dele na v0.9.0
     * (20:28, frame a frame): cápsula do bloqueio ~154px no vídeo
     * (≈124dp, com 1 espaço/lado + ícones cadeado/rostinho) contra
     * ~181px do AUTH/OPEN do overlay (146dp na época) — salto de
     * +18% ao desbloquear, mesmo centro/altura/ícones. Correção
     * dos dois lados: AUTH desceu pra pill+22 (132dp nos 110 dele,
     * IslandView.AUTH_EXTRA_DP) e o bloqueio sobe pra mirar os
     * mesmos pill+22: cada +1 espaço/lado vale ~8dp de largura
     * total (mesma derivada do mapeamento da idle), então
     * espaços = (pill+22 - 116) / 8, onde 116 = 124 medidos com
     * 1 espaço/lado menos os 8dp desse espaço. Nos 110 dele dá
     * 2 espaços/lado. É aproximação calibrada por medição, não
     * promessa: o log registra espaços do bloqueio e da idle pra
     * ajustar pelo próximo vídeo dele se ainda sobrar salto.
     */
    fun lockedSpacesPerSide(widthDp: Int): Int =
        ((widthDp + 22 - 116) / 8.0).roundToInt().coerceIn(0, 16)

    /**
     * Posta/atualiza a IDLE nativa permanente (v0.9.0, decisão dele:
     * "eu quero assim, na ilha nativa" — o overlay sumia na central
     * de notificações/controle, print 20:13; a nativa quem desenha
     * é o SystemUI, então aparece lá e no bloqueio). Conjunto da
     * Permanent Island: isShowNotification=false (sem cartão na
     * shade/central), islandFirstFloat=false, reopen=true,
     * expandedTime=0, dismissIsland=false, prioridade mínima,
     * timeout 24h, sem baseInfo, ongoing. islandProperty=1
     * desbloqueado (no bloqueio quem assume é a variante LOCKED,
     * property=0, na mesma notificação). v1.4.9: islandPriority=1
     * + Notification.PRIORITY_HIGH (antes 0 + PRIORITY_MIN, a
     * única cápsula nossa nessa combinação): no TikTok ele viu a
     * idle CINZA uniforme (#1F1F1F medido no print 10:47), cara
     * de cápsula background/rebaixada do SystemUI; cadeado/
     * download/gravador (prioridade 2 + HIGH) sempre pretos.
     * 1 segue abaixo das ilhas popup (2), e o yielding cancela a
     * idle quando a música entra, sem competir. Pontinho
     * mic/câmera vai como pic na zona direita — sem overlay
     * duplicado por cima da cápsula nativa.
     */
    fun postIdle(ctx: Context, widthDp: Int, mic: Boolean, camera: Boolean, force: Boolean = false, fresh: Boolean = false) {
        val spaces = idleSpacesPerSide(widthDp)
        val key = "idle w=$widthDp spaces=$spaces mic=$mic camera=$camera"
        if (!force && postedKind == Kind.IDLE && lastIdleKey == key) return
        post(
            ctx,
            kind = Kind.IDLE,
            json = idleIslandJson(spaces, mic, camera),
            pics = idlePics(mic, camera),
            title = "Prism Island",
            text = L10n.t(ctx, "native_idle_text"),
            priority = Notification.PRIORITY_HIGH,
            fresh = fresh,
            logMsg = "nativa-idle: postada (islandProperty=1, " +
                "islandPriority=2, fundo=#000000, fresh=$fresh, largura " +
                "slider=${widthDp}dp -> $spaces espaços/lado " +
                "(= bloqueio ${lockedSpacesPerSide(widthDp)}/lado, alvo ~${widthDp + 22}dp)" +
                " geometriaFinal espacos=$spaces blankLen=$spaces dismiss=false variante=${idleVariant + 1}" +
                (if (mic || camera) ", pontinho " +
                    listOfNotNull(
                        if (camera) "verde câmera" else null,
                        if (mic) "laranja mic" else null
                    ).joinToString("+") else "") + ")"
        )
        if (postedKind == Kind.IDLE) lastIdleKey = key
    }

    /**
     * Posta/atualiza a cápsula do bloqueio. Chamar só com a tela acesa.
     * v1.3.9 (vídeo dele 23:02: cadeado+rostinho reaparecendo na
     * home desbloqueado, junto da ilha da música): guarda central —
     * LOCKED só posta com o keyguard REALMENTE bloqueado, conferido
     * aqui no instante da postagem. Qualquer chamador atrasado
     * (burst do face confirm, vigia de geração velha, SCREEN_ON
     * correndo com o desbloqueio) é recusado e logado, nunca
     * reposta o cadeado desbloqueado.
     */
    // v1.4.1: variante alternada do ticker (espaço invisível)
    // pra repost de reassert NÃO ser idêntico — update igual no
    // mesmo ID o SystemUI pode ignorar e a cápsula segue sem
    // desenhar no bloqueio (print dele 2026-12-22 08:26).
    private var lockVariant: Int = 0

    fun postLocked(
        ctx: Context, widthDp: Int, force: Boolean = false,
        // v1.4.2: face confirm derruba isDeviceLocked ANTES do
        // USER_PRESENT (log dele 2026-12-22 08:38) — nesse
        // intervalo ele ainda está na tela de bloqueio e o
        // cadeado TEM que postar property=0. Só o serviço passa
        // true, e só no estado "aguardando USER_PRESENT".
        allowFaceConfirmed: Boolean = false,
        // v1.5.4: fresh = cancela e posta notificação NOVA.
        // Cápsula pré-postada no SCREEN_OFF nasce fora do
        // keyguard; update no mesmo ID ao acender não faz o
        // SystemUI criar a cápsula do bloqueio (ele 12:23:
        // desligou a tela -> bloqueio sem cápsula -> cinza ao
        // desbloquear). Fresh no SCREEN_ON cria com tela acesa.
        fresh: Boolean = false
    ) {
        val km = ctx.getSystemService(Context.KEYGUARD_SERVICE)
            as android.app.KeyguardManager
        // v1.4.5: keyguard na tela (isKeyguardLocked) também é
        // bloqueio pra cápsula — face confirm aguardando
        // deslizar posta; home (os dois false) nunca posta,
        // mesmo com allowFaceConfirmed de ciclo velho.
        if (!km.isDeviceLocked && !km.isKeyguardLocked &&
            !allowFaceConfirmed
        ) {
            Diag.log(
                ctx,
                "desbloqueio: postLocked RECUSADO desbloqueado " +
                    "(keyguardLocked=${km.isKeyguardLocked}, kind=$postedKind) — " +
                    "cadeado nao reposta fora do bloqueio"
            )
            return
        }
        val spaces = lockedSpacesPerSide(widthDp)
        // v1.3.7 debounce: repost idêntico do cadeado em <1,2s
        // (vigia 1s + burst) só faz o SystemUI piscar/morphar.
        val now = android.os.SystemClock.elapsedRealtime()
        // v1.4.1: force fura o debounce — o burst do SCREEN_ON
        // (0/150/400/800ms) era quase todo barrado por ele, então
        // se a primeira postagem caía no instante errado do
        // keyguard, nenhuma das outras chegava ao SystemUI.
        if (!force && postedKind == Kind.LOCKED && lastPostKey == "locked w=$widthDp" && now - lastPostAtMs < 1_200L) return
        lastPostKey = "locked w=$widthDp"; lastPostAtMs = now
        lockVariant++
        post(
            ctx,
            kind = Kind.LOCKED,
            json = lockIslandJson(spaces, lockVariant),
            pics = lockPics(),
            title = "Prism Island",
            text = L10n.t(ctx, "native_lock_text"),
            priority = Notification.PRIORITY_HIGH,
            fresh = fresh,
            logMsg = "desbloqueio: cápsula BLOQUEIO postada " +
                "(islandProperty=0, islandPriority=2, force=$force, fresh=$fresh, " +
                "variante=$lockVariant, " +
                "islandTimeout=24h, cadeado+rostinho, mesma notificação, " +
                "slider=${widthDp}dp -> $spaces espaços/lado, alvo AUTH=" +
                "${widthDp + 22}dp; idle usa os mesmos ${idleSpacesPerSide(widthDp)}/lado)"
        )
    }

    /**
     * Frame da animação de desbloqueio NATIVA (v1.2.7, pedido
     * dele: "melhorar a animação de desbloqueio, deixar na ilha
     * nativa"). Mesma notificação da cápsula do bloqueio,
     * repostada no mesmo ID: quem faz o morph de largura/
     * conteúdo é o SystemUI, sem overlay no meio (antes:
     * cancelava a cápsula e o overlay animava AUTH/OPEN por
     * cima — a troca de desenhista era o picote).
     * stage 0 = cadeado fechado + rostinho (início do teste
     * manual desbloqueado); 1 = arco entreaberto + rostinho;
     * 2 = cadeado aberto + check verde. islandProperty 0->1
     * (já desbloqueou: a cápsula passa a valer no desbloqueado)
     * e needCloseAnimation=true nesta variante pra o SystemUI
     * animar a troca em vez de cortar seco. Retorna false se a
     * postagem falhou — aí o serviço cai pro overlay (fallback).
     */
    fun postUnlockFrame(ctx: Context, widthDp: Int, stage: Int): Boolean {
        val spaces = lockedSpacesPerSide(widthDp)
        return post(
            ctx,
            kind = Kind.UNLOCK,
            json = unlockIslandJson(spaces, stage),
            pics = unlockPics(stage),
            title = "Prism Island",
            text = L10n.t(ctx, "native_lock_text"),
            priority = Notification.PRIORITY_HIGH,
            logMsg = "desbloqueio-nativo: frame $stage postado " +
                "(mesma notificação, islandProperty=1, " +
                "needCloseAnimation=true, $spaces espaços/lado)"
        )
    }

    @Suppress("DEPRECATION") // setPriority: ainda é o sinal de prioridade mínima
    private fun post(
        ctx: Context, kind: Kind, json: String, pics: Bundle,
        title: String, text: String, logMsg: String,
        priority: Int = Notification.PRIORITY_MIN,
        fresh: Boolean = false
    ): Boolean {
        try {
            ensureChannel(ctx)
            val extras = Bundle()
            extras.putString("miui.focus.param", json)
            extras.putBundle("miui.focus.pics", pics)

            val notification = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                // Prioridade mínima, igual à Permanent Island: sem ícone
                // na status bar e sem disputar atenção na shade.
                .setPriority(priority)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_STATUS)
                // Segurança anti-órfã: se o serviço morrer, a notificação
                // expira sozinha. 24h igual à Permanent Island — com
                // isShowNotification=false ela é invisível na shade, e
                // ficar postada entre um acender e outro (sem cancelar no
                // SCREEN_OFF) faz a cápsula já estar lá ao acordar.
                .setTimeoutAfter(24 * 60 * 60 * 1000L)
                .setExtras(extras)
                .build()

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (fresh) nm.cancel(NOTIF_ID)
            nm.notify(NOTIF_ID, notification)
            postedKind = kind
            if (kind != Kind.IDLE) lastIdleKey = ""
            Diag.log(ctx, logMsg)
            return true
        } catch (e: Exception) {
            postedKind = Kind.NONE
            lastIdleKey = ""
            Diag.log(ctx, "ERRO postando ilha nativa ($kind): ${e.javaClass.simpleName}: ${e.message}")
            return false
        }
    }

    private fun lockPics(): Bundle {
        val pics = Bundle()
        fun putPic(name: String, bmp: Bitmap) {
            val icon = Icon.createWithBitmap(bmp)
            pics.putParcelable("miui.focus.pic_$name", icon)
            pics.putParcelable("pic_$name", icon)
        }
        putPic("lock", lockBitmap())
        putPic("face", faceBitmap())
        putPic("hidden_pixel", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        return pics
    }

    private fun unlockPics(stage: Int): Bundle {
        val pics = Bundle()
        fun putPic(name: String, bmp: Bitmap) {
            val icon = Icon.createWithBitmap(bmp)
            pics.putParcelable("miui.focus.pic_$name", icon)
            pics.putParcelable("pic_$name", icon)
        }
        when (stage) {
            0 -> { putPic("lock", lockBitmap()); putPic("face", faceBitmap()) }
            1 -> { putPic("lock_half", lockBitmap(openDegrees = 28f)); putPic("face", faceBitmap()) }
            else -> { putPic("lock_open", lockBitmap(openDegrees = 52f)); putPic("check", checkBitmap()) }
        }
        putPic("hidden_pixel", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        return pics
    }

    private fun idlePics(mic: Boolean, camera: Boolean): Bundle {
        val pics = Bundle()
        fun putPic(name: String, bmp: Bitmap) {
            val icon = Icon.createWithBitmap(bmp)
            pics.putParcelable("miui.focus.pic_$name", icon)
            pics.putParcelable("pic_$name", icon)
        }
        // v1.0.3: pic transparente do MESMO tamanho (96px) dos
        // ícones cadeado/rostinho do bloqueio — mesma estrutura de
        // zonas, pra cápsula idle renderizar do mesmo tamanho da
        // do bloqueio (antes era 1px, zona potencialmente menor).
        putPic("hidden_pixel", Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888))
        if (mic || camera) putPic("privacy_dot", privacyDotBitmap(mic, camera))
        return pics
    }

    // v1.4.8: repost fresco cancel+post da v1.4.7 REMOVIDO —
    // cancelar a cada ~6s piscava a pilula na home/WhatsApp
    // (log dele 09:54). Reassert e update no mesmo ID, sem
    // cancel: o SystemUI morpha sem frame vazio.

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            if (postedKind != Kind.NONE) {
                Diag.log(ctx, "vida: idle nativa cancelada ($reason, era $postedKind)")
            }
            postedKind = Kind.NONE
            lastIdleKey = ""
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cancelando ilha nativa: ${e.message}")
        }
    }

    /**
     * Limpeza anti-fantasma (v1.2.9, bug dele 2026-12-21
     * 09:03: ao atualizar o app a ilha ficava invisível e às
     * vezes aparecia pílula CINZA vazia no topo). Atualizar
     * mata o processo sem onDestroy: as notificações focus
     * da versão velha (idle/cadeado, download, gravador,
     * OTP, notificação) podem sobreviver órfãs no SystemUI,
     * que desenha a cápsula vazia/cinza sem dono. Cancela
     * TODAS pelos IDs conhecidos, mesmo que este processo
     * novo ache que nada está postado (postedKind nasce
     * NONE) — quem chama reposta a idle limpa em seguida.
     */
    fun cancelStaleIslandNotifications(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            // 2=idle/bloqueio, 3=download, 4=gravador, 5=OTP,
            // 6=notificação. O FGS (1) quem repõe é o serviço.
            listOf(NOTIF_ID, 3, 4, 5, 6).forEach { nm.cancel(it) }
            Diag.log(
                ctx,
                "vida: cápsulas velhas canceladas ($reason, " +
                    "era $postedKind neste processo; sem fantasma cinza)"
            )
            postedKind = Kind.NONE
            lastIdleKey = ""
        } catch (e: Exception) {
            Diag.log(
                ctx,
                "vida: ERRO cancelando cápsulas velhas: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    /** Cancela SÓ se o que está postado é a idle (não mexe no cadeado). */
    fun cancelIdle(ctx: Context, reason: String) {
        if (postedKind != Kind.IDLE) return
        cancel(ctx, reason)
    }

    /**
     * JSON param_v2 da cápsula do bloqueio. Texto de espaços nas zonas
     * (v1.0.1: [lockedSpacesPerSide], não mais 1 fixo): o template
     * espera textInfo, e espaço é invisível (mesmo truque da
     * Permanent Island para controlar largura sem mostrar texto).
     */
    private fun lockIslandJson(spaces: Int, variant: Int = 0): String {
        val blank = " ".repeat(spaces)
        val left =
            """{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_lock"},"textInfo":{"title":"$blank"}}"""
        val right =
            """{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_face"},"textInfo":{"title":"$blank"}}"""
        // needCloseAnimation=false (v1.0.4): com true, cancelar a
        // cápsula no desbloqueio fazia o SystemUI animar o
        // fechamento e sobrava um frame de pílula preta VAZIA
        // (ícones já recolhidos) por cima do overlay AUTH — o
        // frame vazio de ~7,45s no vídeo dele da v1.0.3. Sem a
        // animação, o cancelamento revela na hora o overlay já
        // desenhado por baixo, com cadeado+rostinho. Vale também
        // pra idle (cancelar pra música/gravador/download não
        // pode deixar cápsula vazia fechando na tela).
        // Sem baseInfo de propósito (igual à Permanent Island): baseInfo é
        // o template do cartão expandido; com texto de espaços ele virava
        // o cartão cinza vazio do teste da v0.2. isShowNotification=false
        // é o campo que manda o SystemUI NÃO mostrar o cartão da
        // notificação na shade/keyguard — só a cápsula. islandFirstFloat
        // false: nada de abrir expandido na primeira aparição.
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_lock",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"Prism Island${if (variant % 2 == 0) "" else " "}",
          "chatInfo":{"type":1,"title":"Prism Island","content":"Prism Island","picProfile":"miui.focus.pic_lock","appIconPkg":"com.prismisland.app"},
          "bgInfo":{"type":1,"colorBg":"#000000"},
          "param_island":{
            "islandProperty":0,
            "islandPriority":2,
            "highlightColor":"#000000",
            "islandTimeout":86400000,
            "dismissIsland":false,
            "needCloseAnimation":false,
            "expandedTime":0,
            "bigIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right},
            "smallIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right}
          }
        }}
        """.trimIndent()
    }

    /**
     * JSON param_v2 dos frames de desbloqueio (v1.2.7). Mesmo
     * business da cápsula do bloqueio ("prism_island_lock"):
     * trocar o business no meio pode fazer o SystemUI tratar
     * como ilha nova e cortar o morph. islandProperty=1 (já
     * desbloqueou) e needCloseAnimation=true pra troca animar.
     * Limite honesto: o morph é do SystemUI — duração, spring e
     * overshoot são dele, não nossos; só o aparelho diz se
     * ficou mais suave que o overlay.
     */
    private fun unlockIslandJson(spaces: Int, stage: Int): String {
        val blank = " ".repeat(spaces)
        val leftPic = when (stage) {
            0 -> "lock"
            1 -> "lock_half"
            else -> "lock_open"
        }
        val rightPic = if (stage >= 2) "check" else "face"
        val left =
            """{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_$leftPic"},"textInfo":{"title":"$blank"}}"""
        val right =
            """{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_$rightPic"},"textInfo":{"title":"$blank"}}"""
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_lock",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"Prism Island",
          "bgInfo":{"type":1,"colorBg":"#000000"},
          "chatInfo":{"type":1,"title":"Prism Island","content":"Prism Island","picProfile":"miui.focus.pic_hidden_pixel","appIconPkg":"com.prismisland.app"},
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "highlightColor":"#000000",
            "dismissIsland":false,
            "needCloseAnimation":true,
            "expandedTime":0,
            "bigIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right},
            "smallIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right}
          }
        }}
        """.trimIndent()
    }

    /**
     * JSON param_v2 da IDLE permanente. Mesma estrutura de zonas que
     * já renderizou no aparelho dele (cápsula do bloqueio): pic
     * transparente de 96px (mesmo tamanho dos ícones do bloqueio,
     * v1.0.3) + texto de espaços de cada lado da câmera.
     * Com mic/câmera, a zona direita troca o pixel invisível pelo
     * pontinho (verde câmera / laranja mic / os dois lado a lado).
     * Sem baseInfo e isShowNotification=false: nenhum cartão na
     * central de notificações, só a cápsula no topo.
     */
    private var idleVariant: Int = 0
    private fun idleIslandJson(spaces: Int, mic: Boolean, camera: Boolean): String {
        idleVariant++
        val blank = " ".repeat(spaces)
        val left =
            """{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$blank"}}"""
        val rightPic = if (mic || camera) "privacy_dot" else "hidden_pixel"
        val right =
            """{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_$rightPic"},"textInfo":{"title":"$blank"}}"""
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_idle",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"Prism Island${if (idleVariant % 2 == 0) "" else " "}",
          "chatInfo":{"type":1,"title":"Prism Island","content":"Prism Island","picProfile":"miui.focus.pic_hidden_pixel","appIconPkg":"com.prismisland.app"},
          "bgInfo":{"type":1,"colorBg":"#000000"},
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "highlightColor":"#000000",
            "islandTimeout":86400000,
            "dismissIsland":false,
            "needCloseAnimation":false,
            "expandedTime":0,
            "bigIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right},
            "smallIslandArea":{"imageTextInfoLeft":$left,"imageTextInfoRight":$right}
          }
        }}
        """.trimIndent()
    }

    /** Pontinho(s) de privacidade pra zona direita da idle nativa. */
    private fun privacyDotBitmap(mic: Boolean, camera: Boolean): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val cy = size / 2f
        val r = 13f
        fun dot(cx: Float, color: Int) {
            canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
        when {
            camera && mic -> {
                dot(size * 0.32f, Color.rgb(0x30, 0xD1, 0x58))
                dot(size * 0.68f, Color.rgb(0xFF, 0x9F, 0x0A))
            }
            camera -> dot(size / 2f, Color.rgb(0x30, 0xD1, 0x58))
            else -> dot(size / 2f, Color.rgb(0xFF, 0x9F, 0x0A))
        }
        return bmp
    }

    // Ícones próprios, desenhados em bitmap transparente (mesma linguagem
    // visual do overlay: cadeado branco fechado, rostinho verde Face ID).

    private fun lockBitmap(openDegrees: Float = 0f): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f // escala a partir das coordenadas do IslandView
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val whiteStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 4.2f
        }
        val whiteFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        val blackFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        // Arco do cadeado: fechado (0°) ou aberto girando em
        // torno da dobradiça esquerda (v1.2.7, frames nativos
        // entreaberto/aberto — desenho próprio, mesma linguagem
        // do overlay OPEN).
        canvas.save()
        if (openDegrees != 0f) canvas.rotate(-openDegrees, -9.2f, -3f)
        val shackle = Path().apply {
            moveTo(-9.2f, -3f)
            lineTo(-9.2f, -8.4f)
            arcTo(RectF(-9.2f, -17.6f, 9.2f, 0.8f), 180f, 180f)
            lineTo(9.2f, -3f)
        }
        canvas.drawPath(shackle, whiteStroke)
        canvas.restore()
        canvas.drawRoundRect(RectF(-14.4f, -3f, 14.4f, 17.2f), 5.2f, 5.2f, whiteFill)
        canvas.drawCircle(0f, 6.8f, 3.4f, blackFill)
        return bmp
    }

    private fun faceBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val green = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x35, 0xE0, 0x8A)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.4f
        }
        val r = 19f
        val c = 9.2f
        val corner = 6.4f
        val corners = Path().apply {
            moveTo(-r, -r + c); lineTo(-r, -r + corner)
            quadTo(-r, -r, -r + corner, -r); lineTo(-r + c, -r)
            moveTo(r - c, -r); lineTo(r - corner, -r)
            quadTo(r, -r, r, -r + corner); lineTo(r, -r + c)
            moveTo(r, r - c); lineTo(r, r - corner)
            quadTo(r, r, r - corner, r); lineTo(r - c, r)
            moveTo(-r + c, r); lineTo(-r + corner, r)
            quadTo(-r, r, -r, r - corner); lineTo(-r, r - c)
        }
        canvas.drawPath(corners, green)
        val face = Path().apply {
            moveTo(-7.2f, -6.8f); lineTo(-7.2f, -1.6f)
            moveTo(7.2f, -6.8f); lineTo(7.2f, -1.6f)
            moveTo(0f, -5.2f); lineTo(0f, 3.6f); lineTo(-3.6f, 3.6f)
            moveTo(-7.6f, 8.8f)
            quadTo(0f, 14.8f, 7.6f, 8.8f)
        }
        canvas.drawPath(face, green)
        return bmp
    }

    /** Check verde do frame final de desbloqueio (v1.2.7). */
    private fun checkBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val green = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x35, 0xE0, 0x8A)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 5.2f
        }
        val check = Path().apply {
            moveTo(-13f, 1f)
            lineTo(-4.5f, 9.5f)
            lineTo(13.5f, -9f)
        }
        canvas.drawPath(check, green)
        return bmp
    }
}
