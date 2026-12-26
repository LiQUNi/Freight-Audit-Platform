package com.example.freightaudit.document.extraction;

/** 模型调用端口：未配置密钥或 worker 角色时不可用，调用点必须保留人工录入路径。 */
public interface ModelGateway {
    boolean available();
    /** 场景用于观测标签；返回必须是 JSON 对象文本。 */
    String generate(String scene,String instructions,String input);
    /** 记录在不可变候选上的模型标识；未启用时为 manual。 */
    String model();
}
