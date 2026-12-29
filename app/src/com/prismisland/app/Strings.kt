package com.prismisland.app

import android.content.Context
import java.util.Locale

/**
 * v1.0.0 — idiomas: português (pt-BR), inglês, espanhol e chinês
 * simplificado, pedido do usuário em 2026-12-20 ("Bota inglês,
 * espanhol chinês").
 *
 * Sistema próprio de strings (a UI é Kotlin hardcoded, sem
 * strings.xml): cada chave aponta pra um array [pt, en, es, zh].
 * Fallback: chave sem tradução no idioma atual cai no pt; chave
 * desconhecida volta a própria chave (visível no teste, nunca
 * crash). Log de diagnóstico continua em pt (interno).
 *
 * Escolha do idioma: seletor manual no app (Prefs.language:
 * "auto"/"pt"/"en"/"es"/"zh"). Em "auto" segue o idioma do
 * sistema; sistema fora da lista (ex.: alemão) cai no INGLÊS,
 * fallback internacional — documentado no README.
 *
 * Adicionar idioma novo: acrescentar a coluna no fim de cada
 * array, o código em LANGS e a opção no seletor da MainActivity.
 * Placeholders: {0}, {1}... substituídos por t(..., args).
 */
object L10n {

    /** Ordem das colunas em cada array de [STRINGS]. */
    val LANGS = listOf("pt", "en", "es", "zh")

    /** Idioma efetivo agora ("pt"/"en"/"es"/"zh"). */
    fun lang(ctx: Context): String {
        val saved = Prefs.language(ctx)
        if (saved in LANGS) return saved
        // "auto": idioma do sistema; fora da lista -> inglês.
        val sys = Locale.getDefault().language.lowercase(Locale.ROOT)
        return if (sys in LANGS) sys else "en"
    }

    fun t(ctx: Context, key: String, vararg args: Any): String {
        val row = STRINGS[key] ?: return key
        val idx = LANGS.indexOf(lang(ctx)).coerceAtLeast(0)
        var s = row.getOrElse(idx) { row[0] }
        if (s.isEmpty()) s = row[0]
        args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
        return s
    }

