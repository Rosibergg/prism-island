package com.prismisland.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.media.MediaMetadata
import android.os.Bundle

/** Tipo de mídia de uma fonte (app que postou notificação/sessão). */
enum class MediaKind(val label: String) {
    MUSIC("MÚSICA"),
    VIDEO("VÍDEO"),
    UNKNOWN("AMBÍGUA")
}

/**
 * Resultado da classificação de uma fonte de mídia, com a evidência
 * usada — vai pro log pra diagnosticar sem chute se o app de música
 * dele não for reconhecido.
 */
data class MediaClassification(
    val kind: MediaKind,
    /** ApplicationInfo.category do pacote, ou null se não deu pra ler. */
    val appCategory: Int?,
    /** Metadados trazem artist/album/albumArtist? */
    val hasArtistAlbum: Boolean,
    /** Motivo legível da decisão. */
    val reason: String
) {
    fun describe(pkg: String): String =
        "$pkg classificada como ${kind.label} " +
            "(categoriaApp=${categoryLabel(appCategory)}, " +
            "artist/album=${if (hasArtistAlbum) "sim" else "não"}, " +
            "motivo=$reason)"

    companion object {
        fun categoryLabel(category: Int?): String = when (category) {
            null -> "indisponível"
            ApplicationInfo.CATEGORY_UNDEFINED -> "indefinida"
            ApplicationInfo.CATEGORY_GAME -> "jogo"
            ApplicationInfo.CATEGORY_AUDIO -> "áudio"
            ApplicationInfo.CATEGORY_VIDEO -> "vídeo"
            ApplicationInfo.CATEGORY_IMAGE -> "imagem"
            ApplicationInfo.CATEGORY_SOCIAL -> "social"
            ApplicationInfo.CATEGORY_NEWS -> "notícias"
            ApplicationInfo.CATEGORY_MAPS -> "mapas"
            ApplicationInfo.CATEGORY_PRODUCTIVITY -> "produtividade"
            ApplicationInfo.CATEGORY_ACCESSIBILITY -> "acessibilidade"
            else -> "outra($category)"
        }
    }
}

/**
 * Separa MÚSICA de VÍDEO na fonte (v0.4.2).
 *
 * Causa da rodada: o TLN+ (app.tln.plus, filmes/séries) e o YouTube
 * postam notificação de mídia transport + MediaSession igualzinho a um
 * app de música. O yielding tratava toda mídia como música/HyperIsland
 * e a pílula sumia com vídeo em PiP — e também com vídeo normal em
 * tela cheia (print dele 18:17). Vídeo NÃO gera HyperIsland de música
 * pra ceder lugar; quem manda ceder é só música (e ilha focus de
 * verdade).
 *
 * Ordem de decisão (primeira que decide, vence):
 * 1. Lista conhecida de pacotes: vídeo (TLN+, YouTube, Twitch,
 *    Netflix, Prime Video, Disney+, Max, Globoplay, navegadores...)
 *    e música (Spotify, YouTube Music, Deezer, Tidal, Apple Music,
 *    Amazon Music, MIUI Music...). Vem primeiro porque metadado de
 *    vídeo às vezes traz "artista" (canal) e categoria de app é
 *    opcional no manifesto.
 * 2. ApplicationInfo.category do pacote (android:appCategory):
 *    CATEGORY_VIDEO = vídeo, CATEGORY_AUDIO = música. Exige enxergar
 *    o pacote — o manifesto declara <queries> de apps lançáveis;
 *    se mesmo assim não der pra ler, segue pras próximas regras.
 * 3. Metadados da sessão/notificação: artist, albumArtist ou album
 *    presentes = música (vídeo costuma trazer só título). Só título
 *    NÃO decide.
 * 4. Nada claro = AMBÍGUA. Comportamento escolhido: mídia ambígua
 *    NÃO esconde a pílula (nem tocando, nem pausada na janela, nem
 *    via regra B áudio+presença) — é o comportamento que não repete
 *    o bug do PiP. O custo: app de música desconhecido sem
 *    categoria/metadado não faz a pílula ceder; o log registra
 *    pacote/categoria/artist-album/classificação pra entrar na lista
 *    na rodada seguinte.
 */
object MediaClassifier {

