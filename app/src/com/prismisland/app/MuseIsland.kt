package com.prismisland.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle

/** Muse trabalhando (notificação ongoing do app Muse). */
data class MuseInfo(
    val key: String,
    val pkg: String,
    val contentIntent: PendingIntent? = null,
    val sinceMs: Long
)

/**
 * Estado compartilhado: listener publica quando a notificação
 * ongoing "Muse está trabalhando no seu pedido" existe, o
 * IslandService desenha a cápsula e pulsa 1x/s.
 */
object MuseHub {
    @Volatile
    var current: MuseInfo? = null
        private set

    @Volatile
    var onChanged: ((MuseInfo?) -> Unit)? = null

    fun update(info: MuseInfo?) {
        val old = current
        current = info
        if (old?.key != info?.key) {
            onChanged?.invoke(info)
        }
    }
}

/**
 * Cápsula nativa "Muse trabalhando…" (v1.3.4, pedido dele
 * 2026-12-21 22:09 com print da notificação ongoing do
 * Muse, pacote com.facebook.aura). Estado contínuo igual
 * gravador: fica enquanto a notificação existir, some
 * quando ela sair. Ícone real do Muse de um lado da
 * câmera, "Trabalhando" com pontinhos animando do outro
 * (repost 1x/s ciclando os pontos = pulso).
 *
 * Prioridade (IslandService): desbloqueio > música > OTP >
 * download > gravador > notificação > MUSE > idle.
 * Bloqueio: islandProperty=0 com texto genérico
 * "Trabalhando…" — nada sensível, pode mostrar no keyguard.
 * isShowNotification=false: sem cartão duplicado na shade.
 */
object MuseIsland {

    const val CHANNEL_ID = "prism_island_muse"
    // v1.3.6 (print dele 22:35: duas ilhas, idle grande +
    // bolha Muse ao lado): MESMO ID da idle nativa (2) e
    // mesmo business — Muse substitui a idle na mesma
    // cápsula, nunca segunda focus. ID 8 antigo cancelado.
    const val NOTIF_ID = 2
    private const val STALE_NOTIF_ID = 8

    @Volatile
    var isPosted: Boolean = false
        private set

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
            as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "muse_channel_name"),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = L10n.t(ctx, "muse_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    /**
     * Posta/reposta a cápsula. [frame] 0..3 cicla os pontinhos
     * (pulso). [locked] troca islandProperty pra caber no
     * keyguard sem conteúdo sensível.
     */
    @Suppress("DEPRECATION")
    fun post(ctx: Context, info: MuseInfo, frame: Int, locked: Boolean) {
        try {
            ensureChannel(ctx)
            val pics = Bundle()
            fun putPic(name: String, bmp: Bitmap) {
                val icon = Icon.createWithBitmap(bmp)
                pics.putParcelable("miui.focus.pic_$name", icon)
                pics.putParcelable("pic_$name", icon)
            }
            putPic("muse_app", appIconBitmap(ctx, info.pkg))
            putPic(
                "hidden_pixel",
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            )
            val dots = ".".repeat(frame % 4)
            val label = L10n.t(ctx, "muse_working") + dots
            val extras = Bundle()
            extras.putString(
                "miui.focus.param", museJson(info, label, locked)
            )
            extras.putBundle("miui.focus.pics", pics)

            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle("Muse")
                .setContentText(label)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_STATUS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setExtras(extras)
            if (info.contentIntent != null) {
                builder.setContentIntent(info.contentIntent)
            }
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.cancel(STALE_NOTIF_ID)
            nm.notify(NOTIF_ID, builder.build())
            NativeIsland.markMusePosted()
            if (!isPosted) {
                Diag.log(
                    ctx,
                    "muse-ilha: cápsula postada fundo=#000000 prioridade=2 (${info.pkg}, " +
                        "bloqueado=$locked)"
                )
            }
            isPosted = true
        } catch (e: Exception) {
            isPosted = false
            Diag.log(
                ctx,
                "muse-ilha: ERRO postando cápsula: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            nm.cancel(STALE_NOTIF_ID)
            // v1.3.7: ID 2 é compartilhado com cadeado/idle; se o
            // cadeado/desbloqueio é o dono, cancelar aqui derruba ele.
            if (NativeIsland.postedKind == NativeIsland.Kind.LOCKED ||
                NativeIsland.postedKind == NativeIsland.Kind.UNLOCK) {
                isPosted = false
                Diag.log(ctx, "muse-ilha: cancel ignorado, ID e do cadeado ($reason)")
                return
            }
            nm.cancel(NOTIF_ID)
            if (isPosted) {
                Diag.log(ctx, "muse-ilha: cápsula cancelada ($reason)")
            }
            isPosted = false
        } catch (e: Exception) {
            Diag.log(ctx, "muse-ilha: ERRO cancelando: ${e.message}")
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

    private fun museJson(
        info: MuseInfo, label: String, locked: Boolean
    ): String {
        val text = jsonEscape(label)
        // Bloqueado: property 0 (keyguard) e só o genérico
        // "Trabalhando…" — nenhum conteúdo do pedido.
        val property = if (locked) 0 else 1
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_idle",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"Muse $text",
          "bgInfo":{"type":1,"colorBg":"#000000"},
          "chatInfo":{"type":1,"title":"Muse","content":"$text","picProfile":"miui.focus.pic_muse_app","appIconPkg":"${jsonEscape(info.pkg)}"},
          "param_island":{
            "islandProperty":$property,
            "islandPriority":2,
            "dismissIsland":false,
            "highlightColor":"#000000",
            "needCloseAnimation":true,
            "bigIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_muse_app"},"textInfo":{"title":"Muse","content":"$text"}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":""}}},
            "smallIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_muse_app"},"textInfo":{"title":" "}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$text"}}}
          }
        }}
        """.trimIndent()
    }

    private fun appIconBitmap(ctx: Context, pkg: String): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        try {
            val drawable = ctx.packageManager.getApplicationIcon(pkg)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
        } catch (e: Exception) {
            Diag.log(
                ctx,
                "muse-ilha: ícone de $pkg não carregou " +
                    "(${e.javaClass.simpleName}), cápsula sem ícone real"
            )
            val paint = android.graphics.Paint(
                android.graphics.Paint.ANTI_ALIAS_FLAG
            ).apply { color = android.graphics.Color.rgb(0xBF, 0x5A, 0xF2) }
            canvas.drawCircle(size / 2f, size / 2f, size / 3f, paint)
        }
        return bmp
    }
}
