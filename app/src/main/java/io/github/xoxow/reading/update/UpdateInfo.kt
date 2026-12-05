package io.github.xoxow.reading.update

import org.json.JSONObject

/** 릴리스에 함께 올라가는 version.json (CI가 만든다). */
data class UpdateInfo(
    val versionCode: Long,
    val versionName: String,
    val commit: String,
    /** 고정 서명 키로 서명했는가. 아니면 기존 앱 위에 설치되지 않으므로 권하지 않는다. */
    val fixedKey: Boolean,
) {
    /** 지금 설치된 앱보다 새것이고, 덮어 설치할 수 있는가. */
    fun isUpdateFor(installedVersionCode: Long) = fixedKey && versionCode > installedVersionCode

    companion object {
        fun parse(json: String): UpdateInfo {
            val o = JSONObject(json)
            return UpdateInfo(
                versionCode = o.getLong("versionCode"),
                versionName = o.optString("versionName"),
                commit = o.optString("commit"),
                fixedKey = o.optBoolean("fixedKey", false),
            )
        }
    }
}
