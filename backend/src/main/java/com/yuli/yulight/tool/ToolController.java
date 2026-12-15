package com.yuli.yulight.tool;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 公开当前启用的工具参数模式。 */
@RestController
class ToolController {

    private final ToolRegistry registry;

    ToolController(ToolRegistry registry) {
        this.registry = registry;
    }

    /** 列出可用于手动编辑或 Agent 计划的工具。 */
    @GetMapping("/api/v1/tools")
    List<ToolDescriptor> tools() {
        return registry.descriptors();
    }
}
