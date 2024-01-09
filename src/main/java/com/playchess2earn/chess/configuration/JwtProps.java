package com.playchess2earn.chess.configuration;

import com.playchess2earn.chess.exception.ApiException;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Data
@Configuration
@ConfigurationProperties("jwt")
public class JwtProps {

    private Map<String, RedirectUri> redirectsUri;

    public RedirectUri getRedirectUri(String key) {
        RedirectUri redirectUri = redirectsUri.get(key);
        if (redirectUri == null) {
            return redirectsUri.values()
                    .stream()
                    .filter(RedirectUri::getIsDefault)
                    .findFirst()
                    .orElseThrow(() -> new ApiException(400, "Redirect not found"));
        }
        return redirectUri;
    }

    @Data
    public static class RedirectUri {

        private String endpoint;

        private String host;

        private Boolean isDefault = false;

    }

}
