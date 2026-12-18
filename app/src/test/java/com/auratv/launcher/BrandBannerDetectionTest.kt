package com.auratv.launcher

import com.auratv.launcher.ui.BrandBannerFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandBannerDetectionTest {

    @Test
    fun detectsAll42BrandKeysIncludingIndianAndJioStbPackages() {
        val cases = listOf(
            Triple("com.netflix.ninja", "Netflix", "netflix"),
            Triple("com.google.android.youtube.tv", "YouTube", "youtube"),
            Triple("org.smarttube.beta", "SmartTube", "smarttube"),
            Triple("com.google.android.apps.youtube.music", "YouTube Music", "ytmusic"),
            Triple("com.google.android.youtube.kids", "YouTube Kids", "ytkids"),
            Triple("com.amazon.avod", "Prime Video", "prime"),
            Triple("in.startv.hotstar", "JioHotstar", "jiohotstar"),
            Triple("com.disney.disneyplus", "Disney+", "disneyplus"),
            Triple("com.jio.media.ondemand", "JioCinema", "jiocinema"),
            Triple("com.jio.jioplay.tv", "JioTV+", "jiotvplus"),
            Triple("com.jio.media.jiobeats", "JioSaavn", "jiosaavn"),
            Triple("com.jio.jiogames", "JioGames", "jiogames"),
            Triple("com.jio.web", "JioSphere", "jiosphere"),
            Triple("com.sonyliv", "SonyLIV", "sonyliv"),
            Triple("com.graymatrix.did", "ZEE5", "zee5"),
            Triple("com.mxtech.videoplayer.ad", "MX Player", "mxplayer"),
            Triple("com.airtel.tv", "Airtel Xstream", "airtelxstream"),
            Triple("com.suntv.sunnxt", "Sun NXT", "sunnxt"),
            Triple("com.discoveryplus.mobile.android", "discovery+", "discoveryplus"),
            Triple("com.wbd.stream", "Max", "max"),
            Triple("com.hulu.livingroomplus", "Hulu", "hulu"),
            Triple("com.cbs.ott", "Paramount+", "paramountplus"),
            Triple("com.spotify.tv.android", "Spotify", "spotify"),
            Triple("com.plexapp.android", "Plex", "plex"),
            Triple("com.stremio.one", "Stremio", "stremio"),
            Triple("org.jellyfin.androidtv", "Jellyfin", "jellyfin"),
            Triple("ar.tvplayer.tv", "TiviMate", "tivimate"),
            Triple("com.crunchyroll.crunchyroid", "Crunchyroll", "crunchyroll"),
            Triple("tv.twitch.android.app", "Twitch", "twitch"),
            Triple("org.xbmc.kodi", "Kodi", "kodi"),
            Triple("org.videolan.vlc", "VLC", "vlc"),
            Triple("com.aurora.store", "Aurora Store", "aurorastore"),
            Triple("com.android.vending", "Google Play Store", "playstore"),
            Triple("org.localsend.localsend_app", "LocalSend", "localsend"),
            Triple("com.phlox.tvwebbrowser", "TV Bro", "tvbro"),
            Triple("com.micbridge.app", "MicBridge", "micbridge"),
            Triple("com.shevery.app", "Shevery", "shevery"),
            Triple("org.telegram.messenger", "Telegram", "telegram"),
            Triple("com.wireguard.android", "WireGuard VPN", "vpn"),
            Triple("com.android.tv.settings", "Settings", "settings"),
            Triple("com.google.android.documentsui", "Files", "files"),
            Triple("com.android.chrome", "Browser", "browser")
        )

        assertEquals(42, cases.size)
        for ((pkg, label, expected) in cases) {
            assertEquals("Mismatch for $pkg / $label", expected, BrandBannerFactory.detectBrandKey(pkg, label))
        }
    }

    @Test
    fun siblingGuardsPreventYoutubeAndPlexCollisions() {
        assertNotEquals("youtube", BrandBannerFactory.detectBrandKey("com.google.android.apps.youtube.music", "YouTube Music"))
        assertNotEquals("youtube", BrandBannerFactory.detectBrandKey("com.google.android.youtube.kids", "YouTube Kids"))
        assertNotEquals("youtube", BrandBannerFactory.detectBrandKey("com.google.android.apps.youtube.creator", "YouTube Studio"))
        assertNotEquals("youtube", BrandBannerFactory.detectBrandKey("com.google.android.youtube.tvunplugged", "YouTube TV"))

        assertNotEquals("plex", BrandBannerFactory.detectBrandKey("tv.plex.plexamp", "Plexamp"))
        assertNotEquals("plex", BrandBannerFactory.detectBrandKey("com.plex.dash", "Plex Dash"))
        assertNotEquals("airtelxstream", BrandBannerFactory.detectBrandKey("com.airtel.wynk", "Wynk Music"))
    }

    @Test
    fun genericCategoryBannersFlaggedForLabelOverlay() {
        assertTrue(BrandBannerFactory.isGenericCategoryBanner("com.android.chrome", "Chrome"))
        assertTrue(BrandBannerFactory.isGenericCategoryBanner("com.wireguard.android", "WireGuard VPN"))
        assertTrue(BrandBannerFactory.isGenericCategoryBanner("com.google.android.documentsui", "Files"))
        assertTrue(BrandBannerFactory.isGenericCategoryBanner("com.android.tv.settings", "Settings"))
        assertFalse(BrandBannerFactory.isGenericCategoryBanner("com.netflix.ninja", "Netflix"))
        assertFalse(BrandBannerFactory.isGenericCategoryBanner("org.smarttube.beta", "SmartTube"))
    }
}
