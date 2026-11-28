package com.smartlab.management.mapper.workflow;

import com.smartlab.management.entity.workflow.TaskStep;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;

@Mapper
/**
 * TaskStep持久层数据库映射访问接口（MyBatis-Plus）。
 */
public interface TaskStepMapper extends BaseMapper<TaskStep> {

    default TaskStep selectByIdForUpdate(Long id) {
        return selectOne(Wrappers.<TaskStep>lambdaQuery()
                .eq(TaskStep::getId, id)
                .last("FOR UPDATE"));
    }
}

