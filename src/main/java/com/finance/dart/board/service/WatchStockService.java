package com.finance.dart.board.service;

import com.finance.dart.api.common.constants.Market;
import com.finance.dart.board.dto.WatchStockDto;
import com.finance.dart.board.entity.WatchStockEntity;
import com.finance.dart.board.repository.WatchStockRepository;
import com.finance.dart.common.exception.BizException;
import com.finance.dart.common.util.StringUtil;
import com.finance.dart.member.dto.Member;
import com.finance.dart.member.entity.MemberEntity;
import com.finance.dart.member.service.MemberService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.AllArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 찜한 종목 서비스
 * - 로그인 회원 본인 데이터만 조회/등록/수정/삭제
 * - 같은 (회원, 시장, 심볼) 재등록은 기존 행 그대로 반환 (멱등)
 */
@Slf4j
@AllArgsConstructor
@Service
public class WatchStockService {

    private static final DateTimeFormatter CREATED_AT_FORMAT = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final WatchStockRepository watchStockRepository;
    private final MemberService memberService;

    /**
     * 로그인 회원의 시장별 찜한 종목 목록 (최근 등록순)
     * @param marketParam US/KR (없으면 US)
     */
    public List<WatchStockDto> getWatchList(HttpServletRequest request, String marketParam) {
        Long memberId = getLoginMemberId(request);
        Market market = parseMarket(marketParam);
        return watchStockRepository.findByMember_IdAndMarketOrderByCreatedAtDesc(memberId, market)
                .stream().map(this::toDto).toList();
    }

    /**
     * 찜한 종목 등록 (이미 있으면 기존 행 반환)
     * @param reqDto symbol, market, companyName, addPrice
     */
    public WatchStockDto addWatch(HttpServletRequest request, WatchStockDto reqDto) {
        Long memberId = getLoginMemberId(request);
        Market market = reqDto.getMarket() == null ? Market.US : reqDto.getMarket();
        String symbol = normalizeSymbol(reqDto.getSymbol(), market);

        Optional<WatchStockEntity> existing = watchStockRepository.findByMember_IdAndMarketAndSymbol(memberId, market, symbol);
        if (existing.isPresent()) return toDto(existing.get());

        checkMarketLimit(memberId, market);

        WatchStockEntity entity = newEntity(memberId, market, symbol, reqDto);
        return toDto(saveOrGetExisting(entity, memberId, market, symbol));
    }

    /**
     * 찜한 종목 메모 수정 (빈 메모 = 메모 제거)
     * @param reqDto id, memo
     */
    public WatchStockDto updateMemo(HttpServletRequest request, WatchStockDto reqDto) {
        Long memberId = getLoginMemberId(request);
        WatchStockEntity entity = getOwnedEntity(reqDto.getId(), memberId);

        entity.setMemo(normalizeMemo(reqDto.getMemo()));
        entity.setUpdatedAt(LocalDateTime.now());
        return toDto(watchStockRepository.save(entity));
    }

    /**
     * 찜한 종목 삭제
     * @param reqDto id
     */
    public void deleteWatch(HttpServletRequest request, WatchStockDto reqDto) {
        Long memberId = getLoginMemberId(request);
        WatchStockEntity entity = getOwnedEntity(reqDto.getId(), memberId);
        watchStockRepository.delete(entity);
    }

    /**
     * 시장 파라미터 변환 (없으면 US)
     */
    private Market parseMarket(String marketParam) {
        if (StringUtil.isStringEmpty(marketParam)) return Market.US;
        try {
            return Market.valueOf(marketParam.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException("시장 정보가 올바르지 않습니다.");
        }
    }

    /**
     * 심볼 정리 — 앞뒤 공백 제거, 미국은 대문자
     */
    private String normalizeSymbol(String rawSymbol, Market market) {
        String symbol = rawSymbol == null ? "" : rawSymbol.trim();
        if (symbol.isEmpty()) throw new BizException("종목 정보가 존재하지 않습니다.");
        return market == Market.US ? symbol.toUpperCase(Locale.ROOT) : symbol;
    }

    /**
     * 메모 정리 — 공백 제거, 빈 값은 null, 최대 길이 검사
     */
    private String normalizeMemo(String rawMemo) {
        String memo = rawMemo == null ? "" : rawMemo.trim();
        if (memo.length() > WatchStockEntity.MEMO_MAX_LENGTH) {
            throw new BizException("메모는 " + WatchStockEntity.MEMO_MAX_LENGTH + "자까지 입력할 수 있습니다.");
        }
        return memo.isEmpty() ? null : memo;
    }

    /**
     * 시장별 최대 개수 검사
     */
    private void checkMarketLimit(Long memberId, Market market) {
        if (watchStockRepository.countByMember_IdAndMarket(memberId, market) >= WatchStockEntity.MAX_PER_MARKET) {
            throw new BizException("찜한 종목은 시장별 최대 " + WatchStockEntity.MAX_PER_MARKET + "개까지 저장할 수 있습니다.");
        }
    }

    /**
     * 저장 — 동시 요청으로 유니크 제약에 걸리면 먼저 저장된 행 반환
     */
    private WatchStockEntity saveOrGetExisting(WatchStockEntity entity, Long memberId, Market market, String symbol) {
        try {
            return watchStockRepository.save(entity);
        } catch (DataIntegrityViolationException e) {
            log.warn("찜한 종목 중복 저장 감지 memberId={}, market={}, symbol={}", memberId, market, symbol);
            return watchStockRepository.findByMember_IdAndMarketAndSymbol(memberId, market, symbol)
                    .orElseThrow(() -> e);
        }
    }

    /**
     * 본인 소유 행 조회 (없거나 타인 소유면 예외)
     */
    private WatchStockEntity getOwnedEntity(Long id, Long memberId) {
        if (id == null) throw new BizException("찜한 종목 정보가 존재하지 않습니다.");
        WatchStockEntity entity = watchStockRepository.findById(id)
                .orElseThrow(() -> new BizException("찜한 종목 정보가 존재하지 않습니다."));
        if (entity.getMember() == null || !memberId.equals(entity.getMember().getId())) {
            throw new BizException("본인 찜한 종목만 수정/삭제할 수 있습니다.");
        }
        return entity;
    }

    private WatchStockEntity newEntity(Long memberId, Market market, String symbol, WatchStockDto reqDto) {
        MemberEntity member = new MemberEntity();
        member.setId(memberId);
        WatchStockEntity entity = new WatchStockEntity();
        entity.setMember(member);
        entity.setMarket(market);
        entity.setSymbol(symbol);
        entity.setCompanyName(reqDto.getCompanyName());
        entity.setAddPrice(reqDto.getAddPrice());
        return entity;
    }

    private WatchStockDto toDto(WatchStockEntity entity) {
        WatchStockDto dto = new WatchStockDto();
        dto.setId(entity.getId());
        dto.setSymbol(entity.getSymbol());
        dto.setMarket(entity.getMarket());
        dto.setCompanyName(entity.getCompanyName());
        dto.setAddPrice(entity.getAddPrice());
        dto.setMemo(entity.getMemo());
        dto.setCreatedAt(entity.getCreatedAt() == null ? null : entity.getCreatedAt().format(CREATED_AT_FORMAT));
        return dto;
    }

    private Long getLoginMemberId(HttpServletRequest request) {
        Member member = memberService.getLoginMember(request);
        if (member == null) throw new BizException("로그인이 필요합니다.");
        return member.getId();
    }
}
