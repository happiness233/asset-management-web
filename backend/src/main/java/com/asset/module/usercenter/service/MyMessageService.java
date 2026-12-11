package com.asset.module.usercenter.service;

import com.asset.common.exception.BusinessException;
import com.asset.module.message.entity.SysMessage;
import com.asset.module.message.mapper.SysMessageMapper;
import com.asset.module.usercenter.dto.MyDtos;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 前台「系统消息」。
 *
 * <p><b>消息域隔离</b>：这里只读写 {@code sys_message}，接收人一律取 token，
 * 请求体里没有 userId。后台待办与管理员沟通走协同消息，绝不混进这张表。
 * 删除是逻辑删除（保留审计线索），且所有更新都必须带 {@code user_id} 条件，
 * 否则改一下 URL 里的 id 就能把别人的消息标成已读。
 */
@Service
public class MyMessageService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SysMessageMapper mapper;

    public MyMessageService(SysMessageMapper mapper) {
        this.mapper = mapper;
    }

    public List<MyDtos.MessageVO> list(Long userId) {
        List<SysMessage> rows = mapper.selectList(Wrappers.<SysMessage>lambdaQuery()
                .eq(SysMessage::getUserId, userId)
                .eq(SysMessage::getDeleted, 0)
                .orderByDesc(SysMessage::getCreatedAt)
                .orderByDesc(SysMessage::getId));
        List<MyDtos.MessageVO> result = new ArrayList<>(rows.size());
        for (SysMessage m : rows) {
            result.add(new MyDtos.MessageVO(
                    m.getId(), m.getUserId(), m.getMsgType(), m.getTitle(), m.getContent(),
                    m.getIsRead() != null && m.getIsRead() == 1,
                    m.getCreatedAt() == null ? "" : m.getCreatedAt().format(FMT),
                    m.getLink()));
        }
        return result;
    }

    public void read(Long userId, Long id) {
        SysMessage m = requireMine(userId, id);
        if (m.getIsRead() != null && m.getIsRead() == 1) return;
        mapper.update(null, Wrappers.<SysMessage>lambdaUpdate()
                .eq(SysMessage::getId, id)
                .eq(SysMessage::getUserId, userId)
                .set(SysMessage::getIsRead, 1)
                .set(SysMessage::getReadAt, LocalDateTime.now()));
    }

    public int readAll(Long userId) {
        return mapper.update(null, Wrappers.<SysMessage>lambdaUpdate()
                .eq(SysMessage::getUserId, userId)
                .eq(SysMessage::getDeleted, 0)
                .eq(SysMessage::getIsRead, 0)
                .set(SysMessage::getIsRead, 1)
                .set(SysMessage::getReadAt, LocalDateTime.now()));
    }

    public void delete(Long userId, Long id) {
        requireMine(userId, id);
        mapper.update(null, Wrappers.<SysMessage>lambdaUpdate()
                .eq(SysMessage::getId, id)
                .eq(SysMessage::getUserId, userId)
                .set(SysMessage::getDeleted, 1)
                .set(SysMessage::getDeletedAt, LocalDateTime.now()));
    }

    /** 默认只清已读，避免误删未读消息 */
    public int clear(Long userId, boolean onlyRead) {
        List<SysMessage> rows = mapper.selectList(Wrappers.<SysMessage>lambdaQuery()
                .select(SysMessage::getId)
                .eq(SysMessage::getUserId, userId)
                .eq(SysMessage::getDeleted, 0)
                .eq(onlyRead, SysMessage::getIsRead, 1));
        if (rows.isEmpty()) return 0;
        List<Long> ids = rows.stream().map(SysMessage::getId).toList();
        mapper.update(null, Wrappers.<SysMessage>lambdaUpdate()
                .in(SysMessage::getId, ids)
                .eq(SysMessage::getUserId, userId)
                .set(SysMessage::getDeleted, 1)
                .set(SysMessage::getDeletedAt, LocalDateTime.now()));
        return ids.size();
    }

    public long unread(Long userId) {
        return mapper.selectCount(Wrappers.<SysMessage>lambdaQuery()
                .eq(SysMessage::getUserId, userId)
                .eq(SysMessage::getDeleted, 0)
                .eq(SysMessage::getIsRead, 0));
    }

    /** 供法拍提醒等服务端业务写入消息：归属由调用方指定，但调用方必须已核验身份 */
    public void push(Long userId, String type, String title, String content, String link) {
        SysMessage m = new SysMessage();
        m.setUserId(userId);
        m.setMsgType(type == null ? SysMessage.TYPE_SYSTEM : type);
        m.setTitle(title);
        m.setContent(content);
        m.setLink(link);
        m.setIsRead(0);
        m.setDeleted(0);
        mapper.insert(m);
    }

    private SysMessage requireMine(Long userId, Long id) {
        SysMessage m = id == null ? null : mapper.selectById(id);
        if (m == null || !userId.equals(m.getUserId()) || (m.getDeleted() != null && m.getDeleted() == 1)) {
            throw BusinessException.notFound("消息不存在");
        }
        return m;
    }
}
