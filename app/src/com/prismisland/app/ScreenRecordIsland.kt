package com.prismisland.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle

/** Ação da notificação original do gravador (pausar/continuar/parar). */
data class RecordAction(
    val title: String,
    val kind: String, // "pause", "resume", "stop" ou "other"
    val pendingIntent: PendingIntent?
)

/**
 * Estado de uma gravação de tela detectada (ou simulada pelo botão de
 * teste). Tempo decorrido = [baseElapsedMs] + (agora - [runningSinceMs])
 * quando rodando; pausado, só o base (tempo congelado).
 */
data class ScreenRecordInfo(
    val key: String,
    val pkg: String,
    val title: String,
    val paused: Boolean,
    val baseElapsedMs: Long,
    val runningSinceMs: Long,
    val actions: List<RecordAction> = emptyList(),
    val contentIntent: PendingIntent? = null,
    val simulated: Boolean = false
) {
    fun elapsedMs(now: Long = System.currentTimeMillis()): Long =
        baseElapsedMs + if (paused || runningSinceMs <= 0L) 0L
        else (now - runningSinceMs).coerceAtLeast(0L)

    /** Início efetivo (pra TimerInfo count-up do SystemUI). */
    fun effectiveStartMs(now: Long = System.currentTimeMillis()): Long =
        now - elapsedMs(now)

    fun signature(): String =
        "$key|$pkg|$paused|${actions.joinToString(",") { it.kind + ":" + it.title }}|$simulated"
}

/**
 * Estado compartilhado do gravador: o listener publica, o IslandService
 * desenha na ilha nativa. Sem listener conectado não há detecção —
 * MediaProjection de outro app não é observável por API pública.
 */
object ScreenRecordHub {
    @Volatile
    var current: ScreenRecordInfo? = null
        private set

    @Volatile
    var onChanged: ((ScreenRecordInfo?) -> Unit)? = null

    fun update(info: ScreenRecordInfo?) {
        val old = current
        current = info
        // Só avisa em mudança de estado (começou/pausou/voltou/parou/
        // ações mudaram); o tique de 1s do tempo é do IslandService.
        if (old?.signature() != info?.signature()) {
            onChanged?.invoke(info)
        }
    }
}

/**
 * Ilha do gravador de tela NATIVA do HyperOS (v0.6.0, pedido dele:
 * "quando ativar o gravador de tela mostrar na ilha em vez das
 * notificações") — mesmo caminho do download: focus notification
 * (param_v2) desenhada pelo SystemUI.
 *
 * Visual (estilo iPhone): cápsula compacta com ponto vermelho de um
 * lado da câmera e tempo mm:ss do outro; o ponto alterna claro/escuro
 * a cada segundo (pulso, já que pic não anima). Expandido: "Gravando"
 * + sameWidthDigitInfo com TimerInfo tipo 1 (chronometer/count-up,
 * pesquisado no HyperIsland ToolKit: TimerInfo(1, start, start,
 * start) — o SystemUI conta sozinho sem repostar). A cápsula compacta
 * leva o texto mm:ss atualizado 1x/s pelo IslandService (o modelo
 * documentado de timer é do bigIslandArea; o sameWidthDigitInfo
 * também vai no small como bônus, se o SystemUI aceitar) e o
 * chatInfo leva título/tempo pro cartão expandido.
 *
 * Pausado: ponto vira ícone de pause amarelo, título "Pausado",
 * TimerInfo tipo 2 (stop/pause chronometer) + digit congelado.
 *
 * Toque/ações: os botões do expandido (pausar/continuar/parar) são
 * as ações da notificação ORIGINAL do gravador, ligadas pelo
 * mecanismo pesquisado no ToolKit: extras "miui.focus.actions" com
 * Notification.Action por chave "miui.focus.action_<key>", lista
 * "actions" no param_v2 e refs simples no bigIslandArea. Como não
 * sabemos o tipo do PendingIntent original (activity/broadcast/
 * service), o botão aponta pro nosso IslandService (service, tipo 3)
 * que dispara o PendingIntent original guardado no hub — assim o
 * tipo certo é sempre o do gravador. Toque na cápsula usa o
 * contentIntent original (ou abre o app do gravador).
 *
 * Prioridade (IslandService): AUTH/OPEN > música/focus > download
 * (progresso e check) > gravador > pílula idle. Gravador é estado
 * contínuo de fundo; eventos temporários preemptam e ele volta
 * depois. isShowNotification=false: a notificação original do
 * gravador continua na shade pelo app dele; aqui é só a ilha.
 */
