package com.prismisland.app

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform

/**
 * v0.8.0 — AdMob leve, decisão dele: "só anúncio leve, sem estragar
 * o app". Banner discreto no fim da tela inicial + premiado opcional
 * (recompensa cosmética: dourado por 7 dias). NADA na ilha/overlay/
 * tela de bloqueio, nada de intersticial — anúncio flutuando sobre
 * outros apps é proibido pelo AdMob e mataria a conta dele.
 *
 * LANÇAMENTO (2026-12-20, autorização dele "já coloca os anúncios
 * Reais pra nós postar o apk"): ADS_TEST_MODE=false, blocos REAIS
 * dele (conta criada em 2026-12-20, "Banner tela inicial 2" e
 * "Premiado tema 2", sem lances de parceiros). Os IDs de teste
 * foram REMOVIDOS do código pra não irem no APK da loja.
 * NUNCA clicar em anúncio real no próprio aparelho — isso bane a
 * conta AdMob. Pra testar sem risco, voltar temporariamente pros
 * blocos de teste oficiais do Google numa build local.
 *
 * Consentimento: UMP inicializado aqui (formulário só aparece onde
 * é exigido, ex. EEA/UK; no Brasil normalmente não mostra nada).
 * Anúncio só é pedido se canRequestAds() liberar.
 */
object Ads {
    const val ADS_TEST_MODE = false

    // IDs de TESTE oficiais do Google no fonte publico.
    // Troque pelos seus blocos do AdMob (banner/premiado e o app ID
    // no AndroidManifest.xml) pra publicar com anuncios proprios.
    private const val REAL_BANNER = "ca-app-pub-3940256099942544/6300978111"
    private const val REAL_REWARDED = "ca-app-pub-3940256099942544/5224354917"

    val bannerUnitId: String get() = REAL_BANNER
    val rewardedUnitId: String get() = REAL_REWARDED

    @Volatile
    private var initialized = false

    fun initializeOnce(activity: Activity) {
        if (initialized) return
        initialized = true
        MobileAds.initialize(activity) { status ->
            Diag.log(
                activity,
                "ads: MobileAds inicializado (teste=$ADS_TEST_MODE) " +
                    status.adapterStatusMap.entries.joinToString {
                        "${it.key}=${it.value.initializationState}"
                    }
            )
        }
    }
}

/**
 * Dono do banner + premiado da tela inicial. Lifecycle chamado pela
 * MainActivity (onResume/onPause/onDestroy). [onReward] só dispara
 * no callback de recompensa do SDK; [onRewardedReady] avisa quando o
 * premiado carregou (pra habilitar o botão).
 */
