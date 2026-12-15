package com.finance.dart.monitoring.entity;

import jakarta.persistence.*;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 인증 토큰 만료 확인 결과 (백엔드 밖 작업이 직접 기록)
 * - 예: k8s DB 백업 CronJob 이 실행마다 GitLab 토큰 만료일을 조회해 upsert (gos ncloud/backend/db/backup-cronjob.yml)
 * - 2026-12 GitLab 토큰 만료로 백업이 11일 실패한 뒤 추가 — 만료 전에 대시보드에서 보이게
 */
@Data
@NoArgsConstructor
@Entity
@Table(name = "tb_credential_status", schema = "public")
public class CredentialStatusEntity {

    @Id
    @Column(name = "credential_key", length = 50)
    private String credentialKey;           // 예: GITLAB_BACKUP_TOKEN

    @Column(name = "label", length = 100)
    private String label;                   // 화면 이름

    @Column(name = "expires_at")
    private LocalDate expiresAt;            // 만료일 (만료 없음·모름이면 null)

    @Column(name = "check_status", nullable = false, length = 20)
    private String checkStatus;             // OK(조회 성공) / AUTH_FAILED(토큰 거부 — 만료·폐기)

    @Column(name = "checked_at", nullable = false)
    private LocalDateTime checkedAt;        // 확인 시각 (KST)

    @Column(name = "message", length = 300)
    private String message;
}
