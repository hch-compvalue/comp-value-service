package com.finance.dart.api.domestic.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.finance.dart.api.domestic.kis.KisApiException;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Orderbook;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Status;
import com.finance.dart.api.domestic.realtime.KrRealtimeDto.Trade;
import com.finance.dart.api.domestic.realtime.KrRealtimeParser.ControlFrame;
import com.finance.dart.api.domestic.realtime.KrRealtimeParser.DataFrame;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * 국내 종목 실시간 시세 (체결 H0STCNT0 + 호가 H0STASP0) — 조회 전용, 주문 기능 없음
 *
 * <p>KIS 는 앱키당 웹소켓 연결 1개만 허용(두 번째 연결은 OPSP8996 으로 끊김) → 백엔드가 연결 1개를 들고 모든 화면이 공유.
 * <ul>
 *   <li>첫 화면이 열 때 연결, 종목별 화면 수를 세어 첫 화면에 구독·마지막 화면이 닫히면 해제, 구독이 하나도 없으면 60초 뒤 연결 종료</li>
 *   <li>끊기면 1초부터 두 배씩(최대 60초) 재연결, 접속키 거부면 새로 발급 후 재연결, 재연결되면 보던 종목 전부 다시 구독</li>
 *   <li>동시에 볼 수 있는 종목 최대 5개 (세션당 등록 한도 41, 종목당 체결+호가 2개 사용)</li>
 *   <li>체결은 받는 즉시 전송, 호가는 종목별 최신 1건만 250ms 마다 전송 (초당 최대 4회 — 브라우저 과부하 방지)</li>
 *   <li>로컬(app.local=true)은 연결하지 않음 — 로컬이 연결하면 운영 연결이 끊김. snapshot + status disabled 만 보냄</li>
 *   <li>종료 신호를 받는 즉시 스트림·KIS 연결을 닫음 — 기다리면 배포 때 이전 서버가 앱키를 최대 30초 붙잡아 새 서버가 거절당함(12-16)</li>
 *   <li>앱키 사용 중(OPSP8996) 거절은 이전 연결이 곧 풀린다는 뜻 → 3초 간격으로 최대 60초 재시도, 화면엔 '연결 중'</li>
 * </ul>
 * 스레드: 연결 상태(connection·subscribed·재연결)는 scheduler(단일 스레드)에서만 바꾼다. 수신·전송은 웹소켓 스레드, 주기 작업은 ticker.
 */
@Slf4j
@Service
public class KrRealtimeQuoteService {

    static final int MAX_SYMBOLS = 5;
    static final Pattern CODE_PATTERN = Pattern.compile("^[0-9A-Z]{6}$");

    static final String EVENT_STATUS = "status";
    static final String EVENT_SNAPSHOT = "snapshot";
    static final String EVENT_TRADE = "trade";
    static final String EVENT_ORDERBOOK = "orderbook";

    static final String STATE_CONNECTING = "connecting";
    static final String STATE_LIVE = "live";
    static final String STATE_CLOSED = "closed";
    static final String STATE_DISABLED = "disabled";
    static final String STATE_LIMIT = "limit";
    static final String STATE_ERROR = "error";

    private static final long HEARTBEAT_SEC = 15;
    private static final long ORDERBOOK_FLUSH_MS = 250;
    private static final long SESSION_CHECK_SEC = 30;
    private static final long IDLE_CLOSE_SEC = 60;
    private static final long RECONNECT_BASE_MS = 1_000;
    private static final long RECONNECT_MAX_MS = 60_000;
    private static final long IN_USE_RETRY_MS = 3_000;         // 앱키 사용 중 — KIS 는 이전 연결이 닫히면 즉시 풀어 줌(12-16 실측 0.1초)
    private static final Duration IN_USE_RETRY_WINDOW = Duration.ofSeconds(60);   // 넘기면 일반 백오프·오류로
    private static final int RECONNECT_MAX_SHIFT = 6;           // 1초 × 2^6 = 64초 → 60초 상한
    private static final Duration APPROVAL_KEY_TTL = Duration.ofHours(12);   // KIS 유효 24시간, 여유 있게 갱신
    private static final int SNAPSHOT_THREADS = 2;
    private static final long SHUTDOWN_WAIT_SEC = 5;
    private static final String MSG_APPROVAL_HINT = "approval";  // 접속키 오류 응답 문구 (예: invalid approval)
    private static final String RT_OK = "0";

    static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final LocalTime SESSION_OPEN = LocalTime.of(9, 0);
    private static final LocalTime SESSION_CLOSE = LocalTime.of(15, 30);

