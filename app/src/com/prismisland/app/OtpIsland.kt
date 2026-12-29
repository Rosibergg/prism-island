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
import android.graphics.Path
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import java.text.Normalizer
import java.util.Locale

/** Código de verificação detectado numa notificação (ou simulado). */
data class OtpInfo(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val code: String,
    val receivedAtMs: Long,
    val contentIntent: PendingIntent? = null,
    val simulated: Boolean = false
) {
    /** Código mascarado pro log: só os 2 últimos dígitos (privacidade). */
    fun maskedCode(): String = "••" + code.takeLast(2)

    fun signature(): String = "$key|$pkg|$code|$receivedAtMs|$simulated"
}

/**
 * Estado compartilhado do OTP: o listener publica, o IslandService
 * desenha na ilha nativa e agenda o timeout de ~30s. Um código por
 * vez — código novo substitui o anterior.
 */
object OtpHub {
    @Volatile
    var current: OtpInfo? = null
        private set

    @Volatile
    var onChanged: ((OtpInfo?) -> Unit)? = null

    fun update(info: OtpInfo?) {
        val old = current
        current = info
        if (old?.signature() != info?.signature()) {
            onChanged?.invoke(info)
        }
    }
}

/**
 * Detector de código de verificação em texto de notificação
 * (v1.1.0, escolha dele entre chamada/timer/carregamento/código).
 *
 * Regra central: só vira OTP se houver palavra de verificação
 * (código/code/verification/OTP/confirmação/autenticação/验证码...)
 * PERTO do número (até ~90 caracteres). Número solto em notificação
 * comum (preço, data, telefone, rastreio, valor Pix, entrega) não
 * entra. Candidatos: 4–8 dígitos, com ou sem hífen/espaço
 * (123-456, 12 34 56) e prefixo G- (Google). Número colado em
 * outro dígito/letra, valor monetário (R$ 1.234), percentual,
 * data/hora (12/12, 21:32) e sequências longas (9+, telefone/
 * rastreio) são descartados antes da proximidade.
 */
object OtpDetector {

    data class Match(val code: String, val keyword: String)

    // Palavras de verificação pt/en/es/zh (comparadas sem acento,
    // minúsculas). Frases primeiro na prática: a busca é por
    // proximidade, então "codigo" sozinho já cobre a frase.
    private val KEYWORDS = listOf(
        "codigo de verificacao", "codigo de confirmacao",
        "codigo de autenticacao", "codigo de acesso", "codigo",
        "verification code", "confirmation code", "security code",
        "one-time code", "one time code", "one-time password",
        "verification", "verify", "confirmacao", "confirmation",
        "autenticacao", "authentication", "otp", "token",
        "senha temporaria", "senha de uso unico", "clave temporal",
        "codigo de verificacion", "verificacion", "autenticacion",
        "confirmacion", "验证码", "校验码", "动态码", "确认码", "短信码"
    )

    // Contextos que denunciam número que NÃO é código. Só barram
    // quando a palavra de verificação não está bem perto (ex.:
    // "código para confirmar o Pix: 123456" continua valendo).
    private val EXCLUSION_WORDS = listOf(
        "r$", "us$", "€", "valor", "preco", "price", "total",
        "saldo", "limite", "fatura", "vencimento", "entrega",
        "rastreio", "tracking", "pedido", "order", "telefone",
        "phone", "whatsapp business", "promocao", "desconto",
        "off", "cupom", "coupon"
    )

    private val CANDIDATE = Regex(
        """(?<![0-9A-Za-z])(?:G-)?(\d{4,8}|\d{2,4}[- ]\d{2,4}(?:[- ]\d{2,4})?)(?![0-9])"""
    )

