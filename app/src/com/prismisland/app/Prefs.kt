package com.prismisland.app

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ajustes de calibração da pílula, persistidos para alinhar com a câmera sem nova build. */
object Prefs {
    private const val NAME = "prism_island"
    // Padrões de fábrica (lançamento) = calibração dele no POCO X6 Pro (110dp, -14dp). Na v0.4 os
    // sliders voltaram pra 124/2 (padrões antigos): as preferências
    // salvas sumiram — instalação por cima preserva SharedPreferences,
    // então o provável é desinstalar/reinstalar ou limpar dados no meio
    // das tentativas com o Play Protect. Com o padrão igual à
    // calibração dele, mesmo reinstalando do zero a pílula já nasce
    // alinhada; ajuste manual continua mandando depois.
    const val DEFAULT_WIDTH_DP = 110
    const val MIN_WIDTH_DP = 90
    const val MAX_WIDTH_DP = 170
    const val DEFAULT_Y_DP = -14
    const val MIN_Y_DP = -20
    const val MAX_Y_DP = 40

    fun widthDp(ctx: Context): Int {
        ensureMigrated(ctx)
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("widthDp", DEFAULT_WIDTH_DP).coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP)
    }

    fun yDp(ctx: Context): Int {
        ensureMigrated(ctx)
        return ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("yDp", DEFAULT_Y_DP).coerceIn(MIN_Y_DP, MAX_Y_DP)
    }

    private fun ensureMigrated(ctx: Context) {
        migrateYCorrectionOnce(ctx)
        restoreCalibrationOnce(ctx)
    }

    /**
     * Restauração única da v0.4.1: se os valores salvos são exatamente
     * os padrões antigos (124/2) — assinatura de preferências perdidas
     * na reinstalação — volta pra calibração conhecida dele (110/-14).
     * Qualquer outro valor salvo é ajuste manual e fica intocado.
     */
    private fun restoreCalibrationOnce(ctx: Context) {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean("v041_calibration_restored", false)) return
        val editor = prefs.edit().putBoolean("v041_calibration_restored", true)
        val w = prefs.getInt("widthDp", DEFAULT_WIDTH_DP)
        val y = prefs.getInt("yDp", DEFAULT_Y_DP)
        if (w == 124 && y == 2) {
            editor.putInt("widthDp", DEFAULT_WIDTH_DP)
            editor.putInt("yDp", DEFAULT_Y_DP)
            Diag.log(
                ctx,
                "preferências restauradas pra calibração dele " +
                    "(${DEFAULT_WIDTH_DP}dp/${DEFAULT_Y_DP}dp); estavam nos " +
                    "padrões antigos 124/2 (provável reinstalação/dados limpos)"
            )
        }
        editor.commit()
    }

    /**
     * Correção única da v0.2: no teste da v0.1 ele estava em y=0 (mínimo do
     * slider antigo) e pediu a pílula um pouco mais pra cima. Subtrai 8dp do
     * valor salvo uma única vez; depois o ajuste manual manda.
     */
    private fun migrateYCorrectionOnce(ctx: Context) {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean("v2_y_correction_done", false)) return
        val editor = prefs.edit().putBoolean("v2_y_correction_done", true)
        if (prefs.contains("yDp")) {
            val corrected = (prefs.getInt("yDp", DEFAULT_Y_DP) - 8)
                .coerceIn(MIN_Y_DP, MAX_Y_DP)
            editor.putInt("yDp", corrected)
            Diag.log(ctx, "migração v0.2: yDp corrigido para $corrected (pedido: mais pra cima)")
        }
        editor.apply()
    }

    // v0.8.0: recompensa do anúncio premiado opcional — destaque
    // dourado (título + borda da pílula de vitrine) por 7 dias.
    // Só cosmético na tela inicial; a ilha de verdade não muda.
    private const val GOLDEN_MS = 7L * 24 * 60 * 60 * 1000

    fun grantGolden(ctx: Context) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putLong("golden_until", System.currentTimeMillis() + GOLDEN_MS)
            .commit()
        Diag.log(ctx, "ads: recompensa concedida, dourado por 7 dias")
    }

    fun goldenActive(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getLong("golden_until", 0L) > System.currentTimeMillis()

    fun goldenDaysLeft(ctx: Context): Int {
        val left = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getLong("golden_until", 0L) - System.currentTimeMillis()
        return if (left <= 0) 0 else ((left + 86_399_999) / 86_400_000).toInt()
    }

    // v0.9.0: pílula idle na ILHA NATIVA (decisão dele 2026-12-20,
    // "eu quero assim, na ilha nativa") — aparece também na central
    // de notificações/controle, onde o overlay sumia (print 20:13).
    // Padrão LIGADO; desligar volta o comportamento v0.8 (overlay
    // idle), pra comparar ou recuperar se o Focus/HyperIsland
    // estiver desligado no aparelho. Não mexe nos sliders salvos.
    fun nativeIslandEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("native_island_idle", true)

    fun setNativeIslandEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("native_island_idle", enabled)
            .commit()
        Diag.log(
            ctx,
            "nativa-idle: modo ${if (enabled) "NATIVO ligado" else "overlay (v0.8)"} " +
                "pela chave da tela inicial"
        )
    }

    // v1.2.7: animação de desbloqueio na ILHA NATIVA (pedido
    // dele 2026-12-21: "Da pra melhorar a animação lá de
    // desbloqueio??? Deixar na ilha nativa??"). Padrão LIGADA:
    // a cápsula do bloqueio reposta na mesma notificação como
    // cadeado aberto + check e o SystemUI faz o morph pra idle,
    // sem overlay no meio. Desligar volta a animação overlay
    // AUTH/OPEN de antes, pra comparar a suavidade no aparelho.
    fun nativeUnlockEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("native_unlock_animation", true)

    fun setNativeUnlockEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("native_unlock_animation", enabled)
            .commit()
        Diag.log(
            ctx,
            "desbloqueio: animação " +
                if (enabled) "NATIVA ligada (SystemUI faz o morph)"
                else "overlay (AUTH/OPEN desenhado pelo app)"
        )
    }

    // v1.4.4: aparição instantânea no bloqueio — pré-posta a
    // cápsula do cadeado no SCREEN_OFF pra ao acender ser só
    // update (reserva overlay da v1.4.3 é escondida pelo
    // HyperOS no keyguard). Padrão LIGADA; trade-off: pode
    // aparecer no AOD — desligar volta o AOD limpo (v1.3.8)
    // com a demora de criação da cápsula ao acender.
    fun instantLockEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("instant_lock_prepost", true)

    fun setInstantLockEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("instant_lock_prepost", enabled)
            .commit()
        Diag.log(
            ctx,
            "desbloqueio: aparicao instantanea no bloqueio " +
                if (enabled) "LIGADA (pre-posta no SCREEN_OFF; pode aparecer no AOD)"
                else "DESLIGADA (AOD limpo; capsula nasce ao acender)"
        )
    }

    // v1.1.0: código de verificação (OTP) na ilha. Padrão LIGADO;
    // desligar para a detecção no listener e fecha a ilha atual.
    fun otpEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("otp_island", true)

    fun setOtpEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("otp_island", enabled)
            .commit()
        Diag.log(ctx, "otp: chave ${if (enabled) "LIGADA" else "DESLIGADA"} na tela inicial")
    }

    // v1.2.9: notificação saindo da ilha (pedido dele
    // 2026-12-21). Padrão LIGADA; modo "all" = todo app com
    // filtro anti-bagunça, "messages" = só mensagens/e-mail/
    // social. Desligar para a detecção e fecha a ilha atual.
    fun notifEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("notif_island", true)

    fun setNotifEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("notif_island", enabled)
            .commit()
        Diag.log(ctx, "notif-ilha: chave ${if (enabled) "LIGADA" else "DESLIGADA"} em Opções")
    }

    // v1.3.1: última decisão de notificação PERSISTIDA — antes
    // era só memória e a linha em Opções voltava pra "nenhuma
    // ainda nesta sessão" a cada atualização/processo morto,
    // justamente quando ele precisava printar o motivo.
    fun lastNotifDecision(ctx: Context): String? =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getString("last_notif_decision", null)

    fun setLastNotifDecision(ctx: Context, text: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("last_notif_decision", text).commit()
    }

    // v1.3.2: esconder banner heads-up duplicado via ADB
    // (settings global heads_up_notifications_enabled).
    // v1.3.4 (ele 22:06: "tá duplicado"): padrão LIGADO
    // enquanto notificações na ilha estão ligadas — visual
    // único, sem ilha+banner. Escolha manual em Opções
    // (chave gravada) sempre vence o padrão; reversível no
    // mesmo botão; reaplicado na ativação ADB.
    fun hideHeadsUp(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        // v1.5.6 (ele 2026-12-23 20:44): notificação de todo
        // app só na cápsula, sem barra descendo. Migração
        // única liga o esconder heads-up mesmo se estava
        // desligado; depois o botão em Opções manda.
        if (!prefs.getBoolean("hide_heads_up_v156", false)) {
            prefs.edit().putBoolean("hide_heads_up_v156", true)
                .putBoolean("hide_heads_up", true).commit()
            Diag.log(ctx, "notif-ilha: v1.5.6 heads-up escondido ligado (sem barra descendo)")
            return true
        }
        if (prefs.contains("hide_heads_up")) {
            return prefs.getBoolean("hide_heads_up", false)
        }
        return notifEnabled(ctx)
    }

    fun setHideHeadsUp(ctx: Context, hide: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("hide_heads_up", hide)
            .commit()
        Diag.log(
            ctx,
            "notif-ilha: esconder banner duplicado " +
                if (hide) "LIGADO" else "DESLIGADO"
        )
    }

    // v1.3.4: Muse trabalhando na ilha (pedido dele 22:09).
    // v1.3.6: opção oculta a pedido dele — sempre ativa,
    // pref antiga ignorada.
    fun museEnabled(ctx: Context): Boolean = true

    // ---- v1.7.0 interface Compose/Miuix Glass (referência dele) ----
    // Vidro da INTERFACE do app (a ilha nativa é desenhada pelo
    // SystemUI e não aceita transparência/blur/canto nossos).
    fun glassTransparency(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("glass_transparency", 80).coerceIn(0, 100)
    fun setGlassTransparency(ctx: Context, v: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("glass_transparency", v.coerceIn(0, 100)).apply()
    }
    fun glassBlur(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("glass_blur", 60).coerceIn(0, 100)
    fun setGlassBlur(ctx: Context, v: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("glass_blur", v.coerceIn(0, 100)).apply()
    }
    fun glassCorners(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("glass_corners", 100).coerceIn(0, 100)
    fun setGlassCorners(ctx: Context, v: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("glass_corners", v.coerceIn(0, 100)).apply()
    }
    fun liquidGlassEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("liquid_glass", true)
    fun setLiquidGlassEnabled(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("liquid_glass", v).commit()
    }
    // Cor de destaque da interface (aba Cores): 0 azul,1 roxo,2 verde,3 rosa
    fun accentColor(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("accent_color", 0).coerceIn(0, 3)
    fun setAccentColor(ctx: Context, v: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("accent_color", v.coerceIn(0, 3)).commit()
    }
    // Velocidade das animações da interface (aba Animação), %
    fun animSpeed(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("anim_speed", 100).coerceIn(50, 200)
    fun setAnimSpeed(ctx: Context, v: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("anim_speed", v.coerceIn(50, 200)).apply()
    }
    // Yielding de música ligável/desligável (Recursos). Padrão
    // ligado = comportamento aprovado (cede pra ilha da música).
    fun musicYieldEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("music_yield", true)
    fun setMusicYieldEnabled(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("music_yield", v).commit()
        Diag.log(ctx, "musica-yielding: " + if (v) "ligado" else "desligado")
    }

    fun notifMode(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getString("notif_island_mode", "all") ?: "all"

    fun setNotifMode(ctx: Context, mode: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("notif_island_mode", mode)
            .commit()
        Diag.log(ctx, "notif-ilha: modo $mode em Opções")
    }

    // v1.1.1: ilha ligada/desligada pelo toggle, persistida pra
    // ativação automática ao ligar o celular (BootReceiver).
    // Ausência da chave (quem já usava antes da v1.1.1) conta
    // como LIGADA — a ilha permanente é o propósito do app e o
    // pedido dele foi ligar sozinha; desligar pelo toggle (ou
    // pelo botão Parar da notificação do serviço) grava false e
    // o boot respeita. Ligar de novo grava true.
    fun islandEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("island_enabled", true)

    fun setIslandEnabled(ctx: Context, enabled: Boolean) {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        if (prefs.contains("island_enabled") &&
            prefs.getBoolean("island_enabled", true) == enabled
        ) return
        prefs.edit().putBoolean("island_enabled", enabled).commit()
        Diag.log(
            ctx,
            "boot: preferência da ilha gravada como " +
                if (enabled) "LIGADA (sobe sozinha ao ligar o celular)"
                else "DESLIGADA (não sobe no boot)"
        )
    }

    // v1.1.2: opção separada de ativação automática (pedido dele
    // em 2026-12-20 23:35: "Vc botou uma opção pra ativar a
    // ativação automático?"). Padrão LIGADA = comportamento da
    // v1.1.1. Desligar = BootReceiver nunca sobe a ilha no boot
    // nem após atualização, mesmo com o toggle principal ligado;
    // a ilha só volta abrindo o app e ligando na mão.
    fun autoStartEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("auto_start_on_boot", true)

    fun setAutoStartEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("auto_start_on_boot", enabled)
            .commit()
        Diag.log(
            ctx,
            "boot: chave de ativação automática " +
                if (enabled) "LIGADA na tela inicial (sobe ao ligar se a ilha estiver ligada)"
                else "DESLIGADA na tela inicial (nunca sobe no boot)"
        )
    }

    // v1.2.0: ativação ADB obrigatória. Guarda o BOOT_COUNT da
    // ativação: reiniciou, o número muda e a ilha só liga depois
    // de reativar (igual Panda). Pareamento persiste no sistema.
    fun adbActivatedBoot(ctx: Context): Int =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getInt("adb_activated_boot", -1)

    fun setAdbActivatedBoot(ctx: Context, boot: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putInt("adb_activated_boot", boot).commit()
    }

    // v1.2.6: último endpoint ADB que conectou (IP+porta
    // automáticos: mesmo boot reconecta na hora sem digitar;
    // porta mudou, a descoberta mDNS acha a nova).
    fun adbLastEndpoint(ctx: Context): Pair<String, Int>? {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val host = prefs.getString("adb_last_host", null) ?: return null
        val port = prefs.getInt("adb_last_port", -1)
        return if (port in 1..65535) host to port else null
    }

    fun setAdbLastEndpoint(ctx: Context, host: String, port: Int) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("adb_last_host", host)
            .putInt("adb_last_port", port).commit()
    }

    // v1.3.3: endpoint velho que não responde (IP mudou no
    // reboot) é apagado pra nunca travar a reconexão nele.
    fun clearAdbLastEndpoint(ctx: Context) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .remove("adb_last_host").remove("adb_last_port").commit()
    }

    fun adbPaired(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("adb_paired", false)

    fun setAdbPaired(ctx: Context, paired: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("adb_paired", paired).commit()
    }

    // v1.0.0: idioma do app ("auto"/"pt"/"en"/"es"/"zh"), seletor
    // manual na tela inicial. Não mexe em sliders/toggle/dourado.
    // v1.5.0: onboarding de primeira abertura. Quem ja usava o
    // app (pareou ADB / ilha ja configurada) nunca ve: marca
    // como feito e entra direto. Limpar dados apaga a chave e
    // o onboarding volta, como numa instalacao nova.
    fun onboardingDone(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getBoolean("onboarding_done", false)

    fun setOnboardingDone(ctx: Context) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("onboarding_done", true).commit()
        Diag.log(ctx, "onboarding: concluido/pulado, nao mostra de novo")
    }

    fun looksConfigured(ctx: Context): Boolean {
        val prefs = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("adb_paired", false) ||
            prefs.contains("island_enabled") ||
            prefs.contains("adb_activated_boot")
    }

    fun language(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)
            .getString("language", "auto") ?: "auto"

    fun setLanguage(ctx: Context, language: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putString("language", language)
            .commit()
        Diag.log(ctx, "idioma: seletor em \"$language\" (efetivo ${L10n.lang(ctx)})")
    }

    fun save(ctx: Context, widthDp: Int, yDp: Int) {
        // commit() síncrono: ajuste de slider não pode se perder se o
        // processo morrer logo depois (apply() é assíncrono).
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("v2_y_correction_done", true)
            .putBoolean("v041_calibration_restored", true)
            .putInt("widthDp", widthDp.coerceIn(MIN_WIDTH_DP, MAX_WIDTH_DP))
            .putInt("yDp", yDp.coerceIn(MIN_Y_DP, MAX_Y_DP))
            .commit()
        Diag.log(ctx, "preferências salvas widthDp=$widthDp yDp=$yDp")
    }
}

/**
 * Diagnóstico em arquivo fixo (sempre o mesmo nome, últimas ~200 linhas).
 * É a evidência da rodada: se a ilha não aparecer no bloqueio, este log diz
 * se o serviço viu tela acesa bloqueada / desbloqueio e se o overlay entrou.
 */
object Diag {
    const val FILE_NAME = "prism-island-diag.txt"
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun log(ctx: Context, msg: String) {
        try {
            val f = File(ctx.filesDir, FILE_NAME)
            val lines = if (f.exists()) f.readLines().takeLast(399) else emptyList()
            val out = (lines + "${fmt.format(Date())} $msg").joinToString("\n") + "\n"
            f.writeText(out)
        } catch (_: Exception) {
            // Diagnóstico nunca pode derrubar a ilha.
        }
    }

    /** v1.7.3: stack do crash nao tratado, append direto (sem
     *  reescrever o arquivo) pra sobreviver a morte do processo.
     *  Nao esconde o crash: so registra antes de morrer. */
    fun logCrash(ctx: Context, thread: Thread, e: Throwable) {
        try {
            val sw = java.io.StringWriter()
            e.printStackTrace(java.io.PrintWriter(sw))
            val f = File(ctx.filesDir, FILE_NAME)
            f.appendText(
                "${fmt.format(Date())} CRASH thread=${thread.name}\n" +
                    sw.toString().lineSequence().take(60)
                        .joinToString("\n") { "  $it" } + "\n"
            )
        } catch (_: Throwable) {
        }
    }

    fun tail(ctx: Context, maxLines: Int = 14): String {
        return try {
            val f = File(ctx.filesDir, FILE_NAME)
            if (!f.exists()) "(sem eventos ainda)"
            else f.readLines().takeLast(maxLines).joinToString("\n")
        } catch (e: Exception) {
            "(erro lendo log: ${e.message})"
        }
    }
}