    private final KisApprovalKeyClient approvalKeyClient;
    private final KisRealtimeConnector connector;
    private final KrRealtimeSnapshotService snapshotService;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final boolean isLocal;
    private final URI wsUri;

    /** 종목코드 → 보고 있는 화면 (추가·제거·한도 판단은 viewersLock 안에서) */
    private final Map<String, Set<KrRealtimeSink>> viewers = new ConcurrentHashMap<>();
    private final Object viewersLock = new Object();
    /** 구독 없이 heartbeat 만 받는 화면 (로컬 disabled) */
    private final Set<KrRealtimeSink> passiveSinks = ConcurrentHashMap.newKeySet();
    /** 체결 구독 성공 응답을 받은 종목 */
    private final Set<String> confirmed = ConcurrentHashMap.newKeySet();
    /** 종목별 아직 안 보낸 최신 호가 */
    private final Map<String, Orderbook> pendingOrderbooks = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(daemon("kr-realtime-conn"));
    private final ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(daemon("kr-realtime-tick"));
    private final ExecutorService snapshotExecutor = Executors.newFixedThreadPool(SNAPSHOT_THREADS, daemon("kr-realtime-snap"));

    // ---- 아래는 scheduler 스레드에서만 변경 (connection 은 수신 스레드가 읽으므로 volatile) ----
    private volatile Connection connection;
    private final Set<String> subscribed = new HashSet<>();
    private int failures;
    private String approvalKey;
    private Instant approvalKeyIssuedAt;
    private ScheduledFuture<?> reconnectFuture;
    private ScheduledFuture<?> idleCloseFuture;
    private Instant inUseSince;                                  // 앱키 사용 중 거절이 처음 난 시각 (연속 구간)
    /** 종료 시작 — 이후 새 화면은 받지 않음 (요청 스레드에서 읽음) */
    private volatile boolean shuttingDown;
    private Boolean lastSessionOpen;                             // ticker 전용

    @Autowired
    public KrRealtimeQuoteService(KisApprovalKeyClient approvalKeyClient, KisRealtimeConnector connector,
                                  KrRealtimeSnapshotService snapshotService, ObjectMapper objectMapper,
                                  @Value("${app.local}") boolean isLocal,
                                  @Value("${app.kis.ws-url}") String wsUrl) {
        this(approvalKeyClient, connector, snapshotService, objectMapper, Clock.system(KST), isLocal, wsUrl);
    }

    /** 테스트용 (시계 주입) */
    KrRealtimeQuoteService(KisApprovalKeyClient approvalKeyClient, KisRealtimeConnector connector,
                           KrRealtimeSnapshotService snapshotService, ObjectMapper objectMapper,
                           Clock clock, boolean isLocal, String wsUrl) {
        this.approvalKeyClient = approvalKeyClient;
        this.connector = connector;
        this.snapshotService = snapshotService;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.isLocal = isLocal;
        this.wsUri = URI.create(wsUrl);
        ticker.scheduleAtFixedRate(this::sendHeartbeats, HEARTBEAT_SEC, HEARTBEAT_SEC, TimeUnit.SECONDS);
        ticker.scheduleAtFixedRate(this::flushOrderbooks, ORDERBOOK_FLUSH_MS, ORDERBOOK_FLUSH_MS, TimeUnit.MILLISECONDS);
        ticker.scheduleAtFixedRate(this::checkSessionChange, SESSION_CHECK_SEC, SESSION_CHECK_SEC, TimeUnit.SECONDS);
    }

    // =====================================================================
    // 화면 등록 / 해제 (요청 스레드)
    // =====================================================================

    /** 화면 하나가 종목 시세를 보기 시작 */
    public void open(String rawCode, KrRealtimeSink sink) {
        String code = normalizeCode(rawCode);
        if (code == null) {
            sendStatus(sink, new Status(STATE_ERROR, "종목코드 형식이 올바르지 않습니다 (6자리 숫자·영문 대문자)"));
            sink.complete();
            return;
        }
        if (shuttingDown) {                                     // 종료 중 서버 — 닫으면 브라우저가 새 서버로 다시 연결
            sink.complete();
            return;
        }
        if (isLocal) {
            openPassive(code, sink);
            return;
        }
        if (!addViewer(code, sink)) {
            sendStatus(sink, new Status(STATE_LIMIT, "실시간 시세는 동시에 " + MAX_SYMBOLS + "종목까지만 볼 수 있습니다. 다른 화면을 닫은 뒤 다시 시도해 주세요"));
            sink.complete();
            return;
        }
        sendStatus(sink, confirmed.contains(code) ? sessionStatus() : connectingStatus());
        sendSnapshotAsync(code, sink);
        submit(this::reconcile);
    }

