package com.irlstream.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** All keys, passwords and addresses are made up. */
class BackupSecretsTest {
    private val phone = AppSettings(
        profiles = listOf(
            StreamProfile("p1", "Twitch", "rtmp://live.example.invalid/app/SECRET1"),
            StreamProfile("p2", "OBS", "srt://10.0.0.1:9000?streamid=SECRET2&passphrase=SECRET3"),
        ),
        cameras = listOf(
            ExternalCamera(id = "c1", name = "Action", streamKey = "SECRET4", customUrl = "rtmp://u:SECRET5@example.invalid/live/SECRET6"),
        ),
        scenes = listOf(
            Scene(
                id = "s1",
                name = "Main",
                layers = listOf(SceneLayer(id = "l1", kind = LayerKind.BROWSER, url = "https://alerts.example.invalid/w/SECRET7?token=SECRET8")),
            ),
        ),
        djiWifiSsid = "net",
        djiWifiPassword = "SECRET9",
    )

    private fun exported() = BackupSecrets.strip(SettingsStore.toJson(phone))

    private fun imported(file: String, onto: AppSettings) =
        SettingsStore.fromJson(BackupSecrets.restore(file, SettingsStore.toJson(onto)))!!

    @Test fun exportCarriesNoSecrets() {
        assertFalse(exported().contains("SECRET"))
    }

    @Test fun urlsKeepWhatIsNotSecret() {
        assertEquals("rtmp://live.example.invalid/app", BackupSecrets.stripUrl("rtmp://live.example.invalid/app/key"))
        assertEquals("rtmp://example.invalid", BackupSecrets.stripUrl("rtmp://example.invalid/key"))
        assertEquals("srtla://example.invalid:5000", BackupSecrets.stripUrl("srtla://example.invalid:5000?streamid=key"))
        assertEquals("", BackupSecrets.stripUrl("not a url with a key"))
    }

    @Test fun importKeepsWhatThePhoneHas() {
        val result = imported(exported(), phone)
        assertEquals(phone.profiles, result.profiles)
        assertEquals(phone.cameras, result.cameras)
        assertEquals(phone.djiWifiPassword, result.djiWifiPassword)
        assertEquals(phone.scenes.first().layers.first().url, result.scenes.first().layers.first().url)
    }

    @Test fun aChangedServerDoesNotGetThePhonesKey() {
        val file = exported().replace("live.example.invalid", "other.example.invalid")
        assertEquals("rtmp://other.example.invalid/app", imported(file, phone).profiles.first().url)
    }

    @Test fun aPhoneWithoutThemGetsANewCameraKey() {
        val result = imported(exported(), AppSettings(profiles = emptyList(), cameras = emptyList()))
        assertNotEquals("", result.cameras.first().streamKey)
        assertEquals("", result.djiWifiPassword)
    }

    @Test fun anOldBackupWithSecretsStillImports() {
        val result = imported(SettingsStore.toJson(phone), AppSettings())
        assertEquals(phone.profiles, result.profiles)
        assertEquals(phone.cameras, result.cameras)
        assertEquals("SECRET9", result.djiWifiPassword)
    }
}
