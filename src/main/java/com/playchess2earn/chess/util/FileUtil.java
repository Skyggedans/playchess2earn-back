package com.playchess2earn.chess.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class FileUtil {

    private final static String UUID_REGEX = "(?<=/)[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}(?=$|\\\\b)";

    public static String fileNameFromUrl(String fileUrl) {
        Pattern pattern = Pattern.compile(UUID_REGEX);
        Matcher matcher = pattern.matcher(fileUrl);
        if (matcher.find()) {
            return matcher.group();
        }
        return null;
    }

}
