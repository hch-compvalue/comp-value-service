package com.finance.dart.board.controller;

import com.finance.dart.board.dto.*;
import com.finance.dart.board.service.SymbolMemoService;
import com.finance.dart.board.service.TranRecordService;
import com.finance.dart.board.service.WatchStockService;
import com.finance.dart.common.dto.CommonResponse;
import com.finance.dart.common.logging.TransactionLogging;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;


@Slf4j
@AllArgsConstructor
@RequestMapping("tranrecord")
@RestController
public class TranRecordController {

    private final TranRecordService tranRecordService;
    private final SymbolMemoService symbolMemoService;
    private final WatchStockService watchStockService;


    /**
     * 거래기록 등록
     * @param reqBody
     * @return
     */
    @TransactionLogging
    @PostMapping("/regi")
    public ResponseEntity<CommonResponse<TranRecordDto>> regiTranRecord(HttpServletRequest request, @RequestBody TranRecordDto reqBody) {

        TranRecordDto result = tranRecordService.regiTranRecord(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(result), HttpStatus.OK);
    }

    /**
     * 거래기록 수정
     * @param request
     * @param reqBody
     * @return
     */
    @TransactionLogging
    @PostMapping("/modi")
    public ResponseEntity<CommonResponse<TranRecordDto>> modiTranRecord(HttpServletRequest request, @RequestBody TranRecordDto reqBody) {

        TranRecordDto result = tranRecordService.modiTranRecord(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(result), HttpStatus.OK);
    }

    /**
     * 거래기록 삭제
     * @param reqBody
     * @return
     */
    @TransactionLogging
    @PostMapping("/del")
    public ResponseEntity<CommonResponse<Void>> delTranRecord(HttpServletRequest request, @RequestBody TranRecordDto reqBody) {

        tranRecordService.delTranRecord(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(), HttpStatus.OK);
    }


    /**
     * 거래기록 목록 조회
     * @param request
     * @return
     */
    @TransactionLogging
    @GetMapping("")
    public ResponseEntity<CommonResponse<List<TranRecordDto>>> getTranRecordList(HttpServletRequest request) {

        List<TranRecordDto> response = tranRecordService.getTranRecordList(request);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 동기화 목표매도가 재계산 (캐시 만료 종목)
     * @param request
     * @param reqBody symbol
     * @return
     */
    @TransactionLogging
    @PostMapping("/sync-target")
    public ResponseEntity<CommonResponse<TranRecordDto>> syncTargetPrice(HttpServletRequest request, @RequestBody TranRecordDto reqBody)
            throws Exception {

        TranRecordDto response = tranRecordService.syncTargetPrice(request, reqBody.getSymbol(), reqBody.getMarket());

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 종목 메모 목록 조회 (로그인 회원)
     * @param request
     * @return
     */
    @TransactionLogging
    @GetMapping("/memo")
    public ResponseEntity<CommonResponse<List<SymbolMemoDto>>> getSymbolMemoList(HttpServletRequest request) {

        List<SymbolMemoDto> response = symbolMemoService.getMemoList(request);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 종목 메모 저장 (빈 메모 = 삭제)
     * @param request
     * @param reqBody symbol, memo
     * @return
     */
    @TransactionLogging
    @PostMapping("/memo")
    public ResponseEntity<CommonResponse<SymbolMemoDto>> saveSymbolMemo(HttpServletRequest request, @RequestBody SymbolMemoDto reqBody) {

        SymbolMemoDto response = symbolMemoService.saveMemo(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 찜한 종목 목록 조회 (로그인 회원, 시장별, 최근 등록순)
     * @param request
     * @param market US/KR (없으면 US)
     * @return
     */
    @TransactionLogging
    @GetMapping("/watch")
    public ResponseEntity<CommonResponse<List<WatchStockDto>>> getWatchList(HttpServletRequest request,
                                                                          @RequestParam(value = "market", required = false) String market) {

        List<WatchStockDto> response = watchStockService.getWatchList(request, market);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 찜한 종목 등록 (이미 있으면 기존 행 반환)
     * @param request
     * @param reqBody symbol, market, companyName, addPrice
     * @return
     */
    @TransactionLogging
    @PostMapping("/watch")
    public ResponseEntity<CommonResponse<WatchStockDto>> addWatch(HttpServletRequest request, @RequestBody WatchStockDto reqBody) {

        WatchStockDto response = watchStockService.addWatch(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 찜한 종목 메모 수정 (빈 메모 = 메모 제거)
     * @param request
     * @param reqBody id, memo
     * @return
     */
    @TransactionLogging
    @PostMapping("/watch/memo")
    public ResponseEntity<CommonResponse<WatchStockDto>> updateWatchMemo(HttpServletRequest request, @RequestBody WatchStockDto reqBody) {

        WatchStockDto response = watchStockService.updateMemo(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 찜한 종목 삭제
     * @param request
     * @param reqBody id
     * @return
     */
    @TransactionLogging
    @PostMapping("/watch/del")
    public ResponseEntity<CommonResponse<Void>> delWatch(HttpServletRequest request, @RequestBody WatchStockDto reqBody) {

        watchStockService.deleteWatch(request, reqBody);

        return new ResponseEntity<>(new CommonResponse<>(), HttpStatus.OK);
    }

    /**
     * 티커 당 현재가격 조회
     * @param reqBody
     * @return
     */
    @TransactionLogging
    @PostMapping("/price")
    public ResponseEntity<CommonResponse<List<TranRecordCurValueResDto>>> getTranRecordCurValue(
            @RequestBody TranRecordCurValueReqDto reqBody
            ) {

        Set<String> symbols = reqBody.getSymbols().stream().collect(Collectors.toSet());

        List<TranRecordCurValueResDto> response = tranRecordService.getCurValues(symbols, reqBody.getMarket());

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

    /**
     * 환율정보 조회
     * @param reqBody
     * @return
     */
    @TransactionLogging
    @PostMapping("/rate")
    public ResponseEntity<CommonResponse<TranRecordFxRateResDto>> getCurrencyRate(
            @RequestBody TranRecordFxRateReqDto reqBody
    ) {

        TranRecordFxRateResDto response = tranRecordService.getFxRate(reqBody.getCurrency());

        return new ResponseEntity<>(new CommonResponse<>(response), HttpStatus.OK);
    }

}