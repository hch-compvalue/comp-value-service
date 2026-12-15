package com.finance.dart.monitoring.service;

import com.finance.dart.monitoring.config.ManualCredentialProperties;
import com.finance.dart.monitoring.dto.CredentialStatusDto;
import com.finance.dart.monitoring.entity.CredentialStatusEntity;
import com.finance.dart.monitoring.repository.CredentialStatusRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

import static com.finance.dart.api.common.service.schedule.ScheduleManagerService.SCHEDULE_ZONE;

/**
 * 인증 토큰 만료 상태 — 실시간 대시보드용 (2026-12-15 추가)
 * - AUTO: 백엔드 밖 작업이 실제 토큰으로 확인해 tb_credential_status 에 기록 (예: DB 백업 CronJob → GitLab 토큰)
 * - MANUAL: application.yml 에 적은 만료일 (예: GitHub 배포 토큰 — ArgoCD·Actions 5곳)
 * - 만료 30일 전 주의, 7일 전(또는 만료·인증 실패) 중단
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CredentialHealthService {

    public static final String STATE_OK = "OK";
    public static final String STATE_WARN = "WARN";
    public static final String STATE_DOWN = "DOWN";
    public static final String STATE_UNKNOWN = "UNKNOWN";

    public static final String SOURCE_AUTO = "AUTO";
    public static final String SOURCE_MANUAL = "MANUAL";

    /** 백업 스크립트가 기록하는 확인 결과 (backup-cronjob.yml 과 일치) */
    static final String CHECK_AUTH_FAILED = "AUTH_FAILED";

    /** 만료 이 일수 이내면 주의 */
    static final long WARN_DAYS = 30;
    /** 만료 이 일수 이내면 중단 */
    static final long DOWN_DAYS = 7;

    private final CredentialStatusRepository credentialStatusRepository;
    private final ManualCredentialProperties manualCredentialProperties;

    private volatile List<CredentialStatusDto> cachedStatus = List.of();

    public List<CredentialStatusDto> getCachedStatus() {
        return cachedStatus;
    }

    public void refresh() {
        LocalDate today = LocalDate.now(SCHEDULE_ZONE);
        List<CredentialStatusDto> result = new ArrayList<>();
        credentialStatusRepository.findAll().forEach(e -> result.add(fromAuto(e, today)));
        manualCredentialProperties.getManual().forEach(m -> result.add(fromManual(m, today)));
        cachedStatus = List.copyOf(result);
    }

    static CredentialStatusDto fromAuto(CredentialStatusEntity e, LocalDate today) {
        CredentialStatusDto.CredentialStatusDtoBuilder dto = CredentialStatusDto.builder()
                .key(e.getCredentialKey())
                .label(e.getLabel() != null ? e.getLabel() : e.getCredentialKey())
                .source(SOURCE_AUTO)
                .checkedAt(e.getCheckedAt() != null ? e.getCheckedAt().toString() : null)
                .message(e.getMessage());
        if (CHECK_AUTH_FAILED.equals(e.getCheckStatus())) {
            return dto.state(STATE_DOWN).expiresAt(toText(e.getExpiresAt())).build();
        }
        return withExpiry(dto, e.getExpiresAt(), today).build();
    }

    static CredentialStatusDto fromManual(ManualCredentialProperties.Item m, LocalDate today) {
        CredentialStatusDto.CredentialStatusDtoBuilder dto = CredentialStatusDto.builder()
                .key(m.getKey())
                .label(m.getLabel())
                .source(SOURCE_MANUAL);
        try {
            LocalDate expiresAt = m.getExpiresAt() == null || m.getExpiresAt().isBlank() ? null : LocalDate.parse(m.getExpiresAt().trim());
            return withExpiry(dto, expiresAt, today).build();
        } catch (DateTimeParseException e) {
            log.warn("[토큰 만료] {} 만료일 형식 오류 '{}' (yyyy-MM-dd)", m.getKey(), m.getExpiresAt());
            return dto.state(STATE_UNKNOWN).message("만료일 형식 오류: " + m.getExpiresAt()).build();
        }
    }

    /** 만료일 → 남은 일수·상태 (만료일 없으면 만료 없는 토큰으로 보고 정상) */
    private static CredentialStatusDto.CredentialStatusDtoBuilder withExpiry(CredentialStatusDto.CredentialStatusDtoBuilder dto,
                                                                         LocalDate expiresAt, LocalDate today) {
        if (expiresAt == null) return dto.state(STATE_OK);
        long daysLeft = ChronoUnit.DAYS.between(today, expiresAt);
        String state = daysLeft <= DOWN_DAYS ? STATE_DOWN : daysLeft <= WARN_DAYS ? STATE_WARN : STATE_OK;
        return dto.expiresAt(expiresAt.toString()).daysLeft(daysLeft).state(state);
    }

    private static String toText(LocalDate date) {
        return date != null ? date.toString() : null;
    }
}
