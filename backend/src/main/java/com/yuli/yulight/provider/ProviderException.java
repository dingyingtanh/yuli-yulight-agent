package com.yuli.yulight.provider;

/** 表示供应商拒绝、执行失败或外部调用结果待核对。 */
public final class ProviderException extends RuntimeException {

    private final boolean outcomeUnknown;
    private final boolean terminalFailure;

    /** 使用应用提供的安全文案构造供应商错误，文案会显示给用户。 */
    public ProviderException(String message, boolean outcomeUnknown) {
        this(message, outcomeUnknown, false);
    }

    /** 使用应用提供的安全文案区分供应商终态失败和可用原任务 ID 查询的错误。 */
    public ProviderException(String message, boolean outcomeUnknown, boolean terminalFailure) {
        super(message);
        this.outcomeUnknown = outcomeUnknown;
        this.terminalFailure = terminalFailure;
    }

    /** 表明远程调用可能已受理但无法确认，调用方需要停止自动重新提交。 */
    public boolean outcomeUnknown() {
        return outcomeUnknown;
    }

    /** 仅在供应商明确报告终态失败或取消时返回真。 */
    public boolean terminalFailure() {
        return terminalFailure;
    }
}