object ScreenRecordIsland {

    const val CHANNEL_ID = "prism_island_recorder"
    const val NOTIF_ID = 4

    private const val REC_COLOR = "#FF3B30"
    private const val PAUSE_COLOR = "#FFCC00"

    @Volatile
    var isPosted: Boolean = false
        private set

    fun formatElapsed(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val h = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s)
        else String.format("%02d:%02d", m, s)
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "recorder_channel_name"), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = L10n.t(ctx, "recorder_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    /**
     * Posta/atualiza a ilha do gravador. Chamado na mudança de estado
     * e 1x/s enquanto gravando (tempo da cápsula + pulso do ponto).
     * [pulseBright] alterna o ponto claro/escuro.
     */
    @Suppress("DEPRECATION")
    fun post(ctx: Context, info: ScreenRecordInfo, pulseBright: Boolean = true) {
        try {
            ensureChannel(ctx)
            val now = System.currentTimeMillis()
            val elapsed = formatElapsed(info.elapsedMs(now))
            val pics = Bundle()
            fun putPic(name: String, bmp: Bitmap) {
                val icon = Icon.createWithBitmap(bmp)
                pics.putParcelable("miui.focus.pic_$name", icon)
                pics.putParcelable("pic_$name", icon)
            }
            putPic("rec_dot", dotBitmap(bright = true))
            putPic("rec_dot_dim", dotBitmap(bright = false))
            putPic("rec_pause", pauseBitmap())
            putPic("hidden_pixel", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

            // Ações originais embrulhadas: botão -> IslandService ->
            // PendingIntent original do gravador.
            val actionsBundle = Bundle()
            val actionRefs = mutableListOf<Pair<String, RecordAction>>()
            info.actions.take(3).forEachIndexed { index, action ->
                val key = "rec_${action.kind}_$index"
                val serviceIntent = Intent(ctx, IslandService::class.java).apply {
                    this.action = when (action.kind) {
                        "pause" -> IslandService.ACTION_REC_PAUSE
                        "resume" -> IslandService.ACTION_REC_RESUME
                        "stop" -> IslandService.ACTION_REC_STOP
                        else -> IslandService.ACTION_REC_OTHER
                    }
                    putExtra(IslandService.EXTRA_REC_ACTION_INDEX, index)
                }
                val wrapped = PendingIntent.getService(
                    ctx, 100 + index, serviceIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val icon = Icon.createWithBitmap(
                    if (info.paused) pauseBitmap() else dotBitmap(bright = true)
                )
                actionsBundle.putParcelable(
                    "miui.focus.action_$key",
                    Notification.Action.Builder(icon, action.title, wrapped).build()
                )
                actionRefs.add(key to action)
            }

            val extras = Bundle()
            extras.putString(
                "miui.focus.param",
                recordJson(ctx, info, elapsed, now, pulseBright, actionRefs)
            )
            extras.putBundle("miui.focus.pics", pics)
            if (actionRefs.isNotEmpty()) {
                extras.putBundle("miui.focus.actions", actionsBundle)
            }

            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(L10n.t(ctx, if (info.paused) "recording_paused" else "recording_screen"))
                .setContentText(elapsed)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                // Anti-órfã: gravação longa não pode expirar no meio;
                // 12h cobre qualquer gravação real e limpa se morrermos.
                .setTimeoutAfter(12 * 60 * 60 * 1000L)
                .setExtras(extras)
            if (!info.paused) {
                builder.setUsesChronometer(true)
                builder.setWhen(info.effectiveStartMs(now))
                builder.setShowWhen(true)
            } else {
                builder.setShowWhen(false)
            }
            val contentIntent = info.contentIntent ?: launchIntent(ctx, info.pkg)
            if (contentIntent != null) builder.setContentIntent(contentIntent)
            // Ações também na notificação (shade), com o PI original.
            info.actions.take(3).forEach { action ->
                val pi = action.pendingIntent
                if (pi != null) {
                    builder.addAction(
                        Notification.Action.Builder(
                            Icon.createWithBitmap(dotBitmap(bright = true)),
                            action.title, pi
                        ).build()
                    )
                }
            }

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, builder.build())
            isPosted = true
        } catch (e: Exception) {
            isPosted = false
            Diag.log(ctx, "ERRO postando ilha do gravador: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            if (isPosted) Diag.log(ctx, "gravador nativo: ilha cancelada ($reason)")
            isPosted = false
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cancelando ilha do gravador: ${e.message}")
        }
    }

    private fun launchIntent(ctx: Context, pkg: String): PendingIntent? {
        if (pkg.isEmpty() || pkg == ctx.packageName) return null
        val intent = try {
            ctx.packageManager.getLaunchIntentForPackage(pkg)
        } catch (e: Exception) {
            null
        } ?: return null
        return PendingIntent.getActivity(
            ctx, 200, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    private fun jsonEscape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }

    private fun recordJson(
        ctx: Context,
        info: ScreenRecordInfo,
        elapsed: String,
        now: Long,
        pulseBright: Boolean,
        actionRefs: List<Pair<String, RecordAction>>
    ): String {
        val title = L10n.t(ctx, if (info.paused) "recording_paused_short" else "recording")
        val dotPic = when {
            info.paused -> "miui.focus.pic_rec_pause"
            pulseBright -> "miui.focus.pic_rec_dot"
            else -> "miui.focus.pic_rec_dot_dim"
        }
        val start = info.effectiveStartMs(now)
        // TimerInfo pesquisado (HyperIsland ToolKit): tipo 1 = start
        // chronometer (count-up) com when/total/systemCurrent = início;
        // tipo 2 = stop/pause chronometer. O digit congela o valor
        // exibido no pause e serve de fallback visual.
        val timerInfo = if (info.paused) {
            """{"timerType":2,"timerWhen":$start,"timerTotal":$start,"timerSystemCurrent":$now}"""
        } else {
            """{"timerType":1,"timerWhen":$start,"timerTotal":$start,"timerSystemCurrent":$start}"""
        }
        // v0.6.1: content vazio — na v0.6.0 ia "tempo" e o SystemUI
        // desenhava "00:07 tempo" grudado na cápsula (print dele
        // 19:14: "esse nome ai tempo, eu n quero q apareça"). Só o
        // relógio, sem rótulo, no compacto, pausado e expandido.
        val digitInfo =
            """{"digit":"$elapsed","content":"","timerInfo":$timerInfo,"showHighlightColor":true,"turnAnim":false}"""
        val bigActions = if (actionRefs.isEmpty()) "" else
            ""","actions":[${actionRefs.joinToString(",") { (key, _) ->
                """{"action":"miui.focus.action_$key"}"""
            }}]"""
        val rootActions = if (actionRefs.isEmpty()) "" else
            ""","actions":[${actionRefs.joinToString(",") { (key, action) ->
                // type 0 = botão padrão; actionIntentType 3 = service
                // (nosso IslandService dispara o PI original).
                """{"type":0,"action":"miui.focus.action_$key","actionIntentType":3,"actionTitle":"${jsonEscape(action.title)}","actionBgColor":"${if (action.kind == "stop") REC_COLOR else "#2C2C2E"}"}"""
            }}]"""
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_recorder",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"$title $elapsed",
          "chatInfo":{"type":1,"title":"$title","content":"$elapsed","picProfile":"$dotPic","appIconPkg":"${jsonEscape(info.pkg)}"}$rootActions,
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "dismissIsland":false,
            "needCloseAnimation":true,
            "highlightColor":"${if (info.paused) PAUSE_COLOR else REC_COLOR}",
            "bigIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$dotPic"},"textInfo":{"title":"$title","content":""}},"sameWidthDigitInfo":$digitInfo$bigActions},
            "smallIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$dotPic"},"textInfo":{"title":" "}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$elapsed","showHighlightColor":true}},"sameWidthDigitInfo":$digitInfo}
          }
        }}
        """.trimIndent()
    }

    // Ícones próprios em bitmap transparente: ponto vermelho (claro/
    // escuro pro pulso) e pause amarelo.

    private fun dotBitmap(bright: Boolean): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (bright) Color.rgb(0xFF, 0x3B, 0x30)
            else Color.argb(110, 0xFF, 0x3B, 0x30)
        }
        canvas.drawCircle(size / 2f, size / 2f, size * 0.30f, paint)
        return bmp
    }

    private fun pauseBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xFF, 0xCC, 0x00)
        }
        val barW = size * 0.13f
        val barH = size * 0.44f
        val top = (size - barH) / 2f
        canvas.drawRoundRect(
            size / 2f - barW - size * 0.06f, top,
            size / 2f - size * 0.06f, top + barH, barW / 2f, barW / 2f, paint
        )
        canvas.drawRoundRect(
            size / 2f + size * 0.06f, top,
            size / 2f + barW + size * 0.06f, top + barH, barW / 2f, barW / 2f, paint
        )
        return bmp
    }
}
