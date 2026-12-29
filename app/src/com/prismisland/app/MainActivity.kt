package com.prismisland.app

import android.Manifest
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SliderDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.darkColorScheme

/**
 * v1.7.0 — interface da referência dele (2026-12-26) em Kotlin +
 * Jetpack Compose com Miuix Glass REAL (miuix-glass 0.9.5-rc06):
 * Início / Recursos / Personalizar / Config, azul-marinho com
 * gradientes azul/roxo e cartões de vidro fosco.
 *
 * Só a camada de UI mudou: Prefs, AdbActivation, AdsManager,
 * IslandService, listener, yielding e onboarding seguem os mesmos,
 * com as mesmas travas (ADB obrigatório, premiado pulável que
 * nunca prende, slider 110dp dele sem reset).
 *
 * Controles da referência sem função real nossa (bateria,
 * carregamento, atalhos, conexão) NÃO viraram toggle decorativo:
 * a HyperIsland já mostra isso ("Isso já tem", decisão dele).
 * No lugar entram os recursos reais: música (yielding), notifi-
 * cações, OTP, download/arquivos, gravador e mic/câmera.
 */
class MainActivity : ComponentActivity() {

    private lateinit var adsManager: AdsManager
    private val handler = Handler(Looper.getMainLooper())

    // Estado vivo (ticker 1s, igual à UI antiga)
    private var uiTick by mutableIntStateOf(0)
    private var currentTab by mutableIntStateOf(0)
    private var rewardedReady by mutableStateOf(false)
    private var bannerVisible by mutableStateOf(false)

    // Onboarding (mesmo fluxo aprovado na v1.5.2)
    private var onboardingActive by mutableStateOf(false)
    private var onboardingStep by mutableIntStateOf(0)
    private var onboardingAdPending by mutableStateOf(false)
    // v1.7.5: anuncio do onboarding obrigatorio, sem excecao (decisao
    // do dono, avisado do risco). So entra com recompensa ganha;
    // falha de carga tenta de novo, fechar antes volta pra tela.
    private var onboardingAdShowing = false
    private var onboardingRewardEarned = false
    private var onboardingAdClosedEarly by mutableStateOf(false)
    private var notifPermissionRequestedEarly = false
    private val onboardingAdRetry = Runnable {
        if (onboardingActive && onboardingStep == 3) {
            Diag.log(this, "onboarding: tentando carregar premiado de novo")
            adsManager.preloadRewarded()
        }
    }
    private fun scheduleOnboardingAdRetry(delayMs: Long = 15000) {
        handler.removeCallbacks(onboardingAdRetry)
        handler.postDelayed(onboardingAdRetry, delayMs)
    }
    private val ticker = object : Runnable {
        override fun run() {
            uiTick++
            handler.postDelayed(this, 1000)
        }
    }

    private fun s(key: String, vararg args: Any): String = L10n.t(this, key, *args)
    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun startIslandService(action: String?) {
        val intent = Intent(this, IslandService::class.java).apply {
            if (action != null) this.action = action
        }
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(intent)
        else startService(intent)
    }

    private fun refreshService() {
        if (IslandService.isRunning) startIslandService(IslandService.ACTION_REFRESH)
        uiTick++
    }

    /** Snapshot do estado real, recalculado a cada tick/toque. */
    private data class Snapshot(
        val running: Boolean,
        val subtitle: String,
        val adbOn: Boolean,
        val missing: List<String>,
        val badges: Map<Int, Pair<Boolean, String?>>,
        val recorderText: String?,
        val recorderPaused: Boolean,
        val cameraOn: Boolean,
        val micOn: Boolean,
        val listenerConnected: Boolean,
        val listenerAccess: Boolean,
        val golden: Boolean,
        val goldenDays: Int,
    )

    private fun snapshot(): Snapshot {
        val overlay = Settings.canDrawOverlays(this)
        val notif = if (Build.VERSION.SDK_INT >= 33)
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        else true
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifEnabled = nm.areNotificationsEnabled()
        val channel = nm.getNotificationChannel(NativeIsland.CHANNEL_ID)
        val listenerEnabled = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        )?.contains(packageName) == true
        NativeYield.setListenerAccessEnabled(listenerEnabled)
        val usageOk = ForegroundApp.hasAccess(this)
        val recorder = ScreenRecordHub.current
        val missing = mutableListOf<String>()
        if (!overlay) missing.add(s("step_word", 1))
        if (!(notif && notifEnabled)) missing.add(s("step_word", 2))
        if (!listenerEnabled) missing.add(s("step_word", 5))
        if (!usageOk) missing.add(s("step_word", 6))
        val subtitle = when {
            recorder != null && !recorder.paused -> s(
                "subtitle_recording", ScreenRecordIsland.formatElapsed(recorder.elapsedMs()))
            recorder != null -> s(
                "subtitle_rec_paused", ScreenRecordIsland.formatElapsed(recorder.elapsedMs()))
            !AdbActivation.gateOpen(this) -> s("adb_status_off")
            !IslandService.isRunning -> s("subtitle_stopped")
            missing.isNotEmpty() -> s("subtitle_missing", missing.joinToString(", "))
            listenerEnabled && !NativeYield.listenerConnected -> s("subtitle_listener")
            Prefs.nativeIslandEnabled(this) -> s("subtitle_active_native")
            else -> s("subtitle_active_overlay")
        }
        return Snapshot(
            running = IslandService.isRunning,
            subtitle = subtitle,
            adbOn = AdbActivation.isActivated(this),
            missing = missing,
            badges = mapOf(
                1 to (overlay to null),
                2 to ((notif && notifEnabled) to null),
                3 to ((channel != null &&
                    channel.importance != NotificationManager.IMPORTANCE_NONE) to
                    if (channel == null) "—" else null),
                5 to (listenerEnabled to when {
                    NativeYield.listenerConnected -> "OK"
                    listenerEnabled -> s("badge_active")
                    else -> s("badge_missing")
                }),
                6 to (usageOk to null),
            ),
            recorderText = recorder?.let {
                ScreenRecordIsland.formatElapsed(it.elapsedMs()) },
            recorderPaused = recorder?.paused == true,
            cameraOn = PrivacyIndicatorDetector.cameraInUse,
            micOn = PrivacyIndicatorDetector.micInUse,
            listenerConnected = NativeYield.listenerConnected,
            listenerAccess = listenerEnabled,
            golden = Prefs.goldenActive(this),
            goldenDays = Prefs.goldenDaysLeft(this),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(0x03, 0x0B, 0x1E)
        window.navigationBarColor = android.graphics.Color.rgb(0x03, 0x0B, 0x1E)
        // Aba antiga salva (0=Início, 1=Opções) -> nova ordem
        // 0 Início, 1 Recursos, 2 Personalizar, 3 Config.
        currentTab = when (savedInstanceState?.getInt("tab", 0) ?: 0) {
            1 -> 3
            in 0..3 -> savedInstanceState?.getInt("tab", 0) ?: 0
            else -> 0
        }
        adsManager = AdsManager(
            this,
            onReward = {
                Prefs.grantGolden(this)
                if (onboardingActive && onboardingAdShowing) {
                    onboardingRewardEarned = true
                    Diag.log(this, "onboarding: recompensa ganha, entrada liberada")
                }
                toast(s("toast_reward_thanks"))
                uiTick++
            },
            onRewardedReady = { ready ->
                rewardedReady = ready
                if (ready) handler.removeCallbacks(onboardingAdRetry)
                if (ready && onboardingAdPending) {
                    Diag.log(this, "onboarding: premiado carregou apos espera, abrindo")
                    onboardingAdPending = false
                    showOnboardingRewarded()
                }
                uiTick++
            },
            onBannerVisible = { visible -> bannerVisible = visible; uiTick++ },
            onRewardedFailed = { error ->
                // Obrigatorio sem excecao: falha nao libera entrada,
                // agenda nova tentativa e a tela avisa pra conferir
                // a internet.
                Diag.log(this, "onboarding: premiado falhou ($error), " +
                    "tentando de novo em 15s")
                if (onboardingActive && onboardingStep == 3) {
                    scheduleOnboardingAdRetry()
                }
                uiTick++
            },
        )
        adsManager.start()
        maybeShowOnboarding()
        // Já pareou e ainda não ativou neste boot: conecta sozinho.
        if (Prefs.adbPaired(this) && !AdbActivation.isActivated(this) &&
            !AdbActivation.busy
        ) {
            handler.postDelayed({
                if (!AdbActivation.isActivated(this) && !AdbActivation.busy) {
                    runAdb(pairOnly = false, host = "", code = null,
                        pairPort = null, connectPort = null)
                }
            }, 600)
        }
        setContent { PrismApp() }
        handler.postDelayed({ requestNotificationsEarly() }, 350)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", currentTab)
    }

