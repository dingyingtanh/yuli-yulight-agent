package com.yuli.yulight.provider;

/** 封装文生图提交和异步结果查询，便于替换模型供应商。 */
public interface ImageProvider {

    /** 声明提交结果未知时能否直接重做。只有无外部副作用的本地生成器启用。 */
    default boolean safeToRepeatSubmission() {
        return false;
    }

    /** 提交提示词，生成 1 至 4 张图片，或返回供后续查询的任务票据。 */
    GenerationResult submit(String prompt, int count);

    /** 查询现有任务票据，返回等待状态或已生成的图片。 */
    GenerationResult poll(String ticket);
}
