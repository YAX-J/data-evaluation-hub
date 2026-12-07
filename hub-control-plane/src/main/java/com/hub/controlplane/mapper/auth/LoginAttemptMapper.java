package com.hub.controlplane.mapper.auth;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hub.controlplane.entity.auth.LoginAttemptEntity;
import org.apache.ibatis.annotations.Param;

/** LoginAttemptMapper 的纯数据库访问契约；项目业务 SQL 均由 XML 明确限定归属。 */
public interface LoginAttemptMapper extends BaseMapper<LoginAttemptEntity> {

    /**
     * 删除超过保留期的组织认证窗口。
     *
     * @return 受影响行数。
     */
    int clearExpired();

    /**
     * 以单条 UPSERT 返回真实次数，保留并发窗口语义。
     *
     * @param key 幂等请求键。
     * @return 数据库查询结果，不执行业务转换或异常判断。
     */
    int acquire(@Param("key") String key);
}
