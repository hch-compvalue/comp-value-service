package com.finance.dart.api.domestic.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Orderbook;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.PriceLevel;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Trade;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * KIS 실시간 웹소켓 프레임 해석 (상태 없음 — 단위 테스트 대상)
 * - 데이터: "암호화여부|TR_ID|건수|f0^f1^..." — 건수가 2 이상이면 레코드가 이어 붙어 옴
 * - 제어: JSON (구독 응답, PINGPONG)
 * - 필드 순서: KIS 공식 샘플(open-trading-api) 기준, 레코드 필드 수는 2026-12-15 실측 H0STCNT0 47개 / H0STASP0 63개
 */
public final class KrRealtimeParser {

    public static final String TR_TRADE = "H0STCNT0";       // 국내주식 실시간 체결가 (KRX)
    public static final String TR_ORDERBOOK = "H0STASP0";   // 국내주식 실시간 호가 (KRX)
    public static final String TR_PINGPONG = "PINGPONG";

    static final String MSG_SUBSCRIBE_OK = "OPSP0000";
    static final String MSG_UNSUBSCRIBE_OK = "OPSP0001";
    static final String MSG_ALREADY_SUBSCRIBED = "OPSP0002";
    static final String MSG_APPKEY_IN_USE = "OPSP8996";

    private static final String PLAIN = "0";                // 암호화 안 된 데이터 (체결·호가는 평문)
    private static final String FRAME_SEPARATOR = "\\|";
    private static final String FIELD_SEPARATOR = "\\^";
    private static final int FRAME_PARTS = 4;
    private static final String CUSTOMER_TYPE_PERSONAL = "P";
    private static final String TR_TYPE_SUBSCRIBE = "1";
    private static final String TR_TYPE_UNSUBSCRIBE = "2";

    /** TR별 레코드 필드 수 (2026-12-15 실측) — 안 맞으면 KIS가 뒤에 필드를 늘린 경우만(전체÷건수 ≥ 이 수) 허용 */
    private static final Map<String, Integer> RECORD_FIELDS = Map.of(TR_TRADE, 47, TR_ORDERBOOK, 63);

    // H0STCNT0 인덱스
    private static final int T_CODE = 0, T_TIME = 1, T_PRICE = 2, T_SIGN = 3, T_CHANGE = 4, T_RATE = 5,
            T_OPEN = 7, T_HIGH = 8, T_LOW = 9, T_VOLUME = 12, T_ACC_VOLUME = 13, T_STRENGTH = 18, T_SIDE = 21;
    private static final String SIDE_BUY_CODE = "1";
    private static final String SIDE_SELL_CODE = "5";
    static final String SIDE_BUY = "buy";
    static final String SIDE_SELL = "sell";

    // H0STASP0 인덱스
    private static final int O_CODE = 0, O_TIME = 1, O_ASK_PRICE = 3, O_BID_PRICE = 13, O_ASK_QTY = 23, O_BID_QTY = 33,
            O_TOTAL_ASK = 43, O_TOTAL_BID = 44;
    static final int DEPTH = 10;

    /** 전일 대비 부호: 4 하한, 5 하락 */
    private static final List<String> DOWN_SIGNS = List.of("4", "5");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private KrRealtimeParser() {}

    /** 데이터 프레임 (레코드별 필드 배열) */
    public record DataFrame(String trId, List<String[]> records) {}

    /** 제어 프레임 (JSON) — trKey: 종목코드, msgCd: 구독 응답 코드 */
    public record ControlFrame(String trId, String trKey, String rtCd, String msgCd, String msg1) {
        public boolean isPingPong() {
            return TR_PINGPONG.equals(trId);
        }
    }

    /** 데이터 프레임인가 (첫 글자 0/1, JSON 은 '{') */
    public static boolean isDataFrame(String text) {
        return text != null && !text.isEmpty() && (text.charAt(0) == '0' || text.charAt(0) == '1');
    }

