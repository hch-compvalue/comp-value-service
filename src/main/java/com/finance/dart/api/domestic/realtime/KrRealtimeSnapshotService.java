package com.finance.dart.api.domestic.realtime;

import com.finance.dart.api.domestic.entity.KrStockEntity;
import com.finance.dart.api.domestic.kis.KisApi;
import com.finance.dart.api.domestic.kis.KisApiException;
import com.finance.dart.api.domestic.kis.KisClient;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.PriceLevel;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Snapshot;
import com.finance.dart.api.domestic.repository.KrStockRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.finance.dart.api.domestic.realtime.KrRealtimeParser.toDouble;
import static com.finance.dart.api.domestic.realtime.KrRealtimeParser.toLong;

/**
 * 실시간 시세 첫 화면 (snapshot) — REST 현재가(FHKST01010100) + 호가(FHKST01010200)
 * - 둘 중 하나라도 실패하면 snapshot 생략 (스트림은 계속)
 * - 타임아웃·재시도·한도는 KisClient 가 담당
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KrRealtimeSnapshotService {

    static final String MARKET_DIV_STOCK = "J";             // KIS 시장 구분: 주식

    private final KisClient kisClient;
    private final KrStockRepository stockRepository;

    public Optional<Snapshot> fetch(String code) {
        try {
            Map<?, ?> price = output(kisClient.get(KisApi.PRICE, params(code)), "output");
            Map<?, ?> asking = output(kisClient.get(KisApi.ASKING_PRICE, params(code)), "output1");
            return Optional.of(toSnapshot(code, stockName(code), price, asking));
        } catch (KisApiException e) {
            log.warn("[국내 실시간] {} snapshot 생략 (KIS 실패): {}", code, e.getMessage());
            return Optional.empty();
        }
    }

    /** REST 응답 → snapshot (부호는 전일 대비 부호 기준) */
    static Snapshot toSnapshot(String code, String name, Map<?, ?> price, Map<?, ?> asking) {
        String sign = str(price.get("prdy_vrss_sign"));
        return new Snapshot(code, name, str(asking.get("aspr_acpt_hour")),
                toLong(price.get("stck_prpr")),
                KrRealtimeParser.signed(toLong(price.get("prdy_vrss")), sign),
                KrRealtimeParser.signed(toDouble(price.get("prdy_ctrt")), sign),
                toLong(price.get("stck_sdpr")), toLong(price.get("stck_oprc")),
                toLong(price.get("stck_hgpr")), toLong(price.get("stck_lwpr")), toLong(price.get("acml_vol")),
                levels(asking, "askp", "askp_rsqn"), levels(asking, "bidp", "bidp_rsqn"),
                toLong(asking.get("total_askp_rsqn")), toLong(asking.get("total_bidp_rsqn")));
    }

    private static List<PriceLevel> levels(Map<?, ?> asking, String pricePrefix, String qtyPrefix) {
        List<PriceLevel> levels = new ArrayList<>(KrRealtimeParser.DEPTH);
        for (int i = 1; i <= KrRealtimeParser.DEPTH; i++) {
            levels.add(new PriceLevel(toLong(asking.get(pricePrefix + i)), toLong(asking.get(qtyPrefix + i))));
        }
        return levels;
    }

    /** 종목명 (종목 마스터) — 없거나 DB 오류면 null */
    private String stockName(String code) {
        try {
            return stockRepository.findById(code).map(KrStockEntity::getStockName).orElse(null);
        } catch (DataAccessException e) {
            log.warn("[국내 실시간] {} 종목명 조회 실패: {}", code, e.getMessage());
            return null;
        }
    }

    private static Map<String, String> params(String code) {
        return Map.of("FID_COND_MRKT_DIV_CODE", MARKET_DIV_STOCK, "FID_INPUT_ISCD", code);
    }

    private static Map<?, ?> output(Map<String, Object> body, String key) {
        return body.get(key) instanceof Map<?, ?> m ? m : Map.of();
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }
}
