package com.yuli.yulight.provider;

import java.awt.image.BufferedImage;

/** 封装文生图、框选编辑提交和异步结果查询，便于替换模型供应商。 */
public interface ImageProvider {

    /** 返回本次提交使用的公开模型标识，供本人查看生成记录。未知时返回 null，不包含服务地址或凭据。 */
    default String modelName() {
        return null;
    }

    /** 声明提交结果未知时能否直接重做。只有无外部副作用的本地生成器启用。 */
    default boolean safeToRepeatSubmission() {
        return false;
    }

    /** 提交提示词，生成 1 至 4 张图片，或返回供后续查询的任务票据。 */
    GenerationResult submit(String prompt, int count);

    /** 判断当前模型和地域是否支持本应用的框选协议。功能开关、用户确认和额度由任务层另行校验。 */
    default boolean supportsRegion() {
        return false;
    }

    /**
     * 仅供已核验权限、用户确认及调用额度的任务使用。发送完整原图、原图像素选框和指令，申请一张候选。
     * box 按左、上、右、下排列，含左上不含右下。供应商不支持或请求失败时抛出 ProviderException。
     */
    default GenerationResult submitRegion(BufferedImage source, int[] box, String prompt) {
        throw new ProviderException("当前图片服务不支持框选重绘", false);
    }

    /** 查询现有任务票据，返回等待状态或已生成的图片。 */
    GenerationResult poll(String ticket);
}
