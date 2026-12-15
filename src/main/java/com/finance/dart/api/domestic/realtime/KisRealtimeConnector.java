package com.finance.dart.api.domestic.realtime;

import com.finance.dart.api.domestic.kis.KisApiException;

import java.net.URI;

/**
 * KIS 실시간 웹소켓 연결 (테스트에서 가짜로 바꿀 수 있게 분리)
 */
public interface KisRealtimeConnector {

    /**
     * 연결 (타임아웃까지 대기)
     * @throws KisApiException 연결 실패·타임아웃
     */
    Session connect(URI uri, Listener listener);

    /** 열린 연결 */
    interface Session {
        /** 텍스트 프레임 전송 (동시 호출 안전) @throws KisApiException 전송 실패 */
        void send(String text);

        /** 연결 종료 — 이후 Listener 콜백이 와도 무시해야 함 */
        void close();
    }

    /** 수신 콜백 (웹소켓 스레드에서 호출) */
    interface Listener {
        /** 완성된 텍스트 프레임 (조각난 프레임은 합쳐서 전달) */
        void onText(String text);

        /** 상대가 닫음 또는 오류 */
        void onClosed(String reason);
    }
}
