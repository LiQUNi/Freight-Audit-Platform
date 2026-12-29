package com.example.freightaudit.document.domain.mapper;

import java.io.InputStream;

/** 流式 bytea 结果包装：仅在 ResultHandler 回调、ResultSet 打开期间读取。 */
public class BinaryStream {
    private InputStream value;
    public InputStream getValue(){return value;}
    public void setValue(InputStream value){this.value=value;}
}
