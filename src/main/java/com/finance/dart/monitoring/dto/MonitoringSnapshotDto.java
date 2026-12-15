package com.finance.dart.monitoring.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MonitoringSnapshotDto {

    private List<ServiceStatusDto> services;
    private ProcessStatusDto buyProcess;
    private ProcessStatusDto sellProcess;
    private ResourceMetricsDto resources;
    private int holdingsCount;
    private int todayTradeCount;
    private int requestRate;
    private List<ServiceStatusDto> externalApis;
    private List<BatchJobStatusDto> batchJobs;       // 정기 작업 상태 (1분 갱신)
    private List<CredentialStatusDto> credentials;   // 인증 토큰 만료 (1분 갱신)
    private long timestamp;
}
