package com.asset.module.cs.dto;

import java.time.LocalDateTime;
import java.util.List;

/** 客服工单的请求 / 响应结构 */
public final class CsDtos {

    private CsDtos() {
    }

    public record CreateRequest(String category, String subject, String content,
                                Long listingId, Long sessionId) {
    }

    public record ReplyRequest(String content, Boolean internalOnly) {
    }

    public record AssignRequest(Long handlerId) {
    }

    public record CloseRequest(String result) {
    }

    /** 列表行：不返回正文，避免列表接口把整个会话拉下来 */
    public record TicketVO(Long id, String ticketNo, Long userId, String userName,
                           String category, String subject, String status,
                           String handlerName, Long listingId, Long sessionId, String priority,
                           int unread, String lastContent, LocalDateTime lastAt,
                           LocalDateTime createdAt, LocalDateTime closedAt) {
    }

    public record MessageVO(Long id, String senderType, String senderName, String content,
                            boolean internalOnly, LocalDateTime createdAt) {
    }

    public record DetailVO(TicketVO ticket, List<MessageVO> messages) {
    }

    public record UnreadVO(int unread) {
    }
}