    /** 화면 종료 (완료·타임아웃·오류·전송 실패) — 여러 번 불려도 안전 */
    public void close(KrRealtimeSink sink) {
        passiveSinks.remove(sink);
        boolean removed = false;
        synchronized (viewersLock) {
            for (String code : List.copyOf(viewers.keySet())) {
                Set<KrRealtimeSink> sinks = viewers.get(code);
                if (sinks != null && sinks.remove(sink)) {
                    removed = true;
                    if (sinks.isEmpty()) viewers.remove(code);
                }
            }
        }
        if (removed) submit(this::reconcile);
    }

    /** 로컬: KIS 웹소켓에 연결하지 않고 snapshot + disabled 만 (스트림은 열어 둠 — 닫으면 브라우저가 자동 재접속을 반복) */
    private void openPassive(String code, KrRealtimeSink sink) {
        passiveSinks.add(sink);
        sendStatus(sink, new Status(STATE_DISABLED, "로컬 환경에서는 실시간 시세를 받지 않습니다 (운영 연결 보호)"));
        sendSnapshotAsync(code, sink);
    }

    /** 종목 한도 안이면 등록 — 이미 보는 종목은 한도와 무관 */
    private boolean addViewer(String code, KrRealtimeSink sink) {
        synchronized (viewersLock) {
            if (!viewers.containsKey(code) && viewers.size() >= MAX_SYMBOLS) return false;
            viewers.computeIfAbsent(code, k -> ConcurrentHashMap.newKeySet()).add(sink);
            return true;
        }
    }

    static String normalizeCode(String raw) {
        if (raw == null) return null;
        String code = raw.trim().toUpperCase();
        return CODE_PATTERN.matcher(code).matches() ? code : null;
    }

    private void sendSnapshotAsync(String code, KrRealtimeSink sink) {
        try {
            snapshotExecutor.execute(() -> snapshotService.fetch(code)
                    .ifPresent(snapshot -> sendJson(sink, EVENT_SNAPSHOT, snapshot)));
        } catch (RejectedExecutionException e) {
            log.debug("[국내 실시간] 종료 중이라 snapshot 생략: {}", code);
        }
    }

    // =====================================================================
    // 연결 관리 (scheduler 스레드)
    // =====================================================================

    /** 화면 목록에 맞춰 연결·구독 상태를 맞춘다 (여러 번 불려도 결과 같음) */
    private void reconcile() {
        if (viewers.isEmpty()) {
            cancelReconnect();
            if (isOpen()) syncSubscriptions(connection);
            scheduleIdleClose();
            return;
        }
        cancelIdleClose();
        if (connection == null) {
            if (reconnectFuture == null) connect();
            return;
        }
        if (isOpen()) syncSubscriptions(connection);
    }

    private void connect() {
        broadcastAll(connectingStatus());
        Connection conn = new Connection();
        connection = conn;
        try {
            approvalKey();                                  // 구독 프레임에 쓸 접속키 준비
            conn.session = connector.connect(wsUri, conn);
            log.info("[국내 실시간] KIS 웹소켓 연결 ({}종목)", viewers.size());
            syncSubscriptions(conn);
        } catch (KisApiException e) {
            connectionLost(conn, e.getMessage());
        }
    }

    /** 구독 = 보는 종목. 해제 먼저(등록 한도 확보), 그다음 새 종목 구독 */
    private void syncSubscriptions(Connection conn) {
        Set<String> wanted = Set.copyOf(viewers.keySet());
        try {
            for (String code : List.copyOf(subscribed)) {
                if (wanted.contains(code)) continue;
                sendSubscription(conn, code, false);
                subscribed.remove(code);
                confirmed.remove(code);
                pendingOrderbooks.remove(code);
            }
            for (String code : wanted) {
                if (subscribed.contains(code)) continue;
                sendSubscription(conn, code, true);
                subscribed.add(code);
            }
        } catch (KisApiException e) {
            connectionLost(conn, e.getMessage());
        }
    }