    override fun onResume() {
        super.onResume()
        if (::adsManager.isInitialized) adsManager.onResume()
        IslandListenerService.requestRebindIfNeeded(this)
        uiTick++
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, 1000)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(ticker)
        if (::adsManager.isInitialized) adsManager.onPause()
    }

    override fun onDestroy() {
        if (::adsManager.isInitialized) adsManager.onDestroy()
        super.onDestroy()
    }

    private fun requestNotificationsEarly() {
        if (notifPermissionRequestedEarly) return
        notifPermissionRequestedEarly = true
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            Diag.log(this, "onboarding: pedindo POST_NOTIFICATIONS na entrada (antes do ADB)")
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
        }
    }

    // ---------- ações (mesma lógica da UI antiga) ----------

    private fun setIslandOn(checked: Boolean) {
        if (checked) {
            if (!AdbActivation.gateOpen(this)) {
                toast(s("toast_adb_required"))
                currentTab = 0
            } else if (!Settings.canDrawOverlays(this)) {
                toast(s("toast_need_overlay"))
            } else {
                Prefs.setIslandEnabled(this, true)
                startIslandService(null)
                toast(s("toast_island_started"))
            }
        } else {
            Prefs.setIslandEnabled(this, false)
            IslandWatchdog.cancel(this, "usuário desligou pelo toggle")
            stopService(Intent(this, IslandService::class.java))
            toast(s("toast_island_stopped"))
        }
        uiTick++
    }

    private fun runAdb(
        pairOnly: Boolean, host: String, code: String?,
        pairPort: Int?, connectPort: Int?,
    ) {
        AdbActivation.activateAsync(
            this, host, code, pairPort, connectPort, pairOnly
        ) { ok ->
            runOnUiThread {
                try {
                    if (ok && pairOnly) {
                        toast(s("toast_adb_paired"))
                    } else if (ok) {
                        toast(s("toast_adb_ok"))
                        if (Prefs.islandEnabled(this) &&
                            Settings.canDrawOverlays(this)
                        ) startIslandService(null)
                    } else {
                        toast(s(
                            AdbActivation.errorKey ?: "toast_adb_fail",
                            AdbActivation.errorDetail))
                    }
                } catch (e: Throwable) {
                    toast(s("adb_err_generic", e.javaClass.name))
                }
                uiTick++
            }
        }
        uiTick++
    }

    private fun maybeShowOnboarding() {
        if (Prefs.onboardingDone(this)) return
        if (Prefs.looksConfigured(this)) {
            Prefs.setOnboardingDone(this)
            Diag.log(this, "onboarding: usuario ja configurado, pulando")
            return
        }
        onboardingActive = true
        onboardingStep = 0
        Diag.log(this, "onboarding: primeira abertura, mostrando Bem-vindo (tab bar escondida)")
        adsManager.preloadRewarded()
    }

    private fun showOnboardingRewarded() {
        onboardingAdClosedEarly = false
        onboardingRewardEarned = false
        onboardingAdShowing = true
        val shown = adsManager.showRewarded {
            onboardingAdShowing = false
            if (onboardingRewardEarned) {
                Diag.log(this, "onboarding: premiado assistido ate o fim, entrando")
                finishOnboarding()
            } else {
                // Fechou antes da recompensa ou nao abriu: volta pra
                // tela do passo 4 pra tentar de novo, sem entrar.
                Diag.log(this, "onboarding: premiado fechou sem recompensa, " +
                    "voltando pra tela pra tentar de novo")
                onboardingAdClosedEarly = true
                adsManager.preloadRewarded()
                uiTick++
            }
        }
        if (!shown) {
            onboardingAdShowing = false
            Diag.log(this, "onboarding: premiado ainda nao carregou, " +
                "abre sozinho quando carregar")
            onboardingAdPending = true
            scheduleOnboardingAdRetry()
            uiTick++
        }
    }

    private fun finishOnboarding() {
        if (!onboardingActive) return
        onboardingActive = false
        onboardingAdPending = false
        onboardingAdShowing = false
        handler.removeCallbacks(onboardingAdRetry)
        Prefs.setOnboardingDone(this)
        currentTab = 0
        uiTick++
    }

    // ---------- Compose: casca ----------

    @Composable
    private fun PrismApp() {
        val tick = uiTick
        val glass = GlassPrefs(
            transparency = Prefs.glassTransparency(this),
            blur = Prefs.glassBlur(this),
            corners = Prefs.glassCorners(this),
            liquidGlass = Prefs.liquidGlassEnabled(this),
            accent = Prefs.accentColor(this),
            animSpeed = Prefs.animSpeed(this),
        )
        val snap = remember(tick) { snapshot() }
        MiuixTheme(colors = darkColorScheme(primary = glass.accentColor)) {
            val backdrop = rememberLayerBackdrop()
            CompositionLocalProvider(
                LocalGlassPrefs provides glass,
                LocalBackdrop provides backdrop,
            ) {
                Box(Modifier.fillMaxSize()) {
                    // Fundo gravado pro backdrop do vidro amostrar.
                    Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
                        PrismBackground(glass.accentColor)
                    }
                    if (onboardingActive) {
                        OnboardingScreen(snap)
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(1f)) {
                                val dur = (420 * 100 / glass.animSpeed)
                                    .coerceIn(120, 900)
                                AnimatedContent(
                                    targetState = currentTab,
                                    transitionSpec = {
                                        (fadeIn(tween(dur)) +
                                            slideInVertically(tween(dur)) { it / 24 })
                                            .togetherWith(fadeOut(tween(dur / 2)))
                                    },
                                    label = "tab"
                                ) { tab ->
                                    when (tab) {
                                        0 -> HomeScreen(snap)
                                        1 -> ResourcesScreen(snap)
                                        2 -> PersonalizeScreen(snap)
                                        else -> ConfigScreen(snap)
                                    }
                                }
                            }
                            if (currentTab == 0) BannerCard()
                            BottomBar(glass)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BottomBar(glass: GlassPrefs) {
        val items = listOf(
            "home" to s("tab_home"),
            "grid" to s("nav_resources"),
            "pencil" to s("nav_personalize"),
            "gear" to s("nav_config"),
        )
        Box(
            Modifier.fillMaxWidth().navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            GlassCard(cornerBase = 34f) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    items.forEachIndexed { i, (icon, label) ->
                        val selected = currentTab == i
                        val scale by animateFloatAsState(
                            if (selected) 1.08f else 1f,
                            tween((300 * 100 / glass.animSpeed).coerceIn(100, 700)),
                            label = "nav"
                        )
                        Column(
                            Modifier.clip(RoundedCornerShape(24.dp))
                                .background(
                                    if (selected) glass.accentColor.copy(alpha = 0.28f)
                                    else Color.Transparent
                                )
                                .clickable { currentTab = i }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(Modifier.size((24 * scale).dp),
                                contentAlignment = Alignment.Center) {
                                LineIcon(icon,
                                    if (selected) PrismColors.cyan
                                    else PrismColors.whiteSoft, 23.dp)
                            }
                            Text(label,
                                color = if (selected) PrismColors.white
                                else PrismColors.whiteSoft,
                                fontSize = 11.sp,
                                fontWeight = if (selected) FontWeight.Bold
                                else FontWeight.Normal)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ScreenColumn(content: @Composable () -> Unit) {
        Column(
            Modifier.fillMaxSize().statusBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) { content(); Spacer(Modifier.height(6.dp)) }
    }

    @Composable
    private fun ScreenTitle(title: String) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(Color(0x332B8CFF))
                    .clickable { currentTab = 0 },
                contentAlignment = Alignment.Center
            ) { LineIcon("back", PrismColors.white, 20.dp) }
            Spacer(Modifier.width(12.dp))
            Text(title, color = PrismColors.white, fontSize = 24.sp,
                fontWeight = FontWeight.Bold)
        }
    }

    /** Prévia da ilha igual à referência: moldura + pílula preta. */
    @Composable
    private fun IslandPreview(snap: Snapshot, big: Boolean = true) {
        val glass = LocalGlassPrefs.current
        val widthDp = Prefs.widthDp(this)
        val pillW = (110 + (widthDp - 110) * 0.9f).coerceIn(96f, 210f)
        Box(
            Modifier.fillMaxWidth()
                .height(if (big) 168.dp else 128.dp)
                .clip(RoundedCornerShape(glass.cornerDp(34f)))
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF0A2A66), Color(0xFF123B8F),
                            Color(0xFF5B2BD9), Color(0xFF0A1E4D))
                    )
                )
                .border(1.dp, Color(0x66BFE0FF),
                    RoundedCornerShape(glass.cornerDp(34f))),
            contentAlignment = Alignment.TopCenter
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    Brush.radialGradient(
                        listOf(PrismColors.cyan.copy(alpha = .5f), Color.Transparent)),
                    radius = size.width * .55f,
                    center = Offset(size.width * .25f, size.height * .95f))
                drawCircle(
                    Brush.radialGradient(
                        listOf(PrismColors.violet.copy(alpha = .55f), Color.Transparent)),
                    radius = size.width * .5f,
                    center = Offset(size.width * .85f, size.height * .1f))
            }
            // pílula da ilha
            Row(
                Modifier.padding(top = 14.dp)
                    .width(pillW.dp).height(34.dp)
                    .clip(CircleShape).background(Color.Black)
                    .border(1.dp, Color(0x33FFFFFF), CircleShape)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                if (snap.recorderText != null) {
                    Box(Modifier.size(9.dp).clip(CircleShape)
                        .background(Color(0xFFFF3B30)))
                    Text(snap.recorderText, color = PrismColors.white,
                        fontSize = 12.sp, fontWeight = FontWeight.Bold)
                } else {
                    WaveBars(PrismColors.white)
                    WaveBars(PrismColors.violet)
                }
            }
            if (snap.cameraOn || snap.micOn) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(16.dp)
                        .size(9.dp).clip(CircleShape)
                        .background(if (snap.cameraOn) PrismColors.green
                        else Color(0xFFFF9F0A))
                )
            }
        }
    }

    @Composable
    private fun WaveBars(color: Color) {
        Canvas(Modifier.size(width = 26.dp, height = 16.dp)) {
            val heights = listOf(.35f, .7f, 1f, .55f, .8f)
            heights.forEachIndexed { i, hf ->
                val x = size.width * (0.08f + i * 0.21f)
                drawLine(color, Offset(x, size.height * (0.5f - hf / 2)),
                    Offset(x, size.height * (0.5f + hf / 2)),
                    strokeWidth = size.width * 0.09f, cap = StrokeCap.Round)
            }
        }
    }

    // ---------- Tela 1: Início ----------

    @Composable
    private fun HomeScreen(snap: Snapshot) {
        ScreenColumn {
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                PrismLogo(76.dp)
                Spacer(Modifier.height(6.dp))
                Text("Prism Island", color = PrismColors.white, fontSize = 34.sp,
                    fontWeight = FontWeight.Bold)
                Text(s("home_subtitle_ref"), color = PrismColors.whiteSoft,
                    fontSize = 14.sp, textAlign = TextAlign.Center)
            }
            IslandPreview(snap)
            GlassCard {
                ToggleRow(
                    title = "Prism Island",
                    subtitle = s("toggle_sub"),
                    checked = snap.running,
                ) { setIslandOn(it) }
            }
            GlassCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(14.dp).clip(CircleShape).background(
                            if (snap.running) PrismColors.green
                            else PrismColors.red)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            s(if (snap.running) "status_active"
                            else "status_inactive"),
                            color = PrismColors.white, fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold)
                        Text(snap.subtitle, color = PrismColors.whiteSoft,
                            fontSize = 13.sp)
                    }
                }
            }
            // Ativação em destaque só enquanto faltar (comportamento aprovado)
            if (!snap.adbOn) AdbCard(snap)
            if (snap.missing.isNotEmpty()) StepsCard(snap)
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    NavRow("pencil", s("card_personalization"),
                        s("card_personalization_sub")) { currentTab = 2 }
                    NavRow("grid", s("nav_resources"),
                        s("card_resources_sub")) { currentTab = 1 }
                    NavRow("gear", s("card_config"),
                        s("card_config_sub")) { currentTab = 3 }
                }
            }
            SupportCard(snap)
        }
    }

    @Composable
    private fun NavRow(icon: String, title: String, sub: String,
                       onClick: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .clickable { onClick() }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(46.dp).clip(CircleShape)
                    .background(Color(0x332B8CFF))
                    .border(1.dp, Color(0x44BFE0FF), CircleShape),
                contentAlignment = Alignment.Center
            ) { LineIcon(icon, PrismColors.white, 22.dp) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = PrismColors.white, fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(sub, color = PrismColors.whiteSoft, fontSize = 13.sp)
            }
            LineIcon("chevron", PrismColors.whiteSoft, 20.dp)
        }
    }

    @Composable
    private fun SupportCard(snap: Snapshot) {
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s("support_title"), color = PrismColors.white,
                    fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(s("support_text"), color = PrismColors.whiteSoft,
                    fontSize = 13.sp)
                GlassButton(s("btn_reward"), enabled = rewardedReady) {
                    if (!adsManager.showRewarded()) toast(s("toast_reward_loading"))
                }
                if (snap.golden) {
                    Text(
                        s(if (snap.goldenDays == 1) "golden_active_one"
                        else "golden_active_many", snap.goldenDays),
                        color = PrismColors.green, fontSize = 13.sp)
                }
            }
        }
    }

    // v1.7.2: banner FIXO embaixo, acima da barra de navegacao, so
    // no Inicio. Sem anuncio (No fill) colapsa: nenhum buraco.
    @Composable
    private fun BannerCard() {
        if (!bannerVisible) return
        Column(
            Modifier.fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 4.dp)
        ) {
            Text(s("advertising_label"), color = PrismColors.whiteFaint,
                fontSize = 10.sp)
            AndroidView(
                factory = {
                    // Mesmo AdView reaproveitado: solta do pai antigo
                    // antes de entrar, senao o Compose recusa.
                    (adsManager.bannerView.parent as? android.view.ViewGroup)
                        ?.removeView(adsManager.bannerView)
                    adsManager.bannerView
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    // ---------- Tela 3: Recursos ----------

    @Composable
    private fun ResourcesScreen(snap: Snapshot) {
        ScreenColumn {
            ScreenTitle(s("nav_resources"))
            GlassCard {
                ToggleRow(s("music_title"),
                    s(if (Prefs.musicYieldEnabled(this@MainActivity))
                        "music_sub" else "music_off_sub"),
                    Prefs.musicYieldEnabled(this@MainActivity),
                    icon = { LineIcon("music") }) { checked ->
                    Prefs.setMusicYieldEnabled(this@MainActivity, checked)
                    refreshService()
                }
            }
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow(s("notif_toggle_title"), s("notif_card_sub"),
                        Prefs.notifEnabled(this@MainActivity),
                        icon = { LineIcon("bell") }) { checked ->
                        Prefs.setNotifEnabled(this@MainActivity, checked)
                        AdbActivation.setHeadsUpHidden(
                            this@MainActivity,
                            checked && Prefs.hideHeadsUp(this@MainActivity)) { }
                        toast(s(if (checked) "toast_notif_on"
                        else "toast_notif_off"))
                        refreshService()
                    }
                    GlassButton(s(
                        if (Prefs.notifMode(this@MainActivity) == "messages")
                            "notif_mode_messages" else "notif_mode_all")) {
                        Prefs.setNotifMode(this@MainActivity,
                            if (Prefs.notifMode(this@MainActivity) == "messages")
                                "all" else "messages")
                        uiTick++
                    }
                    GlassButton(s(
                        if (Prefs.hideHeadsUp(this@MainActivity))
                            "btn_heads_up_show" else "btn_heads_up_hide")) {
                        val hide = !Prefs.hideHeadsUp(this@MainActivity)
                        Prefs.setHideHeadsUp(this@MainActivity, hide)
                        AdbActivation.setHeadsUpHidden(
                            this@MainActivity, hide) { ok ->
                            runOnUiThread {
                                toast(s(when {
                                    !ok -> "toast_heads_up_fail"
                                    hide -> "toast_heads_up_on"
                                    else -> "toast_heads_up_off"
                                }))
                                uiTick++
                            }
                        }
                        uiTick++
                    }
                    GlassButton(s("btn_floating_per_app")) {
                        val intents = listOf(
                            Intent("android.settings.NOTIFICATION_SETTINGS"),
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName),
                            Intent(Settings.ACTION_SETTINGS)
                        )
                        var opened = false
                        for (intent in intents) {
                            try { startActivity(intent); opened = true; break }
                            catch (_: Exception) { }
                        }
                        if (!opened) toast(s("toast_heads_up_fail"))
                    }
                    Text(
                        s("notif_last_label",
                            NotifDecision.lastPersisted(this@MainActivity)
                                ?: s("notif_last_none")),
                        color = PrismColors.whiteSoft, fontSize = 13.sp)
                    Text(
                        s(when {
                            snap.listenerConnected -> "listener_status_connected"
                            snap.listenerAccess -> "listener_status_disconnected"
                            else -> "listener_status_no_access"
                        }),
                        color = if (snap.listenerConnected) PrismColors.green
                        else PrismColors.red, fontSize = 13.sp)
                    if (!snap.listenerConnected) {
                        GlassButton(s("btn_listener_reconnect")) {
                            toast(s("toast_listener_reconnecting"))
                            if (AdbActivation.adbWifiEnabled(
                                    this@MainActivity) == 0) {
                                toast(s("adb_err_wireless_off",
                                    "adb_wifi_enabled=0"))
                            }
                            IslandListenerService.reconnectNow(this@MainActivity, "botao reconectar")
                            uiTick++
                        }
                    }
                }
            }
            GlassCard {
                ToggleRow(s("otp_toggle_title"), s("otp_card_sub"),
                    Prefs.otpEnabled(this@MainActivity),
                    icon = { LineIcon("key") }) { checked ->
                    Prefs.setOtpEnabled(this@MainActivity, checked)
                    toast(s(if (checked) "toast_otp_on" else "toast_otp_off"))
                    refreshService()
                }
            }
            // Sem toggle: sempre ativos (não inventar chave falsa)
            AlwaysOnCard("download", s("download_card"), s("download_card_sub"))
            AlwaysOnCard("record", s("recorder_card"), s("recorder_card_sub"))
            AlwaysOnCard("mic", s("privacy_card"), s("privacy_card_sub"))
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    ToggleRow(s("native_title"),
                        s(if (Prefs.nativeIslandEnabled(this@MainActivity))
                            "native_on_label" else "native_off_label"),
                        Prefs.nativeIslandEnabled(this@MainActivity),
                        icon = { LineIcon("grid") }) { checked ->
                        Prefs.setNativeIslandEnabled(this@MainActivity, checked)
                        toast(s(if (checked) "toast_native_on"
                        else "toast_overlay_mode"))
                        refreshService()
                    }
                    ToggleRow(s("native_unlock_title"),
                        s(if (Prefs.nativeUnlockEnabled(this@MainActivity))
                            "native_unlock_on_label"
                        else "native_unlock_off_label"),
                        Prefs.nativeUnlockEnabled(this@MainActivity),
                        icon = { LineIcon("lock") }) { checked ->
                        Prefs.setNativeUnlockEnabled(this@MainActivity, checked)
                        toast(s(if (checked) "toast_native_unlock_on"
                        else "toast_native_unlock_off"))
                        uiTick++
                    }
                    ToggleRow(s("instant_lock_title"),
                        s(if (Prefs.instantLockEnabled(this@MainActivity))
                            "instant_lock_on_label"
                        else "instant_lock_off_label"),
                        Prefs.instantLockEnabled(this@MainActivity),
                        icon = { LineIcon("bolt") }) { checked ->
                        Prefs.setInstantLockEnabled(this@MainActivity, checked)
                        toast(s(if (checked) "toast_instant_lock_on"
                        else "toast_instant_lock_off"))
                        uiTick++
                    }
                    ToggleRow(s("boot_toggle_title"),
                        s(if (Prefs.autoStartEnabled(this@MainActivity))
                            "boot_on_label" else "boot_off_label"),
                        Prefs.autoStartEnabled(this@MainActivity),
                        icon = { LineIcon("check") }) { checked ->
                        Prefs.setAutoStartEnabled(this@MainActivity, checked)
                        toast(s(if (checked) "toast_boot_on"
                        else "toast_boot_off"))
                        uiTick++
                    }
                }
            }
            Text(s("hyperos_already"), color = PrismColors.whiteFaint,
                fontSize = 12.sp)
        }
    }

    @Composable
    private fun AlwaysOnCard(icon: String, title: String, sub: String) {
        GlassCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(46.dp).clip(CircleShape)
                        .background(Color(0x332B8CFF))
                        .border(1.dp, Color(0x44BFE0FF), CircleShape),
                    contentAlignment = Alignment.Center
                ) { LineIcon(icon) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, color = PrismColors.white, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text(sub, color = PrismColors.whiteSoft, fontSize = 13.sp)
                }
                Text(s("always_on_label"), color = PrismColors.green,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }

    // ---------- Tela 2: Personalização ----------

    @Composable
    private fun PersonalizeScreen(snap: Snapshot) {
        var tab by remember { mutableIntStateOf(0) }
        val glass = LocalGlassPrefs.current
        ScreenColumn {
            ScreenTitle(s("card_personalization"))
            IslandPreview(snap)
            // Abas Visual / Cores / Animação
            GlassCard(cornerBase = 999f) {
                Row(Modifier.fillMaxWidth()) {
                    listOf(s("tab_visual"), s("tab_colors"),
                        s("tab_animation")).forEachIndexed { i, label ->
                        Box(
                            Modifier.weight(1f).clip(CircleShape)
                                .background(
                                    if (tab == i) Brush.horizontalGradient(
                                        listOf(glass.accentColor,
                                            PrismColors.purple))
                                    else Brush.horizontalGradient(
                                        listOf(Color.Transparent,
                                            Color.Transparent)))
                                .clickable { tab = i }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(label, color = PrismColors.white,
                                fontSize = 14.sp,
                                fontWeight = if (tab == i) FontWeight.Bold
                                else FontWeight.Normal)
                        }
                    }
                }
            }
            when (tab) {
                0 -> {
                    PercentSlider(s("glass_transparency"),
                        Prefs.glassTransparency(this@MainActivity)) {
                        Prefs.setGlassTransparency(this@MainActivity, it)
                        uiTick++
                    }
                    PercentSlider(s("glass_blur"),
                        Prefs.glassBlur(this@MainActivity)) {
                        Prefs.setGlassBlur(this@MainActivity, it)
                        uiTick++
                    }
                    IslandSizeCard()
                    PercentSlider(s("glass_corners"),
                        Prefs.glassCorners(this@MainActivity)) {
                        Prefs.setGlassCorners(this@MainActivity, it)
                        uiTick++
                    }
                    GlassCard {
                        ToggleRow(s("liquid_glass_title"),
                            s("liquid_glass_sub"),
                            Prefs.liquidGlassEnabled(this@MainActivity)) {
                            Prefs.setLiquidGlassEnabled(this@MainActivity, it)
                            uiTick++
                        }
                    }
                    GlassCard {
                        ToggleRow(s("always_active_title"),
                            s("always_active_sub"), snap.running) {
                            setIslandOn(it)
                        }
                    }
                    Text(s("glass_note"), color = PrismColors.whiteFaint,
                        fontSize = 12.sp)
                }
                1 -> {
                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(s("accent_title"), color = PrismColors.white,
                                fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Text(s("accent_sub"), color = PrismColors.whiteSoft,
                                fontSize = 13.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                for (i in 0..3) {
                                    val c = PrismColors.accent(i)
                                    Box(
                                        Modifier.size(52.dp).clip(CircleShape)
                                            .background(
                                                Brush.linearGradient(
                                                    listOf(c, PrismColors.violet)))
                                            .border(
                                                if (glass.accent == i) 3.dp else 1.dp,
                                                if (glass.accent == i)
                                                    PrismColors.white
                                                else Color(0x44FFFFFF),
                                                CircleShape)
                                            .clickable {
                                                Prefs.setAccentColor(
                                                    this@MainActivity, i)
                                                uiTick++
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (glass.accent == i)
                                            LineIcon("check", PrismColors.white, 22.dp)
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    GlassCard {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(s("anim_speed_title"),
                                    color = PrismColors.white, fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold)
                                Text("${Prefs.animSpeed(this@MainActivity)}%",
                                    color = PrismColors.whiteSoft, fontSize = 14.sp)
                            }
                            Text(s("anim_speed_sub"),
                                color = PrismColors.whiteSoft, fontSize = 13.sp)
                            AccentSlider(
                                value = Prefs.animSpeed(this@MainActivity).toFloat(),
                                range = 50f..200f) {
                                Prefs.setAnimSpeed(this@MainActivity, it.toInt())
                                uiTick++
                            }
                        }
                    }
                    GlassCard {
                        ToggleRow(s("native_unlock_title"),
                            s(if (Prefs.nativeUnlockEnabled(this@MainActivity))
                                "native_unlock_on_label"
                            else "native_unlock_off_label"),
                            Prefs.nativeUnlockEnabled(this@MainActivity),
                            icon = { LineIcon("lock") }) { checked ->
                            Prefs.setNativeUnlockEnabled(
                                this@MainActivity, checked)
                            uiTick++
                        }
                    }
                    GlassCard {
                        ToggleRow(s("instant_lock_title"),
                            s(if (Prefs.instantLockEnabled(this@MainActivity))
                                "instant_lock_on_label"
                            else "instant_lock_off_label"),
                            Prefs.instantLockEnabled(this@MainActivity),
                            icon = { LineIcon("bolt") }) { checked ->
                            Prefs.setInstantLockEnabled(
                                this@MainActivity, checked)
                            uiTick++
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun AccentSlider(value: Float, range: ClosedFloatingPointRange<Float>,
                             onChange: (Float) -> Unit) {
        val accent = LocalGlassPrefs.current.accentColor
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            colors = SliderDefaults.sliderColors(
                foregroundColor = accent,
                backgroundColor = Color(0xFF24365E),
                thumbColor = Color.White,
            )
        )
    }

    @Composable
    private fun PercentSlider(title: String, value: Int,
                              onChange: (Int) -> Unit) {
        GlassCard {
            Column {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(title, color = PrismColors.white, fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold)
                    Text("$value%", color = PrismColors.whiteSoft,
                        fontSize = 14.sp)
                }
                AccentSlider(value.toFloat(), 0f..100f) { onChange(it.toInt()) }
            }
        }
    }

    /** Tamanho da ilha = slider de largura real (110dp dele preservado). */
    @Composable
    private fun IslandSizeCard() {
        val width = Prefs.widthDp(this)
        val sizeLabel = when {
            width < 100 -> s("size_small")
            width > 130 -> s("size_large")
            else -> s("size_medium")
        }
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s("island_size"), color = PrismColors.white,
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(sizeLabel, color = PrismColors.whiteSoft,
                        fontSize = 14.sp)
                }
                AccentSlider(
                    width.toFloat(),
                    Prefs.MIN_WIDTH_DP.toFloat()..Prefs.MAX_WIDTH_DP.toFloat()
                ) { v ->
                    Prefs.save(this@MainActivity, v.toInt(),
                        Prefs.yDp(this@MainActivity))
                    refreshService()
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    listOf(95 to s("size_small"), 110 to s("size_medium"),
                        145 to s("size_large")).forEach { (w, label) ->
                        val selected = kotlin.math.abs(width - w) <= 7
                        Box(
                            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                                .background(
                                    if (selected) Color(0x552B8CFF)
                                    else Color(0x1AFFFFFF))
                                .border(1.dp,
                                    if (selected) PrismColors.cyan
                                    else Color(0x33FFFFFF),
                                    RoundedCornerShape(16.dp))
                                .clickable {
                                    Prefs.save(this@MainActivity, w,
                                        Prefs.yDp(this@MainActivity))
                                    refreshService()
                                }
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                Modifier.width((w * 0.32f).dp).height(12.dp)
                                    .clip(CircleShape)
                                    .border(1.5.dp, PrismColors.white,
                                        CircleShape)
                            )
                        }
                    }
                }
                Text(
                    if (Prefs.nativeIslandEnabled(this@MainActivity))
                        s("width_label_native", width,
                            NativeIsland.idleSpacesPerSide(width))
                    else s("width_label", width),
                    color = PrismColors.whiteSoft, fontSize = 13.sp)
                // Posição vertical (calibração dele, -14dp)
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(s("y_label", Prefs.yDp(this@MainActivity)),
                        color = PrismColors.whiteSoft, fontSize = 13.sp)
                }
                AccentSlider(
                    Prefs.yDp(this@MainActivity).toFloat(),
                    Prefs.MIN_Y_DP.toFloat()..Prefs.MAX_Y_DP.toFloat()
                ) { v ->
                    Prefs.save(this@MainActivity,
                        Prefs.widthDp(this@MainActivity), v.toInt())
                    refreshService()
                }
                Text(s("adjust_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
            }
        }
    }

    // ---------- Config ----------

    @Composable
    private fun ConfigScreen(snap: Snapshot) {
        ScreenColumn {
            ScreenTitle(s("card_config"))
            if (snap.adbOn) AdbCard(snap)
            if (snap.missing.isEmpty()) StepsCard(snap)
            LanguageCard()
            GlassCard {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(s("test_title"), color = PrismColors.white,
                        fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    val tests = listOf(
                        "btn_test_unlock" to IslandService.ACTION_TEST,
                        "btn_test_download" to IslandService.ACTION_TEST_DOWNLOAD,
                        "btn_test_system_update" to
                            IslandService.ACTION_TEST_SYSTEM_UPDATE,
                        "btn_test_files" to IslandService.ACTION_TEST_FILES,
                        "btn_test_record" to IslandService.ACTION_TEST_RECORD,
                        "btn_test_otp" to IslandService.ACTION_TEST_OTP,
                        "btn_test_notif" to IslandService.ACTION_TEST_NOTIF,
                        "btn_test_privacy" to IslandService.ACTION_TEST_PRIVACY,
                    )
                    tests.forEach { (key, action) ->
                        GlassButton(s(key)) {
                            if (!Settings.canDrawOverlays(this@MainActivity)) {
                                toast(s("toast_need_overlay"))
                            } else startIslandService(action)
                        }
                    }
                    GlassButton(s("btn_copy_diag")) {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE)
                            as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(
                            "prism-island-diag", Diag.tail(this@MainActivity, 200)))
                        toast(s("toast_diag_copied"))
                    }
                }
            }
            SupportCard(snap)
            Text(s("version_label", "1.7.2"), color = PrismColors.whiteFaint,
                fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center)
        }
    }

    @Composable
    private fun LanguageCard() {
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s("language_title"), color = PrismColors.white,
                    fontSize = 17.sp, fontWeight = FontWeight.Bold)
                val options = listOf(
                    "auto" to s("language_auto"), "pt" to "Português",
                    "en" to "English", "es" to "Español", "zh" to "中文",
                )
                val current = Prefs.language(this@MainActivity)
                options.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { (code, label) ->
                            val selected = current == code
                            Box(
                                Modifier.clip(CircleShape)
                                    .background(
                                        if (selected) Color(0x662B8CFF)
                                        else Color(0x1AFFFFFF))
                                    .border(1.dp,
                                        if (selected) PrismColors.cyan
                                        else Color(0x33FFFFFF), CircleShape)
                                    .clickable {
                                        if (Prefs.language(
                                                this@MainActivity) != code) {
                                            Prefs.setLanguage(
                                                this@MainActivity, code)
                                            refreshService()
                                            recreate()
                                        }
                                    }
                                    .padding(horizontal = 14.dp, vertical = 9.dp)
                            ) {
                                Text(label, color = PrismColors.white,
                                    fontSize = 13.sp)
                            }
                        }
                    }
                }
                Text(s("language_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
            }
        }
    }

    // ---------- Cartão ADB (Como ativar, curto) ----------

    @Composable
    private fun AdbCard(snap: Snapshot) {
        var advanced by remember { mutableStateOf(false) }
        var host by remember { mutableStateOf("") }
        var code by remember { mutableStateOf("") }
        var pairPort by remember { mutableStateOf("") }
        var connectPort by remember { mutableStateOf("") }
        val busy = AdbActivation.busy
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(s("adb_title"), color = PrismColors.white,
                    fontSize = 17.sp, fontWeight = FontWeight.Bold)
                val statusText: String
                val statusColor: Color
                when {
                    busy -> {
                        statusText = s(AdbActivation.phaseKey ?: "adb_activating",
                            AdbActivation.phaseArg)
                        statusColor = PrismColors.cyan
                    }
                    !snap.adbOn && AdbActivation.errorKey != null -> {
                        statusText = s(AdbActivation.errorKey!!,
                            AdbActivation.errorDetail)
                        statusColor = PrismColors.red
                    }
                    !snap.adbOn &&
                        AdbActivation.phaseKey == "adb_phase_paired" -> {
                        statusText = s("adb_phase_paired")
                        statusColor = PrismColors.cyan
                    }
                    else -> {
                        statusText = s(if (snap.adbOn) "adb_status_on"
                        else "adb_status_off")
                        statusColor = if (snap.adbOn) PrismColors.green
                        else PrismColors.whiteSoft
                    }
                }
                Text(statusText, color = statusColor, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(s("adb_steps"), color = PrismColors.whiteSoft,
                    fontSize = 13.sp)
                GlassButton(s("btn_adb_open_settings")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    } catch (e: Exception) {
                        toast(s("toast_step6_fallback"))
                    }
                }
                GlassButton(s("btn_adb_pair_notif")) {
                    AdbActivation.postPairNotification(this@MainActivity)
                    try {
                        startActivity(Intent(
                            Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                    } catch (_: Exception) { }
                }
                GlassButton(s("btn_adb_activate"), enabled = !busy,
                    primary = true) {
                    runAdb(false, host.trim(),
                        code.filter { it.isDigit() }.ifBlank { null },
                        pairPort.toIntOrNull()?.takeIf { it in 1..65535 },
                        connectPort.toIntOrNull()?.takeIf { it in 1..65535 })
                }
                GlassButton(s("btn_adb_advanced")) {
                    advanced = !advanced
                    AdbActivation.lastEndpoint?.let { ep ->
                        if (host.isBlank()) host = ep.host
                        if (connectPort.isBlank())
                            connectPort = ep.port.toString()
                    }
                }
                if (advanced) {
                    AdbField(s("adb_host_hint"), host, false) { host = it }
                    AdbField(s("adb_code_hint"), code, true) { code = it }
                    AdbField(s("adb_pair_port_hint"), pairPort, true) {
                        pairPort = it }
                    AdbField(s("adb_connect_port_hint"), connectPort, true) {
                        connectPort = it }
                    GlassButton(s("btn_adb_pair"), enabled = !busy) {
                        val digits = code.filter { it.isDigit() }
                        if (digits.length != 6) {
                            toast(s("adb_err_no_code"))
                        } else {
                            runAdb(true, host.trim(), digits,
                                pairPort.toIntOrNull()
                                    ?.takeIf { it in 1..65535 },
                                connectPort.toIntOrNull()
                                    ?.takeIf { it in 1..65535 })
                        }
                    }
                }
                GlassButton(s("btn_adb_deactivate")) {
                    AdbActivation.deactivate(this@MainActivity)
                    stopService(Intent(this@MainActivity,
                        IslandService::class.java))
                    uiTick++
                }
                if (AdbActivation.lastSteps.isNotEmpty()) {
                    Text(
                        AdbActivation.lastSteps.joinToString("\n") { step ->
                            (if (step.ok) "✅ " else "⚠️ ") + s(step.key)
                        },
                        color = PrismColors.whiteSoft, fontSize = 13.sp)
                }
            }
        }
    }

    @Composable
    private fun AdbField(hint: String, value: String, numeric: Boolean,
                         onChange: (String) -> Unit) {
        TextField(
            value = value,
            onValueChange = onChange,
            label = hint,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                keyboardType = if (numeric) KeyboardType.Number
                else KeyboardType.Text),
        )
    }

    // ---------- Passos de permissão ----------

    @Composable
    private fun StepsCard(snap: Snapshot) {
        val wantHome = snap.missing.isNotEmpty()
        GlassCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    s(if (wantHome) "activation_title"
                    else "permissions_title"),
                    color = PrismColors.white, fontSize = 17.sp,
                    fontWeight = FontWeight.Bold)
                if (wantHome) {
                    Text(s("activation_note"), color = PrismColors.whiteSoft,
                        fontSize = 13.sp)
                }
                StepRow(1, snap, s("step1_title"), s("step1_sub")) {
                    startActivity(Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")))
                }
                StepRow(2, snap, s("step2_title"), s("step2_sub")) {
                    if (Build.VERSION.SDK_INT >= 33) {
                        requestPermissions(
                            arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
                    } else toast(s("toast_notif_not_needed"))
                }
                StepRow(3, snap, s("step3_title"), s("step3_sub")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        })
                    } catch (e: Exception) {
                        startActivity(Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:$packageName")
                        })
                    }
                }
                Text(s("step3_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
                StepRow(5, snap, s("step5_title"), s("step5_sub")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    } catch (e: Exception) {
                        toast(s("toast_step5_fallback"))
                    }
                }
                Text(s("step5_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
                StepRow(6, snap, s("step6_title"), s("step6_sub")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_USAGE_ACCESS_SETTINGS))
                    } catch (e: Exception) {
                        toast(s("toast_step6_fallback"))
                    }
                }
                Text(s("step6_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
                GlassButton(s("btn_app_settings")) {
                    startActivity(Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$packageName")
                    })
                }
                Text(s("overlay_warning_note"),
                    color = PrismColors.whiteFaint, fontSize = 12.sp)
                GlassButton(s("btn_system_warnings")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, "android")
                        })
                    } catch (e: Exception) {
                        toast(s("toast_overlay_warning_fallback"))
                    }
                }
                Text(s("service_notif_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
                GlassButton(s("btn_hide_service")) {
                    try {
                        startActivity(Intent(
                            Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            putExtra(Settings.EXTRA_CHANNEL_ID,
                                IslandService.CHANNEL_ID)
                        })
                    } catch (e: Exception) {
                        try {
                            startActivity(Intent(
                                Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            })
                            toast(s("toast_hide_service_open"))
                        } catch (e2: Exception) {
                            toast(s("toast_hide_service_fallback"))
                        }
                    }
                }
                Text(s("autostart_note"), color = PrismColors.whiteFaint,
                    fontSize = 12.sp)
                Text(s("permissions_home_note"),
                    color = PrismColors.whiteFaint, fontSize = 12.sp)
            }
        }
    }

    @Composable
    private fun StepRow(number: Int, snap: Snapshot, title: String,
                        sub: String, onClick: () -> Unit) {
        val (ok, label) = snap.badges[number] ?: (false to null)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(Color(0x14FFFFFF))
                .clickable { onClick() }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape)
                    .background(if (ok) Color(0x332EE66B)
                    else Color(0x33FF6B6B)),
                contentAlignment = Alignment.Center
            ) {
                if (ok) LineIcon("check", PrismColors.green, 18.dp)
                else Text("$number", color = PrismColors.white,
                    fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, color = PrismColors.white, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold)
                Text(sub, color = PrismColors.whiteSoft, fontSize = 12.sp)
            }
            Text(label ?: s(if (ok) "badge_active" else "badge_missing"),
                color = if (ok) PrismColors.green else PrismColors.red,
                fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }

    // ---------- Onboarding (mesmo fluxo aprovado, nova cara) ----------

    @Composable
    private fun OnboardingScreen(snap: Snapshot) {
        val step = onboardingStep
        Column(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp)
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (i in 0..3) {
                    Box(
                        Modifier.height(6.dp)
                            .width(if (i == step) 34.dp else 16.dp)
                            .clip(CircleShape)
                            .background(
                                if (i <= step) LocalGlassPrefs.current.accentColor
                                else Color(0x33FFFFFF))
                    )
                    if (i < 3) Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(s("onboarding_step_of", step + 1, 4),
                color = PrismColors.whiteSoft, fontSize = 12.sp,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            Box(Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        (fadeIn(tween(380)) +
                            slideInHorizontally(tween(380)) { it / 6 })
                            .togetherWith(fadeOut(tween(180)))
                    },
                    label = "onboarding"
                ) { page ->
                    Column(
                        Modifier.fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        when (page) {
                            0 -> {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .padding(top = 36.dp),
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally
                                ) {
                                    PrismLogo(110.dp)
                                    Spacer(Modifier.height(18.dp))
                                    Text(s("onboarding_welcome"),
                                        color = PrismColors.white,
                                        fontSize = 32.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center)
                                    Spacer(Modifier.height(8.dp))
                                    Text(s("onboarding_welcome_sub"),
                                        color = PrismColors.whiteSoft,
                                        fontSize = 15.sp,
                                        textAlign = TextAlign.Center)
                                }
                                Spacer(Modifier.height(16.dp))
                                IslandPreview(snap)
                            }
                            1 -> {
                                Text(s("onboarding_adb_title"),
                                    color = PrismColors.white, fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold)
                                Text(s("onboarding_adb_sub"),
                                    color = PrismColors.whiteSoft,
                                    fontSize = 14.sp)
                                AdbCard(snap)
                            }
                            2 -> {
                                Text(s("onboarding_check_title"),
                                    color = PrismColors.white, fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold)
                                Text(s("onboarding_check_sub"),
                                    color = PrismColors.whiteSoft,
                                    fontSize = 14.sp)
                                StepsCard(snap)
                                Text(
                                    s(if (snap.missing.isEmpty())
                                        "onboarding_all_ok"
                                    else "onboarding_missing",
                                        snap.missing.size),
                                    color = if (snap.missing.isEmpty())
                                        PrismColors.green else PrismColors.red,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold)
                            }
                            else -> {
                                Column(
                                    Modifier.fillMaxWidth()
                                        .padding(top = 36.dp),
                                    horizontalAlignment =
                                        Alignment.CenterHorizontally
                                ) {
                                    PrismLogo(90.dp)
                                    Spacer(Modifier.height(16.dp))
                                    Text(s("onboarding_ad_title"),
                                        color = PrismColors.white,
                                        fontSize = 26.sp,
                                        fontWeight = FontWeight.Bold,
                                        textAlign = TextAlign.Center)
                                    Spacer(Modifier.height(8.dp))
                                    Text(s("onboarding_ad_sub"),
                                        color = PrismColors.whiteSoft,
                                        fontSize = 14.sp,
                                        textAlign = TextAlign.Center)
                                }
                                Text(
                                    s(when {
                                        onboardingAdClosedEarly ->
                                            "onboarding_ad_closed_early"
                                        rewardedReady ->
                                            "onboarding_ad_ready"
                                        else -> "onboarding_ad_loading"
                                    }),
                                    color = PrismColors.whiteSoft,
                                    fontSize = 13.sp,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center)
                                GlassButton(s("onboarding_watch_ad"),
                                    primary = true) {
                                    showOnboardingRewarded()
                                }
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            when (step) {
                0 -> GlassButton(s("onboarding_next"), primary = true) {
                    onboardingStep = 1
                }
                1 -> GlassButton(s("onboarding_next"),
                    enabled = snap.adbOn, primary = true) {
                    onboardingStep = 2
                }
                2 -> GlassButton(s("onboarding_next"),
                    enabled = snap.missing.isEmpty(), primary = true) {
                    onboardingStep = 3
                    adsManager.preloadRewarded()
                }
                // Passo 4: sem pular. So entra assistindo o anuncio
                // ate a recompensa (v1.7.5, decisao do dono).
                else -> Spacer(Modifier.height(52.dp))
            }
        }
    }
}
