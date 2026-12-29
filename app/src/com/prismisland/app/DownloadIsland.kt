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

/**
 * Ilha de download NATIVA do HyperOS (v0.4, pedido dele: "como se fosse
 * integrado à ilha original").
 *
 * Quem desenha é o SystemUI, pelo mesmo mecanismo das ilhas aprovadas:
 * notificação focus com extras miui.focus.param (param_v2) + pics.
 * Template pesquisado no HyperBridge (DownloadTranslator/
 * ProgressTranslator, commit 731b579) e no HyperIsland ToolKit
 * (modelos ParamV2/ChatInfo/ProgressInfo/CircularProgressInfo):
 *
 * - chatInfo: título curto do arquivo, conteúdo "47%" / "Baixando…" /
 *   "Concluído", picProfile = nosso ícone de download, appIconPkg = app
 *   que está baixando.
 * - progressInfo (raiz do param_v2): barra linear do cartão expandido.
 * - param_island.bigIslandArea: esquerda ícone, direita progressTextInfo
 *   (anel circular de progresso) — é o expandido ao tocar/segurar.
 * - param_island.smallIslandArea.combinePicInfo: ícone com anel circular
 *   ao redor — é a cápsula compacta, a cara da ilha original.
 * - Indeterminado: sem progressInfo/anel; big island com título +
 *   "Baixando…", small island só o ícone (igual ao tradutor deles).
 * - Concluído: tick verde na small/big island, conteúdo "Concluído",
 *   sem barra; fica ~2s e cancela (quem agenda é o IslandService).
 * - isShowNotification=false: só a ilha, sem cartão na shade (a
 *   notificação original do download já está lá pelo app dele).
 * - enableFloat=false + islandFirstFloat=false: nada de banner.
 * - islandProperty=1 (desbloqueado). No bloqueio quem manda é a cápsula
 *   do cadeado (islandProperty=0): o IslandService cancela/segura a ilha
 *   de download ao bloquear e reposta depois da animação de desbloqueio,
 *   pra não quebrar o desbloqueio nem competir com o cadeado.
 * - islandPriority=2 (padrão do ToolKit pras ilhas de verdade; a cápsula
 *   do bloqueio usa 1). Música nativa continua mandando: se ela entrar,
 *   o serviço cancela/segura esta ilha e reposta quando a música sair.
 *
 * Limite honesto: integrado de verdade no código do sistema não dá sem
 * root/ROM. O que dá é usar o mesmo mecanismo oficial que os apps
 * aprovados usam — visual e comportamento são os da ilha original.
 *
 * Fallback: se o template nativo não renderizar progresso no POCO dele,
 * virar [USE_NATIVE] pra false e o download volta a ser desenhado no
 * nosso overlay (IslandView). Nunca os dois ao mesmo tempo.
 */
object DownloadIsland {

    /** Chave do fallback: true = ilha nativa (SystemUI); false = overlay nosso. */
    const val USE_NATIVE = true

    const val CHANNEL_ID = "prism_island_download"
    const val NOTIF_ID = 3

    private const val PROGRESS_COLOR = "#007AFF" // padrão do tradutor de referência
    private const val FINISH_COLOR = "#34C759"

    @Volatile
    var isPosted: Boolean = false
        private set

    /** Título localizado da operação de arquivo (v1.2.8). */
    fun fileOpTitle(ctx: Context, op: String): String =
        L10n.t(ctx, "file_${op}_title")