class AdsManager(
    private val activity: Activity,
    private val onReward: () -> Unit,
    private val onRewardedReady: (Boolean) -> Unit,
    private val onBannerVisible: (Boolean) -> Unit = {},
    private val onRewardedFailed: (String) -> Unit = {}
) {
    val bannerView: AdView = AdView(activity).apply {
        adUnitId = Ads.bannerUnitId
        visibility = View.GONE // sem buraco feio enquanto não carrega
    }
    private var rewardedAd: RewardedAd? = null
    private var adsStarted = false
    // v1.7.2: banner sem retry morria no primeiro "No fill" (codigo 3,
    // historico dele em 2026-12-22) ate reabrir o app. Agora tenta de
    // novo com espera crescente; premiado sempre teve recarga, banner nao.
    private val handler = Handler(Looper.getMainLooper())
    private var bannerLoaded = false
    private var bannerLoading = false
    // v1.7.3: setAdSize so pode ser chamado UMA vez por AdView;
    // o retry da 1.7.2 chamava de novo e o SDK lancava
    // IllegalStateException na main thread = crash loop dele
    // (banner No fill -> retry 30s -> crash -> reabre -> repete).
    private var bannerSizeSet = false
    @Volatile private var destroyed = false
    private var bannerRetryMs = 30_000L
    private val bannerRetry = Runnable { loadBanner() }
    private var rewardedLoading = false
    var rewardedLastError: String? = null
        private set
    val rewardedIsReady: Boolean get() = rewardedAd != null
    val rewardedIsLoading: Boolean get() = rewardedLoading

    /** Consentimento (UMP) -> inicializa -> carrega banner e premiado. */
    fun start() {
        val params = ConsentRequestParameters.Builder().build()
        val consentInfo: ConsentInformation =
            UserMessagingPlatform.getConsentInformation(activity)
        consentInfo.requestConsentInfoUpdate(
            activity, params,
            {
                Diag.log(
                    activity,
                    "ads: consentimento atualizado, status=" +
                        "${consentInfo.consentStatus} canRequestAds=" +
                        consentInfo.canRequestAds()
                )
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(
                    activity
                ) { formError ->
                    if (formError != null) {
                        Diag.log(
                            activity,
                            "ads: formulário de consentimento " +
                                "${formError.errorCode} ${formError.message}"
                        )
                    }
                    if (consentInfo.canRequestAds()) startAds()
                }
            },
            { error ->
                Diag.log(
                    activity,
                    "ads: erro no consentimento ${error.errorCode} " +
                        "${error.message}; canRequestAds=" +
                        consentInfo.canRequestAds()
                )
                if (consentInfo.canRequestAds()) startAds()
            }
        )
        // Se já pode pedir anúncio (consentimento de sessão anterior),
        // não espera o formulário.
        if (consentInfo.canRequestAds()) startAds()
    }

    private fun startAds() {
        if (adsStarted) return
        adsStarted = true
        Ads.initializeOnce(activity)
        loadBanner()
        loadRewarded()
    }

    private fun loadBanner() {
        if (destroyed || bannerLoaded || bannerLoading) return
        bannerLoading = true
        Diag.log(activity, "ads: banner pedindo anuncio")
        if (!bannerSizeSet) {
            bannerSizeSet = true
            val metrics = activity.resources.displayMetrics
            val widthDp = (metrics.widthPixels / metrics.density).toInt() - 40
            bannerView.setAdSize(
                AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(
                    activity, widthDp
                )
            )
        }
        bannerView.adListener = object : AdListener() {
            override fun onAdLoaded() {
                bannerLoading = false
                bannerLoaded = true
                bannerRetryMs = 30_000L
                bannerView.visibility = View.VISIBLE
                onBannerVisible(true)
                Diag.log(activity, "ads: banner carregou (teste=${Ads.ADS_TEST_MODE})")
            }

            override fun onAdFailedToLoad(error: LoadAdError) {
                bannerLoading = false
                bannerLoaded = false
                bannerView.visibility = View.GONE
                onBannerVisible(false)
                // Codigo 3 = No fill: AdMob sem anuncio pra servir
                // naquele momento (bloco/conta/rede), nao e layout.
                Diag.log(
                    activity,
                    "ads: banner falhou ${error.code} ${error.message}" +
                        if (error.code == 3) " (No fill)" else ""
                )
                if (destroyed) return
                handler.removeCallbacks(bannerRetry)
                handler.postDelayed(bannerRetry, bannerRetryMs)
                Diag.log(activity,
                    "ads: banner nova tentativa em ${bannerRetryMs / 1000}s")
                bannerRetryMs = (bannerRetryMs * 2).coerceAtMost(120_000L)
            }
        }
        bannerView.loadAd(AdRequest.Builder().build())
    }

    /** v1.5.2: pre-carrega o premiado antes da etapa do anuncio
     *  (onboarding). Garante consentimento/init e nao duplica load. */
    fun preloadRewarded() {
        if (rewardedAd != null) { onRewardedReady(true); return }
        if (!adsStarted) { start(); return }
        loadRewarded()
    }

    private fun loadRewarded() {
        if (rewardedLoading || rewardedAd != null) return
        rewardedLoading = true
        Diag.log(activity, "ads: premiado carregando (preload v1.5.2)")
        RewardedAd.load(
            activity, Ads.rewardedUnitId, AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewardedLoading = false
                    rewardedLastError = null
                    rewardedAd = ad
                    Diag.log(activity, "ads: premiado carregou, pronto")
                    onRewardedReady(true)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewardedLoading = false
                    rewardedAd = null
                    rewardedLastError = "${error.code} ${error.message}"
                    Diag.log(
                        activity,
                        "ads: premiado falhou ${error.code} ${error.message}"
                    )
                    onRewardedReady(false)
                    onRewardedFailed(rewardedLastError!!)
                }
            }
        )
    }

    /** Mostra o premiado se carregado. Retorna false se não estava pronto. */
    fun showRewarded(onDone: (() -> Unit)? = null): Boolean {
        val ad = rewardedAd ?: run {
            Diag.log(activity, "ads: showRewarded sem anuncio pronto " +
                "(loading=$rewardedLoading erro=$rewardedLastError)")
            preloadRewarded()
            return false
        }
        Diag.log(activity, "ads: premiado abrindo (show)")
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
                Diag.log(activity, "ads: premiado ABRIU na tela")
            }

            override fun onAdDismissedFullScreenContent() {
                Diag.log(activity, "ads: premiado fechado, recarregando")
                rewardedAd = null
                onRewardedReady(false)
                loadRewarded()
                onDone?.invoke()
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                Diag.log(
                    activity,
                    "ads: premiado não abriu ${error.code} ${error.message}"
                )
                rewardedAd = null
                onRewardedReady(false)
                loadRewarded()
                onDone?.invoke()
            }
        }
        ad.show(activity) { reward ->
            Diag.log(
                activity,
                "ads: recompensa ganha (${reward.amount} ${reward.type})"
            )
            onReward()
        }
        return true
    }

    fun onResume() {
        bannerView.resume()
        // Voltou pro app e banner tinha falhado: tenta ja, sem
        // esperar o retry agendado.
        if (adsStarted && !bannerLoaded && !bannerLoading) {
            handler.removeCallbacks(bannerRetry)
            loadBanner()
        }
    }
    fun onPause() = bannerView.pause()
    fun onDestroy() {
        destroyed = true
        handler.removeCallbacks(bannerRetry)
        bannerView.destroy()
    }
}
