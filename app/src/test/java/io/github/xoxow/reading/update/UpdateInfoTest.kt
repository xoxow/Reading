package io.github.xoxow.reading.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateInfoTest {
    @Test
    fun parsesCiVersionFile() {
        val info = UpdateInfo.parse("""{"versionCode": 42, "versionName": "0.1.42-m1", "commit": "4b72625", "fixedKey": true}""")
        assertEquals(UpdateInfo(42, "0.1.42-m1", "4b72625", true), info)
    }

    @Test
    fun offersOnlyNewerBuildsSignedWithTheFixedKey() {
        val fixed = UpdateInfo(42, "", "", fixedKey = true)
        assertTrue(fixed.isUpdateFor(41))
        assertFalse(fixed.isUpdateFor(42))
        assertFalse(fixed.isUpdateFor(43))
        // 임시 키로 서명된 빌드는 기존 앱 위에 설치되지 않으므로 권하지 않는다
        assertFalse(UpdateInfo(99, "", "", fixedKey = false).isUpdateFor(41))
        assertFalse(UpdateInfo.parse("""{"versionCode": 99}""").isUpdateFor(41))
    }
}