    fun fileOpDone(ctx: Context, op: String): String =
        L10n.t(ctx, "file_${op}_done")

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        // Importância alta e silenciosa, igual ao canal de ilhas ativas do
        // HyperBridge: é o que o SystemUI espera pra tratar como ilha.
        // Sem som/vibração e com enableFloat=false, não vira banner.
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "download_channel_name"), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = L10n.t(ctx, "download_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    /**
     * Posta/atualiza a ilha nativa de download. O IslandService só chama
     * quando o % inteiro (ou título/estado) muda — throttle natural.
     */
    @Suppress("DEPRECATION")
    fun post(ctx: Context, info: DownloadInfo, finished: Boolean = false) {
        try {
            ensureChannel(ctx)
            val pics = Bundle()
            fun putPic(name: String, bmp: Bitmap) {
                val icon = Icon.createWithBitmap(bmp)
                pics.putParcelable("miui.focus.pic_$name", icon)
                pics.putParcelable("pic_$name", icon)
            }
            putPic("download", downloadBitmap())
            putPic("system_update", systemUpdateBitmap())
            putPic("file_delete", trashBitmap())
            putPic("file_move", moveBitmap())
            putPic("file_copy", copyBitmap())
            putPic("file_zip", zipBitmap())
            putPic("file_files", folderBitmap())
            putPic("download_tick", tickBitmap())
            putPic("hidden_pixel", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

            val extras = Bundle()
            extras.putString("miui.focus.param", downloadJson(ctx, info, finished))
            extras.putBundle("miui.focus.pics", pics)

            // v1.1.5: atualização do sistema tem título próprio
            // localizado; download comum mantém o título do arquivo.
            val shortTitle = when {
                info.fileOp != null -> fileOpTitle(ctx, info.fileOp)
                info.systemUpdate -> L10n.t(ctx, "system_update_title")
                else -> info.title.take(40)
            }
            val notification = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(shortTitle)
                .setContentText(
                    when {
                        finished && info.fileOp != null ->
                            fileOpDone(ctx, info.fileOp)
                        finished && info.systemUpdate ->
                            L10n.t(ctx, "system_update_done")
                        finished -> L10n.t(ctx, "download_done")
                        info.percent >= 0 -> "${info.percent}%"
                        info.fileOp != null -> shortTitle
                        info.installing -> L10n.t(ctx, "installing")
                        info.systemUpdate ->
                            L10n.t(ctx, "system_update_downloading")
                        else -> L10n.t(ctx, "downloading")
                    }
                )
                .setOngoing(!finished)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                // Anti-órfã: se o serviço morrer no meio, expira sozinha.
                .setTimeoutAfter(30 * 60 * 1000L)
                .setExtras(extras)
                .build()

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, notification)
            isPosted = true
            Diag.log(
                ctx,
                "${if (info.fileOp != null) "arquivo" else if (info.systemUpdate) "atualizacao" else "download"} " +
                    "nativo: ilha postada ${info.pkg} \"$shortTitle\" " +
                    when {
                        finished -> "CONCLUÍDO"
                        info.percent >= 0 -> "${info.percent}%"
                        else -> "(indeterminado)"
                    }
            )
        } catch (e: Exception) {
            isPosted = false
            Diag.log(ctx, "ERRO postando ilha de download: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            if (isPosted) Diag.log(ctx, "download nativo: ilha cancelada ($reason)")
            isPosted = false
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cancelando ilha de download: ${e.message}")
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
                else -> if (c < ' ') append(String.format("\\u%04x", c.code)) else append(c)
            }
        }
    }

    private fun downloadJson(ctx: Context, info: DownloadInfo, finished: Boolean): String {
        // v1.1.5: atualização do sistema = símbolo próprio de um
        // lado da câmera + anel de progresso do outro (pedido dele,
        // diferente da seta do download comum).
        val sys = info.systemUpdate
        // v1.2.8: arquivo usa o mesmo desenho símbolo+anel da
        // atualização, com símbolo/título próprios por operação.
        val special = sys || info.fileOp != null
        val iconPic = when {
            info.fileOp != null -> "miui.focus.pic_file_${info.fileOp}"
            sys -> "miui.focus.pic_system_update"
            else -> "miui.focus.pic_download"
        }
        val title = jsonEscape(
            when {
                info.fileOp != null -> fileOpTitle(ctx, info.fileOp)
                sys -> L10n.t(ctx, "system_update_title")
                else -> info.title.take(40)
            }
        )
        val determinate = info.percent >= 0
        val content = when {
            finished && info.fileOp != null ->
                fileOpDone(ctx, info.fileOp)
            finished && sys -> L10n.t(ctx, "system_update_done")
            finished -> L10n.t(ctx, "download_done")
            determinate && info.extraCount > 0 ->
                L10n.t(ctx, "download_extra", info.percent, info.extraCount)
            determinate -> "${info.percent}%"
            info.fileOp != null -> fileOpTitle(ctx, info.fileOp)
            info.installing -> L10n.t(ctx, "installing")
            sys -> L10n.t(ctx, "system_update_downloading")
            else -> L10n.t(ctx, "downloading")
        }
        val progressBar = if (determinate && !finished) {
            ""","progressInfo":{"progress":${info.percent},"colorProgress":"$PROGRESS_COLOR"}"""
        } else ""
        val bigArea: String
        val smallArea: String
        when {
            finished -> {
                bigArea = """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"${if (special) iconPic else "miui.focus.pic_hidden_pixel"}"}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_download_tick"}}}"""
                smallArea = if (special) {
                    """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$iconPic"},"textInfo":{"title":" "}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_download_tick"}}}"""
                } else {
                    """{"picInfo":{"type":1,"pic":"miui.focus.pic_download_tick"}}"""
                }
            }
            determinate && special -> {
                // Expandido: símbolo + título à esquerda, anel à
                // direita. Compacto: símbolo numa zona da câmera e
                // anel sozinho na outra (combinePicInfo com pixel
                // invisível = só o anel, a "bolinha" que ele pediu).
                bigArea = """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$iconPic"},"textInfo":{"title":"$title","content":"${info.percent}%"}},"progressTextInfo":{"progressInfo":{"progress":${info.percent},"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
                smallArea = """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$iconPic"},"textInfo":{"title":" "}},"combinePicInfo":{"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"progressInfo":{"progress":${info.percent},"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
            }
            determinate -> {
                bigArea = """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_download"},"textInfo":{"title":""}},"progressTextInfo":{"progressInfo":{"progress":${info.percent},"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
                smallArea = """{"combinePicInfo":{"picInfo":{"type":1,"pic":"miui.focus.pic_download"},"progressInfo":{"progress":${info.percent},"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
            }
            else -> {
                val waitText = when {
                    info.fileOp != null -> fileOpTitle(ctx, info.fileOp)
                    info.installing -> L10n.t(ctx, "installing")
                    sys -> L10n.t(ctx, "system_update_downloading")
                    else -> L10n.t(ctx, "downloading")
                }
                bigArea = """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$iconPic"},"textInfo":{"title":"","content":""}},"imageTextInfoRight":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"$title","content":"${jsonEscape(waitText)}"}}}"""
                // Indeterminado (ex.: Play Store "Instalando..."):
                // ícone com anel ao redor na cápsula compacta.
                smallArea = if (special) {
                    """{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"$iconPic"},"textInfo":{"title":" "}},"combinePicInfo":{"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"progressInfo":{"progress":0,"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
                } else {
                    """{"combinePicInfo":{"picInfo":{"type":1,"pic":"miui.focus.pic_download"},"progressInfo":{"progress":0,"colorReach":"$PROGRESS_COLOR","isCCW":true}}}"""
                }
            }
        }
        return """
        {"param_v2":{
          "protocol":1,
          "business":"${if (info.fileOp != null) "prism_island_file_${info.fileOp}" else if (sys) "prism_island_system_update" else "prism_island_download"}",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"$title",
          "chatInfo":{"type":1,"title":"$title","content":"${jsonEscape(content)}","picProfile":"$iconPic","appIconPkg":"${jsonEscape(info.pkg)}"}$progressBar,
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "dismissIsland":false,
            "needCloseAnimation":true,
            "highlightColor":"${if (finished) FINISH_COLOR else PROGRESS_COLOR}",
            "bigIslandArea":$bigArea,
            "smallIslandArea":$smallArea
          }
        }}
        """.trimIndent()
    }

    // Ícones próprios desenhados em bitmap transparente (sem asset de
    // terceiros): seta de download branca e tick verde de conclusão.

    private fun downloadBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.6f
        }
        val arrow = Path().apply {
            moveTo(0f, -15f)
            lineTo(0f, 6f)
            moveTo(-8.5f, -2.5f)
            lineTo(0f, 7f)
            lineTo(8.5f, -2.5f)
            moveTo(-12f, 13.5f)
            lineTo(12f, 13.5f)
        }
        canvas.drawPath(arrow, white)
        return bmp
    }

    /**
     * Símbolo de atualização do sistema (v1.1.5): duas setas
     * circulares brancas desenhadas à mão, sem asset de terceiros.
     * É o que diferencia da seta pra baixo do download comum.
     */
    private fun systemUpdateBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.4f
        }
        val oval = RectF(-13f, -13f, 13f, 13f)
        // Arco superior (da esquerda pra direita por cima) + ponta.
        canvas.drawArc(oval, 180f, 150f, false, white)
        val topHead = Path().apply {
            moveTo(13.5f, -6f)
            lineTo(12.8f, -14.5f)
            lineTo(5f, -12f)
        }
        canvas.drawPath(topHead, white)
        // Arco inferior (da direita pra esquerda por baixo) + ponta.
        canvas.drawArc(oval, 0f, 150f, false, white)
        val bottomHead = Path().apply {
            moveTo(-13.5f, 6f)
            lineTo(-12.8f, 14.5f)
            lineTo(-5f, 12f)
        }
        canvas.drawPath(bottomHead, white)
        return bmp
    }

    // Símbolos do gerenciador de arquivos (v1.2.8), desenhos
    // próprios em traço branco: lixeira, pasta+seta, duas
    // folhas, arquivo zip e pasta genérica.

    private fun fileCanvas(): Pair<Bitmap, Canvas> {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(size / 48f, size / 48f)
        return bmp to canvas
    }

    private fun filePaint(color: Int = Color.WHITE) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.2f
        }

    private fun trashBitmap(): Bitmap {
        val (bmp, canvas) = fileCanvas()
        val red = filePaint(Color.rgb(0xFF, 0x45, 0x3A))
        val path = Path().apply {
            moveTo(-13f, -10f); lineTo(13f, -10f)
            moveTo(-4f, -10f); lineTo(-4f, -15f); lineTo(4f, -15f)
            lineTo(4f, -10f)
            moveTo(-9f, -10f); lineTo(-7.5f, 14f); lineTo(7.5f, 14f)
            lineTo(9f, -10f)
            moveTo(-3.5f, -3f); lineTo(-3f, 8f)
            moveTo(3.5f, -3f); lineTo(3f, 8f)
        }
        canvas.drawPath(path, red)
        return bmp
    }

    private fun folderPath(): Path = Path().apply {
        moveTo(-14f, 11f); lineTo(-14f, -9f); lineTo(-5f, -9f)
        lineTo(-1f, -4f); lineTo(14f, -4f); lineTo(14f, 11f)
        close()
    }

    private fun folderBitmap(): Bitmap {
        val (bmp, canvas) = fileCanvas()
        canvas.drawPath(folderPath(), filePaint(
            Color.rgb(0xFF, 0xCC, 0x02)))
        return bmp
    }

    private fun moveBitmap(): Bitmap {
        val (bmp, canvas) = fileCanvas()
        canvas.drawPath(folderPath(), filePaint(
            Color.rgb(0xFF, 0xCC, 0x02)))
        val arrow = Path().apply {
            moveTo(-7f, 3f); lineTo(7f, 3f)
            moveTo(2f, -2f); lineTo(7.5f, 3f); lineTo(2f, 8f)
        }
        canvas.drawPath(arrow, filePaint())
        return bmp
    }

    private fun copyBitmap(): Bitmap {
        val (bmp, canvas) = fileCanvas()
        val back = Path().apply {
            moveTo(-4f, -14f); lineTo(11f, -14f); lineTo(11f, 6f)
        }
        canvas.drawPath(back, filePaint(Color.rgb(0x8E, 0x8E, 0x93)))
        val front = Path().apply {
            moveTo(-11f, -6f); lineTo(4f, -6f); lineTo(4f, 14f)
            lineTo(-11f, 14f); close()
            moveTo(-6f, 1f); lineTo(-1f, 1f)
            moveTo(-6f, 7f); lineTo(-1f, 7f)
        }
        canvas.drawPath(front, filePaint())
        return bmp
    }

    private fun zipBitmap(): Bitmap {
        val (bmp, canvas) = fileCanvas()
        val doc = Path().apply {
            moveTo(-10f, -15f); lineTo(5f, -15f); lineTo(11f, -9f)
            lineTo(11f, 15f); lineTo(-10f, 15f); close()
            moveTo(5f, -15f); lineTo(5f, -9f); lineTo(11f, -9f)
        }
        canvas.drawPath(doc, filePaint())
        val zipper = filePaint(Color.rgb(0xFF, 0xCC, 0x02))
        val teeth = Path().apply {
            moveTo(0f, -9f); lineTo(0f, -5f)
            moveTo(-2.5f, -2f); lineTo(2.5f, -2f)
            moveTo(-2.5f, 3f); lineTo(2.5f, 3f)
            moveTo(-2.5f, 8f); lineTo(2.5f, 8f)
        }
        canvas.drawPath(teeth, zipper)
        return bmp
    }

    private fun tickBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val greenFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0x34, 0xC7, 0x59)
        }
        canvas.drawCircle(0f, 0f, 17f, greenFill)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.6f
        }
        val check = Path().apply {
            moveTo(-8f, 0.5f)
            lineTo(-2.5f, 6f)
            lineTo(8.5f, -6.5f)
        }
        canvas.drawPath(check, white)
        return bmp
    }
}