    private void sendSubscription(Connection conn, String code, boolean subscribe) {
        conn.session.send(KrRealtimeParser.subscriptionFrame(approvalKey, KrRealtimeParser.TR_TRADE, code, subscribe));
        conn.session.send(KrRealtimeParser.subscriptionFrame(approvalKey, KrRealtimeParser.TR_ORDERBOOK, code, subscribe));
        log.info("[국내 실시간] {} {}", code, subscribe ? "구독" : "구독 해제");
    }

    /** 연결 끊김·실패 — 보는 화면이 있으면 백오프 후 재연결 */
    private void connectionLost(Connection conn, String reason) {
        if (conn != connection) return;
        resetConnection();
        conn.closeQuietly();
        if (viewers.isEmpty()) return;
        failures++;
        log.warn("[국내 실시간] KIS 웹소켓 끊김 ({}회째): {}", failures, reason);
        broadcastAll(new Status(STATE_ERROR, "실시간 시세 연결 실패 — 잠시 후 다시 연결합니다 (" + reason + ")"));
        scheduleReconnect();
    }

    /** 앱키 사용 중 — 이전 연결(배포 중 이전 서버 등)이 풀릴 때까지 짧게 재시도, 오래가면 일반 끊김으로 */
    private void appKeyInUse(Connection conn) {
        Instant now = clock.instant();
        if (inUseSince == null) inUseSince = now;
        if (now.isAfter(inUseSince.plus(IN_USE_RETRY_WINDOW))) {
            connectionLost(conn, "같은 앱키의 실시간 연결이 이미 사용 중");
            return;
        }
        resetConnection();
        conn.closeQuietly();
        if (viewers.isEmpty()) return;
        log.info("[국내 실시간] 앱키 사용 중 → {}초 뒤 재시도 (이전 연결 정리 대기)", IN_USE_RETRY_MS / 1000);
        broadcastAll(new Status(STATE_CONNECTING, "이전 연결 정리 중 — 곧 연결됩니다"));
        cancelReconnect();
        reconnectFuture = scheduler.schedule(() -> {
            reconnectFuture = null;
            reconcile();
        }, IN_USE_RETRY_MS, TimeUnit.MILLISECONDS);
    }

    private void resetConnection() {
        connection = null;
        subscribed.clear();
        confirmed.clear();
        pendingOrderbooks.clear();
    }

    private void scheduleReconnect() {
        if (reconnectFuture != null) return;
        long delay = Math.min(RECONNECT_BASE_MS << Math.min(failures - 1, RECONNECT_MAX_SHIFT), RECONNECT_MAX_MS);
        reconnectFuture = scheduler.schedule(() -> {
            reconnectFuture = null;
            reconcile();
        }, delay, TimeUnit.MILLISECONDS);
    }

    private void cancelReconnect() {
        if (reconnectFuture == null) return;
        reconnectFuture.cancel(false);
        reconnectFuture = null;
    }

    private void scheduleIdleClose() {
        if (connection == null || idleCloseFuture != null) return;
        idleCloseFuture = scheduler.schedule(this::closeIfIdle, IDLE_CLOSE_SEC, TimeUnit.SECONDS);
    }

    private void cancelIdleClose() {
        if (idleCloseFuture == null) return;
        idleCloseFuture.cancel(false);
        idleCloseFuture = null;
    }

    private void closeIfIdle() {
        idleCloseFuture = null;
        if (!viewers.isEmpty() || connection == null) return;
        Connection conn = connection;
        resetConnection();
        failures = 0;
        inUseSince = null;
        conn.closeQuietly();
        log.info("[국내 실시간] 보는 화면 없음 {}초 → KIS 웹소켓 종료", IDLE_CLOSE_SEC);
    }

    /** 접속키 — 발급 후 12시간 재사용, 거부되면 invalidateApprovalKey 후 새로 발급 */
    private String approvalKey() {
        Instant now = clock.instant();
        if (approvalKey == null || approvalKeyIssuedAt.plus(APPROVAL_KEY_TTL).isBefore(now)) {
            approvalKey = approvalKeyClient.issue();
            approvalKeyIssuedAt = now;
        }
        return approvalKey;
    }

    private boolean isOpen() {
        return connection != null && connection.session != null;
    }

    // =====================================================================
    // 수신 처리 (웹소켓 스레드 → 상태 변경은 scheduler 로 넘김)
    // =====================================================================

    private void handleText(Connection conn, String text) {
        if (conn != connection) return;
        if (KrRealtimeParser.isDataFrame(text)) {
            KrRealtimeParser.parseDataFrame(text).ifPresent(this::dispatchData);
            return;
        }
        KrRealtimeParser.parseControl(text).ifPresent(frame -> {
            if (frame.isPingPong()) echo(conn, text);
            else submit(() -> handleAck(conn, frame));
        });
    }

