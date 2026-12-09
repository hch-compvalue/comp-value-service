package com.finance.dart.board.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.finance.dart.member.entity.MemberEntity;
import com.finance.dart.api.common.constants.Market;
import jakarta.persistence.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 찜한 종목 테이블 (회원 + 시장 + 심볼 단위, 보유 여부와 무관)
 */
@Data
@Entity
@Table(name = "tran_record_watch",
       schema = "public",
       uniqueConstraints = {
            @UniqueConstraint(name = "uk_watch_member_market_symbol", columnNames = {"member_id", "market", "symbol"})
       },
       indexes = {
            @Index(name = "idx_watch_member", columnList = "member_id")
       }
)
public class WatchStockEntity {

    public static final int MEMO_MAX_LENGTH = 500;     // 메모 최대 길이
    public static final int MAX_PER_MARKET = 100;      // 회원당 시장별 최대 찜 개수

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;               // PK

    @JsonIgnore
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "member_id", nullable = false)
    private MemberEntity member;

    @Column(nullable = false)
    private String symbol;         // 티커 (국내는 6자리 코드)

    @Enumerated(EnumType.STRING)
    @Column(name = "market", nullable = false, length = 2, columnDefinition = Market.COLUMN_DEFINITION)
    private Market market = Market.US;  // 시장 (US/KR)

    private String companyName;    // 기업명

    private Double addPrice;       // 찜한 시점 가격 (해당 시장 통화)

    @Column(length = MEMO_MAX_LENGTH)
    private String memo;           // 메모

    private LocalDateTime createdAt = LocalDateTime.now();
    private LocalDateTime updatedAt = LocalDateTime.now();

    /** 시장 미지정 저장 방지 — 기본 US */
    @PrePersist
    private void defaultMarket() {
        if (market == null) market = Market.US;
    }
}
