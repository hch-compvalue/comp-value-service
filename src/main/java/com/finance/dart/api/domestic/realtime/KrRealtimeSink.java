package com.finance.dart.api.domestic.realtime;

/**
 * 시세를 받는 화면 하나 (SSE 연결) — 테스트에서 가짜로 바꿀 수 있게 분리
 */
public interface KrRealtimeSink {

    /** 이름 있는 이벤트 전송 — 실패(연결 끊김)면 false */
    boolean send(String event, String json);

    /** 연결 유지용 주석 전송 — 실패면 false */
    boolean heartbeat();

    /** 스트림 종료 */
    void complete();
}