    /** 데이터 프레임 → 레코드 목록. 암호화·형식 오류·필드 부족이면 empty */
    public static Optional<DataFrame> parseDataFrame(String text) {
        if (!isDataFrame(text)) return Optional.empty();
        String[] parts = text.split(FRAME_SEPARATOR, FRAME_PARTS);
        if (parts.length != FRAME_PARTS || !PLAIN.equals(parts[0])) return Optional.empty();
        String trId = parts[1];
        Integer count = toInt(parts[2]);
        if (count == null || count <= 0 || !RECORD_FIELDS.containsKey(trId)) return Optional.empty();

        String[] fields = parts[3].split(FIELD_SEPARATOR, -1);
        int perRecord = recordSize(trId, fields.length, count);
        if (perRecord == 0) return Optional.empty();

        List<String[]> records = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            records.add(Arrays.copyOfRange(fields, i * perRecord, (i + 1) * perRecord));
        }
        return Optional.of(new DataFrame(trId, records));
    }

    /** 레코드 하나의 필드 수 — 실측 수 우선, 아니면 균등 분할(실측 수 이상일 때만), 형식 오류면 0 */
    private static int recordSize(String trId, int totalFields, int count) {
        int known = RECORD_FIELDS.get(trId);
        if (totalFields == known * count) return known;
        boolean evenSplit = totalFields % count == 0 && totalFields / count >= known;
        return evenSplit ? totalFields / count : 0;
    }

    /** H0STCNT0 레코드 → trade */
    public static Trade toTrade(String[] f) {
        String sign = f[T_SIGN];
        return new Trade(f[T_CODE], f[T_TIME], toLong(f[T_PRICE]), signed(toLong(f[T_CHANGE]), sign),
                signed(toDouble(f[T_RATE]), sign), toLong(f[T_VOLUME]), toLong(f[T_ACC_VOLUME]),
                toDouble(f[T_STRENGTH]), side(f[T_SIDE]), toLong(f[T_OPEN]), toLong(f[T_HIGH]), toLong(f[T_LOW]));
    }

    /** H0STASP0 레코드 → orderbook */
    public static Orderbook toOrderbook(String[] f) {
        return new Orderbook(f[O_CODE], f[O_TIME], levels(f, O_ASK_PRICE, O_ASK_QTY), levels(f, O_BID_PRICE, O_BID_QTY),
                toLong(f[O_TOTAL_ASK]), toLong(f[O_TOTAL_BID]));
    }

    private static List<PriceLevel> levels(String[] f, int priceStart, int qtyStart) {
        List<PriceLevel> levels = new ArrayList<>(DEPTH);
        for (int i = 0; i < DEPTH; i++) {
            levels.add(new PriceLevel(toLong(f[priceStart + i]), toLong(f[qtyStart + i])));
        }
        return levels;
    }

    /** 체결구분 1 매수 / 5 매도 / 그 외(장전 등) null */
    static String side(String code) {
        if (SIDE_BUY_CODE.equals(code)) return SIDE_BUY;
        if (SIDE_SELL_CODE.equals(code)) return SIDE_SELL;
        return null;
    }

    /** 제어 프레임 (JSON) 해석 — JSON 이 아니면 empty */
    public static Optional<ControlFrame> parseControl(String text) {
        if (text == null || isDataFrame(text)) return Optional.empty();
        try {
            JsonNode root = MAPPER.readTree(text);
            JsonNode header = root.path("header");
            JsonNode body = root.path("body");
            return Optional.of(new ControlFrame(textOrNull(header, "tr_id"), textOrNull(header, "tr_key"),
                    textOrNull(body, "rt_cd"), textOrNull(body, "msg_cd"), textOrNull(body, "msg1")));
        } catch (JsonProcessingException e) {
            return Optional.empty();
        }
    }

    /** 구독(subscribe=true) / 해제 요청 프레임 */
    public static String subscriptionFrame(String approvalKey, String trId, String code, boolean subscribe) {
        ObjectNode root = MAPPER.createObjectNode();
        ObjectNode header = root.putObject("header");
        header.put("approval_key", approvalKey);
        header.put("custtype", CUSTOMER_TYPE_PERSONAL);
        header.put("tr_type", subscribe ? TR_TYPE_SUBSCRIBE : TR_TYPE_UNSUBSCRIBE);
        header.put("content-type", "utf-8");
        ObjectNode input = root.putObject("body").putObject("input");
        input.put("tr_id", trId);
        input.put("tr_key", code);
        return root.toString();
    }

    /** 하락·하한 부호인데 값이 양수면 음수로 (이미 음수면 그대로) */
    static Long signed(Long value, String sign) {
        return value != null && value > 0 && DOWN_SIGNS.contains(sign) ? -value : value;
    }

    static Double signed(Double value, String sign) {
        return value != null && value > 0 && DOWN_SIGNS.contains(sign) ? -value : value;
    }

    public static Long toLong(Object v) {
        if (v == null) return null;
        try {
            return Long.parseLong(v.toString().trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static Double toDouble(Object v) {
        if (v == null) return null;
        try {
            double d = Double.parseDouble(v.toString().trim());
            return Double.isFinite(d) ? d : null;      // NaN·Infinity 는 JSON 숫자가 아님
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer toInt(String v) {
        Long l = toLong(v);
        return l == null || l > Integer.MAX_VALUE ? null : l.intValue();
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }
}
