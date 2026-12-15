package com.finance.dart.monitoring.service;

import com.finance.dart.api.common.entity.ScheduleJobEntity;
import com.finance.dart.api.common.entity.ScheduleRunHistoryEntity;
import com.finance.dart.api.common.repository.ScheduleJobRepository;
import com.finance.dart.api.common.service.schedule.ScheduleJobType;
import com.finance.dart.api.common.service.schedule.ScheduleManagerService;
import com.finance.dart.api.common.service.schedule.ScheduleRunHistoryService;
import com.finance.dart.api.common.service.schedule.ScheduleRunStatus;
import com.finance.dart.monitoring.dto.BatchJobStatusDto;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.support.CronExpression;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.finance.dart.api.common.service.schedule.ScheduleManagerService.SCHEDULE_ZONE;

/**
 * 정기 작업(배치) 상태 판정 — 실시간 대시보드용 (2026-12-15 추가)
 * - 배경: GitLab 토큰 만료로 DB 백업이 12-04~12-14 매일 실패했는데, 실패 기록은 스케줄 관리 화면에만 있어 11일간 몰랐음
 * - 판정: 마지막 성공 이후 "놓친 예정 회차" 수 — 0 정상 / 1 주의 / 2 이상 중단
 *   · 놓친 회차 = 그 회차에 실행을 시도했는데 실패했거나, 백엔드가 켜져 있었는데도 실행 기록이 없는 회차
 *   · 백엔드가 꺼져 있던(= 밤·주말 PC 꺼짐) 동안의 회차는 시도가 없으면 세지 않음 → 월요일 아침 오탐 방지
 * - 1분마다 DB 를 읽어 캐시, 스냅샷은 캐시만 읽음
 */
@Slf4j
@Service
public class BatchJobHealthService {

    public static final String STATE_OK = "OK";
    public static final String STATE_RUNNING = "RUNNING";
    public static final String STATE_WARN = "WARN";
    public static final String STATE_DOWN = "DOWN";
    public static final String STATE_NO_HISTORY = "NO_HISTORY";
    public static final String STATE_DISABLED = "DISABLED";

    /** k8s DB 백업 CronJob 주기 (Spring cron, 초 포함) — gos ncloud/backend/db/backup-cronjob.yml 의 schedule "0 15 * * *" 과 함께 수정 */
    static final String DB_BACKUP_CRON = "0 0 15 * * *";
    static final String DB_BACKUP_LABEL = "DB 백업";

    /** 예정 시각 뒤 이 시간 안에 기록이 없어도 놓친 것으로 보지 않음 (백업은 끝날 때만 기록, 패키지 설치 등 몇 분 걸림) */
    static final Duration SLOT_GRACE = Duration.ofHours(1);
    /** 놓친 회차 집계 상한 (화면에는 "N회차 이상") */
    static final int MISSED_SLOTS_CAP = 30;
    /** 이 회차 수 이상 놓치면 중단 */
    static final int DOWN_MISSED_SLOTS = 2;
    /** 마지막 성공 이후 실행 기록 조회 건수 (백업은 실패 시 하루 최대 7건 재시도 기록) */
    private static final int RECENT_HISTORY_LIMIT = 300;
    private static final String FLAG_YES = "Y";

    private final ScheduleJobRepository scheduleJobRepository;
    private final ScheduleRunHistoryService scheduleRunHistoryService;
    /** 백엔드 기동 시각 — 이후의 회차는 "켜져 있었으니 돌았어야 함" */
    private final ZonedDateTime upSince = ZonedDateTime.now(SCHEDULE_ZONE);

    private volatile List<BatchJobStatusDto> cachedStatus = List.of();

    public BatchJobHealthService(ScheduleJobRepository scheduleJobRepository,
                                 ScheduleRunHistoryService scheduleRunHistoryService) {
        this.scheduleJobRepository = scheduleJobRepository;
        this.scheduleRunHistoryService = scheduleRunHistoryService;
    }

    public List<BatchJobStatusDto> getCachedStatus() {
        return cachedStatus;
    }

    /**
     * 백엔드 스케줄 작업 전부 + 외부 작업(DB 백업) 상태 갱신
     */
    public void refresh() {
        ZonedDateTime now = ZonedDateTime.now(SCHEDULE_ZONE);
        List<BatchJobStatusDto> result = new ArrayList<>();
        for (ScheduleJobType type : ScheduleJobType.values()) {
            Optional<ScheduleJobEntity> config = scheduleJobRepository.findById(type.name());
            String cron = config.map(ScheduleJobEntity::getCronExpression).orElse(type.getDefaultCron());
            boolean enabled = config.map(c -> FLAG_YES.equals(c.getEnabled())).orElse(true);
            result.add(evaluateJob(type.name(), type.getLabel(), cron, enabled, now));
        }
        result.add(evaluateJob(ScheduleManagerService.DB_BACKUP_JOB_KEY, DB_BACKUP_LABEL, DB_BACKUP_CRON, true, now));
        cachedStatus = List.copyOf(result);
    }

