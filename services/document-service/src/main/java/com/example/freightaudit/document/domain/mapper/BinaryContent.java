package com.example.freightaudit.document.domain.mapper;

import java.io.InputStream;

/** 写入 bytea 的流式参数：调用方保证 stream 在 mapper 调用期间有效。 */
public record BinaryContent(InputStream stream,long size) {}