    /** KIS PINGPONG 은 받은 그대로 돌려보내야 연결 유지 */
    private void echo(Connection conn, String text) {
        KisRealtimeConnector.Session session = conn.session;
        if (session == null) return;
        try {
            session.send(text);
        } catch (KisApiException e) {
            submit(() -> connectionLost(conn, e.getMessage()));
        }
    }

    /** 체결은 즉시, 호가는 최신 1건만 보관 (flushOrderbooks 가 전송) */
    private void dispatchData(DataFrame frame) {
        for (String[] record : frame.records()) {
            if (KrRealtimeParser.TR_TRADE.equals(frame.trId())) {
                Trade trade = KrRealtimeParser.toTrade(record);
                broadcast(trade.code(), EVENT_TRADE, trade);
            } else if (KrRealtimeParser.TR_ORDERBOOK.equals(frame.trId())) {
                Orderbook orderbook = KrRealtimeParser.toOrderbook(record);
                pendingOrderbooks.put(orderbook.code(), orderbook);
            }
        }
    }

    /** 구독 응답 — 체결 구독 성공이면 그 종목 화면에 live/closed, 접속키 거부면 새 키로 재연결 */
    private void handleAck(Connection conn, ControlFrame frame) {
        if (conn != connection) return;
        String msgCd = frame.msgCd();
        if (KrRealtimeParser.MSG_SUBSCRIBE_OK.equals(msgCd) || KrRealtimeParser.MSG_ALREADY_SUBSCRIBED.equals(msgCd)) {
            onSubscribed(frame);
            return;
        }
        if (KrRealtimeParser.MSG_UNSUBSCRIBE_OK.equals(msgCd) || RT_OK.equals(frame.rtCd())) return;

        log.warn("[국내 실시간] KIS 응답 오류 {} {} {} {}", frame.trId(), frame.trKey(), msgCd, frame.msg1());
        if (isApprovalRejected(frame)) {
            approvalKey = null;
            connectionLost(conn, "접속키 거부 (" + frame.msg1() + ")");
        } else if (KrRealtimeParser.MSG_APPKEY_IN_USE.equals(msgCd)) {
            appKeyInUse(conn);
        } else if (frame.trKey() != null) {
            broadcast(frame.trKey(), EVENT_STATUS, new Status(STATE_ERROR, "실시간 구독 실패 (" + frame.msg1() + ")"));
        }
    }

    private void onSubscribed(ControlFrame frame) {
        if (!KrRealtimeParser.TR_TRADE.equals(frame.trId()) || frame.trKey() == null) return;
        failures = 0;
        inUseSince = null;
        confirmed.add(frame.trKey());
        broadcast(frame.trKey(), EVENT_STATUS, sessionStatus());
    }

    private static boolean isApprovalRejected(ControlFrame frame) {
        return frame.msg1() != null && frame.msg1().toLowerCase().contains(MSG_APPROVAL_HINT);
    }

    // =====================================================================
    // 주기 작업 (ticker 스레드)
    // =====================================================================

    private void sendHeartbeats() {
        for (KrRealtimeSink sink : allSinks()) {
            if (!sink.heartbeat()) close(sink);
        }
    }

    private void flushOrderbooks() {
        for (String code : List.copyOf(pendingOrderbooks.keySet())) {
            Orderbook orderbook = pendingOrderbooks.remove(code);
            if (orderbook != null) broadcast(code, EVENT_ORDERBOOK, orderbook);
        }
    }

    /** 장 시작·마감 시각을 지나면 구독 중인 화면에 live/closed 다시 알림 */
    private void checkSessionChange() {
        boolean open = isRegularSession(ZonedDateTime.now(clock.withZone(KST)));
        if (lastSessionOpen != null && open != lastSessionOpen) {
            Status status = sessionStatus();
            confirmed.forEach(code -> broadcast(code, EVENT_STATUS, status));
        }
        lastSessionOpen = open;
    }

    // =====================================================================
    // 상태 문구
    // =====================================================================