    private BatchJobStatusDto evaluateJob(String key, String label, String cron, boolean enabled, ZonedDateTime now) {
        ScheduleRunHistoryEntity lastSuccess = scheduleRunHistoryService.getLastSuccessByJobKey(key).orElse(null);
        List<ScheduleRunHistoryEntity> recent = scheduleRunHistoryService.getRecent(key, RECENT_HISTORY_LIMIT);
        List<ScheduleRunHistoryEntity> sinceSuccess = lastSuccess == null ? recent
                : recent.stream().filter(h -> h.getStartedAt().isAfter(lastSuccess.getStartedAt())).toList();
        ScheduleRunHistoryEntity last = recent.isEmpty() ? null : recent.get(0);
        return evaluate(key, label, cron, enabled, last, lastSuccess, sinceSuccess, upSince, now);
    }

    /**
     * 상태 판정 (DB 없이 시험할 수 있게 분리)
     * @param last         마지막 실행 (없으면 null)
     * @param lastSuccess  마지막 성공 실행 (없으면 null)
     * @param sinceSuccess 마지막 성공 이후의 실행 기록 (실패·중단·실행 중)
     * @param upSince      백엔드 기동 시각
     */
    static BatchJobStatusDto evaluate(String key, String label, String cron, boolean enabled,
                                      ScheduleRunHistoryEntity last, ScheduleRunHistoryEntity lastSuccess,
                                      List<ScheduleRunHistoryEntity> sinceSuccess,
                                      ZonedDateTime upSince, ZonedDateTime now) {
        BatchJobStatusDto.BatchJobStatusDtoBuilder dto = BatchJobStatusDto.builder()
                .key(key)
                .label(label)
                .scheduleText(cron)
                .lastStatus(last != null ? last.getStatus() : null)
                .lastRunAt(last != null ? last.getStartedAt().toString() : null)
                .lastSuccessAt(lastSuccess != null ? lastSuccess.getStartedAt().toString() : null)
                .lastMessage(last != null ? last.getMessage() : null);

        if (!enabled) return dto.state(STATE_DISABLED).build();
        if (last == null) return dto.state(STATE_NO_HISTORY).build();
        if (lastSuccess == null) return dto.state(STATE_DOWN).build();

        CronExpression expression;
        try {
            expression = CronExpression.parse(cron);
        } catch (IllegalArgumentException e) {
            log.warn("[정기 작업 상태] {} cron 해석 실패 '{}': {}", key, cron, e.getMessage());
            return dto.state(STATE_WARN).build();
        }

        MissedSlots missed = countMissedSlots(expression, lastSuccess.getStartedAt().atZone(SCHEDULE_ZONE),
                sinceSuccess, upSince, now);
        dto.missedSlots(missed.count()).missedCapped(missed.capped());

        boolean running = ScheduleRunStatus.RUNNING.name().equals(last.getStatus());
        boolean lastFailed = !running && !ScheduleRunStatus.SUCCESS.name().equals(last.getStatus());
        String state;
        if (missed.count() >= DOWN_MISSED_SLOTS) state = STATE_DOWN;
        else if (missed.count() > 0) state = STATE_WARN;
        else if (running) state = STATE_RUNNING;
        else if (lastFailed) state = STATE_WARN;   // 아직 회차를 놓치진 않았지만 방금 실패 (재시도 중 등)
        else state = STATE_OK;
        return dto.state(state).build();
    }

    record MissedSlots(int count, boolean capped) {}

    /**
     * 마지막 성공 이후 (지금 - 유예) 까지의 예정 회차 중 놓친 회차 수
     * - 회차 구간 [예정 시각, 다음 예정 시각) 안에 실행 중 기록이 있으면 놓치지 않음
     * - 실패·중단 기록이 있으면 놓침
     * - 기록이 없으면 백엔드가 켜져 있던 회차만 놓침 (PC 꺼짐 제외)
     */
    static MissedSlots countMissedSlots(CronExpression cron, ZonedDateTime lastSuccessAt,
                                       List<ScheduleRunHistoryEntity> sinceSuccess,
                                       ZonedDateTime upSince, ZonedDateTime now) {
        ZonedDateTime cutoff = now.minus(SLOT_GRACE);
        int count = 0;
        ZonedDateTime slot = cron.next(lastSuccessAt);
        while (slot != null && !slot.isAfter(cutoff)) {
            if (count >= MISSED_SLOTS_CAP) return new MissedSlots(count, true);
            ZonedDateTime nextSlot = cron.next(slot);
            List<String> statuses = statusesBetween(sinceSuccess, slot, nextSlot);
            boolean running = statuses.contains(ScheduleRunStatus.RUNNING.name());
            boolean attempted = !statuses.isEmpty();
            boolean shouldHaveRun = !slot.isBefore(upSince);
            if (!running && (attempted || shouldHaveRun)) count++;
            slot = nextSlot;
        }
        return new MissedSlots(count, false);
    }

    /** [from, to) 구간에 시작한 실행들의 상태 (to 가 null 이면 끝 없음) */
    private static List<String> statusesBetween(List<ScheduleRunHistoryEntity> runs, ZonedDateTime from, ZonedDateTime to) {
        LocalDateTime start = from.toLocalDateTime();
        LocalDateTime end = to != null ? to.toLocalDateTime() : null;
        return runs.stream()
                .filter(h -> !h.getStartedAt().isBefore(start) && (end == null || h.getStartedAt().isBefore(end)))
                .map(ScheduleRunHistoryEntity::getStatus)
                .toList();
    }
}
