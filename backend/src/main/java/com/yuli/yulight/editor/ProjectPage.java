package com.yuli.yulight.editor;

import java.util.List;

/** 当前账号匹配搜索条件的一页作品。nextCursor 可用于相同条件的下一页，末页返回 null。 */
public record ProjectPage(List<ProjectView> items, String nextCursor) {
}
