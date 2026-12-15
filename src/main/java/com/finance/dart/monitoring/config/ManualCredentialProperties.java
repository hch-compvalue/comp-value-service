package com.finance.dart.monitoring.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 직접 확인할 수 없는 인증 토큰의 만료일 (application.yml monitoring.credentials.manual)
 * - 백엔드가 토큰 값을 갖고 있지 않아 만료일만 적어 둠 → 토큰을 새로 발급하면 이 값도 함께 수정
 */
@Data
@Component
@ConfigurationProperties(prefix = "monitoring.credentials")
public class ManualCredentialProperties {

    private List<Item> manual = new ArrayList<>();

    @Data
    public static class Item {
        private String key;
        private String label;
        private String expiresAt;   // yyyy-MM-dd
    }
}
