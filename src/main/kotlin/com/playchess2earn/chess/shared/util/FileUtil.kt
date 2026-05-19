package com.playchess2earn.chess.shared.util

import java.util.regex.Pattern


object FileUtil {
    private const val UUID_REGEX =
        "(?<=/)[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}(?=$|\\\\b)"

    fun fileNameFromUrl(fileUrl: String): String? {
        val pattern = Pattern.compile(UUID_REGEX)
        val matcher = pattern.matcher(fileUrl)

        if (matcher.find()) {
            return matcher.group()
        }

        return null
    }
}