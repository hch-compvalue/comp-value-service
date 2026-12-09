package com.finance.dart.board.repository;

import com.finance.dart.api.common.constants.Market;
import com.finance.dart.board.entity.WatchStockEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

/**
 * 찜한 종목 Repository
 */
public interface WatchStockRepository extends JpaRepository<WatchStockEntity, Long> {

    List<WatchStockEntity> findByMember_IdAndMarketOrderByCreatedAtDesc(Long memberId, Market market);

    long countByMember_IdAndMarket(Long memberId, Market market);

    Optional<WatchStockEntity> findByMember_IdAndMarketAndSymbol(Long memberId, Market market, String symbol);
}
