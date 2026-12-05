package com.aegis.api.dto;

import java.util.List;

/** 违规分页响应（total 用于前端分页，items 已按时间倒序） */
public record ViolationPage(List<ViolationView> items, long total, int page, int size) {
}
