package com.finance.dart.board.dto;

import com.finance.dart.api.common.constants.Market;
import lombok.Data;

/**
 * 찜한 종목 DTO
 */
@Data
public class WatchStockDto {

    private Long id;                // PK
    private String symbol;          // 티커
    private Market market;          // 시장 (US/KR, 없으면 US)
    private String companyName;     // 기업명
    private Double addPrice;        // 찜한 시점 가격 (해당 시장 통화)
    private String memo;            // 메모
    private String createdAt;       // 찜한 일시 (ISO LocalDateTime)
}
