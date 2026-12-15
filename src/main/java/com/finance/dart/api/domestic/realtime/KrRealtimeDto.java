package com.finance.dart.api.domestic.realtime;

import java.util.List;

/**
 * 국내 실시간 시세 SSE 이벤트 본문 (프론트 계약 — 필드명 바꾸지 말 것)
 * - 숫자는 JSON 숫자, 해석 못 하면 null
 */
public final class KrRealtimeDto {

    private KrRealtimeDto() {}

    /** 호가 한 단계 */
    public record PriceLevel(Long price, Long qty) {}

    /** status 이벤트 — state: connecting / live / closed / disabled / limit / error */
    public record Status(String state, String message) {}

    /** trade 이벤트 (H0STCNT0 실시간 체결) — side: buy(매수 체결) / sell(매도 체결) / null */
    public record Trade(String code, String time, Long price, Long change, Double changeRate,
                        Long volume, Long accVolume, Double strength, String side,
                        Long open, Long high, Long low) {}

    /** orderbook 이벤트 (H0STASP0 실시간 호가) — asks[0] 매도1호가, bids[0] 매수1호가 */
    public record Orderbook(String code, String time, List<PriceLevel> asks, List<PriceLevel> bids,
                            Long totalAskQty, Long totalBidQty) {}

    /** snapshot 이벤트 (접속 직후 1회, REST 현재가 + 호가) */
    public record Snapshot(String code, String name, String time, Long price, Long change, Double changeRate,
                           Long prevClose, Long open, Long high, Long low, Long accVolume,
                           List<PriceLevel> asks, List<PriceLevel> bids, Long totalAskQty, Long totalBidQty) {}
}
