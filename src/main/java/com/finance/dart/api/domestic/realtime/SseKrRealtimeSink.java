package com.finance.dart.api.domestic.realtime;

import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;

/**
 * SseEmitter 기반 sink — 끊긴 연결에 보내면 IOException(쓰기 실패)·IllegalStateException(이미 완료)
 */
public class SseKrRealtimeSink implements KrRealtimeSink {

    private static final String HEARTBEAT_COMMENT = "heartbeat";

    private final SseEmitter emitter;

    public SseKrRealtimeSink(SseEmitter emitter) {
        this.emitter = emitter;
    }

    @Override
    public boolean send(String event, String json) {
        try {
            emitter.send(SseEmitter.event().name(event).data(json));
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        }
    }

    @Override
    public boolean heartbeat() {
        try {
            emitter.send(SseEmitter.event().comment(HEARTBEAT_COMMENT));
            return true;
        } catch (IOException | IllegalStateException e) {
            return false;
        }
    }

    @Override
    public void complete() {
        try {
            emitter.complete();
        } catch (IllegalStateException e) {
            // 이미 완료된 연결 — 할 일 없음
        }
    }
}
