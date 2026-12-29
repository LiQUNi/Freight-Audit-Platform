package com.example.freightaudit.document.domain.mapper;

import java.util.List;
import java.util.Map;

/** 文档任务领取队列：security definer 函数返回待领取任务，不含租约写入。 */
public interface DocumentQueueMapper {
    List<Map<String,Object>> queue();
}