    /** 정규장(평일 09:00~15:30)이면 live, 아니면 closed — 공휴일은 구분하지 않음(체결 없이 live 표시) */
    Status sessionStatus() {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(KST));
        if (isRegularSession(now)) return new Status(STATE_LIVE, "실시간 시세 수신 중");
        if (isWeekend(now)) return new Status(STATE_CLOSED, "주말 휴장입니다 (평일 09:00 개장)");
        if (now.toLocalTime().isBefore(SESSION_OPEN)) return new Status(STATE_CLOSED, "장 시작 전입니다 (09:00 개장)");
        return new Status(STATE_CLOSED, "장이 마감되었습니다 (15:30 마감)");
    }

    static boolean isRegularSession(ZonedDateTime now) {
        LocalTime t = now.toLocalTime();
        return !isWeekend(now) && !t.isBefore(SESSION_OPEN) && !t.isAfter(SESSION_CLOSE);
    }

    private static boolean isWeekend(ZonedDateTime now) {
        DayOfWeek d = now.getDayOfWeek();
        return d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY;
    }

    private static Status connectingStatus() {
        return new Status(STATE_CONNECTING, "실시간 시세 서버에 연결 중입니다");
    }

    // =====================================================================
    // 전송
    // =====================================================================

    private void broadcastAll(Status status) {
        for (String code : List.copyOf(viewers.keySet())) broadcast(code, EVENT_STATUS, status);
    }

    /** 한 번만 직렬화해서 그 종목의 모든 화면에 전송, 실패한 화면은 정리 */
    private void broadcast(String code, String event, Object data) {
        Set<KrRealtimeSink> sinks = viewers.get(code);
        if (sinks == null || sinks.isEmpty()) return;
        String json = toJson(data);
        if (json == null) return;
        for (KrRealtimeSink sink : List.copyOf(sinks)) {
            if (!sink.send(event, json)) close(sink);
        }
    }

    private void sendStatus(KrRealtimeSink sink, Status status) {
        sendJson(sink, EVENT_STATUS, status);
    }

    private void sendJson(KrRealtimeSink sink, String event, Object data) {
        String json = toJson(data);
        if (json != null && !sink.send(event, json)) close(sink);
    }

    private String toJson(Object data) {
        try {
            return objectMapper.writeValueAsString(data);
        } catch (JsonProcessingException e) {
            log.warn("[국내 실시간] 직렬화 실패: {}", e.getMessage());
            return null;
        }
    }

    private List<KrRealtimeSink> allSinks() {
        List<KrRealtimeSink> all = new ArrayList<>(passiveSinks);
        viewers.values().forEach(all::addAll);
        return all;
    }

    private void submit(Runnable task) {
        try {
            scheduler.execute(task);
        } catch (RejectedExecutionException e) {
            log.debug("[국내 실시간] 종료 중이라 작업 생략");
        }
    }

    private static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    // =====================================================================
    // 종료
    // =====================================================================

    /**
     * 종료 시작 즉시 정리 — ContextClosedEvent 는 웹 서버의 graceful shutdown(진행 중 요청 최대 30초 대기)보다 먼저 온다.
     * SSE 는 스스로 끝나지 않는 요청이라 그대로 두면 30초 동안 KIS 연결도 붙잡혀 새 서버가 OPSP8996 으로 거절당함
     */
    @EventListener(ContextClosedEvent.class)
    public void onContextClosed() {
        shuttingDown = true;
        List<KrRealtimeSink> sinks;
        synchronized (viewersLock) {
            sinks = allSinks();
            viewers.clear();
        }
        passiveSinks.clear();
        submit(() -> {
            cancelReconnect();
            cancelIdleClose();
            Connection conn = connection;
            resetConnection();
            if (conn != null) {
                conn.closeQuietly();
                log.info("[국내 실시간] 서버 종료 시작 → KIS 웹소켓 즉시 종료");
            }
        });
        sinks.forEach(KrRealtimeSink::complete);
    }

    @PreDestroy
    public void shutdown() {
        ticker.shutdownNow();
        snapshotExecutor.shutdownNow();
        submit(() -> {
            Connection conn = connection;
            resetConnection();
            if (conn != null) conn.closeQuietly();
        });
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(SHUTDOWN_WAIT_SEC, TimeUnit.SECONDS)) scheduler.shutdownNow();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        allSinks().forEach(KrRealtimeSink::complete);
    }

    /** KIS 연결 하나 — 이전 연결의 늦은 콜백은 conn != connection 으로 무시 */
    private final class Connection implements KisRealtimeConnector.Listener {

        private volatile KisRealtimeConnector.Session session;

        @Override
        public void onText(String text) {
            handleText(this, text);
        }

        @Override
        public void onClosed(String reason) {
            submit(() -> connectionLost(this, reason));
        }

        private void closeQuietly() {
            KisRealtimeConnector.Session s = session;
            if (s != null) s.close();
        }
    }
}