    fun detect(rawText: String): Match? {
        if (rawText.isBlank()) return null
        val text = normalize(rawText)
        // Posições de cada palavra de verificação no texto.
        val keywordHits = mutableListOf<Pair<IntRange, String>>()
        for (keyword in KEYWORDS) {
            var from = 0
            while (true) {
                val idx = text.indexOf(keyword, from)
                if (idx < 0) break
                // "otp"/"token"/"code" soltos precisam de fronteira
                // pra não casar dentro de outra palavra.
                if (keyword.length <= 5 &&
                    keyword.all { it in 'a'..'z' } &&
                    !hasWordBoundary(text, idx, idx + keyword.length)
                ) {
                    from = idx + keyword.length
                    continue
                }
                keywordHits.add(idx until idx + keyword.length to keyword)
                from = idx + keyword.length
            }
        }
        if (keywordHits.isEmpty()) return null

        var best: Match? = null
        var bestDistance = Int.MAX_VALUE
        for (candidate in CANDIDATE.findAll(text)) {
            val raw = candidate.groupValues[1]
            val digits = raw.filter { it.isDigit() }
            if (digits.length !in 4..8) continue
            // Agrupado precisa somar 4–8 dígitos e cada grupo ter
            // 2–4 (123-456, 12 34); "2026-12-20" soma 8 mas é data:
            // grupo de ano + contexto de data barra abaixo.
            val start = candidate.range.first
            val end = candidate.range.last + 1
            if (isMoneyOrPercentOrDate(text, start, end)) continue
            if (isYearLike(digits, text, start, end, keywordHits)) continue

            val nearest = keywordHits.minByOrNull { (range, _) ->
                distance(start, end, range.first, range.last + 1)
            } ?: continue
            val dist = distance(start, end, nearest.first.first, nearest.first.last + 1)
            if (dist > 90) continue
            // Contexto de exclusão colado no número só barra se a
            // palavra de verificação estiver longe (>25 chars).
            if (dist > 25 && hasExclusionContext(text, start, end)) continue
            if (dist < bestDistance) {
                bestDistance = dist
                best = Match(digits, nearest.second)
            }
        }
        return best
    }

    private fun distance(aStart: Int, aEnd: Int, bStart: Int, bEnd: Int): Int =
        when {
            aEnd <= bStart -> bStart - aEnd
            bEnd <= aStart -> aStart - bEnd
            else -> 0
        }

    private fun hasWordBoundary(text: String, start: Int, end: Int): Boolean {
        val beforeOk = start == 0 || !text[start - 1].isLetter()
        val afterOk = end >= text.length || !text[end].isLetter()
        return beforeOk && afterOk
    }

    /**
     * Número colado em símbolo de moeda/percentual ou separador de
     * data/hora não é código: "R$1234", "50%", "12/2026", "21:32",
     * "1.234" (milhar) e "12,34" (decimal).
     */
    private fun isMoneyOrPercentOrDate(text: String, start: Int, end: Int): Boolean {
        val before = text.substring(maxOf(0, start - 4), start)
        val after = text.substring(end, minOf(text.length, end + 4))
        if (before.contains("r$") || before.contains("us$") ||
            before.trimEnd().endsWith("$") || before.trimEnd().endsWith("€")
        ) return true
        if (after.startsWith("%") || after.startsWith(" %")) return true
        // Data/hora: separador colado dos dois lados ou de um lado
        // com dígito do outro ("12/12", "2026-12", "21:32").
        val charBefore = if (start > 0) text[start - 1] else ' '
        val charAfter = if (end < text.length) text[end] else ' '
        if ((charBefore == '/' || charBefore == ':') &&
            start >= 2 && text[start - 2].isDigit()
        ) return true
        if ((charAfter == '/' || charAfter == ':') &&
            end + 1 < text.length && text[end + 1].isDigit()
        ) return true
        // Milhar/decimal: "1.234" / "12,34" — o candidato seria o
        // pedaço depois do separador, colado nele.
        if ((charBefore == '.' || charBefore == ',') &&
            start >= 2 && text[start - 2].isDigit()
        ) return true
        if ((charAfter == '.' || charAfter == ',') &&
            end + 1 < text.length && text[end + 1].isDigit()
        ) return true
        return false
    }

