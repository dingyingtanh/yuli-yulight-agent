package com.yuli.yulight.tool;

import java.util.Map;

/** 工具标识、中文名称和用于人工操作及模型规划的参数模式。 */
public record ToolDescriptor(String id, String label, Map<String, Object> parameters) {
}
