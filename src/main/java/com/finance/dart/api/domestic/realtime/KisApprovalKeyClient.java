package com.finance.dart.api.domestic.realtime;

import com.finance.dart.api.domestic.kis.KisApiException;
import com.finance.dart.common.component.ConfigComponent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

/**
 * KIS 웹소켓 접속키(approval_key) 발급 — POST /oauth2/Approval
 * - REST 접근 토큰과 별개 (발급해도 REST 토큰에 영향 없음, 2026-12-15 실측). REST 토큰은 계속 trader만 발급
 * - 타임아웃: 연결 5초 / 응답 10초, 재시도: 최대 3회 (네트워크 오류·5xx만)
 */
@Slf4j
@Component
public class KisApprovalKeyClient {

    static final String APPROVAL_PATH = "/oauth2/Approval";
    private static final int MAX_RETRY = 3;
    private static final long RETRY_BACKOFF_MS = 1_000;
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final ParameterizedTypeReference<Map<String, Object>> MAP_TYPE = new ParameterizedTypeReference<>() {};

    private final ConfigComponent configComponent;
    private final RestTemplate restTemplate;

    @Value("${app.kis.base-url}")
    private String baseUrl;

    public KisApprovalKeyClient(ConfigComponent configComponent) {
        this.configComponent = configComponent;
        HttpComponentsClientHttpRequestFactory factory = new HttpComponentsClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        this.restTemplate = new RestTemplate(factory);
    }

    /**
     * 접속키 발급
     * @throws KisApiException 키 미설정, 재시도 후에도 실패
     */
    public String issue() {
        String appKey = configComponent.getKisAppKey();
        String appSecret = configComponent.getKisAppSecret();
        if (isBlank(appKey) || isBlank(appSecret)) {
            throw new KisApiException("KIS_APP_KEY / KIS_APP_SECRET 미설정");
        }
        HttpEntity<Map<String, String>> request = new HttpEntity<>(
                Map.of("grant_type", "client_credentials", "appkey", appKey, "secretkey", appSecret), jsonHeaders());

        String last = "";
        for (int attempt = 1; attempt <= MAX_RETRY; attempt++) {
            try {
                Map<String, Object> body = restTemplate.exchange(baseUrl + APPROVAL_PATH, HttpMethod.POST, request, MAP_TYPE).getBody();
                if (body != null && body.get("approval_key") instanceof String key && !key.isBlank()) {
                    log.info("[KIS 실시간] 웹소켓 접속키 발급");
                    return key;
                }
                last = "응답에 approval_key 없음";
                break;
            } catch (HttpStatusCodeException e) {
                last = "HTTP " + e.getStatusCode().value();
                if (!e.getStatusCode().is5xxServerError()) break;
            } catch (ResourceAccessException e) {
                last = "네트워크 오류: " + e.getMessage();
            }
            log.warn("[KIS 실시간] 접속키 발급 실패 ({}/{}): {}", attempt, MAX_RETRY, last);
            if (attempt < MAX_RETRY) sleep(RETRY_BACKOFF_MS * attempt);
        }
        throw new KisApiException("KIS 웹소켓 접속키 발급 실패: " + last);
    }

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KisApiException("접속키 재시도 대기 중 인터럽트", e);
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