    // chave -> [pt, en, es, zh]
    private val STRINGS: Map<String, Array<String>> = mapOf(
        // ---- tela inicial: toggle e modo nativo ----
        "toggle_title" to arrayOf(
            "Ilha dinâmica", "Dynamic island", "Isla dinámica", "灵动岛"
        ),
        "toggle_sub" to arrayOf(
            "Permanente + tela de bloqueio",
            "Always on + lock screen",
            "Permanente + pantalla de bloqueo",
            "常驻 + 锁屏显示"
        ),
        "native_title" to arrayOf(
            "Ilha nativa (recomendado)",
            "Native island (recommended)",
            "Isla nativa (recomendado)",
            "原生灵动岛（推荐）"
        ),
        "native_on_label" to arrayOf(
            "Pílula do HyperOS: home, central e bloqueio",
            "HyperOS pill: home, control center and lock screen",
            "Píldora de HyperOS: inicio, centro de control y bloqueo",
            "HyperOS 胶囊：桌面、控制中心和锁屏"
        ),
        "native_off_label" to arrayOf(
            "Desligada: pílula desenhada pelo app (some na central)",
            "Off: pill drawn by the app (hidden in control center)",
            "Apagada: píldora dibujada por la app (se oculta en el centro de control)",
            "已关闭：由应用绘制胶囊（控制中心不显示）"
        ),
        "toast_need_overlay" to arrayOf(
            "Falta a permissão de sobrepor (passo 1)",
            "Missing overlay permission (step 1)",
            "Falta el permiso de superposición (paso 1)",
            "缺少悬浮窗权限（第 1 步）"
        ),
        "toast_island_started" to arrayOf(
            "Ilha iniciada — olha o topo da tela",
            "Island started — look at the top of the screen",
            "Isla iniciada — mira la parte superior de la pantalla",
            "灵动岛已启动 — 看屏幕顶部"
        ),
        "toast_island_stopped" to arrayOf(
            "Ilha parada", "Island stopped", "Isla detenida", "灵动岛已停止"
        ),
        "toast_native_on" to arrayOf(
            "Ilha nativa ligada — olha a central de notificações",
            "Native island on — check the notification center",
            "Isla nativa activada — mira el centro de notificaciones",
            "原生灵动岛已开启 — 看通知中心"
        ),
        // v1.2.7: animação de desbloqueio na ilha nativa
        "native_unlock_title" to arrayOf(
            "Animação de desbloqueio nativa",
            "Native unlock animation",
            "Animación de desbloqueo nativa",
            "原生解锁动画"
        ),
        "native_unlock_on_label" to arrayOf(
            "Cadeado abre e vira check na própria ilha do HyperOS, sem desenho do app no meio",
            "The lock opens and turns into a check on the HyperOS island itself, no app drawing in between",
            "El candado se abre y se convierte en check en la propia isla de HyperOS, sin dibujo de la app en el medio",
            "锁在 HyperOS 灵动岛上打开并变成对勾，中间没有应用绘制"
        ),
        "native_unlock_off_label" to arrayOf(
            "Desligada: animação desenhada pelo app (overlay), como antes",
            "Off: animation drawn by the app (overlay), as before",
            "Apagada: animación dibujada por la app (overlay), como antes",
            "已关闭：由应用绘制动画（悬浮层），和之前一样"
        ),
        "toast_native_unlock_on" to arrayOf(
            "Desbloqueio nativo ligado — bloqueia e desbloqueia pra ver",
            "Native unlock on — lock and unlock to see it",
            "Desbloqueo nativo activado — bloquea y desbloquea para verlo",
            "原生解锁已开启 — 锁屏再解锁看看"
        ),
        "toast_native_unlock_off" to arrayOf(
            "Desbloqueio pelo app (overlay)",
            "Unlock drawn by the app (overlay)",
            "Desbloqueo dibujado por la app (overlay)",
            "由应用绘制解锁动画（悬浮层）"
        ),
        "instant_lock_title" to arrayOf(
            "Aparição instantânea no bloqueio",
            "Instant lock-screen appearance",
            "Aparición instantánea en bloqueo",
            "锁屏即时出现"
        ),
        "instant_lock_on_label" to arrayOf(
            "Cápsula pré-postada ao apagar: acendeu, já está lá (pode aparecer na tela sempre ativa/AOD)",
            "Capsule pre-posted when screen turns off: wake it and it's already there (may show on always-on display)",
            "Cápsula prepublicada al apagar: al encender ya está ahí (puede verse en pantalla siempre activa)",
            "熄屏时预先发布胶囊：亮屏即在（可能出现在息屏显示上）"
        ),
        "instant_lock_off_label" to arrayOf(
            "Desligada: nada na tela sempre ativa, mas a cápsula demora um instante ao acender",
            "Off: nothing on always-on display, but the capsule takes a moment when waking",
            "Apagada: nada en pantalla siempre activa, pero la cápsula tarda un instante al encender",
            "已关闭：息屏无显示，但亮屏时胶囊需片刻出现"
        ),
        "toast_instant_lock_on" to arrayOf(
            "Aparição instantânea ligada — apaga e acende pra ver",
            "Instant appearance on — turn screen off and on to see",
            "Aparición instantánea activada — apaga y enciende para ver",
            "即时出现已开启 — 熄屏再亮屏查看"
        ),
        "toast_instant_lock_off" to arrayOf(
            "AOD limpo — cápsula nasce ao acender",
            "Clean always-on display — capsule is created on wake",
            "Pantalla siempre activa limpia — la cápsula nace al encender",
            "息屏干净 — 胶囊在亮屏时创建"
        ),
        "toast_overlay_mode" to arrayOf(
            "Modo overlay — pílula desenhada pelo app",
            "Overlay mode — pill drawn by the app",
            "Modo overlay — píldora dibujada por la app",
            "悬浮模式 — 由应用绘制胶囊"
        ),

        // ---- cartão "Na ilha" ----
        "on_island_title" to arrayOf(
            "Na ilha", "On the island", "En la isla", "岛上功能"
        ),
        "chip_unlock" to arrayOf(
            "🔒 Desbloqueio", "🔒 Unlock", "🔒 Desbloqueo", "🔒 解锁"
        ),
        "chip_download" to arrayOf(
            "⬇️ Download", "⬇️ Download", "⬇️ Descarga", "⬇️ 下载"
        ),
        "chip_recorder" to arrayOf(
            "🔴 Gravador", "🔴 Recorder", "🔴 Grabadora", "🔴 录屏"
        ),
        "chip_mic_camera" to arrayOf(
            "🎙️ Mic/Câmera", "🎙️ Mic/Camera", "🎙️ Mic/Cámara", "🎙️ 麦克风/相机"
        ),
        "chip_otp" to arrayOf(
            "🔑 Código", "🔑 Code", "🔑 Código", "🔑 验证码"
        ),
        "chip_system_update" to arrayOf(
            "🔄 Atualização do sistema", "🔄 System update",
            "🔄 Actualización del sistema", "🔄 系统更新"
        ),
        "chip_files" to arrayOf(
            "🗂️ Arquivos", "🗂️ Files", "🗂️ Archivos", "🗂️ 文件"
        ),
        "chip_notif" to arrayOf(
            "🔔 Notificações", "🔔 Notifications",
            "🔔 Notificaciones", "🔔 通知"
        ),
        "otp_toggle_title" to arrayOf(
            "Código de verificação na ilha",
            "Verification code on the island",
            "Código de verificación en la isla",
            "岛上显示验证码"
        ),
        "otp_on_label" to arrayOf(
            "SMS/WhatsApp com código aparece na ilha por 30s, com botão de copiar",
            "SMS/WhatsApp codes show on the island for 30s, with a copy button",
            "Los códigos de SMS/WhatsApp aparecen en la isla por 30s, con botón de copiar",
            "短信/WhatsApp 验证码在岛上显示 30 秒，带复制按钮"
        ),
        "otp_off_label" to arrayOf(
            "Desligado: código só na notificação original",
            "Off: codes only in the original notification",
            "Apagado: el código solo en la notificación original",
            "已关闭：验证码只在原始通知中显示"
        ),
        "toast_otp_on" to arrayOf(
            "Código na ilha ligado",
            "Code on the island on",
            "Código en la isla activado",
            "岛上验证码已开启"
        ),
        "toast_otp_off" to arrayOf(
            "Código na ilha desligado",
            "Code on the island off",
            "Código en la isla apagado",
            "岛上验证码已关闭"
        ),
        // v1.2.9: notificação saindo da ilha
        "notif_toggle_title" to arrayOf(
            "Notificações na ilha",
            "Notifications on the island",
            "Notificaciones en la isla",
            "岛上显示通知"
        ),
        "notif_on_label" to arrayOf(
            "Notificação nova expande a ilha por 4s com ícone, quem mandou e prévia; toque abre",
            "New notifications expand the island for 4s with icon, sender and preview; tap to open",
            "La notificación nueva expande la isla por 4s con icono, remitente y vista previa; toca para abrir",
            "新通知会让灵动岛展开 4 秒，显示图标、发送者和预览；点击打开"
        ),
        "notif_off_label" to arrayOf(
            "Desligado: notificação só do jeito normal do HyperOS",
            "Off: notifications only the normal HyperOS way",
            "Apagado: notificaciones solo como siempre en HyperOS",
            "已关闭：通知只按 HyperOS 原来的方式显示"
        ),
        "toast_notif_on" to arrayOf(
            "Notificações na ilha ligadas",
            "Notifications on the island on",
            "Notificaciones en la isla activadas",
            "岛上通知已开启"
        ),
        "toast_notif_off" to arrayOf(
            "Notificações na ilha desligadas",
            "Notifications on the island off",
            "Notificaciones en la isla apagadas",
            "岛上通知已关闭"
        ),
        "notif_mode_all" to arrayOf(
            "Apps: todos (com filtro)",
            "Apps: all (filtered)",
            "Apps: todas (con filtro)",
            "应用：全部（带过滤）"
        ),
        "notif_mode_messages" to arrayOf(
            "Apps: só mensagens",
            "Apps: messages only",
            "Apps: solo mensajes",
            "应用：仅消息"
        ),
        "notif_last_label" to arrayOf(
            "Última notificação vista: {0}",
            "Last notification seen: {0}",
            "Última notificación vista: {0}",
            "最近看到的通知：{0}"
        ),
        "notif_last_none" to arrayOf(
            "nenhuma ainda",
            "none yet",
            "ninguna todavía",
            "还没有"
        ),
        // v1.3.1: estado do listener em destaque em Opções +
        // botão de reconectar (ADB ou passo 5).
        "listener_status_connected" to arrayOf(
            "🟢 Listener conectado — enxergando notificações",
            "🟢 Listener connected — seeing notifications",
            "🟢 Listener conectado — viendo notificaciones",
            "🟢 监听器已连接 — 正在接收通知"
        ),
        "listener_status_disconnected" to arrayOf(
            "🔴 Listener DESCONECTADO — download, gravador, código e notificações não entram",
            "🔴 Listener DISCONNECTED — downloads, recorder, codes and notifications won't show",
            "🔴 Listener DESCONECTADO — descargas, grabador, códigos y notificaciones no entran",
            "🔴 监听器已断开 — 下载、录屏、验证码和通知都不会显示"
        ),
        "listener_status_no_access" to arrayOf(
            "⚠️ Listener sem acesso — ativa no passo 5 abaixo",
            "⚠️ Listener has no access — enable it in step 5 below",
            "⚠️ Listener sin acceso — actívalo en el paso 5 abajo",
            "⚠️ 监听器无权限 — 请在下方第 5 步开启"
        ),
        "btn_listener_reconnect" to arrayOf(
            "Reconectar listener agora",
            "Reconnect listener now",
            "Reconectar listener ahora",
            "立即重新连接监听器"
        ),
        "toast_listener_reconnecting" to arrayOf(
            "Reconectando o listener…",
            "Reconnecting the listener…",
            "Reconectando el listener…",
            "正在重新连接监听器…"
        ),
        // v1.1.2: opção separada de ativação automática ao ligar
        "boot_toggle_title" to arrayOf(
            "Ativar automaticamente ao ligar",
            "Turn on automatically on boot",
            "Activar automáticamente al encender",
            "开机自动开启"
        ),
        "boot_on_label" to arrayOf(
            "Ao reiniciar o celular, a ilha volta sozinha (se estiver ligada)",
            "When the phone restarts, the island comes back by itself (if it was on)",
            "Al reiniciar el teléfono, la isla vuelve sola (si estaba activada)",
            "手机重启后，灵动岛会自动恢复（如果之前是开启状态）"
        ),
        "boot_off_label" to arrayOf(
            "Desligado: depois de reiniciar, só liga abrindo o app",
            "Off: after restarting, it only turns on by opening the app",
            "Apagado: tras reiniciar, solo se activa abriendo la app",
            "已关闭：重启后只能打开应用手动开启"
        ),
        "toast_boot_on" to arrayOf(
            "Ativação automática ligada",
            "Automatic start on",
            "Activación automática activada",
            "开机自动开启已打开"
        ),
        "toast_boot_off" to arrayOf(
            "Ativação automática desligada",
            "Automatic start off",
            "Activación automática apagada",
            "开机自动开启已关闭"
        ),
        "on_island_text" to arrayOf(
            "Ilha dinâmica permanente + desbloqueio fiel ao iPhone. " +
                "A pílula é a ilha NATIVA do HyperOS (aparece na home, " +
                "na central de notificações e no bloqueio com cadeado + " +
                "rostinho); nosso desenho entra só na animação do " +
                "cadeado abrindo ao desbloquear. Se a pílula não " +
                "aparecer, confere o passo 3 (Focus/HyperIsland) — " +
                "sem ele o HyperOS ignora a ilha em silêncio, e isso " +
                "não dá pra detectar daqui.",
            "Always-on dynamic island + iPhone-style unlock. " +
                "The pill is HyperOS's NATIVE island (shows on the home " +
                "screen, in the notification center and on the lock " +
                "screen with lock + face); our own drawing only plays " +
                "the lock-opening animation when you unlock. If the " +
                "pill doesn't show up, check step 3 (Focus/HyperIsland) " +
                "— without it HyperOS silently ignores the island, " +
                "and that can't be detected from here.",
            "Isla dinámica permanente + desbloqueo estilo iPhone. " +
                "La píldora es la isla NATIVA de HyperOS (aparece en el " +
                "inicio, en el centro de notificaciones y en el bloqueo " +
                "con candado + carita); nuestro dibujo solo entra en la " +
                "animación del candado al desbloquear. Si la píldora no " +
                "aparece, revisa el paso 3 (Focus/HyperIsland) — sin " +
                "eso HyperOS ignora la isla en silencio, y no se puede " +
                "detectar desde aquí.",
            "常驻灵动岛 + iPhone 风格解锁动画。胶囊是 HyperOS 的原生灵动岛" +
                "（桌面、通知中心和锁屏都会显示，锁屏带锁和人脸图标）；" +
                "我们自己的绘制只负责解锁时开锁的动画。如果胶囊没有出现，" +
                "请检查第 3 步（Focus/HyperIsland）——没有它 HyperOS 会" +
                "静默忽略灵动岛，而且在这里检测不到。"
        ),

        // ---- ajustes / sliders ----
        "adjust_title" to arrayOf(
            "Ajustes da pílula", "Pill settings", "Ajustes de la píldora", "胶囊设置"
        ),
        "width_label" to arrayOf(
            "Largura da pílula: {0} dp",
            "Pill width: {0} dp",
            "Ancho de la píldora: {0} dp",
            "胶囊宽度：{0} dp"
        ),
        "width_label_native" to arrayOf(
            "Largura da pílula: {0} dp (nativa: ~{1} espaços/lado)",
            "Pill width: {0} dp (native: ~{1} spaces/side)",
            "Ancho de la píldora: {0} dp (nativa: ~{1} espacios/lado)",
            "胶囊宽度：{0} dp（原生：每侧约 {1} 个空格）"
        ),
        "y_label" to arrayOf(
            "Posição vertical: {0} dp",
            "Vertical position: {0} dp",
            "Posición vertical: {0} dp",
            "垂直位置：{0} dp"
        ),
        "y_label_native" to arrayOf(
            "Posição vertical (animação de desbloqueio): {0} dp",
            "Vertical position (unlock animation): {0} dp",
            "Posición vertical (animación de desbloqueo): {0} dp",
            "垂直位置（解锁动画）：{0} dp"
        ),
        "adjust_note" to arrayOf(
            "Na ilha nativa a largura é aproximada (espaços no texto " +
                "da cápsula, quem desenha é o HyperOS) e a posição " +
                "vertical vale pra animação de desbloqueio. Os valores " +
                "ficam salvos e valem na hora, sem reinstalar.",
            "On the native island the width is approximate (spaces in " +
                "the capsule text, HyperOS does the drawing) and the " +
                "vertical position applies to the unlock animation. " +
                "Values are saved and apply right away, no reinstall.",
            "En la isla nativa el ancho es aproximado (espacios en el " +
                "texto de la cápsula, dibuja HyperOS) y la posición " +
                "vertical vale para la animación de desbloqueo. Los " +
                "valores se guardan y se aplican al instante.",
            "原生灵动岛的宽度是近似值（靠胶囊文字里的空格，由 HyperOS 绘制），" +
                "垂直位置用于解锁动画。数值会保存并立即生效，无需重装。"
        ),

        // ---- idioma ----
        "language_title" to arrayOf(
            "Idioma", "Language", "Idioma", "语言"
        ),
        "language_auto" to arrayOf(
            "Automático", "Automatic", "Automático", "自动"
        ),
        "language_note" to arrayOf(
            "Automático segue o idioma do celular. Idioma fora da " +
                "lista cai no inglês.",
            "Automatic follows the phone language. Languages not " +
                "listed fall back to English.",
            "Automático sigue el idioma del teléfono. Los idiomas no " +
                "listados usan inglés.",
            "自动跟随手机语言。不在列表中的语言会使用英文。"
        ),

        // ---- abas / ativação (v1.1.2) ----
        "tab_home" to arrayOf(
            "Início", "Home", "Inicio", "首页"
        ),
        "tab_island" to arrayOf(
            "Ilha", "Island", "Isla", "灵动岛"
        ),
        "tab_permissions" to arrayOf(
            "Permissões", "Permissions", "Permisos", "权限"
        ),
        "tab_settings" to arrayOf(
            "Ajustes", "Settings", "Ajustes", "设置"
        ),
        "tab_options" to arrayOf(
            "Opções", "Options", "Opciones", "选项"
        ),
        "activation_title" to arrayOf(
            "Ativação — falta pouco 👀",
            "Activation — almost there 👀",
            "Activación — ya casi 👀",
            "激活 — 就快好了 👀"
        ),
        "activation_note" to arrayOf(
            "Ativa tudo aqui embaixo: quando estiver tudo OK, " +
                "esta seção some da tela inicial sozinha.",
            "Turn everything on below: once it's all OK, " +
                "this section disappears from the home screen by itself.",
            "Activa todo aquí abajo: cuando esté todo OK, " +
                "esta sección desaparece sola de la pantalla inicial.",
            "把下面全部开启：全部 OK 后，这部分会自动从首页消失。"
        ),
        "permissions_home_note" to arrayOf(
            "Se faltar alguma ativação, ela aparece em destaque " +
                "na tela inicial. Com tudo ativado, as permissões " +
                "ficam guardadas aqui pra rever quando precisar.",
            "If any activation is missing, it shows up highlighted " +
                "on the home screen. Once everything is on, the " +
                "permissions stay here for whenever you need them.",
            "Si falta alguna activación, aparece destacada en la " +
                "pantalla inicial. Con todo activado, los permisos " +
                "quedan guardados aquí para revisarlos cuando quieras.",
            "如果有未开启的激活项，会在首页突出显示。全部开启后，" +
                "权限会保留在这里，需要时随时查看。"
        ),
        "island_options_title" to arrayOf(
            "Opções da ilha", "Island options",
            "Opciones de la isla", "灵动岛选项"
        ),

        // ---- permissões / passos ----
        "permissions_title" to arrayOf(
            "Permissões", "Permissions", "Permisos", "权限"
        ),
        "badge_missing" to arrayOf(
            "FALTA", "MISSING", "FALTA", "未设置"
        ),
        "badge_active" to arrayOf(
            "ATIVO", "ON", "ACTIVO", "已开启"
        ),
        "step_word" to arrayOf(
            "passo {0}", "step {0}", "paso {0}", "第 {0} 步"
        ),
        "step1_title" to arrayOf(
            "Sobrepor a outros apps",
            "Display over other apps",
            "Mostrar sobre otras apps",
            "显示在其他应用上层"
        ),
        "step1_sub" to arrayOf(
            "Pra pílula desenhar ao redor da câmera",
            "So the pill can draw around the camera",
            "Para que la píldora se dibuje alrededor de la cámara",
            "让胶囊能绘制在摄像头周围"
        ),
        "step2_title" to arrayOf(
            "Notificações", "Notifications", "Notificaciones", "通知"
        ),
        "step2_sub" to arrayOf(
            "Serviço da ilha + cápsula nativa",
            "Island service + native capsule",
            "Servicio de la isla + cápsula nativa",
            "灵动岛服务 + 原生胶囊"
        ),
        "toast_notif_not_needed" to arrayOf(
            "Neste Android não precisa pedir",
            "Not needed on this Android version",
            "En este Android no hace falta pedirlo",
            "此 Android 版本无需申请"
        ),
        "step3_title" to arrayOf(
            "Ajustes do HyperOS", "HyperOS settings", "Ajustes de HyperOS", "HyperOS 设置"
        ),
        "step3_sub" to arrayOf(
            "Ilha nativa na tela de bloqueio",
            "Native island on the lock screen",
            "Isla nativa en la pantalla de bloqueo",
            "锁屏上的原生灵动岛"
        ),
        "step3_note" to arrayOf(
            "No passo 3, ativa TUDO que aparecer: Permitir notificações, " +
                "\"Focus notifications\" (HyperOS 3) ou \"HyperIsland\" " +
                "(HyperOS 4), \"Mostrar na tela de bloqueio\" e " +
                "\"Notificações flutuantes\". Sem isso o HyperOS ignora " +
                "a cápsula do bloqueio em silêncio.",
            "In step 3, turn ON everything you see: Allow notifications, " +
                "\"Focus notifications\" (HyperOS 3) or \"HyperIsland\" " +
                "(HyperOS 4), \"Show on lock screen\" and \"Floating " +
                "notifications\". Without that, HyperOS silently " +
                "ignores the lock screen capsule.",
            "En el paso 3, activa TODO lo que aparezca: Permitir " +
                "notificaciones, \"Focus notifications\" (HyperOS 3) o " +
                "\"HyperIsland\" (HyperOS 4), \"Mostrar en pantalla de " +
                "bloqueo\" y \"Notificaciones flotantes\". Sin eso, " +
                "HyperOS ignora la cápsula del bloqueo en silencio.",
            "在第 3 步中，把看到的选项全部打开：允许通知、" +
                "“Focus notifications”（HyperOS 3）或“HyperIsland”" +
                "（HyperOS 4）、“在锁屏上显示”和“悬浮通知”。" +
                "没有这些，HyperOS 会静默忽略锁屏胶囊。"
        ),
        "step5_title" to arrayOf(
            "Acesso às notificações",
            "Notification access",
            "Acceso a notificaciones",
            "通知使用权"
        ),
        "step5_sub" to arrayOf(
            "Yielding + download + gravador + código",
            "Yielding + download + recorder + code",
            "Yielding + descarga + grabadora + código",
            "让位 + 下载 + 录屏 + 验证码"
        ),
        "toast_step5_fallback" to arrayOf(
            "Abre Ajustes > Notificações > Acesso às notificações",
            "Open Settings > Notifications > Notification access",
            "Abre Ajustes > Notificaciones > Acceso a notificaciones",
            "打开设置 > 通知 > 通知使用权"
        ),
        "step5_note" to arrayOf(
            "No passo 5, ativa o \"Prism Island (yielding)\". Se aparecer " +
                "\"configuração restrita\", vai em Informações do app > " +
                "menu (⋮) > Permitir configurações restritas e tenta de novo. " +
                "Com o acesso ativado aqui, a música já é detectada pela " +
                "sessão de mídia mesmo se o status disser \"NÃO " +
                "conectado\" (acontece depois de atualizar o app): tocou " +
                "música, a HyperIsland do HyperOS manda e nossa pílula " +
                "some. O listener conectado é quem traz o progresso de " +
                "download e o gravador de tela pra ilha original " +
                "(sem ele conectado, gravando a tela a ilha do " +
                "gravador NÃO aparece — não há outro sinal); se ele " +
                "não conectar, desativa e ativa de novo o Prism Island " +
                "aqui no passo 5 — esse liga/desliga costuma reconectar " +
                "na hora.",
            "In step 5, enable \"Prism Island (yielding)\". If you see " +
                "\"restricted setting\", go to App info > menu (⋮) > " +
                "Allow restricted settings and try again. With access " +
                "enabled here, music is already detected through the " +
                "media session even if the status says \"NOT connected\" " +
                "(that happens after updating the app): music playing " +
                "means HyperOS's HyperIsland takes over and our pill " +
                "goes away. The connected listener is what brings " +
                "download progress and the screen recorder to the " +
                "original island (without it connected, the recorder " +
                "island does NOT show while recording — there is no " +
                "other signal); if it won't connect, toggle Prism " +
                "Island off and on here in step 5 — that usually " +
                "reconnects right away.",
            "En el paso 5, activa \"Prism Island (yielding)\". Si aparece " +
                "\"configuración restringida\", ve a Información de la " +
                "app > menú (⋮) > Permitir ajustes restringidos e " +
                "inténtalo de nuevo. Con el acceso activado aquí, la " +
                "música ya se detecta por la sesión multimedia aunque " +
                "el estado diga \"NO conectado\" (pasa después de " +
                "actualizar la app): suena música, la HyperIsland de " +
                "HyperOS manda y nuestra píldora desaparece. El " +
                "listener conectado es quien trae el progreso de " +
                "descarga y la grabadora de pantalla a la isla " +
                "original (sin él conectado, grabando la pantalla la " +
                "isla de la grabadora NO aparece — no hay otra señal); " +
                "si no conecta, desactiva y activa de nuevo Prism " +
                "Island aquí en el paso 5 — eso suele reconectar al " +
                "instante.",
            "在第 5 步中，开启“Prism Island (yielding)”。如果出现" +
                "“受限设置”，请到应用信息 > 菜单 (⋮) > 允许受限设置后重试。" +
                "只要这里开启了权限，即使状态显示“未连接”（更新应用后会这样），" +
                "音乐也能通过媒体会话被检测到：音乐一响，HyperOS 的 " +
                "HyperIsland 接管，我们的胶囊就会消失。已连接的监听器负责把" +
                "下载进度和录屏带到原生灵动岛（未连接时，录屏的灵动岛不会" +
                "出现——没有其他信号）；如果连不上，在第 5 步把 Prism " +
                "Island 关掉再打开，通常能立刻重连。"
        ),
        "step6_title" to arrayOf(
            "Acesso ao uso", "Usage access", "Acceso de uso", "使用情况访问权限"
        ),
        "step6_sub" to arrayOf(
            "NECESSÁRIO: timing da música",
            "REQUIRED: music timing",
            "NECESARIO: timing de la música",
            "必需：音乐时机"
        ),
        "toast_step6_fallback" to arrayOf(
            "Abre Ajustes > Acesso ao uso > Prism Island",
            "Open Settings > Usage access > Prism Island",
            "Abre Ajustes > Acceso de uso > Prism Island",
            "打开设置 > 使用情况访问权限 > Prism Island"
        ),
        "step6_note" to arrayOf(
            "⚠️ Passo 6 é NECESSÁRIO pra troca sincronizada: " +
                "ativa o \"Prism Island\" no acesso ao uso e a pílula " +
                "fica visível (preta) enquanto tu tá dentro do " +
                "Deezer, sumindo só quando tu sai dele e a ilha da " +
                "música aparece. SEM o passo 6, a música não " +
                "esconde a pílula de jeito nenhum — dentro do " +
                "Deezer ela fica (certo), mas fora dele pode " +
                "sobrepor a ilha da música. Só o nome do app em " +
                "primeiro plano é lido, nada sai do celular.",
            "⚠️ Step 6 is REQUIRED for the synced handoff: enable " +
                "\"Prism Island\" in usage access and the pill stays " +
                "visible (black) while you're inside Deezer, going " +
                "away only when you leave it and the music island " +
                "appears. WITHOUT step 6, music never hides the pill " +
                "— inside Deezer it stays (correct), but outside it " +
                "may overlap the music island. Only the foreground " +
                "app's name is read, nothing leaves the phone.",
            "⚠️ El paso 6 es NECESARIO para el cambio sincronizado: " +
                "activa \"Prism Island\" en el acceso de uso y la " +
                "píldora se queda visible (negra) mientras estás " +
                "dentro de Deezer, desapareciendo solo cuando sales " +
                "de él y aparece la isla de la música. SIN el paso " +
                "6, la música nunca oculta la píldora — dentro de " +
                "Deezer se queda (correcto), pero fuera puede " +
                "superponerse a la isla de la música. Solo se lee el " +
                "nombre de la app en primer plano, nada sale del " +
                "teléfono.",
            "⚠️ 第 6 步是同步切换所必需的：在使用情况访问权限中开启 " +
                "“Prism Island”，你在 Deezer 里时胶囊会保持可见（黑色），" +
                "只有离开 Deezer、音乐灵动岛出现时它才消失。没有第 6 步，" +
                "音乐永远不会隐藏胶囊——在 Deezer 里它会留下（正确），" +
                "但在外面可能会盖住音乐灵动岛。只读取前台应用名称，" +
                "任何数据都不会离开手机。"
        ),
        "btn_app_settings" to arrayOf(
            "Configurações do app (autostart/bateria)",
            "App settings (autostart/battery)",
            "Ajustes de la app (inicio automático/batería)",
            "应用设置（自启动/电池）"
        ),
        "overlay_warning_note" to arrayOf(
            "Apareceu na tela de bloqueio \"Prism Island exibido sobre " +
                "outros apps\"? Esse aviso é do sistema Android, não é " +
                "notificação nossa e o app não apaga sozinho. Pra " +
                "ocultar: segura o dedo nessa notificação > " +
                "Configurações e desliga aquele aviso. Desligar o " +
                "aviso NÃO desliga a ilha — ela continua normal.",
            "Seeing \"Prism Island is displaying over other apps\" on " +
                "the lock screen? That warning comes from Android " +
                "itself, it's not our notification and the app can't " +
                "remove it. To hide it: long-press that notification " +
                "> Settings and turn that warning off. Turning the " +
                "warning off does NOT turn the island off — it keeps " +
                "working as usual.",
            "¿Apareció en la pantalla de bloqueo \"Prism Island se " +
                "muestra sobre otras apps\"? Ese aviso es del sistema " +
                "Android, no es una notificación nuestra y la app no " +
                "puede borrarlo. Para ocultarlo: mantén presionada " +
                "esa notificación > Ajustes y apaga ese aviso. Apagar " +
                "el aviso NO apaga la isla — sigue normal.",
            "锁屏上出现了“Prism Island 正在其他应用上层显示”吗？" +
                "那是 Android 系统的提示，不是我们的通知，应用无法自行删除。" +
                "隐藏方法：长按该通知 > 设置，关闭该提示。关闭提示不会关闭" +
                "灵动岛——它会照常工作。"
        ),
        "btn_system_warnings" to arrayOf(
            "Abrir avisos do sistema Android",
            "Open Android system warnings",
            "Abrir avisos del sistema Android",
            "打开 Android 系统提示"
        ),
        "toast_overlay_warning_fallback" to arrayOf(
            "Segura a notificação \"exibido sobre outros apps\" > Configurações",
            "Long-press the \"displaying over other apps\" notification > Settings",
            "Mantén presionada la notificación \"se muestra sobre otras apps\" > Ajustes",
            "长按“正在其他应用上层显示”通知 > 设置"
        ),
        "service_notif_note" to arrayOf(
            "E a notificação \"Prism Island ativa\" na tela de " +
                "bloqueio? Ela já nasce secreta e mínima no código, " +
                "mas no HyperOS quem manda é a chave da categoria: " +
                "toca no botão abaixo, abre a categoria \"Serviço " +
                "da ilha (pode ocultar do bloqueio)\" e desliga " +
                "\"Mostrar na tela de bloqueio\" SÓ dela. Não " +
                "desliga as notificações do app inteiro — a " +
                "cápsula do cadeado e as ilhas de download/" +
                "gravador precisam delas.",
            "And the \"Prism Island active\" notification on the lock " +
                "screen? It's already secret and minimal in code, but " +
                "on HyperOS the category switch is in charge: tap the " +
                "button below, open the \"Island service (can hide " +
                "from lock screen)\" category and turn off \"Show on " +
                "lock screen\" for THAT category only. Don't turn off " +
                "the whole app's notifications — the lock capsule and " +
                "the download/recorder islands need them.",
            "¿Y la notificación \"Prism Island activa\" en la pantalla " +
                "de bloqueo? Ya nace secreta y mínima en el código, " +
                "pero en HyperOS manda la clave de la categoría: toca " +
                "el botón de abajo, abre la categoría \"Servicio de la " +
                "isla (puede ocultarse del bloqueo)\" y apaga \"Mostrar " +
                "en pantalla de bloqueo\" SOLO en ella. No apagues las " +
                "notificaciones de toda la app — la cápsula del " +
                "candado y las islas de descarga/grabadora las " +
                "necesitan.",
            "锁屏上的“Prism Island 已激活”通知呢？它在代码里已经是" +
                "保密且最低优先级，但在 HyperOS 上由类别开关决定：" +
                "点下面的按钮，打开“灵动岛服务（可从锁屏隐藏）”类别，" +
                "只关闭它的“在锁屏上显示”。不要关闭整个应用的通知——" +
                "锁屏胶囊和下载/录屏灵动岛都需要它们。"
        ),
        "btn_hide_service" to arrayOf(
            "Ocultar \"Prism Island ativa\" do bloqueio",
            "Hide \"Prism Island active\" from lock screen",
            "Ocultar \"Prism Island activa\" del bloqueo",
            "从锁屏隐藏“Prism Island 已激活”"
        ),
        "toast_hide_service_open" to arrayOf(
            "Abre \"Serviço da ilha\" e desliga Mostrar na tela de bloqueio",
            "Open \"Island service\" and turn off Show on lock screen",
            "Abre \"Servicio de la isla\" y apaga Mostrar en pantalla de bloqueo",
            "打开“灵动岛服务”，关闭“在锁屏上显示”"
        ),
        "toast_hide_service_fallback" to arrayOf(
            "Ajustes > Apps > Prism Island > Notificações",
            "Settings > Apps > Prism Island > Notifications",
            "Ajustes > Apps > Prism Island > Notificaciones",
            "设置 > 应用 > Prism Island > 通知"
        ),
        "autostart_note" to arrayOf(
            "Para a ilha ligar sozinha ao reiniciar o celular e não " +
                "morrer no HyperOS: nas configurações do app, ative " +
                "\"Início automático\" (autostart) — sem isso o HyperOS " +
                "não avisa o app que o celular ligou —, deixe a bateria " +
                "em \"Sem restrições\", trave o Prism Island nos " +
                "recentes (cadeado no cartão do app) pra ele não ser " +
                "limpo junto e, se aparecer a opção, permita " +
                "\"Mostrar na tela de bloqueio\" / pop-ups em segundo plano.",
            "So the island turns itself on when the phone restarts and " +
                "doesn't get killed on HyperOS: in the app settings, " +
                "enable \"Autostart\" — without it HyperOS never tells " +
                "the app the phone booted — set battery to \"No " +
                "restrictions\", lock Prism Island in Recents " +
                "(padlock on the app card) so it isn't cleared with " +
                "the rest and, if the option shows up, allow " +
                "\"Show on lock screen\" / background pop-ups.",
            "Para que la isla se active sola al reiniciar el teléfono " +
                "y no muera en HyperOS: en los ajustes de la app, activa " +
                "\"Inicio automático\" (autostart) — sin eso HyperOS no " +
                "avisa a la app de que el teléfono arrancó —, deja la " +
                "batería en \"Sin restricciones\", bloquea Prism " +
                "Island en Recientes (candado en la tarjeta de la app) " +
                "para que no se limpie con el resto y, si aparece la " +
                "opción, permite \"Mostrar en pantalla de bloqueo\" / " +
                "ventanas emergentes en segundo plano.",
            "为了让灵动岛在手机重启后自动开启、且不被 HyperOS 杀掉：" +
                "在应用设置中开启“自启动”——不开的话 HyperOS 不会通知应用" +
                "手机已开机——电池设为“无限制”，在最近任务中锁定 " +
                "Prism Island（应用卡片上的锁图标），避免被一键清理，" +
                "如果有该选项，还要允许“在锁屏上显示”/后台弹出界面。"
        ),

        // ---- testes ----
        "test_title" to arrayOf(
            "Testar na ilha", "Test on the island", "Probar en la isla", "在岛上测试"
        ),
        "btn_test_unlock" to arrayOf(
            "🔒  Animação de desbloqueio",
            "🔒  Unlock animation",
            "🔒  Animación de desbloqueo",
            "🔒  解锁动画"
        ),
        "btn_test_download" to arrayOf(
            "⬇️  Download na ilha (simulação 0→100%)",
            "⬇️  Download on the island (0→100% simulation)",
            "⬇️  Descarga en la isla (simulación 0→100%)",
            "⬇️  岛上下载（0→100% 模拟）"
        ),
        "toast_test_download" to arrayOf(
            "Olha o topo: ilha de download do HyperOS subindo",
            "Look at the top: HyperOS download island going up",
            "Mira arriba: la isla de descarga de HyperOS subiendo",
            "看顶部：HyperOS 下载灵动岛正在上升"
        ),
        "btn_test_system_update" to arrayOf(
            "🔄  Atualização do sistema (simulação 0→100%)",
            "🔄  System update (0→100% simulation)",
            "🔄  Actualización del sistema (simulación 0→100%)",
            "🔄  系统更新（0→100% 模拟）"
        ),
        "toast_test_system_update" to arrayOf(
            "Olha o topo: símbolo de atualização de um lado, anel do outro",
            "Look at the top: update symbol on one side, ring on the other",
            "Mira arriba: símbolo de actualización de un lado, anillo del otro",
            "看顶部：一边是更新符号，另一边是进度环"
        ),
        "btn_test_files" to arrayOf(
            "🗂️  Gerenciador de arquivos (apagar 0→100%)",
            "🗂️  File manager (delete 0→100%)",
            "🗂️  Gestor de archivos (borrar 0→100%)",
            "🗂️  文件管理（删除 0→100%）"
        ),
        "toast_test_files" to arrayOf(
            "Olha o topo: lixeira de um lado, anel do outro",
            "Look at the top: trash on one side, ring on the other",
            "Mira arriba: papelera de un lado, anillo del otro",
            "看顶部：一边是垃圾桶，另一边是进度环"
        ),
        "btn_test_record" to arrayOf(
            "🔴  Gravador na ilha (aperta de novo pra parar)",
            "🔴  Recorder on the island (tap again to stop)",
            "🔴  Grabadora en la isla (toca de nuevo para parar)",
            "🔴  岛上录屏（再点一次停止）"
        ),
        "toast_test_record" to arrayOf(
            "Olha o topo: ponto vermelho + tempo na ilha",
            "Look at the top: red dot + timer on the island",
            "Mira arriba: punto rojo + tiempo en la isla",
            "看顶部：岛上的红点 + 计时"
        ),
        "btn_test_privacy" to arrayOf(
            "🎙️  Pontinho mic/câmera (verde, laranja, os dois)",
            "🎙️  Mic/camera dot (green, orange, both)",
            "🎙️  Puntito mic/cámara (verde, naranja, ambos)",
            "🎙️  麦克风/相机小点（绿、橙、两个）"
        ),
        "btn_test_otp" to arrayOf(
            "🔑  Código na ilha (simulação 123456)",
            "🔑  Code on the island (123456 simulation)",
            "🔑  Código en la isla (simulación 123456)",
            "🔑  岛上验证码（123456 模拟）"
        ),
        "toast_test_otp" to arrayOf(
            "Olha o topo: código na ilha, expande e toca em Copiar",
            "Look at the top: code on the island, expand and tap Copy",
            "Mira arriba: código en la isla, expande y toca Copiar",
            "看顶部：岛上的验证码，展开后点复制"
        ),
        "btn_test_notif" to arrayOf(
            "🔔  Notificação na ilha (simulação de mensagem)",
            "🔔  Notification on the island (message simulation)",
            "🔔  Notificación en la isla (simulación de mensaje)",
            "🔔  岛上通知（消息模拟）"
        ),
        "toast_test_notif" to arrayOf(
            "Olha o topo: notificação saindo da ilha por 4s",
            "Look at the top: notification coming out of the island for 4s",
            "Mira arriba: notificación saliendo de la isla por 4s",
            "看顶部：通知从灵动岛展开 4 秒"
        ),
        "toast_test_privacy" to arrayOf(
            "Olha a pílula: verde, depois laranja, depois os dois",
            "Look at the pill: green, then orange, then both",
            "Mira la píldora: verde, luego naranja, luego ambos",
            "看胶囊：先绿色，再橙色，然后两个一起"
        ),

        // ---- apoiar / anúncios ----
        "support_title" to arrayOf(
            "Apoiar o Prism Island",
            "Support Prism Island",
            "Apoyar Prism Island",
            "支持 Prism Island"
        ),
        "support_text" to arrayOf(
            "O app é grátis. Se quiser apoiar, assiste um anúncio " +
                "curto (opcional, só quando tu tocar) e ganha o " +
                "destaque dourado no título e na pílula daqui por " +
                "7 dias. A ilha funciona igual com ou sem anúncio.",
            "The app is free. If you'd like to support it, watch a " +
                "short ad (optional, only when you tap) and get the " +
                "golden highlight on the title and pill here for 7 " +
                "days. The island works the same with or without ads.",
            "La app es gratis. Si quieres apoyar, mira un anuncio " +
                "corto (opcional, solo cuando toques) y gana el " +
                "destacado dorado en el título y la píldora de aquí " +
                "por 7 días. La isla funciona igual con o sin anuncio.",
            "应用是免费的。如果你想支持，可以看一个短广告（可选，只有你点击" +
                "时才播放），获得标题和此处胶囊 7 天的金色高亮。无论有没有" +
                "广告，灵动岛都一样工作。"
        ),
        "btn_reward" to arrayOf(
            "🎁  Assistir anúncio e apoiar",
            "🎁  Watch an ad and support",
            "🎁  Ver un anuncio y apoyar",
            "🎁  看广告支持一下"
        ),
        "toast_reward_loading" to arrayOf(
            "Anúncio ainda carregando, tenta de novo já já",
            "Ad still loading, try again in a moment",
            "El anuncio aún está cargando, inténtalo en un momento",
            "广告还在加载，稍后再试"
        ),
        "toast_reward_thanks" to arrayOf(
            "Valeu pelo apoio! Dourado ativado por 7 dias ✨",
            "Thanks for the support! Golden active for 7 days ✨",
            "¡Gracias por el apoyo! Dorado activado por 7 días ✨",
            "感谢支持！金色高亮已激活 7 天 ✨"
        ),
        "golden_active_one" to arrayOf(
            "✨ Dourado ativo — falta {0} dia",
            "✨ Golden active — {0} day left",
            "✨ Dorado activo — falta {0} día",
            "✨ 金色高亮已激活 — 还剩 {0} 天"
        ),
        "golden_active_many" to arrayOf(
            "✨ Dourado ativo — faltam {0} dias",
            "✨ Golden active — {0} days left",
            "✨ Dorado activo — faltan {0} días",
            "✨ 金色高亮已激活 — 还剩 {0} 天"
        ),
        "advertising_label" to arrayOf(
            "Publicidade", "Advertisement", "Publicidad", "广告"
        ),

        // ---- subtítulo dinâmico ----
        "subtitle_recording" to arrayOf(
            "Gravando · {0}", "Recording · {0}", "Grabando · {0}", "录制中 · {0}"
        ),
        "subtitle_rec_paused" to arrayOf(
            "Gravação pausada · {0}",
            "Recording paused · {0}",
            "Grabación pausada · {0}",
            "录制已暂停 · {0}"
        ),
        "subtitle_stopped" to arrayOf(
            "Ilha parada · liga no toggle abaixo",
            "Island stopped · turn it on below",
            "Isla detenida · actívala abajo",
            "灵动岛已停止 · 在下方开启"
        ),
        "subtitle_missing" to arrayOf(
            "Ilha ativa · falta {0}",
            "Island active · missing {0}",
            "Isla activa · falta {0}",
            "灵动岛已激活 · 缺少 {0}"
        ),
        "subtitle_listener" to arrayOf(
            "Ilha ativa · listener reconectando (ver Opções)",
            "Island active · listener reconnecting (see Options)",
            "Isla activa · listener reconectando (ver Opciones)",
            "灵动岛已激活 · 监听器重连中（见选项）"
        ),
        "subtitle_active_native" to arrayOf(
            "Ilha ativa · nativa (home + central + bloqueio)",
            "Island active · native (home + center + lock screen)",
            "Isla activa · nativa (inicio + centro + bloqueo)",
            "灵动岛已激活 · 原生（桌面 + 控制中心 + 锁屏）"
        ),
        "subtitle_active_overlay" to arrayOf(
            "Ilha ativa · modo overlay",
            "Island active · overlay mode",
            "Isla activa · modo overlay",
            "灵动岛已激活 · 悬浮模式"
        ),

        // ---- notificações / ilha ----
        "service_channel_name" to arrayOf(
            "Serviço da ilha (pode ocultar do bloqueio)",
            "Island service (can hide from lock screen)",
            "Servicio de la isla (puede ocultarse del bloqueo)",
            "灵动岛服务（可从锁屏隐藏）"
        ),
        "service_channel_desc" to arrayOf(
            "Mantém a ilha dinâmica ativa. Pode desligar " +
                "\"Mostrar na tela de bloqueio\" só desta categoria.",
            "Keeps the dynamic island active. You can turn off " +
                "\"Show on lock screen\" for this category only.",
            "Mantiene la isla dinámica activa. Puedes apagar " +
                "\"Mostrar en pantalla de bloqueo\" solo en esta categoría.",
            "保持灵动岛处于激活状态。可以只关闭此类别的“在锁屏上显示”。"
        ),
        "service_notif_title" to arrayOf(
            "Prism Island ativa",
            "Prism Island active",
            "Prism Island activa",
            "Prism Island 已激活"
        ),
        "service_notif_text" to arrayOf(
            "Ilha permanente + animação de desbloqueio",
            "Always-on island + unlock animation",
            "Isla permanente + animación de desbloqueo",
            "常驻灵动岛 + 解锁动画"
        ),
        "action_stop" to arrayOf(
            "Parar", "Stop", "Parar", "停止"
        ),
        // v1.1.1: fallback do boot — se o sistema/HyperOS barrar
        // a subida automática, notificação pra ativar com 1 toque.
        "boot_channel_name" to arrayOf(
            "Ativação ao ligar", "Start on boot",
            "Activación al encender", "开机启动"
        ),
        "boot_channel_desc" to arrayOf(
            "Avisa se a ilha não conseguir ligar sozinha ao reiniciar o celular.",
            "Warns if the island can't turn itself on when the phone restarts.",
            "Avisa si la isla no puede activarse sola al reiniciar el teléfono.",
            "如果灵动岛在手机重启后无法自动开启，会发出提醒。"
        ),
        "boot_notif_title" to arrayOf(
            "Toque para ativar a ilha", "Tap to turn on the island",
            "Toca para activar la isla", "点按开启灵动岛"
        ),
        "boot_notif_text" to arrayOf(
            "O celular reiniciou e o sistema não deixou a ilha ligar sozinha.",
            "The phone restarted and the system didn't let the island turn itself on.",
            "El teléfono se reinició y el sistema no dejó que la isla se activara sola.",
            "手机已重启，系统未允许灵动岛自动开启。"
        ),
        "action_pause" to arrayOf(
            "Pausar", "Pause", "Pausar", "暂停"
        ),
        "action_resume" to arrayOf(
            "Continuar", "Resume", "Continuar", "继续"
        ),
        "native_channel_name" to arrayOf(
            "Ilha dinâmica (nativa)",
            "Dynamic island (native)",
            "Isla dinámica (nativa)",
            "灵动岛（原生）"
        ),
        "native_channel_desc" to arrayOf(
            "Pílula permanente + cápsula do bloqueio, desenhadas pelo HyperOS",
            "Always-on pill + lock screen capsule, drawn by HyperOS",
            "Píldora permanente + cápsula del bloqueo, dibujadas por HyperOS",
            "常驻胶囊 + 锁屏胶囊，由 HyperOS 绘制"
        ),
        "native_idle_text" to arrayOf(
            "Ilha dinâmica permanente",
            "Always-on dynamic island",
            "Isla dinámica permanente",
            "常驻灵动岛"
        ),
        "native_lock_text" to arrayOf(
            "Ilha na tela de bloqueio",
            "Island on the lock screen",
            "Isla en la pantalla de bloqueo",
            "锁屏上的灵动岛"
        ),
        "download_channel_name" to arrayOf(
            "Download na ilha",
            "Download on the island",
            "Descarga en la isla",
            "岛上下载"
        ),
        "download_channel_desc" to arrayOf(
            "Progresso de download na HyperIsland do HyperOS",
            "Download progress on HyperOS's HyperIsland",
            "Progreso de descarga en la HyperIsland de HyperOS",
            "HyperOS HyperIsland 上的下载进度"
        ),
        "downloading" to arrayOf(
            "Baixando…", "Downloading…", "Descargando…", "下载中…"
        ),
        "installing" to arrayOf(
            "Instalando…", "Installing…", "Instalando…", "安装中…"
        ),
        "download_done" to arrayOf(
            "Concluído", "Done", "Completado", "已完成"
        ),
        "download_extra" to arrayOf(
            "{0}% • +{1} download(s)",
            "{0}% • +{1} download(s)",
            "{0}% • +{1} descarga(s)",
            "{0}% • 还有 {1} 个下载"
        ),
        "test_download_title" to arrayOf(
            "arquivo-teste.zip", "test-file.zip", "archivo-prueba.zip", "测试文件.zip"
        ),
        "system_update_title" to arrayOf(
            "Atualização do sistema", "System update",
            "Actualización del sistema", "系统更新"
        ),
        "system_update_downloading" to arrayOf(
            "Baixando atualização…", "Downloading update…",
            "Descargando actualización…", "正在下载更新…"
        ),
        "system_update_done" to arrayOf(
            "Atualização baixada", "Update downloaded",
            "Actualización descargada", "更新已下载"
        ),
        "file_delete_title" to arrayOf(
            "Apagando arquivos…", "Deleting files…",
            "Borrando archivos…", "正在删除文件…"
        ),
        "file_delete_done" to arrayOf(
            "Arquivos apagados", "Files deleted",
            "Archivos borrados", "文件已删除"
        ),
        "file_move_title" to arrayOf(
            "Movendo arquivos…", "Moving files…",
            "Moviendo archivos…", "正在移动文件…"
        ),
        "file_move_done" to arrayOf(
            "Arquivos movidos", "Files moved",
            "Archivos movidos", "文件已移动"
        ),
        "file_copy_title" to arrayOf(
            "Copiando arquivos…", "Copying files…",
            "Copiando archivos…", "正在复制文件…"
        ),
        "file_copy_done" to arrayOf(
            "Arquivos copiados", "Files copied",
            "Archivos copiados", "文件已复制"
        ),
        "file_zip_title" to arrayOf(
            "Compactando/extraindo…", "Compressing/extracting…",
            "Comprimiendo/extrayendo…", "正在压缩/解压…"
        ),
        "file_zip_done" to arrayOf(
            "Pronto", "Done", "Listo", "完成"
        ),
        "file_files_title" to arrayOf(
            "Arquivos…", "Files…", "Archivos…", "文件…"
        ),
        "file_files_done" to arrayOf(
            "Pronto", "Done", "Listo", "完成"
        ),
        "recorder_channel_name" to arrayOf(
            "Gravador na ilha",
            "Recorder on the island",
            "Grabadora en la isla",
            "岛上录屏"
        ),
        "recorder_channel_desc" to arrayOf(
            "Estado da gravação de tela na HyperIsland do HyperOS",
            "Screen recording state on HyperOS's HyperIsland",
            "Estado de la grabación de pantalla en la HyperIsland de HyperOS",
            "HyperOS HyperIsland 上的录屏状态"
        ),
        "recording" to arrayOf(
            "Gravando", "Recording", "Grabando", "录制中"
        ),
        "recording_paused_short" to arrayOf(
            "Pausado", "Paused", "Pausado", "已暂停"
        ),
        "recording_screen" to arrayOf(
            "Gravando a tela", "Recording screen", "Grabando la pantalla", "正在录制屏幕"
        ),
        "recording_paused" to arrayOf(
            "Gravação pausada", "Recording paused", "Grabación pausada", "录制已暂停"
        ),
        "test_record_title" to arrayOf(
            "Gravando a tela (teste)",
            "Recording screen (test)",
            "Grabando la pantalla (prueba)",
            "正在录制屏幕（测试）"
        ),
        "otp_channel_name" to arrayOf(
            "Código na ilha",
            "Code on the island",
            "Código en la isla",
            "岛上验证码"
        ),
        "otp_channel_desc" to arrayOf(
            "Código de verificação na HyperIsland do HyperOS",
            "Verification code on HyperOS's HyperIsland",
            "Código de verificación en la HyperIsland de HyperOS",
            "HyperOS HyperIsland 上的验证码"
        ),
        "notif_channel_name" to arrayOf(
            "Notificação na ilha",
            "Notification on the island",
            "Notificación en la isla",
            "岛上通知"
        ),
        "notif_channel_desc" to arrayOf(
            "Notificação nova expandindo a HyperIsland do HyperOS",
            "New notification expanding HyperOS's HyperIsland",
            "Notificación nueva expandiendo la HyperIsland de HyperOS",
            "新通知展开 HyperOS 的 HyperIsland"
        ),
        "otp_title" to arrayOf(
            "Código de verificação",
            "Verification code",
            "Código de verificación",
            "验证码"
        ),
        "action_copy" to arrayOf(
            "Copiar", "Copy", "Copiar", "复制"
        ),
        "action_dismiss" to arrayOf(
            "Dispensar", "Dismiss", "Descartar", "忽略"
        ),
        "toast_otp_copied" to arrayOf(
            "Código copiado",
            "Code copied",
            "Código copiado",
            "验证码已复制"
        ),
        // ---- v1.5.0 onboarding primeira abertura ----
        "onboarding_welcome" to arrayOf(
            "Bem-vindo", "Welcome", "Bienvenido", "欢迎"
        ),
        "onboarding_welcome_sub" to arrayOf(
            "Sua ilha dinâmica, permanente e do seu jeito.\nVamos ativar tudo em poucos passos.",
            "Your dynamic island, always on and your way.\nLet's activate everything in a few steps.",
            "Tu isla dinámica, permanente y a tu manera.\nActivemos todo en pocos pasos.",
            "你的灵动岛，常驻显示，随心而动。\n用几个步骤完成全部激活。"
        ),
        "onboarding_next" to arrayOf(
            "Próximo  ›", "Next  ›", "Siguiente  ›", "下一步  ›"
        ),
        "onboarding_ad_closed_early" to arrayOf(
            "O anúncio fechou antes do fim. Assiste até o final pra entrar 💛",
            "The ad closed before the end. Watch it to the end to enter 💛",
            "El anuncio se cerró antes del final. Míralo hasta el final para entrar 💛",
            "广告提前关闭了。看完广告才能进入 💛"
        ),
        "onboarding_step_of" to arrayOf(
            "Passo {0} de 4", "Step {0} of 4", "Paso {0} de 4", "第 {0} 步，共 4 步"
        ),
        "onboarding_adb_title" to arrayOf(
            "Ativação ADB", "ADB activation", "Activación ADB", "ADB 激活"
        ),
        "onboarding_adb_sub" to arrayOf(
            "É ela que libera a ilha de verdade. Ativa aí e o Próximo acende sozinho.",
            "This is what truly unlocks the island. Activate it and Next lights up by itself.",
            "Es lo que libera la isla de verdad. Actívalo y Siguiente se enciende solo.",
            "这一步真正解锁灵动岛。激活后“下一步”会自动亮起。"
        ),
        "onboarding_check_title" to arrayOf(
            "Falta ativar algo?", "Anything left to activate?",
            "¿Falta activar algo?", "还有什么需要激活吗？"
        ),
        "onboarding_check_sub" to arrayOf(
            "Confere a lista: toca no que estiver faltando pra abrir o ajuste certo.",
            "Check the list: tap anything missing to open the right setting.",
            "Revisa la lista: toca lo que falte para abrir el ajuste correcto.",
            "检查列表：点缺少的项目即可打开对应设置。"
        ),
        "onboarding_all_ok" to arrayOf(
            "✅ Tudo ativado! Bora pra tela inicial.",
            "✅ Everything is on! Let's go to the home screen.",
            "✅ ¡Todo activado! Vamos a la pantalla inicial.",
            "✅ 全部激活完成！进入主屏幕吧。"
        ),
        "onboarding_missing" to arrayOf(
            "⚠️ Ainda falta: {0}", "⚠️ Still missing: {0}",
            "⚠️ Aún falta: {0}", "⚠️ 还缺少：{0}"
        ),
        "onboarding_ad_title" to arrayOf(
            "Quase lá! 🏝️", "Almost there! 🏝️", "¡Ya casi! 🏝️", "快好了！🏝️"
        ),
        "onboarding_ad_sub" to arrayOf(
            "Pra entrar, assista a um anúncio rapidinho 💛 É isso que mantém o Prism Island grátis pra você.",
            "To enter, watch a quick ad 💛 That's what keeps Prism Island free for you.",
            "Para entrar, mira un anuncio rapidito 💛 Eso es lo que mantiene Prism Island gratis para ti.",
            "进入前请看一则短广告 💛 正是它让 Prism Island 对你免费。"
        ),
        "onboarding_watch_ad" to arrayOf(
            "Assistir anúncio e entrar  ›", "Watch ad and enter  ›",
            "Ver anuncio y entrar  ›", "观看广告并进入  ›"
        ),
        "onboarding_ad_ready" to arrayOf(
            "Anúncio pronto ✨", "Ad ready ✨", "Anuncio listo ✨", "广告已就绪 ✨"
        ),
        "onboarding_ad_loading" to arrayOf(
            "Carregando anúncio… confere a internet, tentando de novo sozinho.",
            "Loading ad… check your internet, retrying on its own.",
            "Cargando anuncio… revisa tu internet, reintentando solo.",
            "广告加载中…请检查网络，正在自动重试。"
        ),
        "onboarding_finish" to arrayOf(
            "Começar  ›", "Get started  ›", "Empezar  ›", "开始使用  ›"
        ),
        // ---- v1.2.0 ativação ADB obrigatória ----
        "adb_title" to arrayOf(
            "Ativação ADB (obrigatória)", "ADB activation (required)",
            "Activación ADB (obligatoria)", "ADB 激活（必需）"
        ),
        "adb_status_on" to arrayOf(
            "✅ ADB ativo — ilha liberada", "✅ ADB active — island unlocked",
            "✅ ADB activo — isla liberada", "✅ ADB 已激活 — 灵动岛已解锁"
        ),
        "adb_status_off" to arrayOf(
            "⚠️ ADB não ativado — a ilha não liga sem ele",
            "⚠️ ADB not activated — the island won't turn on without it",
            "⚠️ ADB no activado — la isla no se enciende sin él",
            "⚠️ ADB 未激活 — 没有它灵动岛无法开启"
        ),
        "adb_steps" to arrayOf(
            "Como ativar:\n1) Liga o Wi-Fi e conecta numa rede.\n2) Configurações > Configurações adicionais > Opções do desenvolvedor: liga \"Depuração sem fio\".\n3) Primeira vez: toca em \"Parear pela notificação\", abre \"Parear dispositivo com código de pareamento\" e responde os 6 dígitos na notificação, sem fechar a janela do código.\n4) Toca em Ativar ADB — IP e porta são automáticos.",
            "How to activate:\n1) Turn Wi-Fi on and connect to a network.\n2) Settings > Additional settings > Developer options: turn on \"Wireless debugging\".\n3) First time: tap \"Pair via notification\", open \"Pair device with pairing code\" and reply with the 6 digits in the notification, without closing the code window.\n4) Tap Activate ADB — IP and port are automatic.",
            "Cómo activar:\n1) Activa el Wi-Fi y conéctate a una red.\n2) Ajustes > Ajustes adicionales > Opciones de desarrollador: activa \"Depuración inalámbrica\".\n3) Primera vez: toca \"Emparejar por notificación\", abre \"Emparejar dispositivo con código\" y responde los 6 dígitos en la notificación, sin cerrar la ventana del código.\n4) Toca Activar ADB — IP y puerto son automáticos.",
            "如何激活：\n1）打开 Wi-Fi 并连接网络。\n2）设置 > 更多设置 > 开发者选项：打开“无线调试”。\n3）首次：点“通过通知配对”，打开“使用配对码配对设备”，在通知里回复 6 位数字，不要关闭配对码窗口。\n4）点激活 ADB——IP 和端口会自动填写。"
        ),
        "adb_code_hint" to arrayOf(
            "Código de pareamento (6 dígitos, só 1ª vez)",
            "Pairing code (6 digits, first time only)",
            "Código de emparejamiento (6 dígitos, solo 1ª vez)",
            "配对码（6 位，仅首次）"
        ),
        "adb_pair_port_hint" to arrayOf(
            "Porta de pareamento (opcional)", "Pairing port (optional)",
            "Puerto de emparejamiento (opcional)", "配对端口（可选）"
        ),
        "adb_connect_port_hint" to arrayOf(
            "Porta de conexão (opcional)", "Connect port (optional)",
            "Puerto de conexión (opcional)", "连接端口（可选）"
        ),
        "btn_adb_activate" to arrayOf(
            "Ativar ADB", "Activate ADB", "Activar ADB", "激活 ADB"
        ),
        "btn_adb_deactivate" to arrayOf(
            "Desativar ADB", "Deactivate ADB", "Desactivar ADB", "停用 ADB"
        ),
        "btn_adb_open_settings" to arrayOf(
            "Abrir opções do desenvolvedor", "Open developer options",
            "Abrir opciones de desarrollador", "打开开发者选项"
        ),
        "btn_adb_pair_notif" to arrayOf(
            "Parear pela notificação", "Pair via notification",
            "Emparejar por notificación", "通过通知配对"
        ),
        "adb_activating" to arrayOf(
            "Ativando…", "Activating…", "Activando…", "正在激活…"
        ),
        "toast_adb_ok" to arrayOf(
            "ADB ativado! Ilha liberada 🏝️", "ADB activated! Island unlocked 🏝️",
            "¡ADB activado! Isla liberada 🏝️", "ADB 已激活！灵动岛已解锁 🏝️"
        ),
        "toast_adb_fail" to arrayOf(
            "Não ativou. Confere depuração sem fio/código e tenta de novo.",
            "Activation failed. Check wireless debugging/code and try again.",
            "No se activó. Revisa depuración inalámbrica/código e inténtalo de nuevo.",
            "激活失败。检查无线调试/配对码后重试。"
        ),
        "toast_adb_required" to arrayOf(
            "Ativa o ADB primeiro — sem ele a ilha não liga.",
            "Activate ADB first — without it the island won't turn on.",
            "Activa ADB primero — sin él la isla no se enciende.",
            "请先激活 ADB——没有它灵动岛无法开启。"
        ),
        "adb_pair_notif_channel" to arrayOf(
            "Pareamento ADB", "ADB pairing", "Emparejamiento ADB", "ADB 配对"
        ),
        "adb_pair_notif_title" to arrayOf(
            "Prism Island — código de pareamento",
            "Prism Island — pairing code",
            "Prism Island — código de emparejamiento",
            "Prism Island — 配对码"
        ),
        "adb_pair_notif_text" to arrayOf(
            "Abre Depuração sem fio > Parear com código e responde aqui com os 6 dígitos, sem fechar a janela do código.",
            "Open Wireless debugging > Pair with code and reply here with the 6 digits, without closing the code window.",
            "Abre Depuración inalámbrica > Emparejar con código y responde aquí con los 6 dígitos, sin cerrar la ventana del código.",
            "打开无线调试 > 使用配对码配对，在这里回复 6 位数字，不用关掉配对码窗口。"
        ),
        "adb_pair_notif_label" to arrayOf(
            "Código de 6 dígitos", "6-digit code", "Código de 6 dígitos", "6 位配对码"
        ),
        "adb_pair_notif_action" to arrayOf(
            "Digitar código", "Enter code", "Escribir código", "输入配对码"
        ),
        // ---- v1.2.1: fases/erros visíveis da ativação ADB ----
        "adb_host_hint" to arrayOf(
            "IP (vazio = automático; ou o IP da tela de depuração)",
            "IP (empty = automatic; or the IP on the debugging screen)",
            "IP (vacío = automático; o el IP de la pantalla de depuración)",
            "IP（留空 = 自动；或填调试界面的 IP）"
        ),
        "btn_adb_pair" to arrayOf(
            "Parear (só 1ª vez)", "Pair (first time only)",
            "Emparejar (solo 1ª vez)", "配对（仅首次）"
        ),
        "btn_adb_advanced" to arrayOf(
            "Avançado (IP/porta manual)", "Advanced (manual IP/port)",
            "Avanzado (IP/puerto manual)", "高级（手动 IP/端口）"
        ),
        "toast_adb_paired" to arrayOf(
            "Pareado! Agora toca em Ativar ADB 🏝️",
            "Paired! Now tap Activate ADB 🏝️",
            "¡Emparejado! Ahora toca Activar ADB 🏝️",
            "配对成功！现在点激活 ADB 🏝️"
        ),
        "adb_phase_search_pair" to arrayOf(
            "🔎 Procurando a janela de pareamento aberta… (mantém o código visível nas Configurações)",
            "🔎 Looking for the open pairing window… (keep the code visible in Settings)",
            "🔎 Buscando la ventana de emparejamiento abierta… (mantén el código visible en Ajustes)",
            "🔎 正在查找打开的配对窗口…（保持配对码在设置中可见）"
        ),
        "adb_phase_search_connect" to arrayOf(
            "🔎 Procurando a depuração sem fio…",
            "🔎 Looking for wireless debugging…",
            "🔎 Buscando la depuración inalámbrica…",
            "🔎 正在查找无线调试…"
        ),
        "adb_phase_search_round" to arrayOf(
            "🔎 Procurando a depuração sem fio… (tentativa {0})",
            "🔎 Looking for wireless debugging… (try {0})",
            "🔎 Buscando la depuración inalámbrica… (intento {0})",
            "🔎 正在查找无线调试…（第 {0} 次）"
        ),
        "adb_err_wireless_off" to arrayOf(
            "❌ Não achei a depuração sem fio — ela costuma DESLIGAR ao reiniciar o celular. Toca em \"Abrir opções do desenvolvedor\" neste cartão, religa \"Depuração sem fio\" e volta pra tocar em Ativar ADB (sem digitar nada). ({0})",
            "❌ Wireless debugging not found — it usually turns OFF when the phone restarts. Tap \"Open developer options\" on this card, turn \"Wireless debugging\" back on, then tap Activate ADB (nothing to type). ({0})",
            "❌ No encontré la depuración inalámbrica: suele APAGARSE al reiniciar. Toca \"Abrir opciones de desarrollador\", vuelve a activar \"Depuración inalámbrica\" y toca Activar ADB (sin escribir nada). ({0})",
            "❌ 没找到无线调试——重启手机后它通常会关闭。点本卡片的\"打开开发者选项\"，重新打开\"无线调试\"，再点激活 ADB（不用输入任何内容）。（{0}）"
        ),
        "adb_phase_pairing" to arrayOf(
            "🔐 Pareando em {0}…", "🔐 Pairing at {0}…",
            "🔐 Emparejando en {0}…", "🔐 正在 {0} 配对…"
        ),
        "adb_phase_paired" to arrayOf(
            "✅ Pareado! Agora toca em Ativar ADB.",
            "✅ Paired! Now tap Activate ADB.",
            "✅ ¡Emparejado! Ahora toca Activar ADB.",
            "✅ 配对成功！现在点激活 ADB。"
        ),
        "adb_phase_scan_ports" to arrayOf(
            "🔎 Procurando a porta da depuração neste aparelho… ({0})",
            "🔎 Looking for the debugging port on this device… ({0})",
            "🔎 Buscando el puerto de depuración en este dispositivo… ({0})",
            "🔎 正在本机查找调试端口…（{0}）"
        ),
        "adb_phase_connecting" to arrayOf(
            "🔌 Conectando em {0}…", "🔌 Connecting to {0}…",
            "🔌 Conectando a {0}…", "🔌 正在连接 {0}…"
        ),
        "adb_phase_configuring" to arrayOf(
            "⚙️ Conectado! Configurando permissões, bateria e início automático…",
            "⚙️ Connected! Configuring permissions, battery and autostart…",
            "⚙️ ¡Conectado! Configurando permisos, batería e inicio automático…",
            "⚙️ 已连接！正在配置权限、电池和自启动…"
        ),
        "adb_phase_done" to arrayOf(
            "✅ ADB ativo — ilha liberada", "✅ ADB active — island unlocked",
            "✅ ADB activo — isla liberada", "✅ ADB 已激活 — 灵动岛已解锁"
        ),
        "adb_err_pair_not_found" to arrayOf(
            "❌ Não achei a janela de pareamento. Deixa o código de 6 dígitos ABERTO nas Configurações e responde pela notificação — ou preenche IP + porta de pareamento aqui (estão na tela do código) e toca Parear.",
            "❌ Pairing window not found. Keep the 6-digit code OPEN in Settings and reply via the notification — or fill IP + pairing port here (shown on the code screen) and tap Pair.",
            "❌ No encontré la ventana de emparejamiento. Deja el código de 6 dígitos ABIERTO en Ajustes y responde por la notificación, o completa IP + puerto de emparejamiento aquí y toca Emparejar.",
            "❌ 没找到配对窗口。让 6 位配对码在设置中保持打开并通过通知回复——或在这里填 IP + 配对端口（配对码界面有显示）后点配对。"
        ),
        "adb_err_connect_not_found" to arrayOf(
            "❌ Não achei a depuração sem fio. Confere se ela tá ligada (mesma rede Wi-Fi) — ou preenche IP + porta de conexão da tela de depuração e toca Ativar.",
            "❌ Wireless debugging not found. Check it's on (same Wi-Fi) — or fill IP + connect port from the debugging screen and tap Activate.",
            "❌ No encontré la depuración inalámbrica. Revisa que esté activada (misma Wi-Fi) o completa IP + puerto de conexión y toca Activar.",
            "❌ 没找到无线调试。确认已打开（同一 Wi-Fi）——或填调试界面的 IP + 连接端口后点激活。"
        ),
        "adb_err_pair_failed" to arrayOf(
            "❌ O aparelho recusou o pareamento. Confere Wi-Fi ligado, gera um código NOVO e responde rápido sem fechar a janela. ({0})",
            "❌ The phone refused pairing. Check Wi-Fi is on, generate a NEW code and reply quickly without closing the window. ({0})",
            "❌ El teléfono rechazó el emparejamiento. Revisa Wi-Fi activado, genera un código NUEVO y responde rápido sin cerrar la ventana. ({0})",
            "❌ 手机拒绝了配对。确认 Wi-Fi 已打开，生成新配对码并快速回复，不要关掉窗口。（{0}）"
        ),
        "adb_err_connect_failed" to arrayOf(
            "❌ Não conectou. Se nunca pareou, pareia primeiro; confere depuração sem fio ligada. ({0})",
            "❌ Couldn't connect. If never paired, pair first; check wireless debugging is on. ({0})",
            "❌ No conectó. Si nunca emparejaste, empareja primero; revisa la depuración inalámbrica. ({0})",
            "❌ 连接失败。如果从未配对，先配对；确认无线调试已打开。（{0}）"
        ),
        "adb_err_no_code" to arrayOf(
            "❌ Digita o código de pareamento de 6 dígitos primeiro.",
            "❌ Type the 6-digit pairing code first.",
            "❌ Escribe primero el código de 6 dígitos.",
            "❌ 先输入 6 位配对码。"
        ),
        "adb_err_bad_port" to arrayOf(
            "❌ Porta inválida (1 a 65535).",
            "❌ Invalid port (1 to 65535).",
            "❌ Puerto inválido (1 a 65535).",
            "❌ 端口无效（1 到 65535）。"
        ),
        "adb_err_busy" to arrayOf(
            "⏳ Já tem uma ativação andando — espera ela terminar.",
            "⏳ Activation already running — wait for it to finish.",
            "⏳ Ya hay una activación en curso, espera a que termine.",
            "⏳ 已有激活在进行中，请等它完成。"
        ),
        "adb_err_generic" to arrayOf(
            "❌ Não ativou: {0}",
            "❌ Activation failed: {0}",
            "❌ No se activó: {0}",
            "❌ 激活失败：{0}"
        ),
        "adb_step_listener" to arrayOf(
            "Acesso às notificações", "Notification access",
            "Acceso a notificaciones", "通知访问"
        ),
        "adb_step_overlay" to arrayOf(
            "Sobrepor a outros apps", "Display over other apps",
            "Mostrar sobre otras apps", "显示在其他应用上层"
        ),
        "adb_step_usage" to arrayOf(
            "Acesso ao uso", "Usage access", "Acceso al uso", "使用情况访问"
        ),
        "adb_step_notifications" to arrayOf(
            "Permissão de notificações", "Notification permission",
            "Permiso de notificaciones", "通知权限"
        ),
        "adb_step_battery" to arrayOf(
            "Bateria sem restrições (Doze)", "Battery unrestricted (Doze)",
            "Batería sin restricciones (Doze)", "电池无限制（Doze）"
        ),
        "adb_step_autostart" to arrayOf(
            "Início automático (HyperOS)", "Autostart (HyperOS)",
            "Inicio automático (HyperOS)", "自启动（HyperOS）"
        ),
        "adb_step_background" to arrayOf(
            "Rodar em segundo plano", "Run in background",
            "Ejecutar en segundo plano", "后台运行"
        ),
        "adb_step_privacy" to arrayOf(
            "Indicador mic/câmera do canto desligado",
            "Corner mic/camera indicator off",
            "Indicador de mic/cámara de la esquina apagado",
            "关闭角落麦克风/相机指示"
        ),
        "adb_step_heads_up" to arrayOf(
            "Banner duplicado escondido (heads-up)",
            "Duplicate banner hidden (heads-up)",
            "Banner duplicado oculto (heads-up)",
            "隐藏重复横幅（heads-up）"
        ),
        "btn_heads_up_hide" to arrayOf(
            "Banner duplicado: esconder via ADB",
            "Duplicate banner: hide via ADB",
            "Banner duplicado: ocultar vía ADB",
            "重复横幅：通过 ADB 隐藏"
        ),
        "btn_heads_up_show" to arrayOf(
            "Banner duplicado: escondido (tocar pra voltar)",
            "Duplicate banner: hidden (tap to restore)",
            "Banner duplicado: oculto (toca para restaurar)",
            "重复横幅：已隐藏（点击恢复）"
        ),
        "muse_working" to arrayOf(
            "Trabalhando", "Working", "Trabajando", "工作中"
        ),
        "muse_channel_name" to arrayOf(
            "Muse trabalhando", "Muse working",
            "Muse trabajando", "Muse 工作中"
        ),
        "muse_channel_desc" to arrayOf(
            "Cápsula do Muse trabalhando na ilha",
            "Muse working capsule on the island",
            "Cápsula de Muse trabajando en la isla",
            "灵动岛上的 Muse 工作胶囊"
        ),
        "btn_copy_diag" to arrayOf(
            "Copiar diagnóstico",
            "Copy diagnostics",
            "Copiar diagnóstico",
            "复制诊断信息"
        ),
        "toast_diag_copied" to arrayOf(
            "Diagnóstico copiado — cola na conversa",
            "Diagnostics copied — paste it in the chat",
            "Diagnóstico copiado — pégalo en el chat",
            "诊断信息已复制 — 粘贴到对话中"
        ),
        "btn_floating_per_app" to arrayOf(
            "Banner ainda duplica? Flutuantes por app (HyperOS)",
            "Banner still duplicating? Floating per app (HyperOS)",
            "¿El banner se duplica? Flotantes por app (HyperOS)",
            "横幅仍重复？按应用设置悬浮通知（HyperOS）"
        ),
        "toast_heads_up_on" to arrayOf(
            "Banner duplicado escondido — só a ilha avisa",
            "Duplicate banner hidden — island only",
            "Banner duplicado oculto — solo la isla avisa",
            "重复横幅已隐藏 — 只看灵动岛"
        ),
        "toast_heads_up_off" to arrayOf(
            "Banner normal de volta",
            "Normal banner restored",
            "Banner normal de vuelta",
            "普通横幅已恢复"
        ),
        "toast_heads_up_fail" to arrayOf(
            "Não deu pra mudar o banner — ativa o ADB e tenta de novo",
            "Couldn't change the banner — activate ADB and retry",
            "No se pudo cambiar el banner — activa ADB y reintenta",
            "无法更改横幅 — 请先激活 ADB 再试"
        ),
        "adb_step_focus_manual" to arrayOf(
            "Focus/HyperIsland (passo 3, manual)",
            "Focus/HyperIsland (step 3, manual)",
            "Focus/HyperIsland (paso 3, manual)",
            "Focus/HyperIsland（第 3 步，手动）"
        ),
        "test_notif_sender" to arrayOf(
            "Prism Island (teste)",
            "Prism Island (test)",
            "Prism Island (prueba)",
            "Prism Island（测试）"
        ),
        "test_notif_preview" to arrayOf(
            "Oi! A notificação saiu da ilha 😎",
            "Hi! The notification came out of the island 😎",
            "¡Hola! La notificación salió de la isla 😎",
            "你好！通知从灵动岛展开了 😎"
        ),
        "test_otp_sender" to arrayOf(
            "Prism Island (teste)",
            "Prism Island (test)",
            "Prism Island (prueba)",
            "Prism Island（测试）"
        ),
        "home_subtitle_ref" to arrayOf(
            "Aprimore a Ilha Dinâmica da HyperOS", "Enhance the HyperOS Dynamic Island", "Mejora la Isla Dinámica de HyperOS", "增强 HyperOS 灵动岛"
        ),
        "status_active" to arrayOf(
            "Ativa", "Active", "Activa", "已激活"
        ),
        "status_inactive" to arrayOf(
            "Inativa", "Inactive", "Inactiva", "未激活"
        ),
        "nav_resources" to arrayOf(
            "Recursos", "Features", "Recursos", "功能"
        ),
        "nav_personalize" to arrayOf(
            "Personalizar", "Personalize", "Personalizar", "个性化"
        ),
        "nav_config" to arrayOf(
            "Config.", "Settings", "Config.", "设置"
        ),
        "card_personalization" to arrayOf(
            "Personalização", "Personalization", "Personalización", "个性化"
        ),
        "card_personalization_sub" to arrayOf(
            "Ajuste o visual da Ilha", "Adjust the Island look", "Ajusta el visual de la Isla", "调整灵动岛外观"
        ),
        "card_resources_sub" to arrayOf(
            "Adicione funções extras", "Add extra features", "Añade funciones extra", "添加额外功能"
        ),
        "card_config" to arrayOf(
            "Configurações", "Settings", "Configuración", "设置"
        ),
        "card_config_sub" to arrayOf(
            "Permissões e inicialização", "Permissions and startup", "Permisos e inicio", "权限与启动"
        ),
        "tab_visual" to arrayOf(
            "Visual", "Visual", "Visual", "外观"
        ),
        "tab_colors" to arrayOf(
            "Cores", "Colors", "Colores", "颜色"
        ),
        "tab_animation" to arrayOf(
            "Animação", "Animation", "Animación", "动画"
        ),
        "glass_transparency" to arrayOf(
            "Transparência", "Transparency", "Transparencia", "透明度"
        ),
        "glass_blur" to arrayOf(
            "Desfoque (Blur)", "Blur", "Desenfoque (Blur)", "模糊"
        ),
        "island_size" to arrayOf(
            "Tamanho da ilha", "Island size", "Tamaño de la isla", "灵动岛大小"
        ),
        "size_small" to arrayOf(
            "Pequeno", "Small", "Pequeño", "小"
        ),
        "size_medium" to arrayOf(
            "Médio", "Medium", "Medio", "中"
        ),
        "size_large" to arrayOf(
            "Grande", "Large", "Grande", "大"
        ),
        "glass_corners" to arrayOf(
            "Cantos arredondados", "Rounded corners", "Esquinas redondeadas", "圆角"
        ),
        "liquid_glass_title" to arrayOf(
            "Efeito Liquid Glass", "Liquid Glass effect", "Efecto Liquid Glass", "液态玻璃效果"
        ),
        "liquid_glass_sub" to arrayOf(
            "Vidro de verdade da Miuix na interface", "Real Miuix glass in the interface", "Vidrio real de Miuix en la interfaz", "界面中的真 Miuix 玻璃"
        ),
        "always_active_title" to arrayOf(
            "Mostrar sempre ativa", "Always show active", "Mostrar siempre activa", "始终显示"
        ),
        "always_active_sub" to arrayOf(
            "Mantém a ilha visível o tempo todo", "Keeps the island visible at all times", "Mantiene la isla visible todo el tiempo", "始终保持灵动岛可见"
        ),
        "glass_note" to arrayOf(
            "Transparência, blur e cantos valem pra interface do app. A ilha nativa é desenhada pelo HyperOS e não aceita esse vidro.", "Transparency, blur and corners apply to the app interface. The native island is drawn by HyperOS and doesn't take this glass.", "Transparencia, desenfoque y esquinas valen para la interfaz. La isla nativa la dibuja HyperOS.", "透明度、模糊和圆角适用于应用界面。原生灵动岛由 HyperOS 绘制。"
        ),
        "accent_title" to arrayOf(
            "Cor de destaque", "Accent color", "Color de acento", "强调色"
        ),
        "accent_sub" to arrayOf(
            "Botões, sliders e brilhos da interface", "Buttons, sliders and interface glows", "Botones, sliders y brillos", "按钮、滑块与光晕"
        ),
        "anim_speed_title" to arrayOf(
            "Velocidade das animações", "Animation speed", "Velocidad de animaciones", "动画速度"
        ),
        "anim_speed_sub" to arrayOf(
            "Transições e prévias da interface", "Interface transitions and previews", "Transiciones y vistas previas", "界面过渡与预览"
        ),
        "music_title" to arrayOf(
            "Controle de música", "Music control", "Control de música", "音乐控制"
        ),
        "music_sub" to arrayOf(
            "Cede pra ilha da música do HyperOS", "Yields to the HyperOS music island", "Cede a la isla de música de HyperOS", "让位给 HyperOS 音乐灵动岛"
        ),
        "music_off_sub" to arrayOf(
            "Pílula fica mesmo com música tocando", "Pill stays even while music plays", "La píldora queda con música", "播放音乐时胶囊仍显示"
        ),
        "notif_card_sub" to arrayOf(
            "Exibe notificações na ilha", "Shows notifications on the island", "Muestra notificaciones en la isla", "在灵动岛显示通知"
        ),
        "otp_card_sub" to arrayOf(
            "Código de verificação com botão Copiar", "Verification code with Copy button", "Código de verificación con Copiar", "带复制按钮的验证码"
        ),
        "download_card" to arrayOf(
            "Download e arquivos", "Downloads and files", "Descargas y archivos", "下载与文件"
        ),
        "download_card_sub" to arrayOf(
            "Progresso na ilha, símbolo por operação", "Progress on the island, icon per operation", "Progreso en la isla, icono por operación", "灵动岛进度，按操作显示图标"
        ),
        "recorder_card" to arrayOf(
            "Gravador de tela", "Screen recorder", "Grabadora de pantalla", "屏幕录制"
        ),
        "recorder_card_sub" to arrayOf(
            "Ponto vermelho e tempo na ilha", "Red dot and timer on the island", "Punto rojo y tiempo en la isla", "灵动岛红点与计时"
        ),
        "privacy_card" to arrayOf(
            "Mic e câmera", "Mic and camera", "Micrófono y cámara", "麦克风与相机"
        ),
        "privacy_card_sub" to arrayOf(
            "Pontinho de privacidade na ilha", "Privacy dot on the island", "Punto de privacidad en la isla", "灵动岛隐私指示点"
        ),
        "always_on_label" to arrayOf(
            "Sempre ativo", "Always on", "Siempre activo", "始终开启"
        ),
        "hyperos_already" to arrayOf(
            "Bateria, carregamento, atalhos e conexão a HyperIsland já mostra — aqui só o que é nosso, sem duplicar.", "Battery, charging, shortcuts and connection are already shown by HyperIsland — here only what's ours.", "Batería, carga, atajos y conexión ya los muestra HyperIsland.", "电池、充电、快捷方式和连接 HyperIsland 已显示。"
        ),
        "preview_music" to arrayOf(
            "Música", "Music", "Música", "音乐"
        ),
        "preview_playing" to arrayOf(
            "Reproduzindo...", "Playing...", "Reproduciendo...", "播放中..."
        ),
        "version_label" to arrayOf(
            "Versão {0}", "Version {0}", "Versión {0}", "版本 {0}"
        )
    )
}
