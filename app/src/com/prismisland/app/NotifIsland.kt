package com.prismisland.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle

/** Notificação nova importante detectada (ou simulada). */
data class NotifInfo(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val preview: String,
    val extraCount: Int = 0,
    val receivedAtMs: Long,
    val contentIntent: PendingIntent? = null,
    val simulated: Boolean = false
) {
    fun signature(): String =
        "$key|$pkg|$sender|$preview|$extraCount|$receivedAtMs|$simulated"
}

/**
 * Estado compartilhado da notificação na ilha: o listener publica,
 * o IslandService desenha e agenda o fim em ~4s. Uma por vez —
 * notificação nova substitui a anterior (a mais recente manda).
 */
object NotifHub {
    @Volatile
    var current: NotifInfo? = null
        private set

    @Volatile
    var onChanged: ((NotifInfo?) -> Unit)? = null

    fun update(info: NotifInfo?) {
        val old = current
        current = info
        if (old?.signature() != info?.signature()) {
            onChanged?.invoke(info)
        }
    }
}

/**
 * Notificação saindo da ilha NATIVA do HyperOS (v1.2.9, pedido
 * dele: "quando chega notificações, tem como fazer ela tipo
 * saindo da ilha??") — mesmo caminho focus do OTP/download:
 * quem desenha e anima o morph é o SystemUI.
 *
 * Visual v1.5.6 (print dele 2026-12-23 20:44, cápsula Muse
 * no topo): SÓ cápsula compacta ícone + nome do app/
 * remetente, sem cartão flutuante descendo. Pesquisa
 * HyperIsland ToolKit: enableFloat/islandFirstFloat são o
 * expandido heads-up; desligados + expandedTime=0 +
 * maxSize=false, quem aparece é smallIslandArea. Fica ~4s.
 * Toque na cápsula expande/abre a notificação original (contentIntent + bigIslandArea).
 *
 * Banner duplicado: o heads-up da notificação ORIGINAL é
 * do sistema — enableFloat aqui não desliga o dele. O
 * HyperBridge também não suprime: manda desligar
 * "notificações flutuantes" por app nas Configurações.
 * Com nosso ADB, Opções oferece esconder o heads-up global
 * via shell (heads_up_notifications_enabled, reversível).
 *
 * Prioridade (IslandService): desbloqueio > música/focus >
 * OTP > download/arquivo/atualização > gravador >
 * NOTIFICAÇÃO > idle. Não troca cápsula de gravador/
 * download: com um deles ativo, é descartada sem piscar.
 *
 * Privacidade: islandProperty=1 + notificação secreta — NÃO
 * mostra conteúdo na tela de bloqueio, só desbloqueado.
 * isShowNotification=false: a notificação original continua
 * na shade pelo app dela; aqui é só a ilha.
 */
object NotifIsland {

    const val CHANNEL_ID = "prism_island_notif"
    const val NOTIF_ID = 6
    const val TIMEOUT_MS = 4_000L

    @Volatile
    var isPosted: Boolean = false
        private set

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "notif_channel_name"),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = L10n.t(ctx, "notif_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    fun post(ctx: Context, info: NotifInfo) {
        try {
            ensureChannel(ctx)
            val pics = Bundle()
            fun putPic(name: String, bmp: Bitmap) {
                val icon = Icon.createWithBitmap(bmp)
                pics.putParcelable("miui.focus.pic_$name", icon)
                pics.putParcelable("pic_$name", icon)
            }
            putPic("notif_app", appIconBitmap(ctx, info.pkg))
            putPic(
                "hidden_pixel",
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            )

            val extras = Bundle()
            extras.putString("miui.focus.param", notifJson(info))
            extras.putBundle("miui.focus.pics", pics)

            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(info.sender)
                .setContentText(info.preview)
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setTimeoutAfter(TIMEOUT_MS + 2_000L)
                .setExtras(extras)
            if (info.contentIntent != null) {
                builder.setContentIntent(info.contentIntent)
            }

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.notify(NOTIF_ID, builder.build())
            isPosted = true
            Diag.log(
                ctx,
                "notif-ilha nativo: capsula compacta sem float ${info.pkg} " +
                    "remetente=\"${info.sender.take(30)}\"" +
                    if (info.extraCount > 0) " +${info.extraCount}" else "" +
                    if (info.simulated) " (simulação)" else ""
            )
        } catch (e: Exception) {
            isPosted = false
            Diag.log(
                ctx,
                "ERRO postando ilha de notificação: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.cancel(NOTIF_ID)
            if (isPosted) {
                Diag.log(ctx, "notif-ilha nativo: ilha cancelada ($reason)")
            }
            isPosted = false
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cancelando ilha de notificação: ${e.message}")
        }
    }

    private fun jsonEscape(s: String): String = buildString {
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') {
                    append(String.format("\\u%04x", c.code))
                } else append(c)
            }
        }
    }

    private fun notifJson(info: NotifInfo): String {
        val sender = jsonEscape(info.sender.take(40))
        val preview = jsonEscape(info.preview.take(110))
        val appLabel = jsonEscape(info.appLabel.take(30))
        val extra = if (info.extraCount > 0) "+${info.extraCount}" else if (info.appLabel == info.sender) "" else appLabel
        val senderShort = jsonEscape(
            (if (info.appLabel.isNotBlank()) info.appLabel else info.sender).take(18)
        )
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_notif",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"$sender",
          "chatInfo":{"type":1,"title":"$sender","content":"$preview","picProfile":"miui.focus.pic_notif_app","appIconPkg":"${jsonEscape(info.pkg)}"},
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "dismissIsland":true,"maxSize":false,"expandedTime":0,
            "highlightColor":"#0A84FF",
            "needCloseAnimation":true,
            "bigIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_notif_app"},"textInfo":{"title":"$sender","content":"$preview"}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$extra"}}},
            "smallIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_notif_app"},"textInfo":{"title":" "}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$senderShort"}}}
          }
        }}
        """.trimIndent()
    }

    /**
     * Ícone real do app que mandou, desenhado em bitmap 96px
     * (mesma geometria dos pics de cadeado/chave). Se o pacote
     * sumiu, cai num sino desenhado próprio.
     */
    private fun appIconBitmap(ctx: Context, pkg: String): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        try {
            val drawable = ctx.packageManager.getApplicationIcon(pkg)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            return bmp
        } catch (e: Exception) {
            Diag.log(
                ctx,
                "notif-ilha: ícone de $pkg não carregou " +
                    "(${e.javaClass.simpleName}), usando sino"
            )
        }
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        canvas.drawCircle(0f, -13f, 3.4f, paint)
        val bell = android.graphics.Path().apply {
            moveTo(-11f, 8f)
            cubicTo(-11f, -4f, -7f, -11f, 0f, -11f)
            cubicTo(7f, -11f, 11f, -4f, 11f, 8f)
            lineTo(13f, 12f)
            lineTo(-13f, 12f)
            close()
        }
        canvas.drawPath(bell, paint)
        canvas.drawCircle(0f, 16f, 3.6f, paint)
        return bmp
    }
}
