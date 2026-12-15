package com.finance.dart.api.domestic.realtime;

import com.finance.dart.api.domestic.kis.KisApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * JDK java.net.http.WebSocket 기반 KIS 실시간 연결 (추가 의존성 없음)
 * - 타임아웃: 연결 10초 / 전송 5초 / 종료 3초 (재연결은 KrRealtimeQuoteService 가 담당)
 * - 웹소켓 Ping 은 JDK 가 자동 응답, KIS 의 PINGPONG(텍스트)은 서비스가 그대로 돌려보냄
 */
@Slf4j
@Component
public class JdkKisRealtimeConnector implements KisRealtimeConnector {

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(10);
    private static final long CONNECT_WAIT_MARGIN_SEC = 2;
    private static final long SEND_TIMEOUT_SEC = 5;
    private static final long CLOSE_TIMEOUT_SEC = 3;

    private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(CONNECT_TIMEOUT).build();

    @Override
    public Session connect(URI uri, Listener listener) {
        try {
            WebSocket ws = httpClient.newWebSocketBuilder()
                    .connectTimeout(CONNECT_TIMEOUT)
                    .buildAsync(uri, new Adapter(listener))
                    .get(CONNECT_TIMEOUT.toSeconds() + CONNECT_WAIT_MARGIN_SEC, TimeUnit.SECONDS);
            return new JdkSession(ws);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new KisApiException("웹소켓 연결 대기 중 인터럽트", e);
        } catch (ExecutionException e) {
            throw new KisApiException("웹소켓 연결 실패: " + rootMessage(e), e);
        } catch (TimeoutException e) {
            throw new KisApiException("웹소켓 연결 시간 초과", e);
        }
    }

    private static String rootMessage(Throwable t) {
        Throwable cause = t.getCause() != null ? t.getCause() : t;
        return cause.getClass().getSimpleName() + " " + cause.getMessage();
    }

    /** 전송은 한 번에 하나만 (JDK WebSocket 은 이전 전송이 끝나기 전 전송하면 IllegalStateException) */
    private static final class JdkSession implements Session {

        private final WebSocket ws;

        private JdkSession(WebSocket ws) {
            this.ws = ws;
        }

        @Override
        public synchronized void send(String text) {
            try {
                ws.sendText(text, true).get(SEND_TIMEOUT_SEC, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new KisApiException("웹소켓 전송 대기 중 인터럽트", e);
            } catch (ExecutionException | TimeoutException | IllegalStateException e) {
                throw new KisApiException("웹소켓 전송 실패: " + e.getMessage(), e);
            }
        }

        @Override
        public synchronized void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "").get(CLOSE_TIMEOUT_SEC, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException | IllegalStateException e) {
                log.debug("[KIS 실시간] 종료 프레임 전송 실패 (강제 종료): {}", e.getMessage());
            } finally {
                ws.abort();
            }
        }
    }

    /** 조각난 텍스트 프레임을 합쳐 전달, 종료·오류는 한 번만 알림 */
    private static final class Adapter implements WebSocket.Listener {

        private final Listener listener;
        private final StringBuilder buffer = new StringBuilder();
        private final AtomicBoolean closed = new AtomicBoolean(false);

        private Adapter(Listener listener) {
            this.listener = listener;
        }

        @Override
        public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                deliver(text);
            }
            ws.request(1);
            return null;
        }

        /** 처리 중 예외가 수신 루프를 죽이지 않도록 (죽으면 시세가 조용히 멈춤) */
        private void deliver(String text) {
            try {
                listener.onText(text);
            } catch (RuntimeException e) {
                log.error("[KIS 실시간] 수신 프레임 처리 오류", e);
            }
        }

        @Override
        public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
            notifyClosed("상대가 연결 종료 (" + statusCode + " " + reason + ")");
            return null;
        }

        @Override
        public void onError(WebSocket ws, Throwable error) {
            notifyClosed("연결 오류 (" + error.getClass().getSimpleName() + " " + error.getMessage() + ")");
        }

        private void notifyClosed(String reason) {
            if (closed.compareAndSet(false, true)) listener.onClosed(reason);
        }
    }
}
