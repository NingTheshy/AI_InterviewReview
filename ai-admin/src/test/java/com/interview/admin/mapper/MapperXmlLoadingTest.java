package com.interview.admin.mapper;

import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.interview.auth.mapper.RbacMapper;
import com.interview.auth.mapper.UserMapper;
import com.interview.auth.mapper.UserRoleMapper;
import com.interview.interview.mapper.*;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** 验证跨模块 XML 的真实加载、接口绑定及动态 SQL，无需连接业务数据库。 */
class MapperXmlLoadingTest {
    private Configuration loadConfiguration() throws Exception {
        var resources = new PathMatchingResourcePatternResolver().getResources("classpath*:mapper/**/*.xml");
        assertEquals(10, resources.length);
        var factory = new MybatisSqlSessionFactoryBean();
        factory.setDataSource(mock(DataSource.class));
        factory.setMapperLocations(resources);
        var config = new com.baomidou.mybatisplus.core.MybatisConfiguration();
        config.setMapUnderscoreToCamelCase(true);
        factory.setConfiguration(config);
        return factory.getObject().getConfiguration();
    }

    private Map<String, Object> parameters() {
        Map<String, Object> params = new HashMap<>();
        params.put("id", 1L); params.put("userId", 2L); params.put("interviewId", 3L);
        params.put("experienceId", 4L); params.put("resumeId", 5L); params.put("token", "task-token");
        params.put("status", 0); params.put("deleted", 0); params.put("offset", 0); params.put("size", 10);
        params.put("ids", List.of(1L, 2L)); params.put("parentIds", List.of(1L, 2L));
        params.put("roleIds", List.of(1L, 2L));
        return params;
    }

    @Test
    void everyCustomMethodBindsAndBuildsSqlForBothFilterBranches() throws Exception {
        Configuration config = loadConfiguration();
        int count = 0;
        for (Class<?> mapper : List.of(AdminAuditLookupMapper.class, RbacMapper.class, UserMapper.class,
                UserRoleMapper.class, ExperienceInteractionMapper.class, InterviewCommentMapper.class,
                InterviewExperienceMapper.class, InterviewMapper.class, QuestionStandardCacheMapper.class,
                UserResumeMapper.class)) {
            assertTrue(config.hasMapper(mapper));
            for (var method : mapper.getDeclaredMethods()) {
                String id = mapper.getName() + "." + method.getName();
                assertTrue(config.hasStatement(id), id);
                var statement = config.getMappedStatement(id);
                Map<String, Object> params = parameters();
                assertFalse(statement.getBoundSql(params).getSql().isBlank(), id);
                for (String field : List.of("title", "userKeyword", "company", "position", "author",
                        "moderation", "keyword", "experience")) params.put(field, "sample");
                for (String field : List.of("from", "to", "startTime", "endTime")) {
                    params.put(field, java.time.LocalDateTime.of(2026, 1, 1, 0, 0));
                }
                params.put("parentId", 1L);
                assertFalse(statement.getBoundSql(params).getSql().isBlank(), id);
                assertTrue(statement.getResource().contains(".xml"), id);
                count++;
            }
        }
        assertEquals(64, count);
    }

    @Test
    void replyBranchesAndBatchPlaceholdersArePreserved() throws Exception {
        Configuration config = loadConfiguration();
        var thread = config.getMappedStatement(InterviewCommentMapper.class.getName() + ".selectThreadPage");
        var params = parameters();
        assertTrue(thread.getBoundSql(params).getSql().contains("c.parent_id IS NULL"));
        params.put("parentId", 1L);
        assertTrue(thread.getBoundSql(params).getSql().contains("c.parent_id = ?"));
        var roles = config.getMappedStatement(RbacMapper.class.getName() + ".selectPermissionCodesByRoleIds")
                .getBoundSql(params);
        assertEquals(2, roles.getParameterMappings().size());
        assertEquals(AdminAuditLookupMapper.ConfigLabel.class, config.getMappedStatement(
                AdminAuditLookupMapper.class.getName() + ".selectConfigLabels").getResultMaps().get(0).getType());
        assertEquals(com.interview.interview.entity.Interview.class, config.getMappedStatement(
                InterviewMapper.class.getName() + ".selectAdminPage").getResultMaps().get(0).getType());
    }
}
