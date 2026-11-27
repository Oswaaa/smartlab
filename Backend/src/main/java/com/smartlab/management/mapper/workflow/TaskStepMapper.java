package com.smartlab.management.mapper.workflow;

import com.smartlab.management.entity.workflow.TaskStep;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;

@Mapper
/**
 * TaskStep持久层数据库映射访问接口（MyBatis-Plus）。
 */
public interface TaskStepMapper extends BaseMapper<TaskStep> {

    @Select("SELECT * FROM \"TASK_STEP\" WHERE id = #{id} FOR UPDATE")
    TaskStep selectByIdForUpdate(Long id);
}

