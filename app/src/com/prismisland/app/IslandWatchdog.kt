package com.prismisland.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings

/**
 * Vigia de vida da ilha (v1.1.3).
 *
 * Bug relatado: "do nada a pílula preta some e tem que abrir o app
 * pra ela aparecer de novo". No código até a v1.1.2 o serviço já
 * retornava START_STICKY, mas não havia onTaskRemoved nem nenhum
 * watchdog: se o HyperOS matasse o processo (limpar recentes /
 * economia de bateria), o onDestroy cancelava a idle nativa e
 * ninguém repostava nem ressuscitava o serviço até o usuário abrir
 * o app. A notificação idle ainda tinha timeout de 24h e o
 * postIdle tinha dedupe, então nem um refresh comum renovava uma
 * cápsula que o SystemUI tivesse derrubado.
 *
 * Defesa: alarme inexato a cada ~15min (sem custo relevante) +
 * checagem curta (~1min) após onTaskRemoved/onDestroy inesperado.
 * O receiver só age se a ilha estiver LIGADA nas preferências;
 * desligar pelo toggle/Parar cancela o alarme. Ele manda
 * ACTION_WATCHDOG pro serviço: se o serviço morreu, isso o cria de
 * novo; se está vivo, ele reanexa o overlay se preciso e força a
 * repostagem da idle (renovando o timeout de 24h).
 *
 * Limite honesto: alarme inexato pode atrasar em Doze e o HyperOS
 * pode barrar FGS em background em alguns estados; o app tem
 * SYSTEM_ALERT_WINDOW (isenção) e as instruções pedem autostart +
 * bateria sem restrições + travar nos recentes. Force stop segue
 * sem contorno (regra do Android).
 */
object IslandWatchdog {
    private const val REQUEST_PERIODIC = 41
    private const val REQUEST_SOON = 42
    const val PERIOD_MS = 15 * 60 * 1000L
    private const val SOON_MS = 60 * 1000L
    private const val SOON_WINDOW_MS = 5 * 60 * 1000L

    private fun pendingIntent(ctx: Context, requestCode: Int): PendingIntent {
        val intent = Intent(ctx, IslandWatchdogReceiver::class.java)
            .setAction(IslandWatchdogReceiver.ACTION_WATCHDOG)
        return PendingIntent.getBroadcast(
            ctx, requestCode, intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** Agenda (ou renova) a vigia periódica, só com a ilha ligada. */
    fun schedule(ctx: Context, reason: String) {
        if (!Prefs.islandEnabled(ctx)) {
            Diag.log(ctx, "vida: watchdog não agendado ($reason; ilha desligada)")
            return
        }
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setInexactRepeating(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + PERIOD_MS,
                PERIOD_MS,
                pendingIntent(ctx, REQUEST_PERIODIC)
            )
            Diag.log(
                ctx,
                "vida: watchdog periódico agendado (~15min, inexato; $reason)"
            )
        } catch (e: Exception) {
            Diag.log(ctx, "vida: ERRO agendando watchdog: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Checagem curta após remoção dos recentes/morte do serviço. */
    fun scheduleSoon(ctx: Context, reason: String) {
        if (!Prefs.islandEnabled(ctx)) {
            Diag.log(ctx, "vida: watchdog curto não agendado ($reason; ilha desligada)")
            return
        }
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.setWindow(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + SOON_MS,
                SOON_WINDOW_MS,
                pendingIntent(ctx, REQUEST_SOON)
            )
            Diag.log(ctx, "vida: watchdog curto agendado (~1min; $reason)")
        } catch (e: Exception) {
            Diag.log(ctx, "vida: ERRO agendando watchdog curto: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Usuário desligou: nenhuma ressurreição. */
    fun cancel(ctx: Context, reason: String) {
        try {
            val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.cancel(pendingIntent(ctx, REQUEST_PERIODIC))
            am.cancel(pendingIntent(ctx, REQUEST_SOON))
            Diag.log(ctx, "vida: watchdog cancelado ($reason)")
        } catch (e: Exception) {
            Diag.log(ctx, "vida: ERRO cancelando watchdog: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
}

class IslandWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_WATCHDOG) return
        val enabled = Prefs.islandEnabled(context)
        Diag.log(
            context,
            "vida: watchdog acordou (ilha ${if (enabled) "LIGADA" else "DESLIGADA"}, " +
                "serviço rodando=${IslandService.isRunning}, " +
                "idle=${NativeIsland.postedKind})"
        )
        if (!enabled) {
            NativeIsland.cancelStaleIslandNotifications(
                context, "watchdog viu ilha desligada"
            )
            IslandWatchdog.cancel(context, "watchdog viu ilha desligada")
            return
        }
        if (!AdbActivation.gateOpen(context)) {
            if (!IslandService.isRunning) {
                NativeIsland.cancelStaleIslandNotifications(
                    context, "serviço morto sem ADB, sem fantasma"
                )
            }
            Diag.log(context, "vida: watchdog não ressuscita sem ADB ativado neste boot")
            return
        }
        if (!Settings.canDrawOverlays(context)) {
            if (!IslandService.isRunning) {
                NativeIsland.cancelStaleIslandNotifications(
                    context, "serviço morto sem sobrepor, sem fantasma"
                )
            }
            Diag.log(
                context,
                "vida: watchdog não ressuscita sem permissão de sobrepor; " +
                    "abrindo o app e ativando de novo resolve"
            )
            return
        }
        // Mantém a vigia viva mesmo se o alarme repetido for perdido
        // numa morte de processo/ROM agressiva.
        IslandWatchdog.schedule(context, "watchdog renovou a vigia")
        try {
            val service = Intent(context, IslandService::class.java)
                .setAction(IslandService.ACTION_WATCHDOG)
            context.startForegroundService(service)
            Diag.log(
                context,
                if (IslandService.isRunning) {
                    "vida: watchdog pediu conferência/repostagem ao serviço vivo"
                } else {
                    "vida: watchdog ressuscitando o serviço morto"
                }
            )
        } catch (e: Exception) {
            Diag.log(
                context,
                "vida: watchdog barrado ao subir serviço " +
                    "(${e.javaClass.simpleName}: ${e.message}); tenta de novo no próximo ciclo"
            )
        }
    }

    companion object {
        const val ACTION_WATCHDOG = "com.prismisland.app.WATCHDOG"
    }
}
