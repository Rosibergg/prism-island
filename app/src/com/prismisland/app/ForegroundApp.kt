package com.prismisland.app

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Process

/**
 * App em primeiro plano via UsageStats (v0.5.0), acesso OPCIONAL.
 *
 * Por que: o pedido dele (print do Deezer, 2026-12-20 18:43) é a
 * pílula só sumir quando a ilha da música aparecer — não no instante
 * do play dentro do app de música, onde a HyperIsland ainda não
 * surgiu (o HyperOS suprime a ilha de mídia com o próprio app em
 * primeiro plano; ela aparece ao sair do app). Não há API pública do
 * SystemUI avisando "ilha de mídia renderizou": a Permanent Island do
 * HyperBridge cede sincronizada porque ela mesma é uma notificação
 * focus nativa e quem morpha é o SystemUI. Pra um overlay, o sinal
 * observável mais fiel é a troca de app em primeiro plano.
 *
 * UsageStats exige o acesso especial "Acesso ao uso" (passo 6 na
 * tela inicial). Sem ele, desde a v0.5.1 a música NÃO esconde a
 * pílula (o atraso de 3s da v0.5.0 sumia dentro do Deezer sem ilha);
 * só ilha focus do listener abre o portão. Nenhum dado sai do
 * aparelho: só o pacote em primeiro plano é lido, pra comparar com o
 * pacote da música.
 *
 * Leitura incremental: a primeira consulta varre 2h de eventos pra
 * achar o último ACTIVITY_RESUMED; as seguintes só leem desde a
 * última consulta. ACTIVITY_PAUSED/STOPPED do pacote atual limpa o
 * primeiro plano até o próximo RESUMED (transição entre apps).
 */
object ForegroundApp {

    private var lastQueryEnd: Long = 0L
    private var foregroundPkg: String? = null
    private var primed = false

    fun hasAccess(ctx: Context): Boolean {
        return try {
            val appOps = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            @Suppress("DEPRECATION")
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(), ctx.packageName
            )
            mode == AppOpsManager.MODE_ALLOWED
        } catch (e: Exception) {
            false
        }
    }

    /** Pacote em primeiro plano, ou null se desconhecido/sem acesso. */
    @Synchronized
    fun currentPackage(ctx: Context): String? {
        if (!hasAccess(ctx)) {
            primed = false
            lastQueryEnd = 0L
            foregroundPkg = null
            return null
        }
        val now = System.currentTimeMillis()
        val begin = if (primed) lastQueryEnd else now - PRIME_WINDOW_MS
        try {
            val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE)
                as UsageStatsManager
            val events = usm.queryEvents(begin, now)
            val event = UsageEvents.Event()
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                val pkg = event.packageName ?: continue
                when (event.eventType) {
                    UsageEvents.Event.ACTIVITY_RESUMED ->
                        foregroundPkg = pkg
                    UsageEvents.Event.ACTIVITY_PAUSED,
                    UsageEvents.Event.ACTIVITY_STOPPED ->
                        if (foregroundPkg == pkg) foregroundPkg = null
                }
            }
        } catch (e: Exception) {
            Diag.log(ctx, "ERRO UsageStats queryEvents: ${e.message}")
            return foregroundPkg
        }
        primed = true
        lastQueryEnd = now
        return foregroundPkg
    }

    private const val PRIME_WINDOW_MS = 2 * 60 * 60 * 1000L
}