    private val VIDEO_PACKAGES = setOf(
        "app.tln.plus", // TLN+ (filmes e séries) — o PiP do teste dele
        "com.google.android.youtube",
        "com.google.android.apps.youtube.kids",
        "tv.twitch.android.app",
        "com.netflix.mediaclient",
        "com.amazon.avod.thirdpartyclient", // Prime Video
        "com.disney.disneyplus",
        "com.wbd.stream", // Max
        "com.hbo.hbonow",
        "com.globo.globoplay",
        "com.globo.vod",
        "com.paramount.plus",
        "com.cbs.ott",
        "com.peacocktv.peacockandroid",
        "com.hulu.plus",
        "com.crunchyroll.crunchyroid",
        "tv.pluto.android",
        "com.stremio.one",
        "org.xbmc.kodi",
        "com.plexapp.android",
        "com.mxtech.videoplayer.ad",
        "com.mxtech.videoplayer.pro",
        "org.videolan.vlc",
        // Navegadores: vídeo em aba/PiP não é música.
        "com.android.chrome",
        "com.chrome.beta",
        "com.chrome.dev",
        "org.mozilla.firefox",
        "org.mozilla.firefox_beta",
        "com.microsoft.emmx", // Edge
        "com.opera.browser",
        "com.opera.mini.native",
        "com.brave.browser",
        "com.sec.android.app.sbrowser", // Samsung Internet
        "com.mi.globalbrowser",
        "com.android.browser"
    )

    private val MUSIC_PACKAGES = setOf(
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "deezer.android.app",
        "com.aspiro.tidal",
        "com.apple.android.music",
        "com.amazon.mp3", // Amazon Music
        "com.miui.player", // MIUI Music
        "com.xiaomi.music",
        "com.tencent.qqmusic",
        "com.netease.cloudmusic",
        "com.soundcloud.android",
        "com.pandora.android",
        "com.shazam.android",
        "com.rhapsody", // Napster
        "com.qobuz.music",
        "com.anghami",
        "com.jio.media.jiobeats",
        "com.gaana",
        "com.wynk.music",
        "com.hungama.myplay.activity",
        "com.audiomack",
        "com.bandcamp.android",
        "org.lineageos.eleven",
        "com.simplemobiletools.musicplayer",
        "code.name.monkey.retromusic",
        "com.maxmpz.audioplayer" // Poweramp
    )

    fun classify(
        ctx: Context,
        pkg: String,
        metadata: MediaMetadata?,
        extras: Bundle?
    ): MediaClassification {
        val appCategory = appCategoryOf(ctx, pkg)
        val hasArtistAlbum = hasArtistAlbum(metadata, extras)
        return when {
            pkg in VIDEO_PACKAGES -> MediaClassification(
                MediaKind.VIDEO, appCategory, hasArtistAlbum,
                "lista conhecida de vídeo"
            )
            pkg in MUSIC_PACKAGES -> MediaClassification(
                MediaKind.MUSIC, appCategory, hasArtistAlbum,
                "lista conhecida de música"
            )
            appCategory == ApplicationInfo.CATEGORY_VIDEO ->
                MediaClassification(
                    MediaKind.VIDEO, appCategory, hasArtistAlbum,
                    "categoria do app = vídeo"
                )
            appCategory == ApplicationInfo.CATEGORY_AUDIO ->
                MediaClassification(
                    MediaKind.MUSIC, appCategory, hasArtistAlbum,
                    "categoria do app = áudio"
                )
            hasArtistAlbum -> MediaClassification(
                MediaKind.MUSIC, appCategory, hasArtistAlbum,
                "metadados com artist/album"
            )
            else -> MediaClassification(
                MediaKind.UNKNOWN, appCategory, hasArtistAlbum,
                "sem lista/categoria/artist-album — não esconde"
            )
        }
    }

    private fun appCategoryOf(ctx: Context, pkg: String): Int? = try {
        @Suppress("DEPRECATION")
        ctx.packageManager.getApplicationInfo(pkg, 0).category
    } catch (e: Exception) {
        // Pacote não visível pra nós (visibilidade do Android 11+) ou
        // desinstalado no meio: segue sem categoria, log mostra.
        null
    }

    private fun hasArtistAlbum(
        metadata: MediaMetadata?,
        extras: Bundle?
    ): Boolean {
        if (metadata != null) {
            val artist = metadata.getString(MediaMetadata.METADATA_KEY_ARTIST)
            val albumArtist =
                metadata.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            val album = metadata.getString(MediaMetadata.METADATA_KEY_ALBUM)
            if (!artist.isNullOrBlank() || !albumArtist.isNullOrBlank() ||
                !album.isNullOrBlank()
            ) {
                return true
            }
        }
        if (extras != null) {
            // Alguns players põem artist/album direto nos extras da
            // notificação, fora da sessão.
            for (key in extras.keySet()) {
                val k = key.lowercase()
                if ((k.contains("artist") || k.contains("album")) &&
                    !extras.get(key)?.toString().isNullOrBlank()
                ) {
                    return true
                }
            }
        }
        return false
    }
}
