package com.finance.dart.api.domestic.realtime;

import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 국내 종목 실시간 시세 SSE (로그인 사용자, 조회 전용)
 * named events: status / snapshot / trade / orderbook, 15초마다 heartbeat 주석
 *
 * 사용법: curl -N -b 'SESSION=...' 'http://localhost:18080/dart/kr/realtime/stream?code=005930'
 */
@RestController
@RequestMapping("kr/realtime")
@RequiredArgsConstructor
public class KrRealtimeController {

    /** 시간 제한 없음 — 끊긴 화면은 heartbeat 전송 실패로 정리 (MonitoringController 와 같음) */
    private static final long EMITTER_TIMEOUT_MS = Long.MAX_VALUE;

    private final KrRealtimeQuoteService realtimeQuoteService;

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@RequestParam(value = "code", required = false) String code) {
        SseEmitter emitter = new SseEmitter(EMITTER_TIMEOUT_MS);
        SseKrRealtimeSink sink = new SseKrRealtimeSink(emitter);
        emitter.onCompletion(() -> realtimeQuoteService.close(sink));
        emitter.onTimeout(() -> {
            realtimeQuoteService.close(sink);
            emitter.complete();
        });
        emitter.onError(ex -> realtimeQuoteService.close(sink));
        realtimeQuoteService.open(code, sink);
        return emitter;
    }
}
