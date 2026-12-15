package com.finance.dart.monitoring.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 정기 작업(배치) 상태 — 실시간 대시보드 "정기 작업" 칸
 * - 판정은 "마지막 성공 이후 지나간 예정 회차 수" 기준 (실패 기록이 없어도 아예 안 돈 경우까지 잡기 위해)
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BatchJobStatusDto {

    private String key;             // job_key (RECOMMENDED_STOCKS, DB_BACKUP 등)
    private String label;           // 화면 이름
    private String scheduleText;    // 실행 주기 (cron 원문)
    private String state;           // OK / RUNNING / WARN / DOWN / NO_HISTORY / DISABLED
    private String lastStatus;      // 마지막 실행 상태 (SUCCESS / FAILED / RUNNING / INTERRUPTED)
    private String lastRunAt;       // 마지막 실행 시작 (ISO, KST)
    private String lastSuccessAt;   // 마지막 성공 시작 (ISO, KST)
    private int missedSlots;        // 마지막 성공 이후 성공 없이 지나간 예정 회차 수
    private boolean missedCapped;   // missedSlots 가 집계 상한에 걸림 ("N회차 이상")
    private String lastMessage;     // 마지막 실행 메시지
}