    /**
     * Ano (2020–2035) só é código se a palavra de verificação
     * estiver bem perto; senão é data ("entrega em 2026" com um
     * "código" qualquer longe no texto não vira OTP).
     */
    private fun isYearLike(
        digits: String,
        text: String,
        start: Int,
        end: Int,
        keywordHits: List<Pair<IntRange, String>>
    ): Boolean {
        if (digits.length != 4) return false
        val value = digits.toIntOrNull() ?: return false
        if (value !in 2020..2035) return false
        val nearest = keywordHits.minOfOrNull { (range, _) ->
            distance(start, end, range.first, range.last + 1)
        } ?: return true
        return nearest > 25
    }

    private fun hasExclusionContext(text: String, start: Int, end: Int): Boolean {
        val window = text.substring(
            maxOf(0, start - 40), minOf(text.length, end + 40)
        )
        return EXCLUSION_WORDS.any { window.contains(it) }
    }

    private fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{Mn}+"), "")
            .lowercase(Locale.ROOT)
    }
}

/**
 * Ilha do código de verificação NATIVA do HyperOS (v1.1.0) — mesmo
 * caminho do download/gravador: focus notification (param_v2)
 * desenhada pelo SystemUI.
 *
 * Visual: cápsula compacta com chave dourada de um lado da câmera
 * e o código do outro; expandido com código grande (chatInfo),
 * remetente/app e botões Copiar/Dispensar (miui.focus.actions ->
 * nosso IslandService -> clipboard + toast / fecha a ilha).
 * Toque na cápsula abre a notificação original.
 *
 * Prioridade (IslandService): AUTH/OPEN > música/focus > OTP >
 * download (progresso e check) > gravador > idle. OTP é urgente e
 * temporário (~30s): preempta download/gravador, que voltam
 * depois; música e desbloqueio mandam sobre ele.
 *
 * Bloqueio/privacidade: islandProperty=1, então NÃO aparece na
 * tela de bloqueio (diferente do iPhone) — código completo não
 * fica exposto no keyguard. Se chegar bloqueado, espera o
 * desbloqueio dentro da janela de 30s; venceu, descarta.
 * isShowNotification=false: a notificação original continua na
 * shade pelo app dela; aqui é só a ilha. Log sempre mascarado.
 */
object OtpIsland {

    const val CHANNEL_ID = "prism_island_otp"
    const val NOTIF_ID = 5
    const val TIMEOUT_MS = 30_000L

    private const val KEY_COLOR = "#FFCC00"

