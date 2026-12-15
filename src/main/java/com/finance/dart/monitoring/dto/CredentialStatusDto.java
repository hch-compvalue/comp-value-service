package com.finance.dart.monitoring.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 인증 토큰 만료 상태 — 실시간 대시보드 "토큰 만료" 칸
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class CredentialStatusDto {

    private String key;
    private String label;
    private String source;      // AUTO(작업이 실제 토큰으로 확인) / MANUAL(설정 파일에 적은 만료일)
    private String state;       // OK / WARN / DOWN / UNKNOWN
    private String expiresAt;   // 만료일 (ISO 날짜, 만료 없음·모름이면 null)
    private Long daysLeft;      // 남은 일수 (만료일 없으면 null)
    private String checkedAt;   // 마지막 확인 시각 (AUTO 만, ISO KST)
    private String message;     // 상태 설명
}
