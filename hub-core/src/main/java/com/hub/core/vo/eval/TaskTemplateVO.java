package com.hub.core.vo.eval;

import lombok.NoArgsConstructor;
import com.hub.core.bo.eval.TaskTemplateSnapshot;
import lombok.AllArgsConstructor;
import lombok.Data;

/** 项目模板发布状态与内容。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class TaskTemplateVO {

    /** 模板快照。 */
    private TaskTemplateSnapshot snapshot;

    /** 已发布。 */
    private boolean published;

    /** 内置只读。 */
    private boolean builtin;
}