    @Volatile
    var isPosted: Boolean = false
        private set

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID, L10n.t(ctx, "otp_channel_name"),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = L10n.t(ctx, "otp_channel_desc")
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            // Código não aparece no keyguard nem no cartão.
            lockscreenVisibility = Notification.VISIBILITY_SECRET
        }
        nm.createNotificationChannel(channel)
    }

    @Suppress("DEPRECATION")
    fun post(ctx: Context, info: OtpInfo) {
        try {
            ensureChannel(ctx)
            val pics = Bundle()
            fun putPic(name: String, bmp: Bitmap) {
                val icon = Icon.createWithBitmap(bmp)
                pics.putParcelable("miui.focus.pic_$name", icon)
                pics.putParcelable("pic_$name", icon)
            }
            putPic("otp_key", keyBitmap())
            putPic("hidden_pixel", Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))

            // Botões Copiar/Dispensar -> IslandService (service,
            // tipo 3), mesmo mecanismo do gravador.
            val actionsBundle = Bundle()
            val actionDefs = listOf(
                Triple("otp_copy", L10n.t(ctx, "action_copy"), IslandService.ACTION_OTP_COPY),
                Triple("otp_dismiss", L10n.t(ctx, "action_dismiss"), IslandService.ACTION_OTP_DISMISS)
            )
            actionDefs.forEachIndexed { index, (key, title, action) ->
                val wrapped = PendingIntent.getService(
                    ctx, 300 + index,
                    Intent(ctx, IslandService::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                actionsBundle.putParcelable(
                    "miui.focus.action_$key",
                    Notification.Action.Builder(
                        Icon.createWithBitmap(keyBitmap()), title, wrapped
                    ).build()
                )
            }

            val extras = Bundle()
            extras.putString("miui.focus.param", otpJson(ctx, info, actionDefs))
            extras.putBundle("miui.focus.pics", pics)
            extras.putBundle("miui.focus.actions", actionsBundle)

            val senderLabel = info.sender.ifBlank { info.appLabel }
            val builder = Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(L10n.t(ctx, "otp_title"))
                .setContentText(senderLabel)
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_MESSAGE)
                // Secreta: nem o cartão (se vazar) mostra o código.
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setTimeoutAfter(TIMEOUT_MS + 5_000L)
                .setExtras(extras)
            if (info.contentIntent != null) {
                builder.setContentIntent(info.contentIntent)
            }

            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, builder.build())
            isPosted = true
            Diag.log(
                ctx,
                "otp nativo: ilha postada ${info.pkg} código ${info.maskedCode()}" +
                    if (info.simulated) " (simulação)" else ""
            )
        } catch (e: Exception) {
            isPosted = false
            Diag.log(ctx, "ERRO postando ilha de OTP: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun cancel(ctx: Context, reason: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            if (isPosted) Diag.log(ctx, "otp nativo: ilha cancelada ($reason)")
            isPosted = false
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO cancelando ilha de OTP: ${e.message}")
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

    private fun otpJson(
        ctx: Context,
        info: OtpInfo,
        actionDefs: List<Triple<String, String, String>>
    ): String {
        val sender = jsonEscape(info.sender.ifBlank { info.appLabel }.take(40))
        val title = jsonEscape(L10n.t(ctx, "otp_title"))
        val bigActions = ""","actions":[${actionDefs.joinToString(",") { (key, _, _) ->
            """{"action":"miui.focus.action_$key"}"""
        }}]"""
        val rootActions = ""","actions":[${actionDefs.joinToString(",") { (key, label, _) ->
            """{"type":0,"action":"miui.focus.action_$key","actionIntentType":3,"actionTitle":"${jsonEscape(label)}","actionBgColor":"${if (key == "otp_copy") "#007AFF" else "#2C2C2E"}"}"""
        }}]"""
        return """
        {"param_v2":{
          "protocol":1,
          "business":"prism_island_otp",
          "enableFloat":false,
          "isShowNotification":false,
          "islandFirstFloat":false,
          "reopen":true,
          "updatable":true,
          "ticker":"$title",
          "chatInfo":{"type":1,"title":"$sender","content":"${info.code}","picProfile":"miui.focus.pic_otp_key","appIconPkg":"${jsonEscape(info.pkg)}"}$rootActions,
          "param_island":{
            "islandProperty":1,
            "islandPriority":2,
            "dismissIsland":true,
            "needCloseAnimation":true,
            "highlightColor":"$KEY_COLOR",
            "bigIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_otp_key"},"textInfo":{"title":"$title","content":"$sender"}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"${info.code}","showHighlightColor":true}}$bigActions},
            "smallIslandArea":{"imageTextInfoLeft":{"type":1,"picInfo":{"type":1,"pic":"miui.focus.pic_otp_key"},"textInfo":{"title":" "}},"imageTextInfoRight":{"type":2,"picInfo":{"type":1,"pic":"miui.focus.pic_hidden_pixel"},"textInfo":{"title":"${info.code}","showHighlightColor":true}}}
          }
        }}
        """.trimIndent()
    }

    /** Chave dourada desenhada em bitmap transparente (sem asset). */
    private fun keyBitmap(): Bitmap {
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val s = size / 48f
        canvas.translate(size / 2f, size / 2f)
        canvas.scale(s, s)
        val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0xFF, 0xCC, 0x00)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = 4.4f
        }
        // Argola da chave + haste diagonal + dois dentes.
        canvas.drawCircle(-8f, -8f, 8.5f, gold)
        val shaft = Path().apply {
            moveTo(-2f, -2f)
            lineTo(13f, 13f)
            moveTo(7f, 7f)
            lineTo(12f, 2f)
            moveTo(11f, 11f)
            lineTo(16f, 6f)
        }
        canvas.drawPath(shaft, gold)
        return bmp
    }
}
