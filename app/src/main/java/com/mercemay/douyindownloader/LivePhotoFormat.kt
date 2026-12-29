// Adapted from XHS_Downloader_Android by NEORUAA, https://github.com/NEORUAA/XHS_Downloader_Android
// Licensed under the GNU AGPL-3.0, see LICENSE. Modified: package name, legacy vivo paired output removed.
package com.mercemay.douyindownloader

enum class LivePhotoFormat {
    AUTO, STANDARD, XIAOMI, OPLUS, SAMSUNG, VIVO, HUAWEI;

    fun resolve(manufacturer: String, brand: String): LivePhotoFormat {
        if (this != AUTO) return this
        val names = setOf(manufacturer.lowercase(java.util.Locale.ROOT), brand.lowercase(java.util.Locale.ROOT))
        return when {
            names.any { it in setOf("oppo", "oneplus", "realme", "oplus") } -> OPLUS
            "samsung" in names -> SAMSUNG
            names.any { it in setOf("vivo", "iqoo") } -> VIVO
            names.any { it in setOf("huawei", "honor") } -> HUAWEI
            names.any { it in setOf("xiaomi", "redmi", "poco") } -> XIAOMI
            else -> STANDARD
        }
    }
}
