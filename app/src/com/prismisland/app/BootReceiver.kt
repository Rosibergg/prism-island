package com.prismisland.app

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * Ativação automática ao ligar (v1.1.1, pedido dele em
 * 2026-12-20 22:51: "Faz ele ativar automaticamente quando
 * ligar").
 *
 * Caminho: BOOT_COMPLETED / QUICKBOOT_POWERON (HTC/Xiaomi) /
 * MY_PACKAGE_REPLACED (atualização do app) -> se a chave de
 * ativação automática está LIGADA (v1.1.2, opção separada na
 * tela inicial, padrão ligada) E a ilha estava LIGADA
 * (preferência persistida do toggle; ausência = ligada,
 * migração de quem já usava antes desta versão), sobe o
 * IslandService com startForegroundService direto do receiver.
 * Qualquer uma das duas desligada barra a subida (log nomeia
 * qual condição barrou), sem notificação.
 *
 * Por que funciona no Android 12+: BOOT_COMPLETED e
 * MY_PACKAGE_REPLACED estão na lista oficial de isenções da
 * restrição de iniciar foreground service em background
 * (developer.android.com, "Restrictions on starting a
 * foreground service from the background"). No Android 15, o
 * boot não pode iniciar FGS dos tipos dataSync/camera/
 * mediaPlayback/phoneCall/mediaProjection/microphone — o
 * nosso tipo é specialUse, fora dessa lista. De quebra, o app
 * também tem SYSTEM_ALERT_WINDOW e (se ele seguiu as
 * instruções) bateria sem restrições, outras duas isenções.
 *
 * Limites honestos:
 * - No HyperOS, sem "Início automático" (autostart) ligado nas
 *   configurações do app, o sistema pode nem entregar o
 *   BOOT_COMPLETED pra nós. Bateria em "Sem restrições" ajuda
 *   o serviço a não morrer depois. A tela inicial reforça os
 *   dois como requisito.
 * - App forçado a parar (force stop) fica em stopped state e
 *   não recebe broadcast nenhum até ser aberto manualmente —
 *   regra do Android, sem contorno.
 * - Se mesmo assim o sistema barrar a subida
 *   (ForegroundServiceStartNotAllowedException ou outra), ou
 *   faltar a permissão de sobrepor, cai pra notificação
 *   "Toque para ativar a ilha" — tocar abre o app e ele liga
 *   pelo toggle. Cada tentativa/resultados vão pro log com
 *   prefixo "boot:".
 * - Toggle DESLIGADO pelo usuário é respeitado: preferência
 *   false = não sobe, nem notificação.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != ACTION_QUICKBOOT_POWERON &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        val replaced = action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (replaced) {
            // Atualização mata o processo sem onDestroy: a
            // cápsula da versão velha pode ficar órfã no
            // SystemUI (pílula cinza vazia/invisível, bug dele
            // 09:03). Limpa ANTES de qualquer condição — mesmo
            // se a ilha não voltar agora, fantasma não fica.
            NativeIsland.cancelStaleIslandNotifications(
                context, "app atualizado (MY_PACKAGE_REPLACED)"
            )
            Diag.log(
                context,
                "vida: app atualizado, cápsula velha limpa; " +
                    "idle limpa reposta ao subir o serviço"
            )
        }
        if (replaced && AdbActivation.gateOpen(context)) {
            // v1.3.1: atualização mata processo+shell e o
            // listener volta cego; força reconexão via ADB já.
            AdbActivation.forceListenerReconnect(
                context, "app atualizado (MY_PACKAGE_REPLACED)"
            )
            IslandListenerService.startRebindWatch(context)
        }
        val autoStart = Prefs.autoStartEnabled(context)
        val enabled = Prefs.islandEnabled(context)
        Diag.log(
            context,
            "boot: recebido $action, ativação automática " +
                (if (autoStart) "LIGADA" else "DESLIGADA") +
                ", ilha " +
                if (enabled) "estava LIGADA" else "estava DESLIGADA pelo toggle"
        )
        if (!autoStart && !replaced) {
            Diag.log(
                context,
                "boot: barrado pela chave de ativação automática " +
                    "DESLIGADA na tela inicial (não sobe, mesmo com a ilha ligada)"
            )
            return
        }
        if (!autoStart && replaced) {
            Diag.log(
                context,
                "vida: atualização retoma a ilha mesmo com ativação " +
                    "automática desligada (ela já estava ligada; " +
                    "a chave vale pro boot, não pra atualização)"
            )
        }
        if (!enabled) {
            Diag.log(
                context,
                "boot: barrado pelo toggle principal DESLIGADO, " +
                    "respeitando (não sobe)"
            )
            return
        }
        // v1.2.0: ADB obrigatório — reiniciou, o shell caiu;
        // ilha só volta depois de reativar no app (igual Panda).
        if (!AdbActivation.gateOpen(context)) {
            Diag.log(context, "boot: ADB não ativado neste boot, ilha espera reativação")
            postActivateNotification(context)
            return
        }
        Diag.log(context, "boot: condições OK, tentando subir o serviço")
        // Migração: preferência ausente (versão anterior à
        // v1.1.1) conta como ligada; grava pra valer daqui pra
        // frente. Toggle desligado depois grava false.
        Prefs.setIslandEnabled(context, true)

        if (!Settings.canDrawOverlays(context)) {
            Diag.log(
                context,
                "boot: sem permissão de sobrepor (SYSTEM_ALERT_WINDOW), " +
                    "ilha não sobe sozinha; postando notificação de ativação"
            )
            postActivateNotification(context)
            return
        }

        try {
            val service = Intent(context, IslandService::class.java)
            context.startForegroundService(service)
            Diag.log(context, "boot: startForegroundService aceito ($action)")
        } catch (e: Exception) {
            // ForegroundServiceStartNotAllowedException (API 31+,
            // subclasse de IllegalStateException) ou barreira da
            // ROM: não crasha, avisa por notificação.
            Diag.log(
                context,
                "boot: subida barrada pelo sistema " +
                    "(${e.javaClass.simpleName}: ${e.message}); " +
                    "postando notificação de ativação"
            )
            postActivateNotification(context)
        }
    }

    private fun postActivateNotification(context: Context) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            if (Build.VERSION.SDK_INT >= 26) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    L10n.t(context, "boot_channel_name"),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = L10n.t(context, "boot_channel_desc")
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
            val openApp = PendingIntent.getActivity(
                context, 2,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentTitle(L10n.t(context, "boot_notif_title"))
                .setContentText(L10n.t(context, "boot_notif_text"))
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .build()
            val canPost = Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
            nm.notify(NOTIF_ID, notification)
            Diag.log(
                context,
                "boot: notificação de ativação postada " +
                    "(POST_NOTIFICATIONS concedida=$canPost; sem ela o " +
                    "sistema pode esconder a notificação)"
            )
        } catch (e: Exception) {
            Diag.log(
                context,
                "boot: ERRO postando notificação de ativação: " +
                    "${e.javaClass.simpleName}: ${e.message}"
            )
        }
    }

    companion object {
        // Quick boot HTC/Xiaomi: em alguns aparelhos é esse que
        // chega no "ligar rápido", sem BOOT_COMPLETED.
        const val ACTION_QUICKBOOT_POWERON =
            "com.htc.intent.action.QUICKBOOT_POWERON"
        private const val CHANNEL_ID = "prism_island_boot"
        // v1.2.9: era 2, MESMO ID da idle nativa — a notificação
        // de ativação sobrescrevia a cápsula (e vice-versa).
        private const val NOTIF_ID = 7
    }
}
